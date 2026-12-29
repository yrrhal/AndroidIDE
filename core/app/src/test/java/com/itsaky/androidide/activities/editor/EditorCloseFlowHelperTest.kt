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

package com.itsaky.androidide.activities.editor

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.activities.editor.EditorCloseFlowHelper.CloseDecision
import com.itsaky.androidide.activities.editor.EditorCloseFlowHelper.CloseOutcome
import com.itsaky.androidide.models.SaveResult
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Test

class EditorCloseFlowHelperTest {

  @Test
  fun `toProjectRelativePath strips project root prefix`() {
    val projectDir = File("/storage/emulated/0/AndroidIDEProjects/MyApp")
    val file = File(projectDir, "app/src/main/java/com/example/MainActivity.java")

    val formatted = EditorCloseFlowHelper.toProjectRelativePath(file, projectDir)

    assertThat(formatted).isEqualTo("app/src/main/java/com/example/MainActivity.java")
  }

  @Test
  fun `toProjectRelativePath falls back to file path when outside project or projectDir is null`() {
    val projectDir = File("/storage/emulated/0/AndroidIDEProjects/MyApp")
    val externalFile = File("/storage/emulated/0/OtherDir/Notes.txt")

    assertThat(EditorCloseFlowHelper.toProjectRelativePath(externalFile, projectDir))
      .isEqualTo(externalFile.path)
    assertThat(EditorCloseFlowHelper.toProjectRelativePath(externalFile, null))
      .isEqualTo(externalFile.path)
  }

  @Test
  fun `formatFileList joins project-relative paths`() {
    val projectDir = File("/workspace/MyApp")
    val files =
      listOf(
        File(projectDir, "app/build.gradle"),
        File(projectDir, "app/src/main/res/layout/activity_main.xml"),
      )

    val formatted = EditorCloseFlowHelper.formatFileList(files, projectDir)

    assertThat(formatted).isEqualTo("app/build.gradle\napp/src/main/res/layout/activity_main.xml")
  }

  @Test
  fun `executeCloseDecision aborts immediately on CANCEL without saving or discarding`() =
    runBlocking {
      var saveCalled = false
      var discardCalled = false

      val outcome =
        EditorCloseFlowHelper.executeCloseDecision(
          decision = CloseDecision.CANCEL,
          saveAction = {
            saveCalled = true
            SaveResult()
          },
          discardAction = { discardCalled = true },
        )

      assertThat(outcome).isEqualTo(CloseOutcome.Cancelled)
      assertThat(saveCalled).isFalse()
      assertThat(discardCalled).isFalse()
    }

  @Test
  fun `executeCloseDecision invokes discardAction and proceeds on DISCARD_CHANGES`() = runBlocking {
    var saveCalled = false
    var discardCalled = false

    val outcome =
      EditorCloseFlowHelper.executeCloseDecision(
        decision = CloseDecision.DISCARD_CHANGES,
        saveAction = {
          saveCalled = true
          SaveResult()
        },
        discardAction = { discardCalled = true },
      )

    assertThat(outcome).isEqualTo(CloseOutcome.ProceedClose)
    assertThat(saveCalled).isFalse()
    assertThat(discardCalled).isTrue()
  }

  @Test
  fun `executeCloseDecision proceeds on SAVE_AND_CLOSE when zero files fail`() = runBlocking {
    val outcome =
      EditorCloseFlowHelper.executeCloseDecision(
        decision = CloseDecision.SAVE_AND_CLOSE,
        saveAction = { SaveResult(true, false) },
        discardAction = {},
      )

    assertThat(outcome).isEqualTo(CloseOutcome.ProceedClose)
  }

  @Test
  fun `executeCloseDecision halts close on SAVE_AND_CLOSE when any file fails to save`() =
    runBlocking {
      val failedFile = File("/workspace/MyApp/app/src/main/Main.java")
      val saveResult =
        SaveResult().apply { addFailedFile(failedFile, IOException("Read-only file system")) }

      val outcome =
        EditorCloseFlowHelper.executeCloseDecision(
          decision = CloseDecision.SAVE_AND_CLOSE,
          saveAction = { saveResult },
          discardAction = {},
        )

      assertThat(outcome).isInstanceOf(CloseOutcome.HaltedOnSaveFailure::class.java)
      val halted = outcome as CloseOutcome.HaltedOnSaveFailure
      assertThat(halted.saveResult.hasFailures()).isTrue()
      assertThat(halted.saveResult.failedFiles).hasSize(1)
      assertThat(halted.saveResult.failedFiles[0].file).isEqualTo(failedFile)
    }
}
