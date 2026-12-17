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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

public class GenerateApiReleaseNotesTest {

    @Rule public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void parseApiSignature_supportsAllMetalava4TypeHeadersAndAnnotations() {
        String signature =
                String.join(
                        "\n",
                        "// Signature format: 4.0",
                        "package com.example {",
                        "  public static interface Outer.StaticInterface {",
                        "    method public void a();",
                        "  }",
                        "  public abstract static class Outer.AbstractStatic<T extends"
                            + " java.lang.Comparable<T>> {",
                        "    ctor public Outer.AbstractStatic();",
                        "  }",
                        "  public abstract sealed exhaustive class SealedBase {",
                        "    method public void sealedMethod();",
                        "  }",
                        "  @kotlin.annotation.Retention(kotlin.annotation.AnnotationRetention.RUNTIME)"
                            + " @org.gradle.api.Incubating public @interface CustomAnnotation {",
                        "    method @InaccessibleFromKotlin public abstract String message();",
                        "    property public abstract String message;",
                        "  }",
                        "  @com.android.build.api.annotations.ReplacedByIncubating(message=\"Replaced"
                            + " by class Fake (see @Deprecated)\", bugId=123L)"
                            + " @org.gradle.api.Incubating public interface ReplacedInterface {",
                        "    method public void oldMethod();",
                        "  }",
                        "  public static interface ReplacedInterface.Nested {",
                        "    method public void nestedMethod();",
                        "  }",
                        "  @org.gradle.api.IncubatingExtra @DeprecatedSinceApi(api=2) public enum"
                            + " PlainEnum {",
                        "    enum_constant public static final com.example.PlainEnum VALUE_A;",
                        "  }",
                        "}");

        Map<String, ApiReleaseNotesGenerator.ClassDefinition> classes =
                ApiReleaseNotesGenerator.parseApiSignature(signature);

        assertEquals(7, classes.size());

        ApiReleaseNotesGenerator.ClassDefinition staticIface =
                classes.get("com.example.Outer.StaticInterface");
        assertNotNull(staticIface);
        assertEquals(ApiReleaseNotesGenerator.TypeKind.INTERFACE, staticIface.getKind());
        assertEquals(1, staticIface.getMembers().size());

        ApiReleaseNotesGenerator.ClassDefinition abstractStatic =
                classes.get("com.example.Outer.AbstractStatic");
        assertNotNull(abstractStatic);
        assertEquals(ApiReleaseNotesGenerator.TypeKind.CLASS, abstractStatic.getKind());
        assertEquals(1, abstractStatic.getMembers().size());

        ApiReleaseNotesGenerator.ClassDefinition sealedBase = classes.get("com.example.SealedBase");
        assertNotNull(sealedBase);
        assertEquals(ApiReleaseNotesGenerator.TypeKind.CLASS, sealedBase.getKind());
        assertEquals(1, sealedBase.getMembers().size());

        ApiReleaseNotesGenerator.ClassDefinition annotation =
                classes.get("com.example.CustomAnnotation");
        assertNotNull(annotation);
        assertEquals(ApiReleaseNotesGenerator.TypeKind.ANNOTATION, annotation.getKind());
        assertTrue(annotation.isIncubating());
        assertFalse(annotation.isDeprecated());
        // @InaccessibleFromKotlin accessor method is skipped; only property remains.
        assertEquals(1, annotation.getMembers().size());

        ApiReleaseNotesGenerator.ClassDefinition replaced =
                classes.get("com.example.ReplacedInterface");
        assertNotNull(replaced);
        assertTrue(replaced.isIncubating());
        assertFalse(replaced.isDeprecated());
        assertEquals(1, replaced.getMembers().size());

        ApiReleaseNotesGenerator.ClassDefinition nested =
                classes.get("com.example.ReplacedInterface.Nested");
        assertNotNull(nested);
        // Inherits @Incubating from enclosing ReplacedInterface.
        assertTrue(nested.isIncubating());
        assertEquals(1, nested.getMembers().size());

        ApiReleaseNotesGenerator.ClassDefinition plainEnum = classes.get("com.example.PlainEnum");
        assertNotNull(plainEnum);
        assertEquals(ApiReleaseNotesGenerator.TypeKind.ENUM, plainEnum.getKind());
        assertFalse(plainEnum.isIncubating());
        assertFalse(plainEnum.isDeprecated());
        assertEquals(1, plainEnum.getMembers().size());
    }

