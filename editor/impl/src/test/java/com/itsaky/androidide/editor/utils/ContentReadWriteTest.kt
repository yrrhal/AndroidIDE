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

package com.itsaky.androidide.editor.utils

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.editor.utils.ContentReadWrite.readContent
import com.itsaky.androidide.editor.utils.ContentReadWrite.writeTo
import io.github.rosemoe.sora.text.Content
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ContentReadWriteTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun `writeTo atomically replaces target file and leaves no temp files`() {
    val dir = tempFolder.newFolder("project")
    val target = File(dir, "Main.java").apply {
      writeText("class Old {}")
    }

    val updatedContent = Content("class New {\n  void run() {}\n}\n")
    val progressValues = mutableListOf<Int>()

    updatedContent.writeTo(target) { progress ->
      progressValues.add(progress)
    }

    assertThat(target.readText()).isEqualTo("class New {\n  void run() {}\n}\n")
    assertThat(progressValues).isNotEmpty()
    assertThat(progressValues.last()).isEqualTo(100)
    assertThat(dir.listFiles()?.map { it.name }).containsExactly("Main.java")
  }

  @Test
  fun `writeTo handles empty content without divide by zero`() {
    val dir = tempFolder.newFolder("empty")
    val target = File(dir, "Empty.txt").apply {
      writeText("previous")
    }

    val emptyContent = Content("")
    emptyContent.writeTo(target)

    assertThat(target.readText()).isEmpty()
    assertThat(dir.listFiles()?.map { it.name }).containsExactly("Empty.txt")
  }

  @Test
  fun `writeTo throws IOException directly and cleans up temp file when replacement fails`() {
    val dir = tempFolder.newFolder("dirTarget")
    // Replacing a non-empty directory with a file always fails with IOException
    val targetDir = File(dir, "NotAFile").apply {
      mkdirs()
      File(this, "keep.txt").writeText("preserved")
    }

    val content = Content("should not overwrite directory")
    val thrown = assertThrows(IOException::class.java) {
      content.writeTo(targetDir)
    }

    assertThat(thrown).isInstanceOf(IOException::class.java)
    assertThat(File(targetDir, "keep.txt").readText()).isEqualTo("preserved")
    // Ensure temp file was cleaned up in finally block
    val remainingTmp = dir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
    assertThat(remainingTmp).isEmpty()
  }

  @Test
  fun `writeTo preserves existing target file when parent directory is missing`() {
    val missingDir = File(tempFolder.root, "does-not-exist")
    val target = File(missingDir, "Main.java")

    val thrown = assertThrows(IOException::class.java) {
      Content("hello").writeTo(target)
    }

    assertThat(thrown).isInstanceOf(IOException::class.java)
    assertThat(target.exists()).isFalse()
  }

  @Test
  fun `readContent throws IOException for missing file`() {
    val missing = File(tempFolder.root, "missing.java")

    val thrown = assertThrows(IOException::class.java) {
      missing.readContent()
    }

    assertThat(thrown).isInstanceOf(IOException::class.java)
  }
}
