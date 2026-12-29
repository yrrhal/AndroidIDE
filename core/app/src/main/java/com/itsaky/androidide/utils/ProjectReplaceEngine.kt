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

import com.blankj.utilcode.util.FileUtils
import com.itsaky.androidide.models.SearchResult
import com.itsaky.androidide.ui.CodeEditorView
import io.github.rosemoe.sora.text.Content
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * Executes previewed project-wide replacements against both open editor buffers and closed UTF-8
 * files on disk.
 */
object ProjectReplaceEngine {

  private val log = LoggerFactory.getLogger(ProjectReplaceEngine::class.java)

  /**
   * Abstraction over an open editor buffer so open-file replacements can be applied atomically with
   * undo support and unit-tested without an Android UI host.
   */
  interface OpenBufferAdapter {

    /**
     * Applies [edits] (already sorted in descending document order) inside a single undoable batch.
     *
     * @return the number of edits actually applied.
     */
    fun applyBatchEdits(edits: List<SearchResult>): Int
  }

  /** [OpenBufferAdapter] backed by a live [CodeEditorView] buffer. */
  class CodeEditorBufferAdapter(private val editorView: CodeEditorView) : OpenBufferAdapter {

    override fun applyBatchEdits(edits: List<SearchResult>): Int {
      val content = editorView.editor?.text ?: return 0
      return applyEditsToContent(content, edits)
    }
  }

  /**
   * Applies [edits] (sorted in descending line/column order) to a Sora [Content] inside a single
   * batch edit so undo reverts the whole file replacement in one step.
   */
  @JvmStatic
  fun applyEditsToContent(content: Content, edits: List<SearchResult>): Int {
    if (edits.isEmpty()) {
      return 0
    }

    val sorted =
      edits.sortedWith(
        compareByDescending<SearchResult> { it.start.line }.thenByDescending { it.start.column }
      )

    var applied = 0
    content.beginBatchEdit()
    try {
      for (edit in sorted) {
        val replacement = edit.replacement ?: continue
        val startLine = edit.start.line
        val startCol = edit.start.column
        val endLine = edit.end.line
        val endCol = edit.end.column

        if (startLine < 0 || endLine < startLine || endLine >= content.lineCount) {
          continue
        }
        val startLineLen = content.getColumnCount(startLine)
        val endLineLen = content.getColumnCount(endLine)
        if (startCol < 0 || startCol > startLineLen || endCol < 0 || endCol > endLineLen) {
          continue
        }

        val currentText = content.subContent(startLine, startCol, endLine, endCol).toString()
        if (edit.match != null && currentText != edit.match) {
          log.warn(
            "Skipping stale open-editor match in {} at {}:{}",
            edit.file?.name,
            startLine,
            startCol,
          )
          continue
        }

        content.replace(startLine, startCol, endLine, endCol, replacement)
        applied++
      }
    } finally {
      content.endBatchEdit()
    }
    return applied
  }

  data class ReplaceSummary(
    val updatedFiles: Int = 0,
    val updatedOpenFiles: Int = 0,
    val updatedClosedFiles: Int = 0,
    val replacedMatches: Int = 0,
    val skippedBinaryFiles: Int = 0,
    val skippedReadOnlyFiles: Int = 0,
    val failedFiles: Int = 0,
  ) {
    val totalSkippedFiles: Int
      get() = skippedBinaryFiles + skippedReadOnlyFiles + failedFiles
  }