    @Test
    public void diff_detectsDeprecatedAnnotationsInShortAndQualifiedForms() {
        String oldSig =
                String.join(
                        "\n",
                        "// Signature format: 4.0",
                        "package com.example {",
                        "  public class TypeDeprecatedShort {",
                        "    ctor public TypeDeprecatedShort();",
                        "  }",
                        "  public interface TypeDeprecatedQualified {",
                        "  }",
                        "  public class MemberHost {",
                        "    ctor public MemberHost(int x);",
                        "    method public void shortDep();",
                        "    method public void qualifiedDep();",
                        "    property public abstract String prop;",
                        "    field public static final String CONST = \"@Deprecated\";",
                        "    field public static final int VERSION = 3; // 0x3",
                        "  }",
                        "  public enum Mode {",
                        "    enum_constant public static final com.example.Mode LEGACY;",
                        "  }",
                        "}");

        String currentSig =
                String.join(
                        "\n",
                        "// Signature format: 4.0",
                        "package com.example {",
                        "  @Deprecated public class TypeDeprecatedShort {",
                        "    ctor public TypeDeprecatedShort();",
                        "  }",
                        "  @java.lang.Deprecated public interface TypeDeprecatedQualified {",
                        "  }",
                        "  public class MemberHost {",
                        "    ctor @Deprecated public MemberHost(int x);",
                        "    method @Deprecated public void shortDep();",
                        "    method @java.lang.Deprecated public void qualifiedDep();",
                        "    property @Deprecated public abstract String prop;",
                        "    field public static final String CONST = \"@Deprecated\";",
                        "    field @Deprecated public static final int VERSION = 3; // 0x3",
                        "  }",
                        "  public enum Mode {",
                        "    enum_constant @Deprecated public static final com.example.Mode"
                            + " LEGACY;",
                        "  }",
                        "}");

        String markdown = renderSingle("gradle-api", "9.4.0", "9.5.0", oldSig, currentSig);

        String expected =
                String.join(
                        "\n",
                        "# Android Gradle plugin API updates (`gradle-api`: 9.4.0 to 9.5.0)",
                        "",
                        "## Newly Deprecated APIs",
                        "",
                        "### `com.example`",
                        "",
                        "- **`MemberHost`**",
                        "  - Constructor `MemberHost(int x)`",
                        "  - Property `prop`",
                        "  - Method `qualifiedDep()`",
                        "  - Method `shortDep()`",
                        "  - Field `VERSION`",
                        "- **`Mode`**",
                        "  - Enum constant `LEGACY`",
                        "- **`TypeDeprecatedQualified`** (interface)",
                        "- **`TypeDeprecatedShort`** (class)",
                        "");
        assertEquals(expected, markdown);
    }

