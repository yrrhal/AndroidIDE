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

package com.itsaky.androidide.build

import com.itsaky.androidide.lsp.models.DiagnosticItem
import com.itsaky.androidide.lsp.models.DiagnosticSeverity
import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import java.io.File

/**
 * Structured representation of a compiler, AAPT2, XML, or Gradle build error parsed from a single
 * line of build output.
 *
 * @property rawPath The file path token as emitted in the build output.
 * @property file The resolved [File] (relative paths resolved against the active project root).
 * @property line 0-based line index in [file].
 * @property column 0-based column index in [file] (0 if not specified).
 * @property severity Severity of the diagnostic.
 * @property message Human-readable diagnostic message.
 * @property source Diagnostic source identifier (e.g. `javac`, `kotlinc`, `aapt2`, `gradle`).
 * @property linkStart 0-based inclusive start character offset of the clickable token in the source line.
 * @property linkEnd 0-based exclusive end character offset of the clickable token in the source line.
 */
data class ParsedBuildError(
  val rawPath: String,
  val file: File,
  val line: Int,
  val column: Int,
  val severity: DiagnosticSeverity,
  val message: String,
  val source: String,
  val linkStart: Int,
  val linkEnd: Int
)

/**
 * Linear-time (`O(line.length)`) parser for streaming Gradle, `javac`, `kotlinc`, AAPT2, and XML
 * build output lines.
 */
object BuildErrorParser {

  private const val MAX_LINE_LENGTH = 4096

  // Kotlinc modern: "e: file:///path/Main.kt:42:13 Unresolved reference"
  // or "e: /path/Main.kt:42:13: Unresolved reference"
  // or "w: C:\path\Main.kt:42:13 Warning message"
  private val KOTLINC_COLON_REGEX = Regex(
    """^\s*([ew]):\s+((?:file://+)?(?:[A-Za-z]:[\\/])?[^:\r\n]+\.(?:kt|kts)):(-?\d+)(?::(-?\d+))?:?\s+(.+)$"""
  )

  // Kotlinc legacy: "e: /path/Main.kt: (42, 13): Unresolved reference"
  private val KOTLINC_PAREN_REGEX = Regex(
    """^\s*([ew]):\s+((?:file://+)?(?:[A-Za-z]:[\\/])?[^:\r\n]+\.(?:kt|kts)):\s*\((-?\d+),\s*(-?\d+)\):?\s*(.+)$"""
  )

  // AAPT2: "ERROR:/path/res/layout/main.xml:15: AAPT: error: ..."
  // or "ERROR: /path/res/layout/main.xml:15:10: AAPT: error: ..."
  // or "WARN:/path/res/values/strings.xml:8: AAPT: warn: ..."
  private val AAPT2_PREFIXED_REGEX = Regex(
    """^\s*(ERROR|WARN|WARNING):\s*((?:file://+)?(?:[A-Za-z]:[\\/])?[^:\r\n]+):(-?\d+)(?::(-?\d+))?:\s*(?:AAPT:\s*)?(?:(error|warning|warn):\s*)?(.+)$""",
    RegexOption.IGNORE_CASE
  )

  // XML Fatal Error: "[Fatal Error] activity_main.xml:15:3: The element type ..."
  private val XML_FATAL_ERROR_REGEX = Regex(
    """^\s*\[Fatal Error]\s+((?:[A-Za-z]:[\\/])?[^:\r\n]+\.xml):(-?\d+)(?::(-?\d+))?:\s*(.+)$"""
  )

  // Gradle script location: "Build file '/path/app/build.gradle' line: 23"
  // or "Script '/path/settings.gradle.kts' line: 5"
  // or "Settings file '/path/settings.gradle' line: 10"
  private val GRADLE_SCRIPT_LINE_REGEX = Regex(
    """^\s*(?:Build file|Script|Settings file)\s+'([^'\r\n]+)'\s+line:\s*(-?\d+)(?:[:\s]+(.*))?$"""
  )

  // Gradle Groovy startup failure: "startup failed: build file '/path/build.gradle': 14: unexpected token"
  private val GRADLE_STARTUP_FAILED_REGEX = Regex(
    """^\s*startup failed:\s*build file\s+'([^'\r\n]+)':\s*(-?\d+):\s*(.+)$""",
    RegexOption.IGNORE_CASE
  )