  /**
   * Executes replacements for [selectedMatches].
   * - Open files (resolved via [openBufferProvider]) are updated on the main thread via [runOnMain]
   *   so the live [CodeEditorView] buffer keeps undo history and unsaved edits.
   * - Closed files are read, transformed, and written as UTF-8 on [Dispatchers.IO].
   */
  suspend fun executeReplace(
    selectedMatches: Map<File, List<SearchResult>>,
    openBufferProvider: (File) -> OpenBufferAdapter?,
    runOnMain: suspend (() -> Unit) -> Unit = { block -> withContext(Dispatchers.Main) { block() } },
  ): ReplaceSummary {
    var updatedOpenFiles = 0
    var updatedClosedFiles = 0
    var replacedMatches = 0
    var skippedBinaryFiles = 0
    var skippedReadOnlyFiles = 0
    var failedFiles = 0

    for ((file, matches) in selectedMatches) {
      if (matches.isEmpty()) {
        continue
      }

      var openAdapter: OpenBufferAdapter? = null
      runOnMain { openAdapter = openBufferProvider(file) }

      if (openAdapter != null) {
        var appliedInOpen = 0
        runOnMain { appliedInOpen = openAdapter!!.applyBatchEdits(matches) }
        if (appliedInOpen > 0) {
          updatedOpenFiles++
          replacedMatches += appliedInOpen
        }
        continue
      }

      // Closed file: write UTF-8 on background thread
      withContext(Dispatchers.IO) {
        if (!file.exists() || !file.isFile) {
          failedFiles++
          return@withContext
        }
        if (!file.canWrite()) {
          skippedReadOnlyFiles++
          return@withContext
        }
        if (!FileUtils.isUtf8(file)) {
          skippedBinaryFiles++
          return@withContext
        }

        try {
          val original = file.readText(Charsets.UTF_8)
          val applyResult = applyEditsToString(original, matches)
          if (applyResult.appliedCount > 0) {
            file.writeText(applyResult.updatedText, Charsets.UTF_8)
            updatedClosedFiles++
            replacedMatches += applyResult.appliedCount
          }
        } catch (err: Throwable) {
          log.error("Failed to replace matches in {}", file.absolutePath, err)
          failedFiles++
        }
      }
    }

    return ReplaceSummary(
      updatedFiles = updatedOpenFiles + updatedClosedFiles,
      updatedOpenFiles = updatedOpenFiles,
      updatedClosedFiles = updatedClosedFiles,
      replacedMatches = replacedMatches,
      skippedBinaryFiles = skippedBinaryFiles,
      skippedReadOnlyFiles = skippedReadOnlyFiles,
      failedFiles = failedFiles,
    )
  }

  internal data class StringApplyResult(val updatedText: String, val appliedCount: Int)

  internal fun applyEditsToString(original: String, edits: List<SearchResult>): StringApplyResult {
    if (edits.isEmpty()) {
      return StringApplyResult(original, 0)
    }

    val content by lazy { Content(original) }
    val resolvedEdits =
      edits
        .mapNotNull { edit ->
          val replacement = edit.replacement ?: return@mapNotNull null
          val startOffset =
            if (edit.startOffset >= 0) {
              edit.startOffset
            } else {
              content.getCharIndex(edit.start.line, edit.start.column)
            }
          val endOffset =
            if (edit.endOffset >= 0) {
              edit.endOffset
            } else {
              content.getCharIndex(edit.end.line, edit.end.column)
            }
          ResolvedEdit(startOffset, endOffset, edit.match, replacement)
        }
        .sortedByDescending { it.startOffset }

    val sb = StringBuilder(original)
    var applied = 0
    var lastStart = Int.MAX_VALUE

    for (edit in resolvedEdits) {
      if (edit.startOffset < 0 || edit.endOffset < edit.startOffset || edit.endOffset > sb.length) {
        continue
      }
      // Guard against overlapping ranges
      if (edit.endOffset > lastStart) {
        continue
      }
      if (
        edit.expectedMatch != null &&
          sb.substring(edit.startOffset, edit.endOffset) != edit.expectedMatch
      ) {
        continue
      }
      sb.replace(edit.startOffset, edit.endOffset, edit.replacement)
      lastStart = edit.startOffset
      applied++
    }

    return StringApplyResult(sb.toString(), applied)
  }

  private data class ResolvedEdit(
    val startOffset: Int,
    val endOffset: Int,
    val expectedMatch: String?,
    val replacement: String,
  )
}
