/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.tools.internal.metalava;

import com.android.tools.internal.AgpVersion;

import org.jetbrains.annotations.Nullable;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses Metalava API signature files (format 4.0 and earlier), diffs two API surfaces, and formats
 * human-readable Markdown release notes.
 */
final class ApiReleaseNotesGenerator {

    static final String REPORT_FILE_NAME = "api-release-notes.md";

    private static final Pattern INCUBATING_ANNOTATION =
            Pattern.compile("(?<![\\w.$])@org\\.gradle\\.api\\.Incubating(?![\\w.$])");
    private static final Pattern DEPRECATED_ANNOTATION =
            Pattern.compile("(?<![\\w.$])@(?:java\\.lang\\.)?Deprecated(?![\\w.$])");
    private static final Pattern INACCESSIBLE_FROM_KOTLIN =
            Pattern.compile("(?<![\\w.$])@InaccessibleFromKotlin(?![\\w.$])");
    private static final Pattern TYPE_HEADER =
            Pattern.compile("(@interface|\\b(?:class|interface|enum))\\s+([\\w.$]+)");

    private ApiReleaseNotesGenerator() {}

    enum TypeKind {
        CLASS("class"),
        INTERFACE("interface"),
        ENUM("enum"),
        ANNOTATION("annotation");

        private final String label;

        TypeKind(String label) {
            this.label = label;
        }

        String getLabel() {
            return label;
        }

        static TypeKind fromKeyword(String keyword) {
            switch (keyword) {
                case "class":
                    return CLASS;
                case "interface":
                    return INTERFACE;
                case "enum":
                    return ENUM;
                case "@interface":
                    return ANNOTATION;
                default:
                    throw new IllegalArgumentException("Unknown type keyword: " + keyword);
            }
        }
    }

    enum MemberKind {
        CONSTRUCTOR("Constructor"),
        PROPERTY("Property"),
        METHOD("Method"),
        FIELD("Field"),
        ENUM_CONSTANT("Enum constant");

        private final String label;

        MemberKind(String label) {
            this.label = label;
        }

        String getLabel() {
            return label;
        }
    }

    static final class MemberKey implements Comparable<MemberKey> {
        private final MemberKind kind;
        private final String canonicalSignature;

        MemberKey(MemberKind kind, String canonicalSignature) {
            this.kind = kind;
            this.canonicalSignature = canonicalSignature;
        }

        MemberKind getKind() {
            return kind;
        }

        String getCanonicalSignature() {
            return canonicalSignature;
        }

