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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes {@code @org.gradle.api.Incubating} classes and members from a metalava signature file.
 *
 * <p>Metalava's {@code --hide-annotation} only applies to source inputs, not to signature files,
 * so the filtering is done on the signature text. In signature files each class starts on a line
 * with two spaces of indentation and ends with a line that is exactly {@code "  }"}, and each
 * member is a single line with four spaces of indentation. Nested classes are listed as separate
 * classes named {@code Outer.Inner}, so they are removed together with their outer class.
 */
final class IncubatingApiFilter {

    private static final Pattern INCUBATING = Pattern.compile("@org\\.gradle\\.api\\.Incubating\\b");
    private static final Pattern INCUBATING_TOKEN =
            Pattern.compile("@org\\.gradle\\.api\\.Incubating\\b[ \\t]*");
    private static final Pattern CLASS_NAME =
            Pattern.compile("(?:@interface|\\b(?:class|interface|enum))\\s+([\\w.$]+)");

    private IncubatingApiFilter() {}

    static void removeIncubatingApis(Path input, Path output) throws IOException {
        List<String> lines = Files.readAllLines(input, StandardCharsets.UTF_8);
        Files.write(output, removeIncubatingApis(lines), StandardCharsets.UTF_8);
    }

    static List<String> removeIncubatingApis(List<String> lines) {
        List<String> result = new ArrayList<>(lines.size());
        Set<String> removedClasses = new HashSet<>();
        String currentPackage = "";
        boolean skippingClass = false;
        for (String line : lines) {
            if (line.startsWith("package ")) {
                currentPackage = parsePackageName(line);
            } else if (skippingClass) {
                if (line.equals("  }")) {
                    skippingClass = false;
                }
                continue;
            } else if (isClassHeader(line)) {
                String className = currentPackage + "." + getClassName(line);
                if (INCUBATING.matcher(line).find() || isNestedIn(className, removedClasses)) {
                    removedClasses.add(className);
                    skippingClass = true;
                    continue;
                }
            } else if (line.startsWith("    ") && INCUBATING.matcher(line).find()) {
                continue;
            }
            result.add(line);
        }
        return result;
    }

    /**
     * Filters {@code @org.gradle.api.Incubating} APIs from a reference signature file while
     * retaining entries that were promoted unchanged to stable in {@code stableCurrentInput}
     * (the already-filtered current signature file).
     *
     * <p>Promoting an existing {@code @Incubating} member on a stable type removes its
     * {@code @Incubating} annotation without changing the published binary signature; dropping it
     * from the reference signature would make metalava treat the promoted member as newly added
     * (e.g. {@code AddedAbstractMethod}, {@code AddedAbstractProperty}, or {@code ChangedType}).
     * Promoted {@code @Incubating} classes are likewise retained (with {@code @Incubating}
     * stripped) when their header matches and all of their current stable members already existed
     * in the reference file; if new stable members were added upon stabilization, the class is
     * omitted from the reference file so metalava treats it as newly stabilized.
     */
    static void filterReferenceApis(
            Path referenceInput, Path stableCurrentInput, Path referenceOutput)
            throws IOException {
        List<String> referenceLines = Files.readAllLines(referenceInput, StandardCharsets.UTF_8);
        List<String> stableCurrentLines =
                Files.readAllLines(stableCurrentInput, StandardCharsets.UTF_8);
        Files.write(
                referenceOutput,
                filterReferenceApis(referenceLines, stableCurrentLines),
                StandardCharsets.UTF_8);
    }

