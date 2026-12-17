/*
 * Copyright (C) 2024 The Android Open Source Project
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

import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.options.Option;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Generates Markdown API release notes for a single Metalava API module by diffing two Metalava
 * signature files.
 *
 * <p>Examples:
 *
 * <pre>
 *   ./gradlew :base:gradle-api:generateApiReleaseNotes
 *   ./gradlew :base:gradle-api:generateApiReleaseNotes --previous-version=9.3.0 --current-version=9.4.0
 * </pre>
 */
public abstract class GenerateApiReleaseNotes extends DefaultTask {

    @Input
    public abstract Property<String> getModuleName();

    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getInputDirectory();

    @InputDirectory
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract DirectoryProperty getPreviousApisDirectory();

    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    @Input
    public abstract Property<String> getAgpBuildVersion();

    @Input
    @Optional
    @Option(option = "current-version", description = "The current AGP version")
    public abstract Property<String> getCurrentVersion();

    @Input
    @Optional
    @Option(
            option = "previous-version",
            description = "The previous AGP version to compare against")
    public abstract Property<String> getPreviousVersion();

    public GenerateApiReleaseNotes() {}

    @TaskAction
    public void generate() throws IOException {
        ApiReleaseNotesGenerator.ResolvedSignatureFiles resolved =
                ApiReleaseNotesGenerator.resolveSignatureFiles(
                        getPreviousApisDirectory().get().getAsFile(),
                        getInputDirectory().get().getAsFile(),
                        getAgpBuildVersion().get(),
                        getPreviousVersion().getOrNull(),
                        getCurrentVersion().getOrNull());

        Map<String, ApiReleaseNotesGenerator.ClassDefinition> olderApiElements =
                ApiReleaseNotesGenerator.parseApiSignature(
                        Files.readString(
                                resolved.getPreviousFile().toPath(), StandardCharsets.UTF_8));
        Map<String, ApiReleaseNotesGenerator.ClassDefinition> currentApiElements =
                ApiReleaseNotesGenerator.parseApiSignature(
                        Files.readString(
                                resolved.getCurrentFile().toPath(), StandardCharsets.UTF_8));

        ApiReleaseNotesGenerator.ApiDiff diff =
                ApiReleaseNotesGenerator.computeDiff(olderApiElements, currentApiElements);
        String report =
                ApiReleaseNotesGenerator.renderModuleReport(
                        getModuleName().get(),
                        resolved.getPreviousVersion(),
                        resolved.getCurrentVersion(),
                        diff);

        Path outputDir = getOutputDirectory().get().getAsFile().toPath();
        Files.createDirectories(outputDir);
        Path outputFile = outputDir.resolve(ApiReleaseNotesGenerator.REPORT_FILE_NAME);
        Files.writeString(outputFile, report, StandardCharsets.UTF_8);
        getLogger().lifecycle("API release notes written to: {}", outputFile.toAbsolutePath());
    }
}
