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
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitIgnoreMatcherTest {

  @get:Rule val tempFolder = TemporaryFolder()

  @Test
  fun `test comments globs negation and directory rules`() {
    val root = tempFolder.newFolder("proj").canonicalFile
    val matcher =
      GitIgnoreMatcher.fromLines(
        root,
        listOf(
          "# comment line",
          "",
          "*.log",
          "!important.log",
          "generated/",
          "/root-only.txt",
          "**/cache/**",
        ),
      )

    assertThat(matcher.isIgnored(File(root, "debug.log"), false)).isTrue()
    assertThat(matcher.isIgnored(File(root, "sub/error.log"), false)).isTrue()
    assertThat(matcher.isIgnored(File(root, "important.log"), false)).isFalse()

    assertThat(matcher.isIgnored(File(root, "generated"), true)).isTrue()
    assertThat(matcher.isIgnored(File(root, "generated"), false)).isFalse()

    assertThat(matcher.isIgnored(File(root, "root-only.txt"), false)).isTrue()
    assertThat(matcher.isIgnored(File(root, "nested/root-only.txt"), false)).isFalse()

    assertThat(matcher.isIgnored(File(root, "a/b/cache/tmp.kt"), false)).isTrue()
    assertThat(matcher.isIgnored(File(root, "app/build.gradle.kts"), false)).isFalse()
  }

  @Test
  fun `test nested gitignore inherits parent rules`() {
    val root = tempFolder.newFolder("nested-proj").canonicalFile
    File(root, ".gitignore").writeText("*.tmp\n")
    val subDir = File(root, "module").apply { mkdirs() }
    File(subDir, ".gitignore").writeText("local.txt\n")

    val rootMatcher = GitIgnoreMatcher.fromDirectory(root)
    val subMatcher = rootMatcher.forSubdirectory(subDir)

    assertThat(subMatcher.isIgnored(File(subDir, "foo.tmp"), false)).isTrue()
    assertThat(subMatcher.isIgnored(File(subDir, "local.txt"), false)).isTrue()
    assertThat(subMatcher.isIgnored(File(subDir, "Main.kt"), false)).isFalse()
  }
}