  // Standard javac / AAPT2 unprefixed / generic compiler:
  // "/path/MainActivity.java:25: error: cannot find symbol"
  // "/path/MainActivity.java:25:12: warning: [deprecation] ..."
  // "/path/res/layout/activity_main.xml:15: AAPT: error: ..."
  private val GENERIC_COMPILER_REGEX = Regex(
    """^\s*((?:file://+)?(?:[A-Za-z]:[\\/])?[^:\r\n]+\.(?:java|kt|kts|xml|gradle|groovy|c|cpp|cc|h|hpp|aidl)):(-?\d+)(?::(-?\d+))?:\s*(?:AAPT:\s*)?(error|warning|warn):\s*(.+)$""",
    RegexOption.IGNORE_CASE
  )

  /**
   * Parses a single line of build output into a [ParsedBuildError], or returns `null` if the line
   * does not contain a recognized compiler/tool error or warning.
   *
   * Runs in O(line.length) time and caps processing at [MAX_LINE_LENGTH] characters.
   */
  @JvmStatic
  @JvmOverloads
  fun parseLine(line: String?, projectRoot: File? = null): ParsedBuildError? {
    if (line.isNullOrBlank() || line.length > MAX_LINE_LENGTH) {
      return null
    }

    // Fast path: every supported error format contains either ':' or "line:"
    if (line.indexOf(':') == -1) {
      return null
    }

    parseKotlinc(line, projectRoot)?.let { return it }
    parseAapt2Prefixed(line, projectRoot)?.let { return it }
    parseXmlFatalError(line, projectRoot)?.let { return it }
    parseGradleScript(line, projectRoot)?.let { return it }
    parseGenericCompiler(line, projectRoot)?.let { return it }

    return null
  }

  /**
   * Converts a [ParsedBuildError] into a [DiagnosticItem] suitable for `DiagnosticsListFragment`.
   */
  @JvmStatic
  fun toDiagnosticItem(error: ParsedBuildError): DiagnosticItem {
    val displayLine = error.line + 1
    val locationPrefix = if (error.column > 0) {
      "Line $displayLine:${error.column + 1}"
    } else {
      "Line $displayLine"
    }
    return DiagnosticItem(
      message = "$locationPrefix: ${error.message}",
      code = "build.${error.source}",
      range = Range.pointRange(error.line, error.column),
      source = error.source,
      severity = error.severity
    )
  }

  /**
   * Clamps a [Range] so its start and end positions lie within `[0, lineCount - 1]` and
   * `[0, columnCountForLine(line)]`. Mirrors `IDEEditor.validateRange` for pure JVM validation.
   */
  @JvmStatic
  fun clampRange(
    range: Range,
    lineCount: Int,
    columnCountForLine: (Int) -> Int
  ): Range {
    if (lineCount <= 0) {
      return Range(Position(0, 0), Position(0, 0))
    }

    val startLine = range.start.line.coerceIn(0, lineCount - 1)
    val startColMax = columnCountForLine(startLine).coerceAtLeast(0)
    val startCol = range.start.column.coerceIn(0, startColMax)

    val endLine = range.end.line.coerceIn(0, lineCount - 1)
    val endColMax = columnCountForLine(endLine).coerceAtLeast(0)
    val endCol = range.end.column.coerceIn(0, endColMax)

    return Range(Position(startLine, startCol), Position(endLine, endCol))
  }

  /**
   * Resolves a raw compiler file path (which may be a `file://` URI, Windows-style path, or
   * relative path) against [projectRoot].
   */
  @JvmStatic
  fun resolveFile(rawPath: String, projectRoot: File?): File {
    var cleaned = rawPath.trim()
    if (cleaned.startsWith("file://")) {
      cleaned = cleaned.removePrefix("file://")
      // Handle file:///C:/... -> C:/...
      if (cleaned.length >= 3 && cleaned[0] == '/' && cleaned[1].isLetter() && cleaned[2] == ':') {
        cleaned = cleaned.substring(1)
      }
    }

    val isWindowsDriveAbsolute =
      cleaned.length >= 3 && cleaned[0].isLetter() && cleaned[1] == ':' &&
        (cleaned[2] == '\\' || cleaned[2] == '/')

    if (isWindowsDriveAbsolute) {
      return File(cleaned)
    }

    val normalized = cleaned.replace('\\', '/')
    val candidate = File(normalized)
    if (candidate.isAbsolute) {
      return candidate
    }

    return if (projectRoot != null) {
      File(projectRoot, normalized)
    } else {
      candidate
    }
  }