    @Test
    public void diff_handlesIncubatingTransitionsAndRemovals() {
        String oldSig =
                String.join(
                        "\n",
                        "// Signature format: 4.0",
                        "package com.example {",
                        "  @org.gradle.api.Incubating public interface StabilizedType {",
                        "    method @org.gradle.api.Incubating public void promotedMethod();",
                        "    method @org.gradle.api.Incubating public void"
                            + " stillIncubatingMethod();",
                        "  }",
                        "  @org.gradle.api.Incubating public interface StillIncubatingType {",
                        "    method @org.gradle.api.Incubating public void unannotatedLater();",
                        "    method public void removedFromIncubatingType();",
                        "  }",
                        "  @org.gradle.api.Incubating public interface RemovedIncubatingType {",
                        "    method public void gone();",
                        "  }",
                        "  public interface StableType {",
                        "    method @org.gradle.api.Incubating public void promotedMember();",
                        "    method @org.gradle.api.Incubating public void"
                            + " removedIncubatingMember();",
                        "    method @Deprecated public void removedDeprecatedMember();",
                        "    method public void removedStableMember();",
                        "  }",
                        "}");

        String currentSig =
                String.join(
                        "\n",
                        "// Signature format: 4.0",
                        "package com.example {",
                        "  public interface StabilizedType {",
                        "    method public void promotedMethod();",
                        "    method @org.gradle.api.Incubating public void"
                            + " stillIncubatingMethod();",
                        "  }",
                        "  @org.gradle.api.Incubating public interface StillIncubatingType {",
                        "    method public void unannotatedLater();",
                        "    method public void addedOnIncubatingType();",
                        "  }",
                        "  public interface StableType {",
                        "    method public void promotedMember();",
                        "    method @org.gradle.api.Incubating @Deprecated public void"
                            + " addedIncubatingDeprecated();",
                        "  }",
                        "  @org.gradle.api.Incubating public interface AddedIncubatingType {",
                        "  }",
                        "}");

        String markdown = renderSingle("gradle-api", "9.4.0", "9.5.0", oldSig, currentSig);

        String expected =
                String.join(
                        "\n",
                        "# Android Gradle plugin API updates (`gradle-api`: 9.4.0 to 9.5.0)",
                        "",
                        "## Stabilized APIs",
                        "",
                        "### `com.example`",
                        "",
                        "- **`StabilizedType`** (interface)",
                        "  - Method `promotedMethod()`",
                        "- **`StableType`**",
                        "  - Method `promotedMember()`",
                        "",
                        "## New APIs",
                        "",
                        "### `com.example`",
                        "",
                        "- **`AddedIncubatingType`** (interface, incubating)",
                        "- **`StableType`**",
                        "  - Method `addedIncubatingDeprecated()` *(incubating, deprecated)*",
                        "- **`StillIncubatingType`**",
                        "  - Method `addedOnIncubatingType()` *(incubating)*",
                        "",
                        "## Removed APIs",
                        "",
                        "### `com.example`",
                        "",
                        "- **`RemovedIncubatingType`** (interface, incubating)",
                        "- **`StableType`**",
                        "  - Method `removedDeprecatedMember()` *(deprecated)*",
                        "  - Method `removedIncubatingMember()` *(incubating)*",
                        "  - Method `removedStableMember()`",
                        "- **`StillIncubatingType`**",
                        "  - Method `removedFromIncubatingType()` *(incubating)*",
                        "");
        assertEquals(expected, markdown);
    }

    @Test
    public void diff_skipsInaccessibleFromKotlinPropertyAccessors() {
        String oldSig =
                String.join(
                        "\n",
                        "// Signature format: 4.0",
                        "package com.android.build.api.dsl {",
                        "  public interface Lint {",
                        "    method @InaccessibleFromKotlin public boolean getAbortOnError();",
                        "    method @InaccessibleFromKotlin public void setAbortOnError(boolean);",
                        "    property public abstract boolean abortOnError;",
                        "  }",
                        "}");

        String currentSig =
                String.join(
                        "\n",
                        "// Signature format: 4.0",
                        "package com.android.build.api.dsl {",
                        "  public interface Lint {",
                        "    method @InaccessibleFromKotlin public boolean getAbortOnError();",
                        "    method @InaccessibleFromKotlin public void setAbortOnError(boolean);",
                        "    method @InaccessibleFromKotlin public"
                            + " org.gradle.jvm.toolchain.JavaToolchainSpec getToolchain();",
                        "    method public void toolchain(kotlin.jvm.functions.Function1<? super"
                            + " org.gradle.jvm.toolchain.JavaToolchainSpec,kotlin.Unit> action);",
                        "    property public abstract boolean abortOnError;",
                        "    property public abstract org.gradle.jvm.toolchain.JavaToolchainSpec"
                            + " toolchain;",
                        "  }",
                        "}");

        String markdown =
                renderSingle("gradle-common-api", "9.4.0", "9.6.0-dev", oldSig, currentSig);

        String expected =
                String.join(
                        "\n",
                        "# Android Gradle plugin API updates (`gradle-common-api`: 9.4.0 to"
                            + " 9.6.0-dev)",
                        "",
                        "## New APIs",
                        "",
                        "### `com.android.build.api.dsl`",
                        "",
                        "- **`Lint`**",
                        "  - Property `toolchain`",
                        "  - Method `toolchain(kotlin.jvm.functions.Function1<? super"
                            + " org.gradle.jvm.toolchain.JavaToolchainSpec,kotlin.Unit> action)`",
                        "");
        assertEquals(expected, markdown);
    }

