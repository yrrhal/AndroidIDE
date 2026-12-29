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

import com.itsaky.androidide.models.LogLine
import com.itsaky.androidide.utils.ILogger.Level
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Immutable representation of a log entry retained in [LogFilterBuffer]. */
data class LogEntry(
  val level: Level,
  val tag: String,
  val message: String,
  val renderedText: String,
)

/** Filter criteria applied to buffered [LogEntry] items. */
data class LogFilter(val minLevel: Level = Level.VERBOSE, val query: String = "") {

  private val trimmedQuery = query.trim()
  private val tagTerms: List<String>
  private val textTerms: List<String>

  init {
    if (trimmedQuery.isEmpty()) {
      tagTerms = emptyList()
      textTerms = emptyList()
    } else {
      val tags = mutableListOf<String>()
      val texts = mutableListOf<String>()
      for (token in trimmedQuery.split(WHITESPACE_REGEX)) {
        if (token.startsWith(TAG_PREFIX, ignoreCase = true)) {
          val tagValue = token.substring(TAG_PREFIX.length)
          if (tagValue.isNotEmpty()) {
            tags.add(tagValue)
          }
        } else if (token.isNotEmpty()) {
          texts.add(token)
        }
      }
      tagTerms = tags
      textTerms = texts
    }
  }

  fun matches(entry: LogEntry): Boolean {
    if (severityRank(entry.level) < severityRank(minLevel)) {
      return false
    }

    if (trimmedQuery.isEmpty() || (tagTerms.isEmpty() && textTerms.isEmpty())) {
      return true
    }

    if (tagTerms.isEmpty()) {
      // No tag: qualifier; match the full trimmed query case-insensitively
      return entry.renderedText.contains(trimmedQuery, ignoreCase = true) ||
        entry.message.contains(trimmedQuery, ignoreCase = true) ||
        entry.tag.contains(trimmedQuery, ignoreCase = true)
    }

    for (tagTerm in tagTerms) {
      if (!entry.tag.contains(tagTerm, ignoreCase = true)) {
        return false
      }
    }

    for (textTerm in textTerms) {
      val matched =
        entry.renderedText.contains(textTerm, ignoreCase = true) ||
          entry.message.contains(textTerm, ignoreCase = true) ||
          entry.tag.contains(textTerm, ignoreCase = true)
      if (!matched) {
        return false
      }
    }

    return true
  }

  companion object {
    private const val TAG_PREFIX = "tag:"
    private val WHITESPACE_REGEX = Regex("\\s+")

    /** Ordered severity levels from lowest to highest. */
    val ORDERED_LEVELS: List<Level> =
      listOf(Level.VERBOSE, Level.DEBUG, Level.INFO, Level.WARNING, Level.ERROR)

    /**
     * Maps [Level] to an explicit monotonic severity rank because [Level] enum constants are not
     * declared in severity order.
     */
    fun severityRank(level: Level): Int =
      when (level) {
        Level.VERBOSE -> 0
        Level.DEBUG -> 1
        Level.INFO -> 2
        Level.WARNING -> 3
        Level.ERROR -> 4
      }
  }
}

/** Lock-guarded bounded ring buffer of immutable [LogEntry] records with live filtering support. */
class LogFilterBuffer(val maxEntries: Int = LogViewFragment.MAX_LINE_COUNT) {

  init {
    require(maxEntries > 0) { "maxEntries must be > 0, was $maxEntries" }
  }

  private val lock = ReentrantLock()
  private val entries = ArrayDeque<LogEntry>(minOf(maxEntries, INITIAL_CAPACITY))

  private var filter = LogFilter()
  private var lastLevel: Level? = null
  private var lastTag: String? = null

  /**
   * Copies fields from [line] into an immutable [LogEntry] and appends it to the buffer. Callers
   * should invoke [LogLine.recycle] after this method returns.
   *
   * Unformatted continuation lines (`line.formatted == false`, such as stack traces) inherit the
   * severity level and tag of the preceding entry so multi-line errors stay visible under severity
   * or tag filters.
   *
   * @return A pair of the created [LogEntry] and whether it matches the current filter.
   */
  fun appendFromLogLine(line: LogLine, simpleFormatting: Boolean): Pair<LogEntry, Boolean> {
    val formatted = line.formatted
    val rawRendered =
      if (simpleFormatting) {
        line.toSimpleString()
      } else {
        line.toString()
      }
    val rawLevel = line.level
    val rawTag = line.tag
    val rawMessage =
      if (formatted) {
        line.message ?: ""
      } else {
        line.unformatted ?: rawRendered
      }

    return lock.withLock {
      val resolvedLevel =
        if (formatted) {
          rawLevel ?: Level.DEBUG
        } else {
          lastLevel ?: Level.DEBUG
        }
      val resolvedTag =
        if (formatted) {
          rawTag ?: ""
        } else {
          lastTag ?: ""
        }

      val entry =
        LogEntry(
          level = resolvedLevel,
          tag = resolvedTag,
          message = rawMessage,
          renderedText = ensureTrailingNewline(rawRendered),
        )
      appendLocked(entry)
    }
  }

  /**
   * Appends a structured log entry (for example from Logback's [ILoggingEvent]).
   *
   * @return A pair of the created [LogEntry] and whether it matches the current filter.
   */
  fun appendStructured(
    level: Level,
    tag: String,
    message: String,
    renderedLine: String,
  ): Pair<LogEntry, Boolean> {
    val entry =
      LogEntry(
        level = level,
        tag = tag,
        message = message,
        renderedText = ensureTrailingNewline(renderedLine),
      )
    return lock.withLock { appendLocked(entry) }
  }

  /**
   * Appends an unstructured raw log line, inheriting the preceding entry's level and tag if any.
   *
   * @return A pair of the created [LogEntry] and whether it matches the current filter.
   */
  fun appendRawLine(line: String): Pair<LogEntry, Boolean> {
    return lock.withLock {
      val entry =
        LogEntry(
          level = lastLevel ?: Level.DEBUG,
          tag = lastTag ?: "",
          message = line,
          renderedText = ensureTrailingNewline(line),
        )
      appendLocked(entry)
    }
  }

  private fun appendLocked(entry: LogEntry): Pair<LogEntry, Boolean> {
    if (entries.size >= maxEntries) {
      entries.removeFirst()
    }
    entries.addLast(entry)
    lastLevel = entry.level
    lastTag = entry.tag
    return entry to filter.matches(entry)
  }

  fun updateFilter(minLevel: Level = filter.minLevel, query: String = filter.query): LogFilter {
    return lock.withLock {
      filter = LogFilter(minLevel = minLevel, query = query)
      filter
    }
  }

  fun currentFilter(): LogFilter = lock.withLock { filter }

  fun getMatchingEntries(): List<LogEntry> = lock.withLock { entries.filter { filter.matches(it) } }

  fun getMatchingText(): String =
    lock.withLock {
      val builder = StringBuilder()
      for (entry in entries) {
        if (filter.matches(entry)) {
          builder.append(entry.renderedText)
        }
      }
      builder.toString()
    }

  fun isEmpty(): Boolean = lock.withLock { entries.isEmpty() }

  fun hasEntries(): Boolean = lock.withLock { entries.isNotEmpty() }

  fun size(): Int = lock.withLock { entries.size }

  fun clear() {
    lock.withLock {
      entries.clear()
      lastLevel = null
      lastTag = null
    }
  }

  companion object {
    private const val INITIAL_CAPACITY = 256

    private fun ensureTrailingNewline(text: String): String {
      return if (text.endsWith("\n")) text else "$text\n"
    }
  }
}
