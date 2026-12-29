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

import com.itsaky.androidide.models.SaveResult
import java.io.File

/**
 * Helper utilities for formatting project-relative file paths and coordinating editor close flows.
 */
object EditorCloseFlowHelper {

  /**
   * User selection in the three-button unsaved-files close dialog.
   */
  enum class CloseDecision {
    SAVE_AND_CLOSE,
    DISCARD_CHANGES,
    CANCEL
  }

  /**
   * Result of executing a close-flow decision.
   */
  sealed class CloseOutcome {
    object ProceedClose : CloseOutcome()
    object Cancelled : CloseOutcome()
    data class HaltedOnSaveFailure(val saveResult: SaveResult) : CloseOutcome()
  }

  /**
   * Formats [file] relative to [projectDir] when the file resides inside [projectDir],
   * otherwise falls back to the file's path.
   */
  @JvmStatic
  fun toProjectRelativePath(file: File, projectDir: File?): String {
    if (projectDir == null) {
      return file.path
    }

    val normalizedFile = file.absoluteFile.normalize()
    val normalizedProject = projectDir.absoluteFile.normalize()
    val filePath = normalizedFile.toPath()
    val projectPath = normalizedProject.toPath()

    return if (filePath.startsWith(projectPath) && filePath != projectPath) {
      projectPath.relativize(filePath).toString().replace(File.separatorChar, '/')
    } else {
      file.path
    }
  }

  /**
   * Formats a list of files as project-relative paths joined by [separator].
   */
  @JvmStatic
  fun formatFileList(
    files: List<File>,
    projectDir: File?,
    separator: String = "\n"
  ): String {
    return files.joinToString(separator = separator) { file ->
      toProjectRelativePath(file, projectDir)
    }
  }

  /**
   * Executes a close-flow [decision]:
   * - [CloseDecision.CANCEL] aborts immediately and returns [CloseOutcome.Cancelled].
   * - [CloseDecision.DISCARD_CHANGES] invokes [discardAction] and returns [CloseOutcome.ProceedClose].
   * - [CloseDecision.SAVE_AND_CLOSE] invokes [saveAction]; if [SaveResult.hasFailures] is true,
   *   halts closing with [CloseOutcome.HaltedOnSaveFailure], otherwise returns [CloseOutcome.ProceedClose].
   */
  suspend fun executeCloseDecision(
    decision: CloseDecision,
    saveAction: suspend () -> SaveResult,
    discardAction: () -> Unit
  ): CloseOutcome {
    return when (decision) {
      CloseDecision.CANCEL -> CloseOutcome.Cancelled
      CloseDecision.DISCARD_CHANGES -> {
        discardAction()
        CloseOutcome.ProceedClose
      }
      CloseDecision.SAVE_AND_CLOSE -> {
        val result = saveAction()
        if (result.hasFailures()) {
          CloseOutcome.HaltedOnSaveFailure(result)
        } else {
          CloseOutcome.ProceedClose
        }
      }
    }
  }
}
