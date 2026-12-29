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

package com.itsaky.androidide.lsp

import com.itsaky.androidide.lsp.models.DiagnosticItem
import com.itsaky.androidide.lsp.util.DiagnosticUtil
import java.io.File

/**
 * Coordinates LSP diagnostics and build-output diagnostics in separate backing maps so live Java
 * LSP updates never erase build errors for Kotlin, XML, or Gradle files, and clearing build
 * diagnostics preserves live LSP diagnostics.
 */
class DiagnosticsCoordinator(
  private val maxItemsPerFile: Int = IDELanguageClientImpl.MAX_DIAGNOSTIC_ITEMS_PER_FILE
) {

  private val lock = Any()
  private val lspDiagnostics: MutableMap<File, List<DiagnosticItem>> = LinkedHashMap()
  private val buildDiagnostics: MutableMap<File, MutableList<DiagnosticItem>> = LinkedHashMap()

  /**
   * Replaces LSP diagnostics for [file] without affecting any stored build diagnostics.
   */
  fun updateLspDiagnostics(file: File, items: List<DiagnosticItem>?) {
    synchronized(lock) {
      if (items.isNullOrEmpty()) {
        lspDiagnostics.remove(file)
      } else {
        lspDiagnostics[file] = ArrayList(items)
      }
    }
  }

  /**
   * Appends a build diagnostic for [file], deduplicating by `(range, message)` and capping per-file
   * entries at [maxItemsPerFile].
   *
   * @return `true` if the diagnostic was added, `false` if it was a duplicate or the per-file cap
   * was already reached.
   */
  fun addBuildDiagnostic(file: File, item: DiagnosticItem): Boolean {
    synchronized(lock) {
      val list = buildDiagnostics.getOrPut(file) { ArrayList() }
      if (list.size >= maxItemsPerFile) {
        return false
      }
      val duplicate = list.any { existing ->
        existing.range == item.range && existing.message == item.message
      }
      if (duplicate) {
        return false
      }
      list.add(item)
      return true
    }
  }

  /**
   * Clears all build diagnostics while preserving live LSP diagnostics.
   *
   * @return `true` if any build diagnostics were cleared.
   */
  fun clearBuildDiagnostics(): Boolean {
    synchronized(lock) {
      if (buildDiagnostics.isEmpty()) {
        return false
      }
      buildDiagnostics.clear()
      return true
    }
  }

  /**
   * Returns a merged snapshot of LSP and build diagnostics grouped by file, capped per file at
   * [maxItemsPerFile].
   */
  fun getMergedDiagnostics(): Map<File, List<DiagnosticItem>> {
    synchronized(lock) {
      val merged = LinkedHashMap<File, List<DiagnosticItem>>()
      val allFiles = LinkedHashSet<File>()
      allFiles.addAll(lspDiagnostics.keys)
      allFiles.addAll(buildDiagnostics.keys)

      for (file in allFiles) {
        val lspList = lspDiagnostics[file]
        val buildList = buildDiagnostics[file]
        val combined = ArrayList<DiagnosticItem>(
          (lspList?.size ?: 0) + (buildList?.size ?: 0)
        )
        if (!lspList.isNullOrEmpty()) {
          combined.addAll(lspList)
        }
        if (!buildList.isNullOrEmpty()) {
          combined.addAll(buildList)
        }
        if (combined.isNotEmpty()) {
          val limited = if (combined.size > maxItemsPerFile) {
            ArrayList(combined.subList(0, maxItemsPerFile))
          } else {
            combined
          }
          merged[file] = limited
        }
      }
      return merged
    }
  }

  /**
   * Looks up a diagnostic at `(line, column)` for [file], checking LSP diagnostics first and
   * falling back to build diagnostics.
   */
  fun getDiagnosticAt(file: File?, line: Int, column: Int): DiagnosticItem? {
    if (file == null) {
      return null
    }
    synchronized(lock) {
      val lspList = lspDiagnostics[file]
      if (!lspList.isNullOrEmpty()) {
        DiagnosticUtil.binarySearchDiagnostic(lspList, line, column)?.let { return it }
      }
      val buildList = buildDiagnostics[file]
      if (!buildList.isNullOrEmpty()) {
        return buildList.firstOrNull { it.range.start.line == line }
      }
      return null
    }
  }

  /**
   * Returns `true` if neither LSP nor build diagnostics contain any items.
   */
  fun isEmpty(): Boolean {
    synchronized(lock) {
      return lspDiagnostics.values.all { it.isEmpty() } &&
        buildDiagnostics.values.all { it.isEmpty() }
    }
  }
}
