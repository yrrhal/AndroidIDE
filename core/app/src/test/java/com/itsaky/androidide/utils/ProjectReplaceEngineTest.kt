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
import io.github.rosemoe.sora.text.Content
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectReplaceEngineTest {

  @get:Rule val tempFolder = TemporaryFolder()

  @Test
  fun `test selective replace updates only selected matches on disk`() = runBlocking {
    val root = tempFolder.newFolder("replace-selective").canonicalFile
    val fileA =
      File(root, "A.kt").apply { writeText("val first = oldName\nval second = oldName\n") }
    val fileB = File(root, "B.kt").apply { writeText("val other = oldName\n") }

    val preview =
      RecursiveFileSearcher.search(
        "oldName",
        emptyList(),
        listOf(root),
        RecursiveFileSearcher.SearchOptions(true, false, null, true, emptyMap(), "newName"),
      )

    // Select only the first match in fileA; exclude second match in fileA and all of fileB
    val selectedOnly = mapOf(fileA.canonicalFile to listOf(preview[fileA.canonicalFile]!!.first()))

    val summary =
      ProjectReplaceEngine.executeReplace(
        selectedMatches = selectedOnly,
        openBufferProvider = { null },
        runOnMain = { block -> block() },
      )

    assertThat(summary.updatedFiles).isEqualTo(1)
    assertThat(summary.updatedClosedFiles).isEqualTo(1)
    assertThat(summary.replacedMatches).isEqualTo(1)
    assertThat(fileA.readText()).isEqualTo("val first = newName\nval second = oldName\n")
    assertThat(fileB.readText()).isEqualTo("val other = oldName\n")
  }

  @Test
  fun `test open editor buffer replace preserves unsaved edits supports undo and leaves disk intact`() =
    runBlocking {
      val root = tempFolder.newFolder("replace-open-editor").canonicalFile
      val diskText = "// disk content\nval a = oldApi()\nval b = oldApi()\n"
      val file = File(root, "Open.kt").apply { writeText(diskText) }

      val unsavedBufferText = "// unsaved comment\nval a = oldApi()\nval b = oldApi()\n"
      val soraContent = Content(unsavedBufferText)

      val preview =
        RecursiveFileSearcher.search(
          "oldApi",
          emptyList(),
          listOf(root),
          RecursiveFileSearcher.SearchOptions(
            true,
            false,
            null,
            true,
            mapOf(file to soraContent.toString()),
            "newApi",
          ),
        )

      val openAdapter =
        object : ProjectReplaceEngine.OpenBufferAdapter {
          override fun applyBatchEdits(
            edits: List<com.itsaky.androidide.models.SearchResult>
          ): Int {
            return ProjectReplaceEngine.applyEditsToContent(soraContent, edits)
          }
        }

      val summary =
        ProjectReplaceEngine.executeReplace(
          selectedMatches = preview,
          openBufferProvider = { target ->
            if (target.canonicalFile == file.canonicalFile) openAdapter else null
          },
          runOnMain = { block -> block() },
        )

      assertThat(summary.updatedFiles).isEqualTo(1)
      assertThat(summary.updatedOpenFiles).isEqualTo(1)
      assertThat(summary.updatedClosedFiles).isEqualTo(0)
      assertThat(summary.replacedMatches).isEqualTo(2)

      // Unsaved edits preserved and both matches updated
      assertThat(soraContent.toString())
        .isEqualTo("// unsaved comment\nval a = newApi()\nval b = newApi()\n")
      // Disk was NOT overwritten behind the editor
      assertThat(file.readText()).isEqualTo(diskText)

      // Single undo restores the entire batch replacement
      assertThat(soraContent.canUndo()).isTrue()
      soraContent.undo()
      assertThat(soraContent.toString()).isEqualTo(unsavedBufferText)
    }

  @Test
  fun `test closed file replace skips read only and binary files and reports summary`() =
    runBlocking {
      val root = tempFolder.newFolder("replace-skipped").canonicalFile
      val readOnlyFile = File(root, "ReadOnly.kt").apply { writeText("val x = target\n") }
      val binaryFile = File(root, "Binary.dat").apply { writeText("target") }

      val preview =
        RecursiveFileSearcher.search(
          "target",
          emptyList(),
          listOf(root),
          RecursiveFileSearcher.SearchOptions(true, false, null, true, emptyMap(), "done"),
        )

      // Make readOnlyFile read-only and turn binaryFile into invalid UTF-8 binary before execution
      readOnlyFile.setWritable(false)
      binaryFile.writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x02))

      try {
        val summary =
          ProjectReplaceEngine.executeReplace(
            selectedMatches = preview,
            openBufferProvider = { null },
            runOnMain = { block -> block() },
          )

        assertThat(summary.updatedFiles).isEqualTo(0)
        assertThat(summary.skippedBinaryFiles).isEqualTo(1)
        // Note: if running as root, File.canWrite() can still return true; check accordingly
        if (!readOnlyFile.canWrite()) {
          assertThat(summary.skippedReadOnlyFiles).isEqualTo(1)
        }
      } finally {
        readOnlyFile.setWritable(true)
      }
    }
}
