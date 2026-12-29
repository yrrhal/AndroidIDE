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
import java.util.ArrayDeque

/**
 * Represents a project file indexed for Quick Open.
 */
data class IndexedFile(
  val file: File,
  val name: String,
  val relativePath: String,
) {
  internal val nameLower: String = name.lowercase()
  internal val relativePathLower: String = relativePath.lowercase()
}

/**
 * Pure utilities for scanning project files, matching Quick Open queries, and resolving
 * startup entry files without depending on Gradle workspace sync.
 */
object ProjectFileIndex {

  val DEFAULT_EXCLUDED_DIRS: Set<String> = setOf(
    ".git",
    ".gradle",
    "build",
    ".idea",
    ".cxx",
  )

  const val DEFAULT_MAX_SCAN_DEPTH: Int = 12
  const val DEFAULT_MAX_INDEXED_FILES: Int = 10_000
  const val DEFAULT_MAX_DISPLAYED_RESULTS: Int = 100

  val ENTRY_FILE_PRIORITY: List<String> = listOf(
    "MainActivity.kt",
    "MainActivity.java",
    "AndroidManifest.xml",
    "build.gradle.kts",
    "build.gradle",
    "README.md",
  )

  /**
   * Iteratively scans [projectDir] using breadth-first traversal so shallow files are always
   * indexed before deep files, respecting [maxDepth], [maxFiles], and [excludedDirs].
   */
  fun scanProjectFiles(
    projectDir: File,
    maxDepth: Int = DEFAULT_MAX_SCAN_DEPTH,
    maxFiles: Int = DEFAULT_MAX_INDEXED_FILES,
    excludedDirs: Set<String> = DEFAULT_EXCLUDED_DIRS,
  ): List<IndexedFile> {
    if (!projectDir.exists() || !projectDir.isDirectory || maxFiles <= 0 || maxDepth < 0) {
      return emptyList()
    }

    val rootPath = projectDir.absolutePath
    val results = ArrayList<IndexedFile>()
    val queue = ArrayDeque<Pair<File, Int>>()
    queue.add(projectDir to 0)

    while (queue.isNotEmpty() && results.size < maxFiles) {
      val (dir, depth) = queue.removeFirst()
      val children = dir.listFiles() ?: continue
      children.sortWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })

      for (child in children) {
        if (results.size >= maxFiles) {
          break
        }
        val childName = child.name
        if (child.isDirectory) {
          if (depth < maxDepth && childName !in excludedDirs) {
            queue.addLast(child to depth + 1)
          }
        } else if (child.isFile) {
          val relPath = toRelativePath(rootPath, child.absolutePath)
          results.add(IndexedFile(file = child, name = childName, relativePath = relPath))
        }
      }
    }

    return results
  }

  /**
   * Searches [projectDir] for the best startup entry file according to [ENTRY_FILE_PRIORITY].
   * Runs cleanly off the main thread and does not depend on Gradle sync.
   */
  fun findEntryFile(
    projectDir: File,
    maxDepth: Int = DEFAULT_MAX_SCAN_DEPTH,
    excludedDirs: Set<String> = DEFAULT_EXCLUDED_DIRS,
  ): File? {
    if (!projectDir.exists() || !projectDir.isDirectory || maxDepth < 0) {
      return null
    }

    val rootPath = projectDir.absolutePath
    val priorityMap = ENTRY_FILE_PRIORITY.withIndex().associate { it.value to it.index }
    val bestByPriority = arrayOfNulls<EntryCandidate>(ENTRY_FILE_PRIORITY.size)

    val queue = ArrayDeque<Pair<File, Int>>()
    queue.add(projectDir to 0)

    while (queue.isNotEmpty()) {
      val (dir, depth) = queue.removeFirst()
      val children = dir.listFiles() ?: continue

      for (child in children) {
        val childName = child.name
        if (child.isDirectory) {
          if (depth < maxDepth && childName !in excludedDirs) {
            queue.addLast(child to depth + 1)
          }
        } else if (child.isFile) {
          val priority = priorityMap[childName] ?: continue
          val relPath = toRelativePath(rootPath, child.absolutePath)
          val candidate = EntryCandidate(
            file = child,
            relativePath = relPath,
            depth = depth,
            isMainSourceSet = relPath.contains("/src/main/") || relPath.startsWith("src/main/"),
          )
          val existing = bestByPriority[priority]
          if (existing == null || candidate.isBetterThan(existing)) {
            bestByPriority[priority] = candidate
          }
        }
      }
    }

    return bestByPriority.firstOrNull { it != null }?.file
  }

  /**
   * Filters and ranks [files] for [query] using case-insensitive substring and fuzzy path matching.
   * Currently open ([openedFiles]) and recently opened ([recentFiles], most-recent-first) files
   * are ranked above other matches when [query] is blank or when match scores are tied.
   */
  fun filterAndRank(
    files: List<IndexedFile>,
    query: String,
    openedFiles: Set<String> = emptySet(),
    recentFiles: List<String> = emptyList(),
    maxResults: Int = DEFAULT_MAX_DISPLAYED_RESULTS,
  ): List<IndexedFile> {
    if (files.isEmpty() || maxResults <= 0) {
      return emptyList()
    }

    val normalizedQuery = query.trim().lowercase()
    val recentIndexMap = HashMap<String, Int>(recentFiles.size)
    recentFiles.forEachIndexed { idx, path ->
      recentIndexMap.putIfAbsent(path, idx)
    }

    fun recencyRank(filePath: String): Int {
      val isOpen = filePath in openedFiles
      val recentIdx = recentIndexMap[filePath]
      return when {
        isOpen && recentIdx != null -> recentIdx
        isOpen -> recentFiles.size + 1
        recentIdx != null -> recentFiles.size + 2 + recentIdx
        else -> Int.MAX_VALUE
      }
    }

    if (normalizedQuery.isEmpty()) {
      return files
        .sortedWith(
          compareBy<IndexedFile> { recencyRank(it.file.absolutePath) }
            .thenBy { it.relativePathLower }
        )
        .take(maxResults)
    }

    val scored = ArrayList<ScoredFile>()
    for (entry in files) {
      val score = computeMatchScore(entry, normalizedQuery)
      if (score > 0) {
        scored.add(
          ScoredFile(
            entry = entry,
            score = score,
            recencyRank = recencyRank(entry.file.absolutePath),
          )
        )
      }
    }

    scored.sortWith(
      compareByDescending<ScoredFile> { it.score }
        .thenBy { it.recencyRank }
        .thenBy { it.entry.relativePath.length }
        .thenBy { it.entry.relativePathLower }
    )

    return scored.take(maxResults).map { it.entry }
  }

  internal fun computeMatchScore(entry: IndexedFile, normalizedQuery: String): Int {
    val name = entry.nameLower
    val path = entry.relativePathLower

    // 1. Exact filename match
    if (name == normalizedQuery) {
      return 1000
    }

    // 2. Filename prefix match
    if (name.startsWith(normalizedQuery)) {
      return 850
    }

    // 3. Filename substring match
    val nameIdx = name.indexOf(normalizedQuery)
    if (nameIdx >= 0) {
      return 700 - minOf(nameIdx, 50)
    }

    // 4. Relative path substring match
    val pathIdx = path.indexOf(normalizedQuery)
    if (pathIdx >= 0) {
      val boundaryBonus = if (pathIdx == 0 || path[pathIdx - 1] == '/') 40 else 0
      return 550 + boundaryBonus - minOf(pathIdx, 50)
    }

    // 5. Fuzzy subsequence match on filename
    val nameFuzzy = fuzzySubsequenceScore(name, normalizedQuery)
    if (nameFuzzy > 0) {
      return 350 + nameFuzzy
    }

    // 6. Fuzzy subsequence match on relative path
    val pathFuzzy = fuzzySubsequenceScore(path, normalizedQuery)
    if (pathFuzzy > 0) {
      return 150 + pathFuzzy
    }

    return 0
  }

  /**
   * Computes a positive score if all characters in [query] appear in order within [target],
   * awarding higher scores for consecutive matches and word/path-boundary matches.
   * Returns 0 if [query] is not a subsequence of [target].
   */
  internal fun fuzzySubsequenceScore(target: String, query: String): Int {
    if (query.isEmpty() || query.length > target.length) {
      return 0
    }

    var qi = 0
    var score = 1
    var consecutive = 0

    for (ti in target.indices) {
      if (target[ti] == query[qi]) {
        consecutive++
        score += 5 + consecutive * 4
        if (ti == 0 || isBoundaryChar(target[ti - 1])) {
          score += 12
        }
        qi++
        if (qi == query.length) {
          return minOf(score, 190)
        }
      } else {
        consecutive = 0
      }
    }

    return 0
  }

  private fun isBoundaryChar(ch: Char): Boolean {
    return ch == '/' || ch == '\\' || ch == '_' || ch == '-' || ch == '.'
  }

  private fun toRelativePath(rootPath: String, filePath: String): String {
    val relative = if (filePath.startsWith(rootPath)) {
      filePath.substring(rootPath.length).trimStart(File.separatorChar, '/', '\\')
    } else {
      filePath
    }
    return relative.replace(File.separatorChar, '/')
  }

  private data class EntryCandidate(
    val file: File,
    val relativePath: String,
    val depth: Int,
    val isMainSourceSet: Boolean,
  ) {
    fun isBetterThan(other: EntryCandidate): Boolean {
      if (isMainSourceSet != other.isMainSourceSet) {
        return isMainSourceSet
      }
      if (depth != other.depth) {
        return depth < other.depth
      }
      return relativePath < other.relativePath
    }
  }

  private data class ScoredFile(
    val entry: IndexedFile,
    val score: Int,
    val recencyRank: Int,
  )
}

/**
 * Thread-safe in-memory cache of indexed project files for Quick Open.
 * Invalidated on file creation, deletion, rename, or when the project directory changes.
 */
class ProjectFileCache(
  private val maxDepth: Int = ProjectFileIndex.DEFAULT_MAX_SCAN_DEPTH,
  private val maxFiles: Int = ProjectFileIndex.DEFAULT_MAX_INDEXED_FILES,
  private val excludedDirs: Set<String> = ProjectFileIndex.DEFAULT_EXCLUDED_DIRS,
) {
  private val lock = Any()
  private var cachedProjectDirPath: String? = null
  private var cachedFiles: List<IndexedFile>? = null

  fun isValidFor(projectDir: File): Boolean = synchronized(lock) {
    cachedFiles != null && cachedProjectDirPath == projectDir.absolutePath
  }

  fun getCached(projectDir: File): List<IndexedFile>? = synchronized(lock) {
    if (cachedProjectDirPath == projectDir.absolutePath) cachedFiles else null
  }

  fun getOrScan(projectDir: File): List<IndexedFile> {
    val path = projectDir.absolutePath
    getCached(projectDir)?.let { return it }

    val scanned = ProjectFileIndex.scanProjectFiles(
      projectDir = projectDir,
      maxDepth = maxDepth,
      maxFiles = maxFiles,
      excludedDirs = excludedDirs,
    )

    synchronized(lock) {
      cachedProjectDirPath = path
      cachedFiles = scanned
    }
    return scanned
  }

  fun invalidate() = synchronized(lock) {
    cachedProjectDirPath = null
    cachedFiles = null
  }
}
