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

import java.io.File
import java.util.regex.Pattern

/**
 * Evaluates `.gitignore` rules relative to a base directory.
 *
 * Supports comments (`#`), blank lines, negation (`!`), directory-only patterns (`dir/`), anchored
 * patterns (`/foo`, `a/b`), and glob wildcards (`*`, `?`, `**`).
 */
class GitIgnoreMatcher
private constructor(
  private val baseDir: File,
  private val rules: List<Rule>,
  private val parent: GitIgnoreMatcher? = null,
) {

  private data class Rule(
    val negated: Boolean,
    val directoryOnly: Boolean,
    val anchored: Boolean,
    val regex: Pattern,
  )

  /**
   * Returns `true` if [file] should be ignored according to this matcher and any parent matchers.
   */
  fun isIgnored(file: File, isDirectory: Boolean = file.isDirectory): Boolean {
    var ignored = parent?.isIgnored(file, isDirectory) ?: false
    if (rules.isEmpty()) {
      return ignored
    }

    val relativePath = relativePathFromBase(file) ?: return ignored
    val fileName = file.name

    for (rule in rules) {
      if (rule.directoryOnly && !isDirectory) {
        continue
      }
      val matched =
        if (rule.anchored) {
          rule.regex.matcher(relativePath).matches()
        } else {
          rule.regex.matcher(fileName).matches() || rule.regex.matcher(relativePath).matches()
        }
      if (matched) {
        ignored = !rule.negated
      }
    }

    return ignored
  }

  /** Creates a child matcher if [dir] contains a `.gitignore` file; otherwise returns `this`. */
  fun forSubdirectory(dir: File): GitIgnoreMatcher {
    val gitIgnoreFile = File(dir, ".gitignore")
    if (!gitIgnoreFile.exists() || !gitIgnoreFile.isFile) {
      return this
    }
    return fromFile(dir, gitIgnoreFile, parent = this)
  }

  private fun relativePathFromBase(file: File): String? {
    val basePath = baseDir.path.trimEnd(File.separatorChar)
    val filePath = file.path
    if (!filePath.startsWith(basePath)) {
      return null
    }
    if (filePath.length == basePath.length) {
      return ""
    }
    if (filePath[basePath.length] != File.separatorChar) {
      return null
    }
    return filePath.substring(basePath.length + 1).replace(File.separatorChar, '/')
  }

  companion object {

    @JvmStatic
    fun fromDirectory(dir: File): GitIgnoreMatcher {
      val canonicalDir = runCatching { dir.canonicalFile }.getOrDefault(dir)
      val gitIgnoreFile = File(canonicalDir, ".gitignore")
      if (!gitIgnoreFile.exists() || !gitIgnoreFile.isFile) {
        return GitIgnoreMatcher(canonicalDir, emptyList(), null)
      }
      return fromFile(canonicalDir, gitIgnoreFile, null)
    }

    @JvmStatic
    fun fromLines(
      baseDir: File,
      lines: List<String>,
      parent: GitIgnoreMatcher? = null,
    ): GitIgnoreMatcher {
      val canonicalDir = runCatching { baseDir.canonicalFile }.getOrDefault(baseDir)
      val rules = lines.mapNotNull { parseRule(it) }
      return GitIgnoreMatcher(canonicalDir, rules, parent)
    }

    private fun fromFile(
      baseDir: File,
      gitIgnoreFile: File,
      parent: GitIgnoreMatcher?,
    ): GitIgnoreMatcher {
      val lines = runCatching { gitIgnoreFile.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
      return fromLines(baseDir, lines, parent)
    }

    private fun parseRule(rawLine: String): Rule? {
      var line = rawLine.trimEnd('\r', '\n')
      if (line.isBlank()) {
        return null
      }
      // Trim unescaped trailing spaces
      while (line.endsWith(" ") && !line.endsWith("\\ ")) {
        line = line.dropLast(1)
      }
      if (line.isEmpty() || line.startsWith("#")) {
        return null
      }

      var negated = false
      if (line.startsWith("!")) {
        negated = true
        line = line.substring(1)
      } else if (line.startsWith("\\#") || line.startsWith("\\!")) {
        line = line.substring(1)
      }

      if (line.isEmpty()) {
        return null
      }

      val directoryOnly = line.endsWith("/")
      if (directoryOnly) {
        line = line.dropLast(1)
      }
      if (line.isEmpty()) {
        return null
      }

      val anchored = line.startsWith("/") || line.contains("/")
      if (line.startsWith("/")) {
        line = line.substring(1)
      }

      val regex = globToRegex(line, anchored)
      return Rule(
        negated = negated,
        directoryOnly = directoryOnly,
        anchored = anchored,
        regex = Pattern.compile(regex),
      )
    }

    private fun globToRegex(glob: String, anchored: Boolean): String {
      val sb = StringBuilder()
      sb.append("^")
      var i = 0
      while (i < glob.length) {
        val c = glob[i]
        when {
          c == '*' && i + 1 < glob.length && glob[i + 1] == '*' -> {
            if (i + 2 < glob.length && glob[i + 2] == '/') {
              sb.append("(?:.*/)?")
              i += 3
            } else {
              sb.append(".*")
              i += 2
            }
          }
          c == '*' -> {
            sb.append("[^/]*")
            i++
          }
          c == '?' -> {
            sb.append("[^/]")
            i++
          }
          c == '\\' && i + 1 < glob.length -> {
            sb.append(Pattern.quote(glob[i + 1].toString()))
            i += 2
          }
          ".+()[]{}^$|".indexOf(c) >= 0 -> {
            sb.append('\\').append(c)
            i++
          }
          else -> {
            sb.append(c)
            i++
          }
        }
      }
      if (!anchored && !glob.contains('/')) {
        // Matches either the filename itself or any path ending with /<glob>
        return "(?:^|.*/)" + sb.substring(1) + "$"
      }
      sb.append("$")
      return sb.toString()
    }
  }
}
