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
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.blankj.utilcode.util.ThreadUtils
import com.itsaky.androidide.R
import com.itsaky.androidide.databinding.FragmentLogBinding
import com.itsaky.androidide.editor.language.treesitter.LogLanguage
import com.itsaky.androidide.editor.language.treesitter.TreeSitterLanguageProvider
import com.itsaky.androidide.editor.schemes.IDEColorScheme
import com.itsaky.androidide.editor.schemes.IDEColorSchemeProvider
import com.itsaky.androidide.fragments.EmptyStateFragment
import com.itsaky.androidide.models.LogLine
import com.itsaky.androidide.utils.ILogger.Level
import com.itsaky.androidide.utils.jetbrainsMono
import io.github.rosemoe.sora.widget.style.CursorAnimator
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.min
import org.slf4j.LoggerFactory

/**
 * Fragment to show logs.
 *
 * @author Akash Yadav
 */
abstract class LogViewFragment :
  EmptyStateFragment<FragmentLogBinding>(R.layout.fragment_log, FragmentLogBinding::bind),
  ShareableOutputFragment {

  companion object {

    private val log = LoggerFactory.getLogger(LogViewFragment::class.java)

    /** The maximum number of characters to append to the editor in case of huge log texts. */
    const val MAX_CHUNK_SIZE = 10000

    /**
     * The time duration, in milliseconds which is used to determine whether logs are too frequent
     * or not. If the logs are produced within this time duration, they are considered as too
     * frequent. In this case, the logs are cached and appended in chunks of [MAX_CHUNK_SIZE]
     * characters in size.
     */
    const val LOG_FREQUENCY = 50L

    /**
     * The time duration, in milliseconds we wait before appending the logs. This must be greater
     * than [LOG_FREQUENCY].
     */
    const val LOG_DELAY = 100L

    /**
     * Trim the logs when the number of lines reaches this value. Only [MAX_LINE_COUNT] number of
     * lines are kept in the logs.
     */
    const val TRIM_ON_LINE_COUNT = 5000

    /**
     * The maximum number of lines that are shown in the log view. This value must be less than
     * [TRIM_ON_LINE_COUNT] by a difference of [LOG_FREQUENCY] or preferably, more.
     */
    const val MAX_LINE_COUNT = TRIM_ON_LINE_COUNT - 300
  }

  private var lastLog = -1L

  private val logBuffer = LogFilterBuffer(MAX_LINE_COUNT)
  private val isAutoScrollPaused = AtomicBoolean(false)

  private val cacheLock = ReentrantLock()
  private val cache = StringBuilder()
  private var cacheLineTrack = ArrayBlockingQueue<Int>(MAX_LINE_COUNT, true)

  private val isTrimming = AtomicBoolean(false)

  private val logHandler = Handler(Looper.getMainLooper())
  private val logRunnable =
    object : Runnable {
      override fun run() {
        cacheLock.withLock {
          if (isAutoScrollPaused.get()) {
            cache.clear()
            cacheLineTrack.clear()
            return
          }

          if (cacheLineTrack.size == MAX_LINE_COUNT) {
            cache.delete(0, cacheLineTrack.poll()!!)
          }

          cacheLineTrack.clear()

          if (cache.length < MAX_CHUNK_SIZE) {
            append(cache.toString())
            cache.clear()
          } else {
            // Append the lines in chunks to avoid UI lags
            val length = min(cache.length, MAX_CHUNK_SIZE)
            append(cache.subSequence(0, length).toString())
            cache.delete(0, length)
          }

          if (cache.isNotEmpty()) {
            // if we still have data left to append, reschedule this
            logHandler.removeCallbacks(this)
            logHandler.postDelayed(this, LOG_DELAY)
          } else {
            trimLinesAtStart()
          }
        }
      }
    }

  fun appendLog(line: LogLine) {
    val (entry, matchesFilter) =
      logBuffer.appendFromLogLine(line = line, simpleFormatting = isSimpleFormattingEnabled())
    line.recycle()
    handleBufferedEntry(entry, matchesFilter)
  }

  protected fun appendStructuredLog(
    level: Level,
    tag: String,
    message: String,
    renderedLine: String,
  ) {
    val (entry, matchesFilter) =
      logBuffer.appendStructured(
        level = level,
        tag = tag,
        message = message,
        renderedLine = renderedLine,
      )
    handleBufferedEntry(entry, matchesFilter)
  }

  protected fun appendLine(line: String) {
    val (entry, matchesFilter) = logBuffer.appendRawLine(line)
    handleBufferedEntry(entry, matchesFilter)
  }

  private fun handleBufferedEntry(entry: LogEntry, matchesFilter: Boolean) {
    markNonEmptyIfNeeded()

    if (!matchesFilter || isAutoScrollPaused.get()) {
      return
    }

    enqueueForEditor(entry.renderedText)
  }

  private fun markNonEmptyIfNeeded() {
    ThreadUtils.runOnUiThread {
      if (_binding != null && emptyStateViewModel.isEmpty.value != false) {
        emptyStateViewModel.isEmpty.value = false
      }
    }
  }

  private fun enqueueForEditor(lineStr: String) {
    if (
      isTrimming.get() ||
        cache.isNotEmpty() ||
        System.currentTimeMillis() - lastLog <= LOG_FREQUENCY
    ) {
      cacheLock.withLock {
        if (isAutoScrollPaused.get()) {
          return
        }
        logHandler.removeCallbacks(logRunnable)

        // If the log lines are too frequent, cache the lines to log them later at once
        cache.append(lineStr)
        logHandler.postDelayed(logRunnable, LOG_DELAY)

        lastLog = System.currentTimeMillis()

        val length = cache.length + 1
        if (!cacheLineTrack.offer(length)) {
          cacheLineTrack.poll()
          cacheLineTrack.offer(length)
        }
      }
      return
    }

    lastLog = System.currentTimeMillis()

    append(lineStr)
    trimLinesAtStart()
  }

  private fun append(chars: CharSequence?) {
    chars?.let {
      ThreadUtils.runOnUiThread {
        if (isAutoScrollPaused.get()) {
          return@runOnUiThread
        }
        _binding?.editor?.let { editor ->
          editor.append(chars)
          editor.goToEnd()
          emptyStateViewModel.isEmpty.value = false
        }
      }
    }
  }

  private fun trimLinesAtStart() {
    if (isTrimming.get() || isAutoScrollPaused.get()) {
      // trimming is already in progress or autoscroll is paused
      return
    }

    ThreadUtils.runOnUiThread {
      if (isAutoScrollPaused.get()) {
        return@runOnUiThread
      }
      _binding?.editor?.text?.apply {
        if (lineCount <= TRIM_ON_LINE_COUNT) {
          isTrimming.set(false)
          return@apply
        }

        isTrimming.set(true)
        val lastLine = lineCount - MAX_LINE_COUNT
        log.debug("Deleting log text till line {}", lastLine)
        delete(0, 0, lastLine, getColumnCount(lastLine))
        isTrimming.set(false)
      }
    }
  }

  private fun clearPendingCache() {
    cacheLock.withLock {
      logHandler.removeCallbacks(logRunnable)
      cache.clear()
      cacheLineTrack.clear()
    }
  }

  private fun rerenderFilteredLogs() {
    clearPendingCache()
    val matchingText = logBuffer.getMatchingText()
    val hasEntries = logBuffer.hasEntries()
    ThreadUtils.runOnUiThread {
      _binding?.editor?.let { editor ->
        editor.replaceContent(matchingText)
        if (!isAutoScrollPaused.get()) {
          editor.goToEnd()
        }
      }
      // Keep emptyStateViewModel.isEmpty false when buffered entries exist so the filter toolbar
      // stays visible
      emptyStateViewModel.isEmpty.value = !hasEntries
    }
  }

  abstract fun isSimpleFormattingEnabled(): Boolean

  protected open fun logLine(level: Level, tag: String, message: String) {
    val line = LogLine.obtain(level, tag, message)
    appendLog(line)
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    val editor = this.binding.editor
    editor.props.autoIndent = false
    editor.isEditable = false
    editor.dividerWidth = 0f
    editor.isWordwrap = false
    editor.isUndoEnabled = false
    editor.typefaceLineNumber = jetbrainsMono()
    editor.setTextSize(12f)
    editor.typefaceText = jetbrainsMono()
    editor.isEnsurePosAnimEnabled = false
    editor.cursorAnimator =
      object : CursorAnimator {
        override fun markStartPos() {}

        override fun markEndPos() {}

        override fun start() {}

        override fun cancel() {}

        override fun isRunning(): Boolean {
          return false
        }

        override fun animatedX(): Float {
          return 0f
        }

        override fun animatedY(): Float {
          return 0f
        }

        override fun animatedLineHeight(): Float {
          return 0f
        }

        override fun animatedLineBottom(): Float {
          return 0f
        }
      }

    IDEColorSchemeProvider.readSchemeAsync(
      context = requireContext(),
      coroutineScope = editor.editorScope,
      type = LogLanguage.TS_TYPE,
    ) { scheme ->
      val language = TreeSitterLanguageProvider.forType(LogLanguage.TS_TYPE, requireContext())
      checkNotNull(language) { "No TreeSitterLanguage found for type ${LogLanguage.TS_TYPE}" }

      if (scheme is IDEColorScheme) {
        language.setupWith(scheme)
      }

      editor.applyTreeSitterLang(language, LogLanguage.TS_TYPE, scheme)
    }

    setupFilterToolbar()

    if (logBuffer.hasEntries()) {
      rerenderFilteredLogs()
    }
  }

  private fun setupFilterToolbar() {
    val currentFilter = logBuffer.currentFilter()

    binding.logLevelButton.text = currentFilter.minLevel.levelChar.toString()
    TooltipCompat.setTooltipText(binding.logLevelButton, getString(R.string.log_filter_level_desc))
    binding.logLevelButton.setOnClickListener { anchor ->
      val popup = PopupMenu(requireContext(), anchor)
      LogFilter.ORDERED_LEVELS.forEachIndexed { index, level ->
        popup.menu.add(0, index, index, getLevelLabelRes(level))
      }
      popup.setOnMenuItemClickListener { item ->
        val selected =
          LogFilter.ORDERED_LEVELS.getOrNull(item.itemId) ?: return@setOnMenuItemClickListener false
        binding.logLevelButton.text = selected.levelChar.toString()
        logBuffer.updateFilter(minLevel = selected)
        rerenderFilteredLogs()
        true
      }
      popup.show()
    }

    if (binding.logFilterInput.text?.toString() != currentFilter.query) {
      binding.logFilterInput.setText(currentFilter.query)
    }
    binding.logFilterClear.isVisible = currentFilter.query.isNotEmpty()
    TooltipCompat.setTooltipText(binding.logFilterClear, getString(R.string.log_filter_clear_desc))
    binding.logFilterClear.setOnClickListener { binding.logFilterInput.setText("") }
    binding.logFilterInput.doAfterTextChanged { editable ->
      val query = editable?.toString().orEmpty()
      binding.logFilterClear.isVisible = query.isNotEmpty()
      logBuffer.updateFilter(query = query)
      rerenderFilteredLogs()
    }

    binding.logPauseScrollButton.isChecked = isAutoScrollPaused.get()
    updatePauseScrollUi(isAutoScrollPaused.get())
    binding.logPauseScrollButton.setOnClickListener {
      val paused = binding.logPauseScrollButton.isChecked
      isAutoScrollPaused.set(paused)
      updatePauseScrollUi(paused)
      if (paused) {
        clearPendingCache()
      } else {
        rerenderFilteredLogs()
      }
    }
  }

  private fun updatePauseScrollUi(paused: Boolean) {
    val desc =
      getString(
        if (paused) R.string.log_filter_resume_autoscroll else R.string.log_filter_pause_autoscroll
      )
    binding.logPauseScrollButton.contentDescription = desc
    TooltipCompat.setTooltipText(binding.logPauseScrollButton, desc)
  }

  private fun getLevelLabelRes(level: Level): Int =
    when (level) {
      Level.VERBOSE -> R.string.log_filter_level_verbose
      Level.DEBUG -> R.string.log_filter_level_debug
      Level.INFO -> R.string.log_filter_level_info
      Level.WARNING -> R.string.log_filter_level_warning
      Level.ERROR -> R.string.log_filter_level_error
    }

  override fun onDestroyView() {
    _binding?.editor?.release()
    clearPendingCache()
    super.onDestroyView()
  }

  override fun getContent(): String {
    return this._binding?.editor?.text?.toString() ?: ""
  }

  override fun clearOutput() {
    logBuffer.clear()
    clearPendingCache()
    _binding?.editor?.setText("")
    emptyStateViewModel.isEmpty.value = true
  }
}
