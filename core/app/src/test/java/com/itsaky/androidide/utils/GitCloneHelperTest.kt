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

package com.itsaky.androidide.utils

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GitCloneHelperTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun `normalizeCloneUrl appends git suffix and strips trailing slash`() {
    assertThat(GitCloneHelper.normalizeCloneUrl("https://github.com/user/demo/"))
      .isEqualTo("https://github.com/user/demo.git")
    assertThat(GitCloneHelper.normalizeCloneUrl("  https://github.com/user/demo.git  "))
      .isEqualTo("https://github.com/user/demo.git")
    assertThat(GitCloneHelper.normalizeCloneUrl("   ")).isNull()
    assertThat(GitCloneHelper.normalizeCloneUrl(null)).isNull()
  }

  @Test
  fun `validateCloneTarget returns Valid when target directory does not exist`() {
    val projectsDir = tempFolder.newFolder("AndroidIDEProjects")
    val result = GitCloneHelper.validateCloneTarget(
      projectsDir,
      "https://github.com/android/sample-app"
    )

    assertThat(result).isInstanceOf(GitCloneHelper.TargetValidationResult.Valid::class.java)
    val valid = result as GitCloneHelper.TargetValidationResult.Valid
    assertThat(valid.normalizedUrl).isEqualTo("https://github.com/android/sample-app.git")
    assertThat(valid.repoName).isEqualTo("sample-app")
    assertThat(valid.targetDir).isEqualTo(File(projectsDir, "sample-app"))
  }

  @Test
  fun `validateCloneTarget returns TargetAlreadyExists when folder exists`() {
    val projectsDir = tempFolder.newFolder("AndroidIDEProjects")
    val existing = File(projectsDir, "sample-app").apply { mkdirs() }

    val result = GitCloneHelper.validateCloneTarget(
      projectsDir,
      "https://github.com/android/sample-app.git"
    )

    assertThat(result)
      .isInstanceOf(GitCloneHelper.TargetValidationResult.TargetAlreadyExists::class.java)
    val exists = result as GitCloneHelper.TargetValidationResult.TargetAlreadyExists
    assertThat(exists.repoName).isEqualTo("sample-app")
    assertThat(exists.targetDir).isEqualTo(existing)
  }

  @Test
  fun `validateCloneTarget rejects invalid urls`() {
    val projectsDir = tempFolder.newFolder("AndroidIDEProjects")

    assertThat(GitCloneHelper.validateCloneTarget(projectsDir, ""))
      .isEqualTo(GitCloneHelper.TargetValidationResult.InvalidUrl)
    assertThat(GitCloneHelper.validateCloneTarget(projectsDir, "   "))
      .isEqualTo(GitCloneHelper.TargetValidationResult.InvalidUrl)
    assertThat(GitCloneHelper.validateCloneTarget(projectsDir, ".git"))
      .isEqualTo(GitCloneHelper.TargetValidationResult.InvalidUrl)
  }
}