    @Test
    public void diff_handlesOverloadedMethodsConstructorsThrowsAndParameterRenames() {
        String oldSig =
                String.join(
                        "\n",
                        "// Signature format: 4.0",
                        "package com.example {",
                        "  public final class Version {",
                        "    ctor public Version(int major, int minor);",
                        "    method public void configure(String value);",
                        "    method public void"
                            + " withFlavor(kotlin.Pair<java.lang.String,java.lang.String>"
                            + " flavorToDimension);",
                        "    method public void run(optional String arg) throws"
                            + " java.io.IOException;",
                        "  }",
                        "}");

        String currentSig =
                String.join(
                        "\n",
                        "// Signature format: 4.0",
                        "package com.example {",
                        "  public final class Version {",
                        "    ctor public Version(int major, int minor);",
                        "    ctor public Version(int major, int minor, int micro);",
                        "    method public void configure(String value);",
                        "    method public void configure(java.lang.String... values);",
                        "    method public void configure(int count);",
                        "    method public void"
                            + " withFlavor(kotlin.Pair<java.lang.String,java.lang.String>"
                            + " dimensionToFlavor);",
                        "    method @Deprecated public void run(optional String renamedArg) throws"
                            + " java.io.IOException;",
                        "  }",
                        "}");

        String markdown = renderSingle("gradle-api", "9.3.0", "9.4.0", oldSig, currentSig);

        String expected =
                String.join(
                        "\n",
                        "# Android Gradle plugin API updates (`gradle-api`: 9.3.0 to 9.4.0)",
                        "",
                        "## New APIs",
                        "",
                        "### `com.example`",
                        "",
                        "- **`Version`**",
                        "  - Constructor `Version(int major, int minor, int micro)`",
                        "  - Method `configure(int count)`",
                        "  - Method `configure(java.lang.String... values)`",
                        "",
                        "## Newly Deprecated APIs",
                        "",
                        "### `com.example`",
                        "",
                        "- **`Version`**",
                        "  - Method `run(optional String renamedArg)`",
                        "");
        assertEquals(expected, markdown);
    }

