/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

import com.itsaky.androidide.build.config.CI
import com.itsaky.androidide.build.config.FDroidConfig
import com.itsaky.androidide.plugins.tasks.VerifyLocalizationTask

require(project == rootProject) { "This script must be apply to the root project." }

FDroidConfig.load(project)

tasks.register("installGitHooks") {
  group = "git hooks"
  description = "Configures Git to run the tracked pre-commit formatting hook."

  onlyIf { CI.isGitRepo && !FDroidConfig.isFDroidBuild }

  doLast {
    val hooksDir = rootProject.file("scripts/git-hooks")
    val preCommitHook = hooksDir.resolve("pre-commit")
    check(preCommitHook.isFile) {
      "Expected pre-commit hook script at ${preCommitHook.absolutePath}"
    }

    preCommitHook.setExecutable(true, false)

    val process =
      ProcessBuilder("git", "config", "core.hooksPath", "scripts/git-hooks")
        .directory(rootProject.rootDir)
        .redirectErrorStream(true)
        .start()
    val output = process.inputStream.bufferedReader().readText().trim()
    val exitCode = process.waitFor()
    check(exitCode == 0) { "Failed to configure Git core.hooksPath (exit code $exitCode): $output" }

    logger.lifecycle("Configured Git hooks path to scripts/git-hooks")
  }
}

tasks.register<VerifyLocalizationTask>("verifyLocalization") {
  group = "verification"
  description =
    "Verifies crowdin.yml paths, format placeholders, missing keys, and locale completeness."

  repoRootDir.set(rootProject.layout.projectDirectory)
  crowdinConfigFile.set(rootProject.layout.projectDirectory.file("crowdin.yml"))
  localeProviderFile.set(
    rootProject.layout.projectDirectory.file(
      "core/resources/src/main/java/com/itsaky/androidide/resources/localization/LocaleProvider.java"
    )
  )
  resourcesDir.set(rootProject.layout.projectDirectory.dir("core/resources/src/main/res"))
  defaultMinCompleteness.set(1.0)
  completenessThresholds.set(
    mapOf(
      "ar-rSA/strings.xml" to 84.0,
      "ar-rSA/termux_app_strings.xml" to 90.0,
      "ar-rSA/termux_shared_strings.xml" to 90.0,
      "bn-rIN/strings.xml" to 99.0,
      "bn-rIN/termux_app_strings.xml" to 90.0,
      "bn-rIN/termux_shared_strings.xml" to 88.0,
      "de-rDE/strings.xml" to 88.0,
      "de-rDE/termux_app_strings.xml" to 49.0,
      "de-rDE/termux_shared_strings.xml" to 28.0,
      "es-rES/strings.xml" to 69.0,
      "es-rES/termux_app_strings.xml" to 90.0,
      "es-rES/termux_shared_strings.xml" to 90.0,
      "fr-rFR/strings.xml" to 55.0,
      "fr-rFR/termux_app_strings.xml" to 90.0,
      "fr-rFR/termux_shared_strings.xml" to 90.0,
      "hi-rIN/strings.xml" to 99.0,
      "hi-rIN/termux_app_strings.xml" to 100.0,
      "hi-rIN/termux_shared_strings.xml" to 100.0,
      "in-rID/strings.xml" to 94.0,
      "in-rID/termux_app_strings.xml" to 95.0,
      "in-rID/termux_shared_strings.xml" to 91.0,
      "pt-rBR/strings.xml" to 97.0,
      "pt-rBR/termux_app_strings.xml" to 89.0,
      "pt-rBR/termux_shared_strings.xml" to 77.0,
      "ro-rRO/strings.xml" to 61.0,
      "ro-rRO/termux_app_strings.xml" to 90.0,
      "ro-rRO/termux_shared_strings.xml" to 90.0,
      "ru-rRU/strings.xml" to 99.0,
      "ru-rRU/termux_app_strings.xml" to 90.0,
      "ru-rRU/termux_shared_strings.xml" to 88.0,
      "tr-rTR/strings.xml" to 99.0,
      "tr-rTR/termux_app_strings.xml" to 89.0,
      "tr-rTR/termux_shared_strings.xml" to 60.0,
      "zh-rCN/strings.xml" to 99.0,
      "zh-rCN/termux_app_strings.xml" to 100.0,
      "zh-rCN/termux_shared_strings.xml" to 100.0,
    )
  )
}

tasks.register("lintLocalization") {
  group = "verification"
  description =
    "Runs targeted localization and RTL Android Lint checks across core:app, utilities:flashbar, and termux:shared."
  dependsOn(":core:app:lintDebug", ":utilities:flashbar:lintDebug", ":termux:shared:lintDebug")
}