  private fun parseKotlinc(line: String, projectRoot: File?): ParsedBuildError? {
    val trimmedStart = line.trimStart()
    if (trimmedStart.length < 3 || (trimmedStart[0] != 'e' && trimmedStart[0] != 'w') || trimmedStart[1] != ':') {
      return null
    }

    KOTLINC_COLON_REGEX.matchEntire(line)?.let { match ->
      val severity = if (match.groupValues[1] == "w") DiagnosticSeverity.WARNING else DiagnosticSeverity.ERROR
      val pathGroup = match.groups[2]!!
      val lineGroup = match.groups[3]!!
      val colGroup = match.groups[4]
      val rawPath = pathGroup.value
      val message = match.groupValues[5].trim()
      val linkStart = pathGroup.range.first
      val linkEnd = (colGroup?.range?.last ?: lineGroup.range.last) + 1
      val zeroLine = toZeroBasedIndex(lineGroup.value)
      val zeroCol = colGroup?.value?.let { toZeroBasedIndex(it) } ?: 0
      val source = if (rawPath.endsWith(".kts", ignoreCase = true)) "gradle" else "kotlinc"

      return ParsedBuildError(
        rawPath = rawPath,
        file = resolveFile(rawPath, projectRoot),
        line = zeroLine,
        column = zeroCol,
        severity = severity,
        message = message,
        source = source,
        linkStart = linkStart,
        linkEnd = linkEnd
      )
    }

    KOTLINC_PAREN_REGEX.matchEntire(line)?.let { match ->
      val severity = if (match.groupValues[1] == "w") DiagnosticSeverity.WARNING else DiagnosticSeverity.ERROR
      val pathGroup = match.groups[2]!!
      val lineGroup = match.groups[3]!!
      val colGroup = match.groups[4]!!
      val rawPath = pathGroup.value
      val message = match.groupValues[5].trim()
      val linkStart = pathGroup.range.first
      // Cover through the closing ')' of "(line, col)"
      val closingParen = line.indexOf(')', colGroup.range.last)
      val linkEnd = if (closingParen != -1) closingParen + 1 else colGroup.range.last + 1
      val zeroLine = toZeroBasedIndex(lineGroup.value)
      val zeroCol = toZeroBasedIndex(colGroup.value)
      val source = if (rawPath.endsWith(".kts", ignoreCase = true)) "gradle" else "kotlinc"

      return ParsedBuildError(
        rawPath = rawPath,
        file = resolveFile(rawPath, projectRoot),
        line = zeroLine,
        column = zeroCol,
        severity = severity,
        message = message,
        source = source,
        linkStart = linkStart,
        linkEnd = linkEnd
      )
    }

    return null
  }

  private fun parseAapt2Prefixed(line: String, projectRoot: File?): ParsedBuildError? {
    val trimmed = line.trimStart()
    if (!trimmed.startsWith("ERROR:", ignoreCase = true) &&
      !trimmed.startsWith("WARN:", ignoreCase = true) &&
      !trimmed.startsWith("WARNING:", ignoreCase = true)
    ) {
      return null
    }

    val match = AAPT2_PREFIXED_REGEX.matchEntire(line) ?: return null
    val level = match.groupValues[1].uppercase()
    val severity = if (level == "ERROR") DiagnosticSeverity.ERROR else DiagnosticSeverity.WARNING
    val pathGroup = match.groups[2]!!
    val lineGroup = match.groups[3]!!
    val colGroup = match.groups[4]
    val rawPath = pathGroup.value.trim()
    val message = match.groupValues[6].trim()
    val linkStart = pathGroup.range.first
    val linkEnd = (colGroup?.range?.last ?: lineGroup.range.last) + 1

    return ParsedBuildError(
      rawPath = rawPath,
      file = resolveFile(rawPath, projectRoot),
      line = toZeroBasedIndex(lineGroup.value),
      column = colGroup?.value?.let { toZeroBasedIndex(it) } ?: 0,
      severity = severity,
      message = message,
      source = "aapt2",
      linkStart = linkStart,
      linkEnd = linkEnd
    )
  }

