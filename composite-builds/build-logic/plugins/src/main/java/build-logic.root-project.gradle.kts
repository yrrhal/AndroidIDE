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