    static List<String> filterReferenceApis(
            List<String> referenceLines, List<String> stableCurrentLines) {
        Map<String, ClassSignature> stableCurrentClasses = indexClasses(stableCurrentLines);
        List<String> result = new ArrayList<>(referenceLines.size());
        Set<String> incubatingClasses = new HashSet<>();
        Set<String> droppedClasses = new HashSet<>();
        String currentPackage = "";
        String currentClassName = null;
        boolean inIncubatingClass = false;
        String incubatingClassHeader = null;
        List<String> incubatingClassMembers = null;

        for (String line : referenceLines) {
            if (line.startsWith("package ")) {
                currentPackage = parsePackageName(line);
                result.add(line);
            } else if (inIncubatingClass) {
                if (line.equals("  }")) {
                    ClassSignature currentClass = stableCurrentClasses.get(currentClassName);
                    String strippedHeader = stripIncubating(incubatingClassHeader);
                    if (!isNestedIn(currentClassName, droppedClasses)
                            && currentClass != null
                            && currentClass.headerLine.equals(strippedHeader)) {
                        List<String> promotedMembers = new ArrayList<>();
                        Set<String> promotedMemberSet = new HashSet<>();
                        for (String member : incubatingClassMembers) {
                            String strippedMember = stripIncubating(member);
                            if (currentClass.memberLines.contains(strippedMember)
                                    && promotedMemberSet.add(strippedMember)) {
                                promotedMembers.add(strippedMember);
                            }
                        }
                        if (promotedMemberSet.containsAll(currentClass.memberLines)) {
                            result.add(strippedHeader);
                            result.addAll(promotedMembers);
                            result.add(line);
                        } else {
                            droppedClasses.add(currentClassName);
                        }
                    } else {
                        droppedClasses.add(currentClassName);
                    }
                    inIncubatingClass = false;
                    currentClassName = null;
                    incubatingClassHeader = null;
                    incubatingClassMembers = null;
                } else if (line.startsWith("    ")) {
                    incubatingClassMembers.add(line);
                }
            } else if (isClassHeader(line)) {
                currentClassName = currentPackage + "." + getClassName(line);
                if (INCUBATING.matcher(line).find()
                        || isNestedIn(currentClassName, incubatingClasses)) {
                    incubatingClasses.add(currentClassName);
                    inIncubatingClass = true;
                    incubatingClassHeader = line;
                    incubatingClassMembers = new ArrayList<>();
                } else {
                    result.add(line);
                }
            } else if (line.equals("  }")) {
                currentClassName = null;
                result.add(line);
            } else if (line.startsWith("    ") && INCUBATING.matcher(line).find()) {
                String strippedMember = stripIncubating(line);
                ClassSignature currentClass =
                        currentClassName != null
                                ? stableCurrentClasses.get(currentClassName)
                                : null;
                if (currentClass != null && currentClass.memberLines.contains(strippedMember)) {
                    result.add(strippedMember);
                }
            } else {
                result.add(line);
            }
        }
        return result;
    }

    private static Map<String, ClassSignature> indexClasses(List<String> lines) {
        Map<String, ClassSignature> classes = new HashMap<>();
        String currentPackage = "";
        ClassSignature currentClass = null;
        for (String line : lines) {
            if (line.startsWith("package ")) {
                currentPackage = parsePackageName(line);
            } else if (isClassHeader(line)) {
                String className = currentPackage + "." + getClassName(line);
                currentClass = new ClassSignature(line);
                classes.put(className, currentClass);
            } else if (line.equals("  }")) {
                currentClass = null;
            } else if (currentClass != null && line.startsWith("    ")) {
                currentClass.memberLines.add(line);
            }
        }
        return classes;
    }

    private static boolean isClassHeader(String line) {
        return line.startsWith("  ") && !line.startsWith("   ") && line.endsWith("{");
    }

    private static String parsePackageName(String packageLine) {
        return packageLine.substring(
                "package ".length(), packageLine.indexOf(' ', "package ".length()));
    }

    private static String stripIncubating(String line) {
        return INCUBATING_TOKEN.matcher(line).replaceAll("").stripTrailing();
    }

    private static String getClassName(String classLine) {
        Matcher matcher = CLASS_NAME.matcher(stripAnnotationArguments(classLine));
        if (!matcher.find()) {
            throw new IllegalStateException("Cannot find the class name in: " + classLine);
        }
        return matcher.group(1);
    }

    private static String stripAnnotationArguments(String classLine) {
        StringBuilder out = new StringBuilder(classLine.length());
        int parenDepth = 0;
        boolean inString = false;
        boolean inChar = false;
        for (int i = 0; i < classLine.length(); i++) {
            char c = classLine.charAt(i);
            if (inString) {
                if (c == '\\' && i + 1 < classLine.length()) {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
            } else if (inChar) {
                if (c == '\\' && i + 1 < classLine.length()) {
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

    private static boolean isNestedIn(String className, Set<String> outerClasses) {
        for (String outer : outerClasses) {
            if (className.startsWith(outer + ".")) {
                return true;
            }
        }
        return false;
    }

    private static final class ClassSignature {
        final String headerLine;
        final Set<String> memberLines = new HashSet<>();

        ClassSignature(String headerLine) {
            this.headerLine = headerLine;
        }
    }
}
