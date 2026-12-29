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

package com.itsaky.androidide.fragments.output

import com.itsaky.androidide.build.BuildErrorParser
import java.io.File

/**
 * Represents a clickable `file:line` or `file:line:column` link range inside `BuildOutputFragment`.
 */
data class BuildOutputLink(
  val editorLine: Int,
  val startColumn: Int,
  val endColumn: Int,
  val file: File,
  val targetLine: Int,
  val targetColumn: Int
)

/**
 * Tracks clickable build-error link ranges per editor line in `BuildOutputFragment`.
 */
class BuildOutputLinkRegistry {

  private val lock = Any()
  private val linksByLine: MutableMap<Int, MutableList<BuildOutputLink>> = HashMap()

  /**
   * Parses [lineText] and, if a build error location is found, records a [BuildOutputLink] at
   * [editorLine] offset by [columnOffset].
   */
  fun recordLine(
    editorLine: Int,
    lineText: String,
    projectRoot: File?,
    columnOffset: Int = 0
  ): BuildOutputLink? {
    val parsed = BuildErrorParser.parseLine(lineText, projectRoot) ?: return null
    val link = BuildOutputLink(
      editorLine = editorLine,
      startColumn = columnOffset + parsed.linkStart,
      endColumn = columnOffset + parsed.linkEnd,
      file = parsed.file,
      targetLine = parsed.line,
      targetColumn = parsed.column
    )
    synchronized(lock) {
      linksByLine.getOrPut(editorLine) { ArrayList() }.add(link)
    }
    return link
  }

  /**
   * Returns the [BuildOutputLink] covering `(editorLine, column)`, or `null` if none matches.
   */
  fun findLinkAt(editorLine: Int, column: Int): BuildOutputLink? {
    synchronized(lock) {
      val lineLinks = linksByLine[editorLine] ?: return null
      return lineLinks.firstOrNull { column >= it.startColumn && column < it.endColumn }
    }
  }

  /**
   * Returns a snapshot of links recorded on [editorLine].
   */
  fun getLinksForLine(editorLine: Int): List<BuildOutputLink> {
    synchronized(lock) {
      return linksByLine[editorLine]?.toList() ?: emptyList()
    }
  }

  /**
   * Returns a snapshot of all recorded links grouped by editor line.
   */
  fun snapshot(): Map<Int, List<BuildOutputLink>> {
    synchronized(lock) {
      return linksByLine.mapValues { it.value.toList() }
    }
  }

  /**
   * Clears all recorded link ranges.
   */
  fun clear() {
    synchronized(lock) {
      linksByLine.clear()
    }
  }
}
