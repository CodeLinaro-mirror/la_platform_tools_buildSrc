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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class IncubatingApiFilterTest {

    @Rule public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void removeIncubatingApis_stripsIncubatingClassesNestedClassesAndMembers() {
        List<String> input =
                List.of(
                        "// Signature format: 4.0",
                        "package com.example {",
                        "  public interface Stable {",
                        "    method public void keep();",
                        "    method @InaccessibleFromKotlin @org.gradle.api.Incubating public boolean getIncubating();",
                        "    method @com.example.ReplacedByIncubating public void keepReplaced();",
                        "    property @org.gradle.api.Incubating public abstract boolean incubating;",
                        "  }",
                        "  @org.gradle.api.Incubating public interface Outer {",
                        "    method public void a();",
                        "  }",
                        "  public static interface Outer.Inner {",
                        "    method public void b();",
                        "  }",
                        "  public interface Outer2 {",
                        "    method public void c();",
                        "  }",
                        "}");

        List<String> expected =
                List.of(
                        "// Signature format: 4.0",
                        "package com.example {",
                        "  public interface Stable {",
                        "    method public void keep();",
                        "    method @com.example.ReplacedByIncubating public void keepReplaced();",
                        "  }",
                        "  public interface Outer2 {",
                        "    method public void c();",
                        "  }",
                        "}");

        assertEquals(expected, IncubatingApiFilter.removeIncubatingApis(input));
    }

    @Test
    public void filterReferenceApis_retainsPromotedMembersAndDropsUnpromotedOrModified() {
        List<String> reference =
                List.of(
                        "// Signature format: 4.0",
                        "package com.android.build.api.dsl {",
                        "  public interface ApplicationAndroidResources {",
                        "    method @InaccessibleFromKotlin @org.gradle.api.Incubating public boolean getGenerateLocaleConfig();",
                        "    method @InaccessibleFromKotlin @org.gradle.api.Incubating public java.util.Set<java.lang.String> getLocaleFilters();",
                        "    method @InaccessibleFromKotlin @org.gradle.api.Incubating public void setGenerateLocaleConfig(boolean);",
                        "    method @org.gradle.api.Incubating public void removedIncubating();",
                        "    method @org.gradle.api.Incubating public void changedSignature(int);",
                        "    property @org.gradle.api.Incubating public abstract boolean generateLocaleConfig;",
                        "    property @org.gradle.api.Incubating public abstract java.util.Set<java.lang.String> localeFilters;",
                        "  }",
                        "}");

        List<String> current =
                List.of(
                        "// Signature format: 4.0",
                        "package com.android.build.api.dsl {",
                        "  public interface ApplicationAndroidResources {",
                        "    method @InaccessibleFromKotlin public boolean getGenerateLocaleConfig();",
                        "    method @InaccessibleFromKotlin @org.gradle.api.Incubating public java.util.Set<java.lang.String> getLocaleFilters();",
                        "    method @InaccessibleFromKotlin public void setGenerateLocaleConfig(boolean);",
                        "    method public void changedSignature(String);",
                        "    method public void brandNewStable();",
                        "    property public abstract boolean generateLocaleConfig;",
                        "    property @org.gradle.api.Incubating public abstract java.util.Set<java.lang.String> localeFilters;",
                        "  }",
                        "}");

        List<String> stableCurrent = IncubatingApiFilter.removeIncubatingApis(current);
        List<String> expectedReference =
                List.of(
                        "// Signature format: 4.0",
                        "package com.android.build.api.dsl {",
                        "  public interface ApplicationAndroidResources {",
                        "    method @InaccessibleFromKotlin public boolean getGenerateLocaleConfig();",
                        "    method @InaccessibleFromKotlin public void setGenerateLocaleConfig(boolean);",
                        "    property public abstract boolean generateLocaleConfig;",
                        "  }",
                        "}");

        assertEquals(
                expectedReference,
                IncubatingApiFilter.filterReferenceApis(reference, stableCurrent));
    }

    @Test
    public void filterReferenceApis_preservesStableMembersOnRemovalModificationOrDemotion() {
        List<String> reference =
                List.of(
                        "package com.example {",
                        "  public interface Stable {",
                        "    method public void removed();",
                        "    method public void demoted();",
                        "    method public void modified(int);",
                        "  }",
                        "  public interface DemotedClass {",
                        "    method public void x();",
                        "  }",
                        "}");

        List<String> current =
                List.of(
                        "package com.example {",
                        "  public interface Stable {",
                        "    method @org.gradle.api.Incubating public void demoted();",
                        "    method public void modified(String);",
                        "    method public void newlyAdded();",
                        "  }",
                        "  @org.gradle.api.Incubating public interface DemotedClass {",
                        "    method public void x();",
                        "  }",
                        "}");

        List<String> stableCurrent = IncubatingApiFilter.removeIncubatingApis(current);
        assertEquals(reference, IncubatingApiFilter.filterReferenceApis(reference, stableCurrent));
    }

    @Test
    public void filterReferenceApis_retainsPromotedClassAndMemberReturningPromotedClass() {
        List<String> reference =
                List.of(
                        "package com.android.build.api.variant {",
                        "  @org.gradle.api.Incubating public interface ApplicationAndroidResources extends com.android.build.api.variant.AndroidResources {",
                        "    method @InaccessibleFromKotlin @org.gradle.api.Incubating public boolean getGenerateLocaleConfig();",
                        "    method @InaccessibleFromKotlin @org.gradle.api.Incubating public java.util.Set<java.lang.String> getLocaleFilters();",
                        "    property @org.gradle.api.Incubating public abstract boolean generateLocaleConfig;",
                        "    property @org.gradle.api.Incubating public abstract java.util.Set<java.lang.String> localeFilters;",
                        "  }",
                        "  public interface ApplicationVariant {",
                        "    method @InaccessibleFromKotlin @org.gradle.api.Incubating public com.android.build.api.variant.ApplicationAndroidResources getAndroidResources();",
                        "    property @org.gradle.api.Incubating public abstract com.android.build.api.variant.ApplicationAndroidResources androidResources;",
                        "  }",
                        "}");

        List<String> current =
                List.of(
                        "package com.android.build.api.variant {",
                        "  public interface ApplicationAndroidResources extends com.android.build.api.variant.AndroidResources {",
                        "    method @InaccessibleFromKotlin public boolean getGenerateLocaleConfig();",
                        "    method @InaccessibleFromKotlin @org.gradle.api.Incubating public java.util.Set<java.lang.String> getLocaleFilters();",
                        "    property public abstract boolean generateLocaleConfig;",
                        "    property @org.gradle.api.Incubating public abstract java.util.Set<java.lang.String> localeFilters;",
                        "  }",
                        "  public interface ApplicationVariant {",
                        "    method @InaccessibleFromKotlin public com.android.build.api.variant.ApplicationAndroidResources getAndroidResources();",
                        "    property public abstract com.android.build.api.variant.ApplicationAndroidResources androidResources;",
                        "  }",
                        "}");

        List<String> stableCurrent = IncubatingApiFilter.removeIncubatingApis(current);
        List<String> expectedReference =
                List.of(
                        "package com.android.build.api.variant {",
                        "  public interface ApplicationAndroidResources extends com.android.build.api.variant.AndroidResources {",
                        "    method @InaccessibleFromKotlin public boolean getGenerateLocaleConfig();",
                        "    property public abstract boolean generateLocaleConfig;",
                        "  }",
                        "  public interface ApplicationVariant {",
                        "    method @InaccessibleFromKotlin public com.android.build.api.variant.ApplicationAndroidResources getAndroidResources();",
                        "    property public abstract com.android.build.api.variant.ApplicationAndroidResources androidResources;",
                        "  }",
                        "}");

        assertEquals(
                expectedReference,
                IncubatingApiFilter.filterReferenceApis(reference, stableCurrent));
    }

    @Test
    public void filterReferenceApis_promotedClassWithRemovedOrAddedMembersOrChangedHeader() {
        List<String> reference =
                List.of(
                        "package com.example {",
                        "  @org.gradle.api.Incubating public interface ShrunkOnPromotion {",
                        "    method public void kept();",
                        "    method public void droppedUnannotatedMember();",
                        "  }",
                        "  @org.gradle.api.Incubating public interface ExpandedOnPromotion {",
                        "    method @org.gradle.api.Incubating public void existing();",
                        "  }",
                        "  @org.gradle.api.Incubating public interface HeaderChangedOnPromotion {",
                        "    method @org.gradle.api.Incubating public void existing();",
                        "  }",
                        "}");

        List<String> current =
                List.of(
                        "package com.example {",
                        "  public interface ShrunkOnPromotion {",
                        "    method public void kept();",
                        "  }",
                        "  public interface ExpandedOnPromotion {",
                        "    method public void existing();",
                        "    method public void addedAtStabilization();",
                        "  }",
                        "  public interface HeaderChangedOnPromotion extends com.example.Base {",
                        "    method public void existing();",
                        "  }",
                        "}");

        List<String> stableCurrent = IncubatingApiFilter.removeIncubatingApis(current);
        List<String> expectedReference =
                List.of(
                        "package com.example {",
                        "  public interface ShrunkOnPromotion {",
                        "    method public void kept();",
                        "  }",
                        "}");

        assertEquals(
                expectedReference,
                IncubatingApiFilter.filterReferenceApis(reference, stableCurrent));
    }

    @Test
    public void filterReferenceApis_nestedClassesUnderIncubatingOuter() {
        List<String> reference =
                List.of(
                        "package com.example {",
                        "  @org.gradle.api.Incubating public interface PromotedOuter {",
                        "    method public void a();",
                        "  }",
                        "  public static interface PromotedOuter.PromotedInner {",
                        "    method public void keep();",
                        "    method public void dropped();",
                        "  }",
                        "  @org.gradle.api.Incubating public static interface PromotedOuter.StillIncubatingInner {",
                        "    method public void x();",
                        "  }",
                        "  public static interface PromotedOuter.StillIncubatingInner.Deep {",
                        "    method public void y();",
                        "  }",
                        "  @org.gradle.api.Incubating public interface ExpandedOuter {",
                        "    method public void a();",
                        "  }",
                        "  public static interface ExpandedOuter.UnchangedInner {",
                        "    method public void b();",
                        "  }",
                        "  @org.gradle.api.Incubating public interface StillIncubatingOuter {",
                        "    method public void a();",
                        "  }",
                        "  public static interface StillIncubatingOuter.UnannotatedInner {",
                        "    method public void b();",
                        "  }",
                        "}");

        List<String> current =
                List.of(
                        "package com.example {",
                        "  public interface PromotedOuter {",
                        "    method public void a();",
                        "  }",
                        "  public static interface PromotedOuter.PromotedInner {",
                        "    method public void keep();",
                        "  }",
                        "  @org.gradle.api.Incubating public static interface PromotedOuter.StillIncubatingInner {",
                        "    method public void x();",
                        "  }",
                        "  public static interface PromotedOuter.StillIncubatingInner.Deep {",
                        "    method public void y();",
                        "  }",
                        "  public interface ExpandedOuter {",
                        "    method public void a();",
                        "    method public void added();",
                        "  }",
                        "  public static interface ExpandedOuter.UnchangedInner {",
                        "    method public void b();",
                        "  }",
                        "  @org.gradle.api.Incubating public interface StillIncubatingOuter {",
                        "    method public void a();",
                        "  }",
                        "  public static interface StillIncubatingOuter.UnannotatedInner {",
                        "    method public void b();",
                        "  }",
                        "}");

        List<String> stableCurrent = IncubatingApiFilter.removeIncubatingApis(current);
        List<String> expectedReference =
                List.of(
                        "package com.example {",
                        "  public interface PromotedOuter {",
                        "    method public void a();",
                        "  }",
                        "  public static interface PromotedOuter.PromotedInner {",
                        "    method public void keep();",
                        "  }",
                        "}");

        assertEquals(
                expectedReference,
                IncubatingApiFilter.filterReferenceApis(reference, stableCurrent));
    }

    @Test
    public void filterReferenceApis_handlesAnnotationSpacingAndSameNameAcrossPackages() {
        List<String> reference =
                List.of(
                        "package com.a {",
                        "  @Deprecated @org.gradle.api.Incubating public interface Foo {",
                        "    method @A @org.gradle.api.Incubating @B public void middle();",
                        "    method @org.gradle.api.Incubating public void leading();",
                        "    method @org.gradle.api.IncubatingExtra public void notIncubating();",
                        "    method public void trailing() @org.gradle.api.Incubating",
                        "  }",
                        "}",
                        "package com.b {",
                        "  public interface Foo {",
                        "    method @org.gradle.api.Incubating public void leading();",
                        "  }",
                        "}");

        List<String> current =
                List.of(
                        "package com.a {",
                        "  @Deprecated public interface Foo {",
                        "    method @A @B public void middle();",
                        "    method public void leading();",
                        "    method @org.gradle.api.IncubatingExtra public void notIncubating();",
                        "    method public void trailing()",
                        "  }",
                        "}",
                        "package com.b {",
                        "  public interface Foo {",
                        "    method @org.gradle.api.Incubating public void leading();",
                        "  }",
                        "}");

        List<String> stableCurrent = IncubatingApiFilter.removeIncubatingApis(current);
        List<String> expectedReference =
                List.of(
                        "package com.a {",
                        "  @Deprecated public interface Foo {",
                        "    method @A @B public void middle();",
                        "    method public void leading();",
                        "    method @org.gradle.api.IncubatingExtra public void notIncubating();",
                        "    method public void trailing()",
                        "  }",
                        "}",
                        "package com.b {",
                        "  public interface Foo {",
                        "  }",
                        "}");

        assertEquals(
                expectedReference,
                IncubatingApiFilter.filterReferenceApis(reference, stableCurrent));
    }

    @Test
    public void filterReferenceApis_ignoresKeywordsInsideAnnotationArgumentsOnClassHeaders() {
        List<String> reference =
                List.of(
                        "package com.android.build.api.variant {",
                        "  @com.android.build.api.annotations.ReplacedByIncubating(message=\"Replaced by the new interface HasDeviceTestsBuilder (see class \\\"Foo\\\")\", bugId=357083708L) public interface HasAndroidTestBuilder {",
                        "    method @org.gradle.api.Incubating public boolean getOldEnabled();",
                        "  }",
                        "  public interface HasDeviceTestsBuilder {",
                        "    method @org.gradle.api.Incubating public java.util.Map<java.lang.String,com.android.build.api.variant.DeviceTestBuilder> getDeviceTests();",
                        "  }",
                        "  @org.gradle.api.Incubating @com.example.Note(delim=')', text=\"enum Fake\") public @interface CustomAnnotation {",
                        "    method @org.gradle.api.Incubating public abstract String value();",
                        "  }",
                        "}");

        List<String> current =
                List.of(
                        "package com.android.build.api.variant {",
                        "  @com.android.build.api.annotations.ReplacedByIncubating(message=\"Replaced by the new interface HasDeviceTestsBuilder (see class \\\"Foo\\\")\", bugId=357083708L) public interface HasAndroidTestBuilder {",
                        "    method public boolean getOldEnabled();",
                        "  }",
                        "  public interface HasDeviceTestsBuilder {",
                        "    method public java.util.Map<java.lang.String,com.android.build.api.variant.DeviceTestBuilder> getDeviceTests();",
                        "  }",
                        "  @com.example.Note(delim=')', text=\"enum Fake\") public @interface CustomAnnotation {",
                        "    method public abstract String value();",
                        "  }",
                        "}");

        List<String> stableCurrent = IncubatingApiFilter.removeIncubatingApis(current);
        assertEquals(
                stableCurrent,
                IncubatingApiFilter.filterReferenceApis(reference, stableCurrent));
    }

    @Test
    public void pathOverloads_roundTripFiles() throws IOException {
        Path refFile = tempFolder.newFile("9.4.0.txt").toPath();
        Path curFile = tempFolder.newFile("current.txt").toPath();
        Path stableCurFile = tempFolder.newFile("current-stable.txt").toPath();
        Path stableRefFile = tempFolder.newFile("reference-stable.txt").toPath();

        Files.write(
                refFile,
                List.of(
                        "package com.example {",
                        "  public interface Api {",
                        "    method @org.gradle.api.Incubating public void promoted();",
                        "    method @org.gradle.api.Incubating public void stillIncubating();",
                        "  }",
                        "}"),
                StandardCharsets.UTF_8);
        Files.write(
                curFile,
                List.of(
                        "package com.example {",
                        "  public interface Api {",
                        "    method public void promoted();",
                        "    method @org.gradle.api.Incubating public void stillIncubating();",
                        "  }",
                        "}"),
                StandardCharsets.UTF_8);

        IncubatingApiFilter.removeIncubatingApis(curFile, stableCurFile);
        IncubatingApiFilter.filterReferenceApis(refFile, stableCurFile, stableRefFile);

        List<String> expected =
                List.of(
                        "package com.example {",
                        "  public interface Api {",
                        "    method public void promoted();",
                        "  }",
                        "}");
        assertEquals(expected, Files.readAllLines(stableCurFile, StandardCharsets.UTF_8));
        assertEquals(expected, Files.readAllLines(stableRefFile, StandardCharsets.UTF_8));
    }
}
