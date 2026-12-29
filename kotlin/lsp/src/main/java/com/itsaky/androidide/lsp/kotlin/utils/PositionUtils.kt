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

package com.itsaky.androidide.lsp.kotlin.utils

import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import org.jetbrains.kotlin.com.intellij.openapi.util.TextRange

/**
 * Utility functions for converting between 0-based LSP [Position]/[Range] and character offsets.
 */
object PositionUtils {

  /**
   * Convert a 0-based character [offset] in [content] to a 0-based [Position] (with [Position.index] set).
   */
  fun offsetToPosition(content: CharSequence, offset: Int): Position {
    val clamped = offset.coerceIn(0, content.length)
    var line = 0
    var col = 0
    var i = 0
    while (i < clamped) {
      if (content[i] == '\n') {
        line++
        col = 0
      } else {
        col++
      }
      i++
    }
    return Position(line, col, clamped)
  }

  /**
   * Convert a 0-based [Position] to a character offset in [content].
   * Uses [Position.index] directly if valid; otherwise scans lines and columns.
   */
  fun positionToOffset(content: CharSequence, position: Position): Int {
    if (position.index >= 0 && position.index <= content.length) {
      return position.index
    }

    var currentLine = 0
    var i = 0
    val len = content.length
    while (i < len && currentLine < position.line) {
      if (content[i] == '\n') {
        currentLine++
      }
      i++
    }
    val offset = i + position.column.coerceAtLeast(0)
    return offset.coerceIn(0, len)
  }

  /**
   * Convert an IntelliJ [TextRange] to a 0-based LSP [Range] in [content].
   */
  fun textRangeToRange(content: CharSequence, textRange: TextRange): Range {
    val start = offsetToPosition(content, textRange.startOffset)
    val end = offsetToPosition(content, textRange.endOffset)
    return Range(start, end)
  }

  /**
   * Convert character offsets [[startOffset], [endOffset]] to an LSP [Range].
   */
  fun offsetsToRange(content: CharSequence, startOffset: Int, endOffset: Int): Range {
    val start = offsetToPosition(content, startOffset)
    val end = offsetToPosition(content, endOffset)
    return Range(start, end)
  }
}