        @Override
        public int compareTo(MemberKey other) {
            int cmp = Integer.compare(this.kind.ordinal(), other.kind.ordinal());
            if (cmp != 0) {
                return cmp;
            }
            return this.canonicalSignature.compareTo(other.canonicalSignature);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof MemberKey)) {
                return false;
            }
            MemberKey that = (MemberKey) o;
            return kind == that.kind && Objects.equals(canonicalSignature, that.canonicalSignature);
        }

        @Override
        public int hashCode() {
            return Objects.hash(kind, canonicalSignature);
        }
    }

    static final class MemberDefinition {
        private final MemberKind kind;
        private final String canonicalSignature;
        private final String displaySignature;
        private final boolean incubating;
        private final boolean deprecated;

        MemberDefinition(
                MemberKind kind,
                String canonicalSignature,
                String displaySignature,
                boolean incubating,
                boolean deprecated) {
            this.kind = kind;
            this.canonicalSignature = canonicalSignature;
            this.displaySignature = displaySignature;
            this.incubating = incubating;
            this.deprecated = deprecated;
        }

        MemberKey getKey() {
            return new MemberKey(kind, canonicalSignature);
        }

        MemberKind getKind() {
            return kind;
        }

        String getCanonicalSignature() {
            return canonicalSignature;
        }

        String getDisplaySignature() {
            return displaySignature;
        }

        boolean isIncubating() {
            return incubating;
        }

        boolean isDeprecated() {
            return deprecated;
        }
    }

    static final class ClassDefinition {
        private final String packageName;
        private final String className;
        private final TypeKind kind;
        private boolean incubating;
        private final boolean deprecated;
        private final Map<MemberKey, MemberDefinition> members = new LinkedHashMap<>();

        ClassDefinition(
                String packageName,
                String className,
                TypeKind kind,
                boolean incubating,
                boolean deprecated) {
            this.packageName = packageName;
            this.className = className;
            this.kind = kind;
            this.incubating = incubating;
            this.deprecated = deprecated;
        }

        String getPackageName() {
            return packageName;
        }

        String getClassName() {
            return className;
        }

        String getQualifiedName() {
            return packageName.isEmpty() ? className : packageName + "." + className;
        }

        TypeKind getKind() {
            return kind;
        }

        boolean isIncubating() {
            return incubating;
        }

        void markIncubating() {
            this.incubating = true;
        }

        boolean isDeprecated() {
            return deprecated;
        }

        Map<MemberKey, MemberDefinition> getMembers() {
            return members;
        }

        void addMember(MemberDefinition member) {
            members.putIfAbsent(member.getKey(), member);
        }
    }

    static final class MemberEntry {
        private final MemberKind kind;
        private final String displaySignature;
        private final boolean incubating;
        private final boolean deprecated;

        MemberEntry(
                MemberKind kind, String displaySignature, boolean incubating, boolean deprecated) {
            this.kind = kind;
            this.displaySignature = displaySignature;
            this.incubating = incubating;
            this.deprecated = deprecated;
        }

        MemberKind getKind() {
            return kind;
        }

        String getDisplaySignature() {
            return displaySignature;
        }

        boolean isIncubating() {
            return incubating;
        }

        boolean isDeprecated() {
            return deprecated;
        }
    }

    static final class ClassChangeGroup {
        @Nullable private TypeKind typeKind;
        private boolean typeIncubating;
        private boolean typeDeprecated;
        private final List<MemberEntry> members = new ArrayList<>();

        void setTypeChange(TypeKind kind, boolean incubating, boolean deprecated) {
            this.typeKind = kind;
            this.typeIncubating = incubating;
            this.typeDeprecated = deprecated;
        }

        void addMember(MemberEntry entry) {
            members.add(entry);
        }

        @Nullable
        TypeKind getTypeKind() {
            return typeKind;
        }

        boolean isTypeIncubating() {
            return typeIncubating;
        }

        boolean isTypeDeprecated() {
            return typeDeprecated;
        }

        List<MemberEntry> getMembers() {
            return members;
        }
    }

    static final class ChangeSection {
        // packageName -> (className -> ClassChangeGroup)
        private final TreeMap<String, TreeMap<String, ClassChangeGroup>> packages = new TreeMap<>();

        ClassChangeGroup getOrCreateClassGroup(String packageName, String className) {
            return packages.computeIfAbsent(packageName, k -> new TreeMap<>())
                    .computeIfAbsent(className, k -> new ClassChangeGroup());
        }

        boolean isEmpty() {
            return packages.isEmpty();
        }

        TreeMap<String, TreeMap<String, ClassChangeGroup>> getPackages() {
            return packages;
        }
    }

    static final class ApiDiff {
        private final ChangeSection stabilized = new ChangeSection();
        private final ChangeSection added = new ChangeSection();
        private final ChangeSection deprecated = new ChangeSection();
        private final ChangeSection removed = new ChangeSection();

        ChangeSection getStabilized() {
            return stabilized;
        }

        ChangeSection getAdded() {
            return added;
        }

        ChangeSection getDeprecated() {
            return deprecated;
        }

        ChangeSection getRemoved() {
            return removed;
        }

        boolean isEmpty() {
            return stabilized.isEmpty()
                    && added.isEmpty()
                    && deprecated.isEmpty()
                    && removed.isEmpty();
        }
    }

    static final class ResolvedSignatureFiles {
        private final File previousFile;
        private final File currentFile;
        private final String previousVersion;
        private final String currentVersion;

        ResolvedSignatureFiles(
                File previousFile,
                File currentFile,
                String previousVersion,
                String currentVersion) {
            this.previousFile = previousFile;
            this.currentFile = currentFile;
            this.previousVersion = previousVersion;
            this.currentVersion = currentVersion;
        }

        File getPreviousFile() {
            return previousFile;
        }

        File getCurrentFile() {
            return currentFile;
        }

        String getPreviousVersion() {
            return previousVersion;
        }

        String getCurrentVersion() {
            return currentVersion;
        }
    }

    static final class ModuleReport {
        private final String moduleName;
        @Nullable private final String previousVersion;
        @Nullable private final String currentVersion;
        @Nullable private final ApiDiff diff;
        @Nullable private final String note;

        private ModuleReport(
                String moduleName,
                @Nullable String previousVersion,
                @Nullable String currentVersion,
                @Nullable ApiDiff diff,
                @Nullable String note) {
            this.moduleName = moduleName;
            this.previousVersion = previousVersion;
            this.currentVersion = currentVersion;
            this.diff = diff;
            this.note = note;
        }

        static ModuleReport ofDiff(
                String moduleName, String previousVersion, String currentVersion, ApiDiff diff) {
            return new ModuleReport(moduleName, previousVersion, currentVersion, diff, null);
        }

        static ModuleReport ofNote(String moduleName, String note) {
            return new ModuleReport(moduleName, null, null, null, note);
        }

        String getModuleName() {
            return moduleName;
        }

        @Nullable
        String getPreviousVersion() {
            return previousVersion;
        }

        @Nullable
        String getCurrentVersion() {
            return currentVersion;
        }

        @Nullable
        ApiDiff getDiff() {
            return diff;
        }

        @Nullable
        String getNote() {
            return note;
        }
    }

    static ResolvedSignatureFiles resolveSignatureFiles(
            File previousApisDir,
            File currentInputDir,
            String agpBuildVersion,
            @Nullable String previousVersionOpt,
            @Nullable String currentVersionOpt) {
        File olderApiSignatureFile;
        String previousVersion;
        if (previousVersionOpt != null) {
            olderApiSignatureFile = new File(previousApisDir, previousVersionOpt + ".txt");
            if (!olderApiSignatureFile.exists()) {
                throw new IllegalArgumentException(
                        "Supplied previous-version ("
                                + previousVersionOpt
                                + ") is not present in "
                                + previousApisDir
                                + ".");
            }
            previousVersion = previousVersionOpt;
        } else {
            File[] files = previousApisDir.listFiles();
            Optional<AgpVersion> previousStableVersion =
                    files == null
                            ? Optional.empty()
                            : List.of(files).stream()
                                    .map(file -> AgpVersion.parseFileNameOrNull(file.getName()))
                                    .filter(Objects::nonNull)
                                    .max(Comparator.naturalOrder());
            if (previousStableVersion.isEmpty()) {
                throw new IllegalStateException(
                        "Could not find any API signature files in "
                                + previousApisDir
                                + ". Please run ./gradlew generateOldApis first.");
            }
            previousVersion = previousStableVersion.get().toString();
            olderApiSignatureFile = new File(previousApisDir, previousVersion + ".txt");
        }

        File currentApiSignatureFile;
        String currentVersion;
        if (currentVersionOpt != null) {
            currentApiSignatureFile = new File(previousApisDir, currentVersionOpt + ".txt");
            if (!currentApiSignatureFile.exists()) {
                throw new IllegalArgumentException(
                        "Supplied current-version ("
                                + currentVersionOpt
                                + ") is not present in "
                                + previousApisDir
                                + ".");
            }
            currentVersion = currentVersionOpt;
        } else {
            currentApiSignatureFile = new File(currentInputDir, "current.txt");
            if (!currentApiSignatureFile.exists()) {
                throw new IllegalStateException(
                        "Current API signature file does not exist: " + currentApiSignatureFile);
            }
            currentVersion = agpBuildVersion;
        }

        return new ResolvedSignatureFiles(
                olderApiSignatureFile, currentApiSignatureFile, previousVersion, currentVersion);
    }

    static Map<String, ClassDefinition> parseApiSignature(String inputString) {
        Map<String, ClassDefinition> classes = new LinkedHashMap<>();
        String currentPackage = "";
        ClassDefinition currentClass = null;

        try (BufferedReader br = new BufferedReader(new StringReader(inputString))) {
            String rawLine;
            while ((rawLine = br.readLine()) != null) {
                String line = rawLine.trim();
                if (line.isEmpty() || line.startsWith("//")) {
                    continue;
                }

                if (currentClass == null) {
                    if (line.startsWith("package ") && line.endsWith("{")) {
                        currentPackage = parsePackageName(line);
                    } else if (line.equals("}")) {
                        currentPackage = "";
                    } else if (!currentPackage.isEmpty()
                            && (line.endsWith("{") || line.endsWith("{}"))) {
                        ClassDefinition parsed = parseClassHeader(currentPackage, line);
                        classes.putIfAbsent(parsed.getQualifiedName(), parsed);
                        if (!line.endsWith("{}")) {
                            currentClass = classes.get(parsed.getQualifiedName());
                        }
                    }
                } else {
                    if (line.equals("}")) {
                        currentClass = null;
                    } else {
                        MemberDefinition member = parseMemberLine(line);
                        if (member != null) {
                            currentClass.addMember(member);
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        propagateIncubatingToNestedClasses(classes);
        return classes;
    }

    private static void propagateIncubatingToNestedClasses(Map<String, ClassDefinition> classes) {
        Set<String> incubatingClasses = new HashSet<>();
        for (ClassDefinition clazz : classes.values()) {
            if (clazz.isIncubating()) {
                incubatingClasses.add(clazz.getQualifiedName());
            }
        }
        if (incubatingClasses.isEmpty()) {
            return;
        }
        for (ClassDefinition clazz : classes.values()) {
            if (!clazz.isIncubating()
                    && isNestedInAny(clazz.getQualifiedName(), incubatingClasses)) {
                clazz.markIncubating();
            }
        }
    }

    private static boolean isNestedInAny(String qualifiedName, Set<String> outerClasses) {
        int dot = qualifiedName.lastIndexOf('.');
        while (dot > 0) {
            String prefix = qualifiedName.substring(0, dot);
            if (outerClasses.contains(prefix)) {
                return true;
            }
            dot = qualifiedName.lastIndexOf('.', dot - 1);
        }
        return false;
    }

    private static String parsePackageName(String packageLine) {
        String rest = packageLine.substring("package ".length()).trim();
        int end = 0;
        while (end < rest.length()
                && !Character.isWhitespace(rest.charAt(end))
                && rest.charAt(end) != '{') {
            end++;
        }
        return rest.substring(0, end);
    }

    private static ClassDefinition parseClassHeader(String packageName, String line) {
        String stripped = stripAnnotationArguments(line);
        Matcher matcher = TYPE_HEADER.matcher(stripped);
        if (!matcher.find()) {
            throw new IllegalArgumentException(
                    "Unable to parse class header in Metalava signature: " + line);
        }
        TypeKind kind = TypeKind.fromKeyword(matcher.group(1));
        String className = matcher.group(2);
        boolean isIncubating = INCUBATING_ANNOTATION.matcher(stripped).find();
        boolean isDeprecated = DEPRECATED_ANNOTATION.matcher(stripped).find();
        return new ClassDefinition(packageName, className, kind, isIncubating, isDeprecated);
    }

    @Nullable
    private static MemberDefinition parseMemberLine(String line) {
        int firstSpace = findFirstWhitespace(line);
        if (firstSpace < 0) {
            return null;
        }
        String keyword = line.substring(0, firstSpace);
        switch (keyword) {
            case "method":
                return parseCallableMember(MemberKind.METHOD, line);
            case "ctor":
                return parseCallableMember(MemberKind.CONSTRUCTOR, line);
            case "property":
                return parseValueMember(MemberKind.PROPERTY, line);
            case "field":
                return parseValueMember(MemberKind.FIELD, line);
            case "enum_constant":
                return parseValueMember(MemberKind.ENUM_CONSTANT, line);
            default:
                return null;
        }
    }

    @Nullable
    private static MemberDefinition parseCallableMember(MemberKind kind, String line) {
        int[] paramSpan = findParameterListSpan(line);
        if (paramSpan == null) {
            throw new IllegalArgumentException(
                    "Unable to find parameter list in callable signature: " + line);
        }
        String prefix = stripAnnotationArguments(line.substring(0, paramSpan[0]));
        if (INACCESSIBLE_FROM_KOTLIN.matcher(prefix).find()) {
            return null;
        }
        boolean isIncubating = INCUBATING_ANNOTATION.matcher(prefix).find();
        boolean isDeprecated = DEPRECATED_ANNOTATION.matcher(prefix).find();
        String name = extractLastToken(prefix);
        String rawParams = line.substring(paramSpan[0] + 1, paramSpan[1]);
        String displaySignature = name + "(" + rawParams + ")";
        String canonicalSignature = name + "(" + canonicalizeParameters(rawParams) + ")";
        return new MemberDefinition(
                kind, canonicalSignature, displaySignature, isIncubating, isDeprecated);
    }

    private static MemberDefinition parseValueMember(MemberKind kind, String line) {
        String stripped = stripAnnotationArguments(line);
        String declaration = stripInitializerAndComment(stripped);
        if (declaration.endsWith(";")) {
            declaration = declaration.substring(0, declaration.length() - 1).trim();
        }
        boolean isIncubating = INCUBATING_ANNOTATION.matcher(declaration).find();
        boolean isDeprecated = DEPRECATED_ANNOTATION.matcher(declaration).find();
        String name = extractLastToken(declaration);
        return new MemberDefinition(kind, name, name, isIncubating, isDeprecated);
    }

    @Nullable
    private static int[] findParameterListSpan(String line) {
        boolean inString = false;
        boolean inChar = false;
        int depth = 0;
        int start = -1;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inString) {
                if (c == '\\' && i + 1 < line.length()) {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
            } else if (inChar) {
                if (c == '\\' && i + 1 < line.length()) {
                    i++;
                } else if (c == '\'') {
                    inChar = false;
                }
            } else if (c == '"') {
                inString = true;
            } else if (c == '\'') {
                inChar = true;
            } else if (c == '(') {
                if (depth == 0) {
                    start = i;
                }
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0 && start >= 0) {
                    if (!isPrecededByAnnotationName(line, start)) {
                        return new int[] {start, i};
                    }
                    start = -1;
                }
            }
        }
        return null;
    }

    private static boolean isPrecededByAnnotationName(String line, int openParenIndex) {
        int j = openParenIndex - 1;
        while (j >= 0) {
            char c = line.charAt(j);
            if (Character.isLetterOrDigit(c) || c == '.' || c == '_' || c == '$') {
                j--;
            } else {
                return c == '@';
            }
        }
        return false;
    }

    private static String stripAnnotationArguments(String text) {
        StringBuilder out = new StringBuilder(text.length());
        int parenDepth = 0;
        boolean inString = false;
        boolean inChar = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (c == '\\' && i + 1 < text.length()) {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
            } else if (inChar) {
                if (c == '\\' && i + 1 < text.length()) {
                    i++;
                } else if (c == '\'') {
                    inChar = false;
                }
            } else if (c == '"') {
                inString = true;
            } else if (c == '\'') {
                inChar = true;
            } else if (c == '(') {
                parenDepth++;
            } else if (c == ')') {
                if (parenDepth > 0) {
                    parenDepth--;
                }
            } else if (parenDepth == 0) {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String stripInitializerAndComment(String text) {
        boolean inString = false;
        boolean inChar = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (c == '\\' && i + 1 < text.length()) {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
            } else if (inChar) {
                if (c == '\\' && i + 1 < text.length()) {
                    i++;
                } else if (c == '\'') {
                    inChar = false;
                }
            } else if (c == '"') {
                inString = true;
            } else if (c == '\'') {
                inChar = true;
            } else if (c == '=') {
                return text.substring(0, i).trim();
            } else if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
                return text.substring(0, i).trim();
            }
        }
        return text.trim();
    }

    private static String canonicalizeParameters(String rawParams) {
        String trimmed = rawParams.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        List<String> params = splitTopLevelParams(trimmed);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < params.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(extractParameterType(params.get(i)));
        }
        return sb.toString();
    }

    private static List<String> splitTopLevelParams(String rawParams) {
        List<String> result = new ArrayList<>();
        int angleDepth = 0;
        int parenDepth = 0;
        boolean inString = false;
        boolean inChar = false;
        int start = 0;
        for (int i = 0; i < rawParams.length(); i++) {
            char c = rawParams.charAt(i);
            if (inString) {
                if (c == '\\' && i + 1 < rawParams.length()) {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
            } else if (inChar) {
                if (c == '\\' && i + 1 < rawParams.length()) {
                    i++;
                } else if (c == '\'') {
                    inChar = false;
                }
            } else if (c == '"') {
                inString = true;
            } else if (c == '\'') {
                inChar = true;
            } else if (c == '<') {
                angleDepth++;
            } else if (c == '>') {
                if (angleDepth > 0) {
                    angleDepth--;
                }
            } else if (c == '(') {
                parenDepth++;
            } else if (c == ')') {
                if (parenDepth > 0) {
                    parenDepth--;
                }
            } else if (c == ',' && angleDepth == 0 && parenDepth == 0) {
                String param = rawParams.substring(start, i).trim();
                if (!param.isEmpty()) {
                    result.add(param);
                }
                start = i + 1;
            }
        }
        String tail = rawParams.substring(start).trim();
        if (!tail.isEmpty()) {
            result.add(tail);
        }
        return result;
    }

    private static String extractParameterType(String param) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int angleDepth = 0;
        int parenDepth = 0;
        boolean inString = false;
        boolean inChar = false;
        for (int i = 0; i < param.length(); i++) {
            char c = param.charAt(i);
            if (inString) {
                current.append(c);
                if (c == '\\' && i + 1 < param.length()) {
                    current.append(param.charAt(++i));
                } else if (c == '"') {
                    inString = false;
                }
            } else if (inChar) {
                current.append(c);
                if (c == '\\' && i + 1 < param.length()) {
                    current.append(param.charAt(++i));
                } else if (c == '\'') {
                    inChar = false;
                }
            } else if (c == '"') {
                inString = true;
                current.append(c);
            } else if (c == '\'') {
                inChar = true;
                current.append(c);
            } else if (c == '<') {
                angleDepth++;
                current.append(c);
            } else if (c == '>') {
                if (angleDepth > 0) {
                    angleDepth--;
                }
                current.append(c);
            } else if (c == '(') {
                parenDepth++;
                current.append(c);
            } else if (c == ')') {
                if (parenDepth > 0) {
                    parenDepth--;
                }
                current.append(c);
            } else if (Character.isWhitespace(c) && angleDepth == 0 && parenDepth == 0) {
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(c);
            }
        }
        if (current.length() > 0) {
            tokens.add(current.toString());
        }
        for (String token : tokens) {
            if (token.equals("optional") || token.equals("vararg") || token.startsWith("@")) {
                continue;
            }
            return token;
        }
        return param.trim();
    }

    private static int findFirstWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private static String extractLastToken(String text) {
        String trimmed = text.trim();
        int i = trimmed.length() - 1;
        while (i >= 0 && !Character.isWhitespace(trimmed.charAt(i))) {
            i--;
        }
        String token = trimmed.substring(i + 1);
        if (token.isEmpty()) {
            throw new IllegalArgumentException("Could not extract identifier from: " + text);
        }
        return token;
    }

    static ApiDiff computeDiff(
            Map<String, ClassDefinition> oldApis, Map<String, ClassDefinition> currentApis) {
        ApiDiff diff = new ApiDiff();

        TreeSet<String> allClassNames = new TreeSet<>();
        allClassNames.addAll(oldApis.keySet());
        allClassNames.addAll(currentApis.keySet());

        for (String fqName : allClassNames) {
            ClassDefinition oldClass = oldApis.get(fqName);
            ClassDefinition currentClass = currentApis.get(fqName);

            if (currentClass != null && oldClass == null) {
                diff.getAdded()
                        .getOrCreateClassGroup(
                                currentClass.getPackageName(), currentClass.getClassName())
                        .setTypeChange(
                                currentClass.getKind(),
                                currentClass.isIncubating(),
                                currentClass.isDeprecated());
            } else if (currentClass == null && oldClass != null) {
                diff.getRemoved()
                        .getOrCreateClassGroup(oldClass.getPackageName(), oldClass.getClassName())
                        .setTypeChange(
                                oldClass.getKind(),
                                oldClass.isIncubating(),
                                oldClass.isDeprecated());
            } else if (currentClass != null) {
                if (oldClass.isIncubating() && !currentClass.isIncubating()) {
                    diff.getStabilized()
                            .getOrCreateClassGroup(
                                    currentClass.getPackageName(), currentClass.getClassName())
                            .setTypeChange(
                                    currentClass.getKind(), false, currentClass.isDeprecated());
                }
                if (!oldClass.isDeprecated() && currentClass.isDeprecated()) {
                    diff.getDeprecated()
                            .getOrCreateClassGroup(
                                    currentClass.getPackageName(), currentClass.getClassName())
                            .setTypeChange(
                                    currentClass.getKind(), currentClass.isIncubating(), false);
                }

                diffMembers(oldClass, currentClass, diff);
            }
        }

        return diff;
    }

    private static void diffMembers(
            ClassDefinition oldClass, ClassDefinition currentClass, ApiDiff diff) {
        TreeSet<MemberKey> allKeys = new TreeSet<>();
        allKeys.addAll(oldClass.getMembers().keySet());
        allKeys.addAll(currentClass.getMembers().keySet());

        String pkg = currentClass.getPackageName();
        String cls = currentClass.getClassName();

        for (MemberKey key : allKeys) {
            MemberDefinition oldMember = oldClass.getMembers().get(key);
            MemberDefinition currentMember = currentClass.getMembers().get(key);

            if (currentMember != null && oldMember == null) {
                boolean incubating = currentMember.isIncubating() || currentClass.isIncubating();
                diff.getAdded()
                        .getOrCreateClassGroup(pkg, cls)
                        .addMember(
                                new MemberEntry(
                                        currentMember.getKind(),
                                        currentMember.getDisplaySignature(),
                                        incubating,
                                        currentMember.isDeprecated()));
            } else if (currentMember == null && oldMember != null) {
                boolean incubating = oldMember.isIncubating() || oldClass.isIncubating();
                diff.getRemoved()
                        .getOrCreateClassGroup(pkg, cls)
                        .addMember(
                                new MemberEntry(
                                        oldMember.getKind(),
                                        oldMember.getDisplaySignature(),
                                        incubating,
                                        oldMember.isDeprecated()));
            } else if (currentMember != null) {
                if (oldMember.isIncubating()
                        && !currentMember.isIncubating()
                        && !currentClass.isIncubating()) {
                    diff.getStabilized()
                            .getOrCreateClassGroup(pkg, cls)
                            .addMember(
                                    new MemberEntry(
                                            currentMember.getKind(),
                                            currentMember.getDisplaySignature(),
                                            false,
                                            currentMember.isDeprecated()));
                }
                if (!oldMember.isDeprecated() && currentMember.isDeprecated()) {
                    boolean incubating =
                            currentMember.isIncubating() || currentClass.isIncubating();
                    diff.getDeprecated()
                            .getOrCreateClassGroup(pkg, cls)
                            .addMember(
                                    new MemberEntry(
                                            currentMember.getKind(),
                                            currentMember.getDisplaySignature(),
                                            incubating,
                                            false));
                }
            }
        }
    }

    static String renderModuleReport(
            @Nullable String moduleName,
            String previousVersion,
            String currentVersion,
            ApiDiff diff) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Android Gradle plugin API updates");
        if (moduleName != null && !moduleName.isEmpty()) {
            sb.append(" (`").append(moduleName).append("`: ");
        } else {
            sb.append(" (");
        }
        sb.append(previousVersion).append(" to ").append(currentVersion).append(")\n\n");

        renderDiffSections(sb, diff, 2);
        return sb.toString();
    }

    static String renderCombinedReport(List<ModuleReport> moduleReports) {
        StringBuilder sb = new StringBuilder();
        String sharedRange = findSharedVersionRange(moduleReports);
        sb.append("# Android Gradle plugin API updates");
        if (sharedRange != null) {
            sb.append(" (").append(sharedRange).append(")");
        }
        sb.append("\n\n");

        boolean anyModuleRendered = false;
        for (ModuleReport report : moduleReports) {
            if (anyModuleRendered) {
                sb.append("\n");
            }
            anyModuleRendered = true;

            sb.append("## `").append(report.getModuleName()).append("`");
            if (sharedRange == null
                    && report.getPreviousVersion() != null
                    && report.getCurrentVersion() != null) {
                sb.append(" (")
                        .append(report.getPreviousVersion())
                        .append(" to ")
                        .append(report.getCurrentVersion())
                        .append(")");
            }
            sb.append("\n\n");

            if (report.getNote() != null) {
                sb.append("> ").append(report.getNote()).append("\n");
            } else if (report.getDiff() != null) {
                renderDiffSections(sb, report.getDiff(), 3);
            }
        }

        if (!anyModuleRendered) {
            sb.append("No API modules configured.\n");
        }
        return sb.toString();
    }

    @Nullable
    private static String findSharedVersionRange(List<ModuleReport> reports) {
        String shared = null;
        for (ModuleReport report : reports) {
            if (report.getPreviousVersion() == null || report.getCurrentVersion() == null) {
                return null;
            }
            String range = report.getPreviousVersion() + " to " + report.getCurrentVersion();
            if (shared == null) {
                shared = range;
            } else if (!shared.equals(range)) {
                return null;
            }
        }
        return shared;
    }

    private static void renderDiffSections(
            StringBuilder sb, ApiDiff diff, int sectionHeadingLevel) {
        if (diff.isEmpty()) {
            sb.append("No notable API changes were detected.\n");
            return;
        }
        boolean wroteSection = false;
        wroteSection |=
                renderSection(
                        sb,
                        "Stabilized APIs",
                        diff.getStabilized(),
                        sectionHeadingLevel,
                        wroteSection);
        wroteSection |=
                renderSection(sb, "New APIs", diff.getAdded(), sectionHeadingLevel, wroteSection);
        wroteSection |=
                renderSection(
                        sb,
                        "Newly Deprecated APIs",
                        diff.getDeprecated(),
                        sectionHeadingLevel,
                        wroteSection);
        renderSection(sb, "Removed APIs", diff.getRemoved(), sectionHeadingLevel, wroteSection);
    }

    private static boolean renderSection(
            StringBuilder sb,
            String title,
            ChangeSection section,
            int headingLevel,
            boolean prependBlankLine) {
        if (section.isEmpty()) {
            return false;
        }
        if (prependBlankLine) {
            sb.append("\n");
        }
        String sectionHashes = "#".repeat(headingLevel);
        String packageHashes = "#".repeat(headingLevel + 1);
        sb.append(sectionHashes).append(" ").append(title).append("\n");

        for (Map.Entry<String, TreeMap<String, ClassChangeGroup>> pkgEntry :
                section.getPackages().entrySet()) {
            sb.append("\n")
                    .append(packageHashes)
                    .append(" `")
                    .append(pkgEntry.getKey())
                    .append("`\n\n");
            for (Map.Entry<String, ClassChangeGroup> classEntry : pkgEntry.getValue().entrySet()) {
                String className = classEntry.getKey();
                ClassChangeGroup group = classEntry.getValue();
                sb.append("- **`").append(className).append("`**");
                if (group.getTypeKind() != null) {
                    sb.append(" (").append(group.getTypeKind().getLabel());
                    if (group.isTypeIncubating()) {
                        sb.append(", incubating");
                    }
                    if (group.isTypeDeprecated()) {
                        sb.append(", deprecated");
                    }
                    sb.append(")");
                }
                sb.append("\n");
                for (MemberEntry member : group.getMembers()) {
                    sb.append("  - ")
                            .append(member.getKind().getLabel())
                            .append(" `")
                            .append(member.getDisplaySignature())
                            .append("`");
                    String suffix = formatMemberTags(member.isIncubating(), member.isDeprecated());
                    if (!suffix.isEmpty()) {
                        sb.append(" *").append(suffix).append("*");
                    }
                    sb.append("\n");
                }
            }
        }
        return true;
    }

    private static String formatMemberTags(boolean incubating, boolean deprecated) {
        if (incubating && deprecated) {
            return "(incubating, deprecated)";
        }
        if (incubating) {
            return "(incubating)";
        }
        if (deprecated) {
            return "(deprecated)";
        }
        return "";
    }
}
