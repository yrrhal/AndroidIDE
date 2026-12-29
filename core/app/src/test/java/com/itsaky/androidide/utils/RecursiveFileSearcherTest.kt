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
import java.util.regex.PatternSyntaxException
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecursiveFileSearcherTest {

  @get:Rule val tempFolder = TemporaryFolder()

  @Test
  fun `test root search finds gradle scripts and skips excluded and gitignored dirs`() {
    val root = tempFolder.newFolder("sample-project").canonicalFile
    val settingsFile =
      File(root, "settings.gradle.kts").apply {
        writeText("rootProject.name = \"Demo\"\ninclude(\":app\")\n")
      }
    val rootGradle =
      File(root, "build.gradle.kts").apply {
        writeText("dependencies {\n    implementation(\"com.example:retrofit:2.9.0\")\n}\n")
      }
    val appSrc =
      File(root, "app/src/main/java/Main.kt").apply {
        parentFile!!.mkdirs()
        writeText("val lib = \"retrofit\"\n")
      }

    // Excluded directories that must be pruned
    File(root, "build/generated/retrofit.kt").apply {
      parentFile!!.mkdirs()
      writeText("val generated = \"retrofit\"\n")
    }
    File(root, ".gradle/cache/retrofit.txt").apply {
      parentFile!!.mkdirs()
      writeText("retrofit\n")
    }
    File(root, ".git/config").apply {
      parentFile!!.mkdirs()
      writeText("retrofit\n")
    }
    File(root, ".idea/workspace.xml").apply {
      parentFile!!.mkdirs()
      writeText("retrofit\n")
    }

    // .gitignore excluded directory and file
    File(root, ".gitignore").writeText("ignored_dir/\n*.ignored\n")
    File(root, "ignored_dir/skip.kt").apply {
      parentFile!!.mkdirs()
      writeText("retrofit\n")
    }
    File(root, "skip.ignored").writeText("retrofit\n")

    // Binary file with invalid UTF-8 bytes
    File(root, "binary.bin").writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x01))

    val results =
      RecursiveFileSearcher.search(
        "retrofit",
        emptyList(),
        listOf(root),
        RecursiveFileSearcher.SearchOptions(),
      )

    assertThat(results.keys).containsExactly(rootGradle.canonicalFile, appSrc.canonicalFile)
    assertThat(results.keys).doesNotContain(settingsFile.canonicalFile)

    val gradleMatch = results[rootGradle.canonicalFile]!!.single()
    assertThat(gradleMatch.start.line).isEqualTo(1)
    assertThat(gradleMatch.start.column).isEqualTo(32)
    assertThat(gradleMatch.end.line).isEqualTo(1)
    assertThat(gradleMatch.end.column).isEqualTo(40)
    assertThat(gradleMatch.match).isEqualTo("retrofit")
  }

  @Test
  fun `test case insensitive and regex search with replacement preview`() {
    val root = tempFolder.newFolder("regex-project").canonicalFile
    val ktFile = File(root, "Api.kt").apply { writeText("fun oldCall(a: Int) = OldCall(1)\n") }

    // Case-sensitive literal finds only exact "oldCall"
    val caseSensitive =
      RecursiveFileSearcher.search(
        "oldCall",
        emptyList(),
        listOf(root),
        RecursiveFileSearcher.SearchOptions(true, false, null, true, emptyMap(), null),
      )
    assertThat(caseSensitive[ktFile.canonicalFile]).hasSize(1)

    // Case-insensitive literal finds both "oldCall" and "OldCall"
    val caseInsensitive =
      RecursiveFileSearcher.search(
        "oldCall",
        emptyList(),
        listOf(root),
        RecursiveFileSearcher.SearchOptions(false, false, null, true, emptyMap(), "new\$Call"),
      )
    val ciMatches = caseInsensitive[ktFile.canonicalFile]!!
    assertThat(ciMatches).hasSize(2)
    // Literal replacement preserves '$'
    assertThat(ciMatches[0].replacement).isEqualTo("new\$Call")
    assertThat(ciMatches[0].previewLine).contains("new\$Call")

    // Regex mode with capture group replacement
    val regexResults =
      RecursiveFileSearcher.search(
        "old(Call)\\(([^)]+)\\)",
        emptyList(),
        listOf(root),
        RecursiveFileSearcher.SearchOptions(false, true, null, true, emptyMap(), "new$1($2)"),
      )
    val regexMatches = regexResults[ktFile.canonicalFile]!!
    assertThat(regexMatches).hasSize(2)
    assertThat(regexMatches[0].replacement).isEqualTo("newCall(a: Int)")
    assertThat(regexMatches[1].replacement).isEqualTo("newCall(1)")
  }

  @Test
  fun `test invalid regex throws PatternSyntaxException`() {
    assertThrows(PatternSyntaxException::class.java) {
      RecursiveFileSearcher.compilePattern("foo(", true, true)
    }
  }

  @Test
  fun `test search uses open editor buffer instead of stale disk content`() {
    val root = tempFolder.newFolder("open-buffer-project").canonicalFile
    val file = File(root, "Unsaved.kt").apply { writeText("val value = \"diskOnly\"\n") }

    val openContents = mapOf(file to "val value = \"inMemoryUnsaved\"\n")
    val options =
      RecursiveFileSearcher.SearchOptions(true, false, null, true, openContents, "replaced")

    val foundInMemory =
      RecursiveFileSearcher.search("inMemoryUnsaved", emptyList(), listOf(root), options)
    assertThat(foundInMemory[file.canonicalFile]).hasSize(1)
    assertThat(foundInMemory[file.canonicalFile]!!.single().replacement).isEqualTo("replaced")

    val notFoundDiskOnly =
      RecursiveFileSearcher.search("diskOnly", emptyList(), listOf(root), options)
    assertThat(notFoundDiskOnly).isEmpty()
  }
}
