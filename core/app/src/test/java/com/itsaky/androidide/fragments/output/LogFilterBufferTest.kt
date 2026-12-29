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

import ch.qos.logback.classic.Level as LogbackLevel
import com.itsaky.androidide.logging.LifecycleAwareAppender
import com.itsaky.androidide.models.LogLine
import com.itsaky.androidide.utils.ILogger.Level
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogFilterBufferTest {

  @Test
  fun testRingBufferEvictsOldestAtMaxLineCount() {
    val buffer = LogFilterBuffer()
    assertEquals(LogViewFragment.MAX_LINE_COUNT, buffer.maxEntries)

    val overflow = 25
    val total = LogViewFragment.MAX_LINE_COUNT + overflow
    for (i in 0 until total) {
      buffer.appendStructured(
        level = Level.INFO,
        tag = "Tag",
        message = "line-$i",
        renderedLine = "line-$i",
      )
    }

    assertEquals(LogViewFragment.MAX_LINE_COUNT, buffer.size())
    val entries = buffer.getMatchingEntries()
    assertEquals("line-$overflow", entries.first().message)
    assertEquals("line-${total - 1}", entries.last().message)
  }

  @Test
  fun testExplicitSeverityOrderingNotEnumOrdinals() {
    assertTrue(LogFilter.severityRank(Level.VERBOSE) < LogFilter.severityRank(Level.DEBUG))
    assertTrue(LogFilter.severityRank(Level.DEBUG) < LogFilter.severityRank(Level.INFO))
    assertTrue(LogFilter.severityRank(Level.INFO) < LogFilter.severityRank(Level.WARNING))
    assertTrue(LogFilter.severityRank(Level.WARNING) < LogFilter.severityRank(Level.ERROR))

    val buffer = LogFilterBuffer(maxEntries = 10)
    buffer.appendStructured(Level.VERBOSE, "T", "v-msg", "V T v-msg")
    buffer.appendStructured(Level.DEBUG, "T", "d-msg", "D T d-msg")
    buffer.appendStructured(Level.INFO, "T", "i-msg", "I T i-msg")
    buffer.appendStructured(Level.WARNING, "T", "w-msg", "W T w-msg")
    buffer.appendStructured(Level.ERROR, "T", "e-msg", "E T e-msg")

    buffer.updateFilter(minLevel = Level.INFO, query = "")
    assertEquals(
      listOf(Level.INFO, Level.WARNING, Level.ERROR),
      buffer.getMatchingEntries().map { it.level },
    )

    buffer.updateFilter(minLevel = Level.WARNING, query = "")
    assertEquals(listOf(Level.WARNING, Level.ERROR), buffer.getMatchingEntries().map { it.level })

    buffer.updateFilter(minLevel = Level.ERROR, query = "")
    assertEquals(listOf(Level.ERROR), buffer.getMatchingEntries().map { it.level })
  }

  @Test
  fun testCaseInsensitiveTextAndTagFiltering() {
    val buffer = LogFilterBuffer(maxEntries = 10)
    buffer.appendStructured(
      Level.INFO,
      "ActivityManager",
      "Displayed MainActivity",
      "I ActivityManager Displayed MainActivity",
    )
    buffer.appendStructured(
      Level.ERROR,
      "NetworkClient",
      "Connection TIMEOUT occurred",
      "E NetworkClient Connection TIMEOUT occurred",
    )
    buffer.appendStructured(
      Level.DEBUG,
      "NetworkClient",
      "Retrying request",
      "D NetworkClient Retrying request",
    )

    // Case-insensitive text search
    buffer.updateFilter(minLevel = Level.VERBOSE, query = "timeout")
    assertEquals(
      listOf("Connection TIMEOUT occurred"),
      buffer.getMatchingEntries().map { it.message },
    )

    // Case-insensitive tag: search
    buffer.updateFilter(minLevel = Level.VERBOSE, query = "TAG:networkclient")
    assertEquals(2, buffer.getMatchingEntries().size)

    // Combined tag: and text search
    buffer.updateFilter(minLevel = Level.VERBOSE, query = "tag:network retry")
    assertEquals(listOf("Retrying request"), buffer.getMatchingEntries().map { it.message })

    // Empty tag: prefix does not filter out everything while typing
    buffer.updateFilter(minLevel = Level.VERBOSE, query = "tag:")
    assertEquals(3, buffer.getMatchingEntries().size)

    // Zero matches keeps hasEntries() true so toolbar remains visible
    buffer.updateFilter(minLevel = Level.VERBOSE, query = "does-not-exist")
    assertTrue(buffer.hasEntries())
    assertEquals("", buffer.getMatchingText())
  }

  @Test
  fun testUnformattedStackTraceLinesInheritPrecedingLevelAndTag() {
    val buffer = LogFilterBuffer(maxEntries = 10)
    buffer.updateFilter(minLevel = Level.ERROR, query = "tag:CrashHandler")

    val headerLine =
      LogLine.forLogString(
        "01-01 12:00:00.000 100 101 E CrashHandler java.lang.NullPointerException: boom"
      )!!
    val (headerEntry, headerMatches) =
      buffer.appendFromLogLine(headerLine, simpleFormatting = false)
    headerLine.recycle()

    assertTrue(headerMatches)
    assertEquals(Level.ERROR, headerEntry.level)
    assertEquals("CrashHandler", headerEntry.tag)

    val stackLine = LogLine.forLogString("    at com.example.App.run(App.kt:42)")!!
    assertFalse(stackLine.formatted)
    val (stackEntry, stackMatches) = buffer.appendFromLogLine(stackLine, simpleFormatting = false)
    stackLine.recycle()

    assertTrue(stackMatches)
    assertEquals(Level.ERROR, stackEntry.level)
    assertEquals("CrashHandler", stackEntry.tag)
    assertEquals("    at com.example.App.run(App.kt:42)\n", stackEntry.renderedText)
    assertEquals(2, buffer.getMatchingEntries().size)
  }

  @Test
  fun testLogLineFieldsCopiedBeforeRecycle() {
    val buffer = LogFilterBuffer(maxEntries = 10)
    val line = LogLine.obtain(Level.WARNING, "BuildRunner", "Deprecated API")
    val (entry, matches) = buffer.appendFromLogLine(line, simpleFormatting = true)
    line.recycle()

    assertTrue(matches)
    assertEquals(Level.WARNING, entry.level)
    assertEquals("BuildRunner", entry.tag)
    assertEquals("Deprecated API", entry.message)
    assertTrue(entry.renderedText.contains("BuildRunner"))
    assertTrue(entry.renderedText.contains("Deprecated API"))
    assertTrue(entry.renderedText.endsWith("\n"))
  }

  @Test
  fun testClearResetsBufferAndInheritedMetadata() {
    val buffer = LogFilterBuffer(maxEntries = 10)
    buffer.appendStructured(Level.ERROR, "CrashTag", "Fatal error", "E CrashTag Fatal error")
    assertTrue(buffer.hasEntries())
    assertFalse(buffer.isEmpty())

    buffer.clear()

    assertFalse(buffer.hasEntries())
    assertTrue(buffer.isEmpty())
    assertEquals(0, buffer.size())
    assertEquals("", buffer.getMatchingText())

    // After clear, an unformatted line should not inherit the cleared ERROR/CrashTag
    val orphan = LogLine.forLogString("unformatted orphan line")!!
    val (entry, _) = buffer.appendFromLogLine(orphan, simpleFormatting = false)
    orphan.recycle()

    assertEquals(Level.DEBUG, entry.level)
    assertEquals("", entry.tag)
  }

  @Test
  fun testLifecycleAwareAppenderLogbackLevelMapping() {
    assertEquals(Level.ERROR, LifecycleAwareAppender.mapLogbackLevel(LogbackLevel.ERROR))
    assertEquals(Level.WARNING, LifecycleAwareAppender.mapLogbackLevel(LogbackLevel.WARN))
    assertEquals(Level.INFO, LifecycleAwareAppender.mapLogbackLevel(LogbackLevel.INFO))
    assertEquals(Level.DEBUG, LifecycleAwareAppender.mapLogbackLevel(LogbackLevel.DEBUG))
    assertEquals(Level.VERBOSE, LifecycleAwareAppender.mapLogbackLevel(LogbackLevel.TRACE))
    assertEquals(Level.VERBOSE, LifecycleAwareAppender.mapLogbackLevel(null))
  }
}