  private fun parseXmlFatalError(line: String, projectRoot: File?): ParsedBuildError? {
    if (!line.contains("[Fatal Error]")) {
      return null
    }

    val match = XML_FATAL_ERROR_REGEX.matchEntire(line) ?: return null
    val pathGroup = match.groups[1]!!
    val lineGroup = match.groups[2]!!
    val colGroup = match.groups[3]
    val rawPath = pathGroup.value
    val message = match.groupValues[4].trim()
    val linkStart = pathGroup.range.first
    val linkEnd = (colGroup?.range?.last ?: lineGroup.range.last) + 1

    return ParsedBuildError(
      rawPath = rawPath,
      file = resolveFile(rawPath, projectRoot),
      line = toZeroBasedIndex(lineGroup.value),
      column = colGroup?.value?.let { toZeroBasedIndex(it) } ?: 0,
      severity = DiagnosticSeverity.ERROR,
      message = message,
      source = "aapt2",
      linkStart = linkStart,
      linkEnd = linkEnd
    )
  }

  private fun parseGradleScript(line: String, projectRoot: File?): ParsedBuildError? {
    GRADLE_SCRIPT_LINE_REGEX.matchEntire(line)?.let { match ->
      val pathGroup = match.groups[1]!!
      val lineGroup = match.groups[2]!!
      val rawPath = pathGroup.value
      val trailing = match.groupValues[3].trim()
      val zeroLine = toZeroBasedIndex(lineGroup.value)
      val message = trailing.ifEmpty { "Gradle script error" }
      val linkStart = pathGroup.range.first
      val linkEnd = lineGroup.range.last + 1

      return ParsedBuildError(
        rawPath = rawPath,
        file = resolveFile(rawPath, projectRoot),
        line = zeroLine,
        column = 0,
        severity = DiagnosticSeverity.ERROR,
        message = message,
        source = "gradle",
        linkStart = linkStart,
        linkEnd = linkEnd
      )
    }

    GRADLE_STARTUP_FAILED_REGEX.matchEntire(line)?.let { match ->
      val pathGroup = match.groups[1]!!
      val lineGroup = match.groups[2]!!
      val rawPath = pathGroup.value
      val message = match.groupValues[3].trim()
      val linkStart = pathGroup.range.first
      val linkEnd = lineGroup.range.last + 1

      return ParsedBuildError(
        rawPath = rawPath,
        file = resolveFile(rawPath, projectRoot),
        line = toZeroBasedIndex(lineGroup.value),
        column = 0,
        severity = DiagnosticSeverity.ERROR,
        message = message,
        source = "gradle",
        linkStart = linkStart,
        linkEnd = linkEnd
      )
    }

    return null
  }

  private fun parseGenericCompiler(line: String, projectRoot: File?): ParsedBuildError? {
    val match = GENERIC_COMPILER_REGEX.matchEntire(line) ?: return null
    val pathGroup = match.groups[1]!!
    val lineGroup = match.groups[2]!!
    val colGroup = match.groups[3]
    val level = match.groupValues[4].lowercase()
    val rawPath = pathGroup.value
    val message = match.groupValues[5].trim()
    val severity = if (level == "error") DiagnosticSeverity.ERROR else DiagnosticSeverity.WARNING
    val linkStart = pathGroup.range.first
    val linkEnd = (colGroup?.range?.last ?: lineGroup.range.last) + 1
    val source = detectSource(rawPath, line)

    return ParsedBuildError(
      rawPath = rawPath,
      file = resolveFile(rawPath, projectRoot),
      line = toZeroBasedIndex(lineGroup.value),
      column = colGroup?.value?.let { toZeroBasedIndex(it) } ?: 0,
      severity = severity,
      message = message,
      source = source,
      linkStart = linkStart,
      linkEnd = linkEnd
    )
  }

  private fun detectSource(rawPath: String, line: String): String {
    if (line.contains("AAPT:", ignoreCase = true) || rawPath.endsWith(".xml", ignoreCase = true)) {
      return "aapt2"
    }
    return when {
      rawPath.endsWith(".java", ignoreCase = true) -> "javac"
      rawPath.endsWith(".kt", ignoreCase = true) -> "kotlinc"
      rawPath.endsWith(".kts", ignoreCase = true) ||
        rawPath.endsWith(".gradle", ignoreCase = true) -> "gradle"
      else -> "build"
    }
  }

  private fun toZeroBasedIndex(rawOneBased: String): Int {
    val parsed = rawOneBased.toLongOrNull() ?: return 0
    if (parsed <= 1L) {
      return 0
    }
    val zeroBased = parsed - 1L
    return if (zeroBased > Int.MAX_VALUE) Int.MAX_VALUE else zeroBased.toInt()
  }
}
