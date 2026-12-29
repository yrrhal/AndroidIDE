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

package com.itsaky.androidide.lsp.kotlin.providers

import com.itsaky.androidide.lsp.kotlin.compiler.KotlinCompilerService
import com.itsaky.androidide.lsp.kotlin.utils.PositionUtils
import com.itsaky.androidide.lsp.models.ExpandSelectionParams
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.projects.FileManager
import org.slf4j.LoggerFactory

/**
 * Expands the current selection range to the smallest enclosing Kotlin PSI AST node.
 */
class KotlinSelectionProvider(
  private val compiler: KotlinCompilerService
) {

  fun expandSelection(params: ExpandSelectionParams): Range {
    return try {
      val content = FileManager.getDocumentContents(params.file)
      if (content.isEmpty()) {
        return params.selection
      }

      val startOffset = PositionUtils.positionToOffset(content, params.selection.start)
      val endOffset = PositionUtils.positionToOffset(content, params.selection.end)
        .coerceAtLeast(startOffset)

      val ktFile = compiler.parseFile(params.file, content)
      var element = ktFile.findElementAt(startOffset)
        ?: if (startOffset > 0) ktFile.findElementAt(startOffset - 1) else null

      while (element != null) {
        val range = element.textRange
        if (range != null &&
          range.startOffset <= startOffset &&
          range.endOffset >= endOffset &&
          (range.startOffset < startOffset || range.endOffset > endOffset)
        ) {
          return PositionUtils.textRangeToRange(content, range)
        }
        element = element.parent
      }

      params.selection
    } catch (e: Throwable) {
      log.warn("Failed to expand Kotlin selection", e)
      params.selection
    }
  }

  companion object {
    private val log = LoggerFactory.getLogger(KotlinSelectionProvider::class.java)
  }
}
