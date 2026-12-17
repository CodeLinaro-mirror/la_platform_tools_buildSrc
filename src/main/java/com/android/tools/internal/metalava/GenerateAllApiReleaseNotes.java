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

import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.Nested;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Generates a combined Markdown API release notes report across all subprojects applying {@link
 * MetalavaPlugin}.
 *
 * <p>Examples:
 *
 * <pre>
 *   ./gradlew generateAllApiReleaseNotes
 *   ./gradlew generateAllApiReleaseNotes --previous-version=9.3.0 --current-version=9.4.0
 * </pre>
 */
public abstract class GenerateAllApiReleaseNotes extends DefaultTask {

    public interface ModuleApiInputs {
        @Input
        Property<String> getModuleName();

        @InputDirectory
        @PathSensitive(PathSensitivity.RELATIVE)
        DirectoryProperty getInputDirectory();

        @InputDirectory
        @PathSensitive(PathSensitivity.RELATIVE)
        DirectoryProperty getPreviousApisDirectory();
    }

    @Nested
    public abstract ListProperty<ModuleApiInputs> getModules();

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

    public GenerateAllApiReleaseNotes() {}

    @TaskAction
    public void generate() throws IOException {
        List<ModuleApiInputs> sortedModules = new ArrayList<>(getModules().get());
        sortedModules.sort(Comparator.comparing(m -> m.getModuleName().get()));

        String previousVersionOpt = getPreviousVersion().getOrNull();
        String currentVersionOpt = getCurrentVersion().getOrNull();

        List<ApiReleaseNotesGenerator.ModuleReport> reports = new ArrayList<>();
        int resolvedCount = 0;
        IllegalArgumentException firstVersionError = null;

        for (ModuleApiInputs module : sortedModules) {
            String moduleName = module.getModuleName().get();
            try {
                ApiReleaseNotesGenerator.ResolvedSignatureFiles resolved =
                        ApiReleaseNotesGenerator.resolveSignatureFiles(
                                module.getPreviousApisDirectory().get().getAsFile(),
                                module.getInputDirectory().get().getAsFile(),
                                getAgpBuildVersion().get(),
                                previousVersionOpt,
                                currentVersionOpt);

                Map<String, ApiReleaseNotesGenerator.ClassDefinition> olderApis =
                        ApiReleaseNotesGenerator.parseApiSignature(
                                Files.readString(
                                        resolved.getPreviousFile().toPath(),
                                        StandardCharsets.UTF_8));
                Map<String, ApiReleaseNotesGenerator.ClassDefinition> currentApis =
                        ApiReleaseNotesGenerator.parseApiSignature(
                                Files.readString(
                                        resolved.getCurrentFile().toPath(),
                                        StandardCharsets.UTF_8));

                ApiReleaseNotesGenerator.ApiDiff diff =
                        ApiReleaseNotesGenerator.computeDiff(olderApis, currentApis);
                reports.add(
                        ApiReleaseNotesGenerator.ModuleReport.ofDiff(
                                moduleName,
                                resolved.getPreviousVersion(),
                                resolved.getCurrentVersion(),
                                diff));
                resolvedCount++;
            } catch (IllegalArgumentException e) {
                if (firstVersionError == null) {
                    firstVersionError = e;
                }
                reports.add(
                        ApiReleaseNotesGenerator.ModuleReport.ofNote(moduleName, e.getMessage()));
            }
        }

        if (resolvedCount == 0 && firstVersionError != null) {
            throw firstVersionError;
        }

        String combinedReport = ApiReleaseNotesGenerator.renderCombinedReport(reports);
        Path outputDir = getOutputDirectory().get().getAsFile().toPath();
        Files.createDirectories(outputDir);
        Path outputFile = outputDir.resolve(ApiReleaseNotesGenerator.REPORT_FILE_NAME);
        Files.writeString(outputFile, combinedReport, StandardCharsets.UTF_8);
        getLogger()
                .lifecycle(
                        "Combined API release notes written to: {}", outputFile.toAbsolutePath());
    }
}