    @Test
    public void diff_realisticAgp940ToCurrentRegression() {
        String agp940 =
                String.join(
                        "\n",
                        "// Signature format: 4.0",
                        "package com.android.build.api.artifact {",
                        "  public abstract sealed exhaustive class SingleArtifact<T extends"
                            + " org.gradle.api.file.FileSystemLocation> extends"
                            + " com.android.build.api.artifact.Artifact.Single<T> {",
                        "    field public static final"
                            + " com.android.build.api.artifact.SingleArtifact.Companion Companion;",
                        "  }",
                        "  public static final class SingleArtifact.APK extends"
                            + " com.android.build.api.artifact.SingleArtifact<org.gradle.api.file.Directory>"
                            + " {",
                        "    field public static final"
                            + " com.android.build.api.artifact.SingleArtifact.APK INSTANCE;",
                        "  }",
                        "}",
                        "package com.android.build.api.dsl {",
                        "  @org.gradle.api.Incubating public interface DeclarativeLibraryExtension"
                            + " {",
                        "    property @org.gradle.api.Incubating public abstract String namespace;",
                        "  }",
                        "  public interface VariantDimension {",
                        "    method @InaccessibleFromKotlin public java.io.File?"
                            + " getMultiDexKeepProguard();",
                        "    method @InaccessibleFromKotlin public void"
                            + " setMultiDexKeepProguard(java.io.File?);",
                        "    property public abstract java.io.File? multiDexKeepProguard;",
                        "  }",
                        "}",
                        "package com.android.build.api.variant {",
                        "  @org.gradle.api.Incubating public interface ApplicationAndroidResources"
                            + " {",
                        "    method @InaccessibleFromKotlin @org.gradle.api.Incubating public"
                            + " boolean getGenerateLocaleConfig();",
                        "    property @org.gradle.api.Incubating public abstract boolean"
                            + " generateLocaleConfig;",
                        "  }",
                        "  @org.gradle.api.Incubating public interface TestSuite {",
                        "    method @InaccessibleFromKotlin @org.gradle.api.Incubating public"
                            + " boolean getCodeCoverage();",
                        "    property @org.gradle.api.Incubating public abstract boolean"
                            + " codeCoverage;",
                        "  }",
                        "}");

        String agpCurrent =
                String.join(
                        "\n",
                        "// Signature format: 4.0",
                        "package com.android.build.api.artifact {",
                        "  public abstract sealed exhaustive class SingleArtifact<T extends"
                            + " org.gradle.api.file.FileSystemLocation> extends"
                            + " com.android.build.api.artifact.Artifact.Single<T> {",
                        "    field public static final"
                            + " com.android.build.api.artifact.SingleArtifact.Companion Companion;",
                        "  }",
                        "  public static final class SingleArtifact.APK extends"
                            + " com.android.build.api.artifact.SingleArtifact<org.gradle.api.file.Directory>"
                            + " {",
                        "    field public static final"
                            + " com.android.build.api.artifact.SingleArtifact.APK INSTANCE;",
                        "  }",
                        "  @org.gradle.api.Incubating public static final class"
                            + " SingleArtifact.R8_METADATA extends"
                            + " com.android.build.api.artifact.SingleArtifact<org.gradle.api.file.RegularFile>"
                            + " {",
                        "    field public static final"
                            + " com.android.build.api.artifact.SingleArtifact.R8_METADATA"
                            + " INSTANCE;",
                        "  }",
                        "}",
                        "package com.android.build.api.dsl {",
                        "  public interface VariantDimension {",
                        "    method @InaccessibleFromKotlin @Deprecated public java.io.File?"
                            + " getMultiDexKeepProguard();",
                        "    method @InaccessibleFromKotlin @Deprecated public void"
                            + " setMultiDexKeepProguard(java.io.File?);",
                        "    property @Deprecated public abstract java.io.File?"
                            + " multiDexKeepProguard;",
                        "  }",
                        "}",
                        "package com.android.build.api.variant {",
                        "  public interface ApplicationAndroidResources {",
                        "    method @InaccessibleFromKotlin public boolean"
                            + " getGenerateLocaleConfig();",
                        "    property public abstract boolean generateLocaleConfig;",
                        "  }",
                        "  @org.gradle.api.Incubating public interface TestSuite {",
                        "    method @InaccessibleFromKotlin @org.gradle.api.Incubating public"
                            + " boolean getCodeCoverageEnabled();",
                        "    property @org.gradle.api.Incubating public abstract boolean"
                            + " codeCoverageEnabled;",
                        "  }",
                        "}");

        String markdown = renderSingle("gradle-api", "9.4.0", "9.6.0-dev", agp940, agpCurrent);

        String expected =
                String.join(
                        "\n",
                        "# Android Gradle plugin API updates (`gradle-api`: 9.4.0 to 9.6.0-dev)",
                        "",
                        "## Stabilized APIs",
                        "",
                        "### `com.android.build.api.variant`",
                        "",
                        "- **`ApplicationAndroidResources`** (interface)",
                        "  - Property `generateLocaleConfig`",
                        "",
                        "## New APIs",
                        "",
                        "### `com.android.build.api.artifact`",
                        "",
                        "- **`SingleArtifact.R8_METADATA`** (class, incubating)",
                        "",
                        "### `com.android.build.api.variant`",
                        "",
                        "- **`TestSuite`**",
                        "  - Property `codeCoverageEnabled` *(incubating)*",
                        "",
                        "## Newly Deprecated APIs",
                        "",
                        "### `com.android.build.api.dsl`",
                        "",
                        "- **`VariantDimension`**",
                        "  - Property `multiDexKeepProguard`",
                        "",
                        "## Removed APIs",
                        "",
                        "### `com.android.build.api.dsl`",
                        "",
                        "- **`DeclarativeLibraryExtension`** (interface, incubating)",
                        "",
                        "### `com.android.build.api.variant`",
                        "",
                        "- **`TestSuite`**",
                        "  - Property `codeCoverage` *(incubating)*",
                        "");
        assertEquals(expected, markdown);
    }

