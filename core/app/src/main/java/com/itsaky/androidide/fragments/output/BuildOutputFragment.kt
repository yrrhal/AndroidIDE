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

import android.os.Bundle
import android.view.View
import com.blankj.utilcode.util.FileUtils
import com.blankj.utilcode.util.ThreadUtils
import com.itsaky.androidide.R
import com.itsaky.androidide.activities.editor.EditorHandlerActivity
import com.itsaky.androidide.editor.ui.IDEEditor
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.projects.IProjectManager
import com.itsaky.androidide.syntax.colorschemes.SchemeAndroidIDE
import io.github.rosemoe.sora.event.ClickEvent
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.analysis.SimpleAnalyzeManager
import io.github.rosemoe.sora.lang.styling.MappedSpans
import io.github.rosemoe.sora.lang.styling.SpanFactory
import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.lang.styling.TextStyle
import io.github.rosemoe.sora.lang.styling.color.EditorColor
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import java.io.File

class BuildOutputFragment : NonEditableEditorFragment() {
  private val unsavedLines: MutableList<String?> = ArrayList()
  internal val linkRegistry = BuildOutputLinkRegistry()

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    emptyStateViewModel.emptyMessage.value = getString(R.string.msg_emptyview_buildoutput)
    editor?.let { ideEditor ->
      ideEditor.setEditorLanguage(BuildOutputLinkLanguage(linkRegistry))
      ideEditor.subscribeEvent(ClickEvent::class.java) { event, _ ->
        val link = linkRegistry.findLinkAt(event.line, event.column) ?: return@subscribeEvent
        onBuildErrorLinkClicked(link)
      }
      if (unsavedLines.isNotEmpty()) {
        for (line in unsavedLines) {
          appendToEditor(ideEditor, line)
        }
        unsavedLines.clear()
      }
    }
  }

  override fun onDestroyView() {
    linkRegistry.clear()
    editor?.release()
    super.onDestroyView()
  }

  override fun clearOutput() {
    unsavedLines.clear()
    linkRegistry.clear()
    super.clearOutput()
  }

  fun appendOutput(output: String?) {
    if (editor == null) {
      unsavedLines.add(output)
      return
    }
    ThreadUtils.runOnUiThread {
      val ideEditor = editor ?: run {
        unsavedLines.add(output)
        return@runOnUiThread
      }
      appendToEditor(ideEditor, output)
    }
  }

  private fun appendToEditor(ideEditor: IDEEditor, output: String?) {
    val message = if (output == null || output.endsWith("\n")) {
      output
    } else {
      "${output}\n"
    }

    val content = ideEditor.text
    val baseLine = (content.lineCount - 1).coerceAtLeast(0)
    val baseCol = if (content.lineCount > 0) content.getColumnCount(baseLine) else 0

    var recordedAnyLink = false
    if (!message.isNullOrEmpty()) {
      val projectRoot = activeProjectRoot()
      val lines = message.split('\n')
      for (i in lines.indices) {
        val rawLine = lines[i].trimEnd('\r')
        if (rawLine.isEmpty()) {
          continue
        }
        val editorLine = baseLine + i
        val colOffset = if (i == 0) baseCol else 0
        if (linkRegistry.recordLine(editorLine, rawLine, projectRoot, colOffset) != null) {
          recordedAnyLink = true
        }
      }
    }

    ideEditor.append(message).also {
      emptyStateViewModel.isEmpty.value = false
    }

    if (recordedAnyLink) {
      ideEditor.rerunAnalysis()
    }
  }

  private fun onBuildErrorLinkClicked(link: BuildOutputLink) {
    val file = link.file
    if (!file.exists() || !file.isFile || !FileUtils.isUtf8(file)) {
      return
    }

    val editorActivity = activity as? EditorHandlerActivity ?: return
    editorActivity.openFileAndSelect(file, Range.pointRange(link.targetLine, link.targetColumn))
    editorActivity.hideBottomSheet()
  }

  private fun activeProjectRoot(): File? {
    return try {
      IProjectManager.getInstance().projectDir
    } catch (_: Throwable) {
      null
    }
  }

  private class BuildOutputLinkLanguage(
    private val linkRegistry: BuildOutputLinkRegistry
  ) : EmptyLanguage() {

    private val analyzer = BuildOutputLinkAnalyzeManager(linkRegistry)

    override fun getAnalyzeManager() = analyzer
  }

  private class BuildOutputLinkAnalyzeManager(
    private val linkRegistry: BuildOutputLinkRegistry
  ) : SimpleAnalyzeManager<Unit>() {

    override fun analyze(text: StringBuilder, delegate: Delegate<Unit>): Styles {
      val styles = Styles()
      val colors = MappedSpans.Builder()
      val normalStyle = TextStyle.makeStyle(SchemeAndroidIDE.TEXT_NORMAL)
      val linkStyle = TextStyle.makeStyle(SchemeAndroidIDE.FUNCTION_NAME)
      val underlineColor = EditorColor(EditorColorScheme.UNDERLINE)

      val linksByLine = linkRegistry.snapshot()
      val lineCount = countLines(text)

      for (line in 0 until lineCount) {
        if (delegate.isCancelled) {
          break
        }
        val lineLinks = linksByLine[line]
        if (lineLinks.isNullOrEmpty()) {
          colors.addNormalIfNull()
          colors.addIfNeeded(line, 0, normalStyle)
          continue
        }

        val sortedLinks = lineLinks.sortedBy { it.startColumn }
        var cursor = 0
        for (link in sortedLinks) {
          if (link.startColumn > cursor) {
            colors.add(line, SpanFactory.obtain(cursor, normalStyle))
          }
          val linkSpan = SpanFactory.obtain(link.startColumn, linkStyle).apply {
            setUnderlineColor(underlineColor)
          }
          colors.add(line, linkSpan)
          cursor = link.endColumn
        }
        colors.add(line, SpanFactory.obtain(cursor, normalStyle))
      }

      colors.determine(lineCount)
      styles.spans = colors.build()
      return styles
    }

    private fun countLines(text: CharSequence): Int {
      var lines = 1
      for (i in 0 until text.length) {
        if (text[i] == '\n') {
          lines++
        }
      }
      return lines
    }
  }
}