    @Test
    public void renderCombinedReport_formatsMultipleModulesAndEmptyDiff() {
        ApiReleaseNotesGenerator.ApiDiff emptyDiff =
                ApiReleaseNotesGenerator.computeDiff(Map.of(), Map.of());
        Map<String, ApiReleaseNotesGenerator.ClassDefinition> currentCommon =
                ApiReleaseNotesGenerator.parseApiSignature(
                        "package com.example {\n  public interface NewApi {\n  }\n}\n");
        ApiReleaseNotesGenerator.ApiDiff nonEmptyDiff =
                ApiReleaseNotesGenerator.computeDiff(Map.of(), currentCommon);

        String combined =
                ApiReleaseNotesGenerator.renderCombinedReport(
                        List.of(
                                ApiReleaseNotesGenerator.ModuleReport.ofDiff(
                                        "gradle-api", "9.4.0", "9.6.0-dev", emptyDiff),
                                ApiReleaseNotesGenerator.ModuleReport.ofDiff(
                                        "gradle-common-api", "9.4.0", "9.6.0-dev", nonEmptyDiff)));

        String expected =
                String.join(
                        "\n",
                        "# Android Gradle plugin API updates (9.4.0 to 9.6.0-dev)",
                        "",
                        "## `gradle-api`",
                        "",
                        "No notable API changes were detected.",
                        "",
                        "## `gradle-common-api`",
                        "",
                        "### New APIs",
                        "",
                        "#### `com.example`",
                        "",
                        "- **`NewApi`** (interface)",
                        "");
        assertEquals(expected, combined);
    }

    @Test
    public void resolveSignatureFiles_selectsLatestPreviousAndHandlesExplicitVersions()
            throws IOException {
        File previousDir = tempFolder.newFolder("previous-gradle-apis");
        File inputDir = tempFolder.newFolder("current");
        Files.writeString(new File(previousDir, "9.3.0.txt").toPath(), "", StandardCharsets.UTF_8);
        Files.writeString(new File(previousDir, "9.4.0.txt").toPath(), "", StandardCharsets.UTF_8);
        Files.writeString(
                new File(previousDir, "compatibility-baseline.txt").toPath(),
                "",
                StandardCharsets.UTF_8);
        Files.writeString(new File(inputDir, "current.txt").toPath(), "", StandardCharsets.UTF_8);

        ApiReleaseNotesGenerator.ResolvedSignatureFiles latest =
                ApiReleaseNotesGenerator.resolveSignatureFiles(
                        previousDir, inputDir, "9.6.0-dev", null, null);
        assertEquals("9.4.0", latest.getPreviousVersion());
        assertEquals("9.6.0-dev", latest.getCurrentVersion());
        assertEquals("9.4.0.txt", latest.getPreviousFile().getName());
        assertEquals("current.txt", latest.getCurrentFile().getName());

        ApiReleaseNotesGenerator.ResolvedSignatureFiles explicit =
                ApiReleaseNotesGenerator.resolveSignatureFiles(
                        previousDir, inputDir, "9.6.0-dev", "9.3.0", "9.4.0");
        assertEquals("9.3.0", explicit.getPreviousVersion());
        assertEquals("9.4.0", explicit.getCurrentVersion());
        assertEquals("9.3.0.txt", explicit.getPreviousFile().getName());
        assertEquals("9.4.0.txt", explicit.getCurrentFile().getName());

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        ApiReleaseNotesGenerator.resolveSignatureFiles(
                                previousDir, inputDir, "9.6.0-dev", "9.9.9", null));
    }

    private static String renderSingle(
            String moduleName,
            String previousVersion,
            String currentVersion,
            String oldSignature,
            String currentSignature) {
        Map<String, ApiReleaseNotesGenerator.ClassDefinition> oldApis =
                ApiReleaseNotesGenerator.parseApiSignature(oldSignature);
        Map<String, ApiReleaseNotesGenerator.ClassDefinition> currentApis =
                ApiReleaseNotesGenerator.parseApiSignature(currentSignature);
        ApiReleaseNotesGenerator.ApiDiff diff =
                ApiReleaseNotesGenerator.computeDiff(oldApis, currentApis);
        return ApiReleaseNotesGenerator.renderModuleReport(
                moduleName, previousVersion, currentVersion, diff);
    }
}
