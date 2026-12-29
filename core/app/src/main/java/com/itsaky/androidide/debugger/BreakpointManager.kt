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

package com.itsaky.androidide.debugger

import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import com.itsaky.androidide.debugger.model.Breakpoint
import com.itsaky.androidide.editor.ui.BreakpointState
import org.slf4j.LoggerFactory
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Persists line breakpoints per project (`.androidide/breakpoints.json`), resolves JVM class names
 * for Java/Kotlin source files, and synchronizes breakpoint mutations with active debug sessions
 * and open editors.
 */
class BreakpointManager {

  interface BreakpointObserver {
    fun onBreakpointsChanged(filePath: String, breakpoints: List<Breakpoint>)
  }

  interface ActiveSessionSync {
    fun onBreakpointAdded(breakpoint: Breakpoint)
    fun onBreakpointRemoved(filePath: String, lineNumber: Int)
  }

  private val log = LoggerFactory.getLogger(BreakpointManager::class.java)
  private val gson = GsonBuilder().setPrettyPrinting().create()

  private val lock = Any()
  private val breakpointsByFile = LinkedHashMap<String, MutableList<Breakpoint>>()
  private val observers = CopyOnWriteArrayList<BreakpointObserver>()

  @Volatile
  var activeSessionSync: ActiveSessionSync? = null

  @Volatile
  private var currentProjectDir: File? = null

  fun addObserver(observer: BreakpointObserver) {
    observers.addIfAbsent(observer)
  }

  fun removeObserver(observer: BreakpointObserver) {
    observers.remove(observer)
  }

  /**
   * Loads persisted breakpoints for [projectDir] from `<projectDir>/.androidide/breakpoints.json`.
   */
  fun loadForProject(projectDir: File) {
    synchronized(lock) {
      currentProjectDir = projectDir
      breakpointsByFile.clear()

      val storeFile = storeFileFor(projectDir)
      if (!storeFile.exists() || !storeFile.isFile) {
        return
      }

      try {
        val type = object : TypeToken<List<Breakpoint>>() {}.type
        val loaded: List<Breakpoint> = gson.fromJson(storeFile.readText(), type) ?: emptyList()
        for (bp in loaded) {
          val normalizedPath = normalizePath(bp.filePath)
          val normalizedBp = bp.copy(filePath = normalizedPath, verified = false)
          breakpointsByFile.getOrPut(normalizedPath) { mutableListOf() }.add(normalizedBp)
        }
      } catch (err: Throwable) {
        log.warn("Failed to load breakpoints from {}", storeFile, err)
      }
    }
  }

  /**
   * Persists all current breakpoints for the active project directory.
   */
  fun saveForCurrentProject() {
    val projectDir = currentProjectDir ?: return
    saveForProject(projectDir)
  }

  fun saveForProject(projectDir: File) {
    val snapshot = getAllBreakpoints().map { it.copy(verified = false) }
    val storeFile = storeFileFor(projectDir)
    try {
      storeFile.parentFile?.mkdirs()
      storeFile.writeText(gson.toJson(snapshot))
    } catch (err: Throwable) {
      log.warn("Failed to save breakpoints to {}", storeFile, err)
    }
  }

  /**
   * Toggles a breakpoint at 1-based [lineNumber] in [file].
   *
   * @return The added [Breakpoint] if inserted, or `null` if an existing breakpoint was removed.
   */
  fun toggleBreakpoint(file: File, lineNumber: Int): Breakpoint? {
    val normalizedPath = normalizePath(file.absolutePath)
    var added: Breakpoint? = null
    val updatedList: List<Breakpoint>

    synchronized(lock) {
      val list = breakpointsByFile.getOrPut(normalizedPath) { mutableListOf() }
      val existingIndex = list.indexOfFirst { it.lineNumber == lineNumber }
      if (existingIndex >= 0) {
        list.removeAt(existingIndex)
        if (list.isEmpty()) {
          breakpointsByFile.remove(normalizedPath)
        }
      } else {
        val resolvedClass = resolveJvmClassName(file)
        val bp = Breakpoint(
          filePath = normalizedPath,
          lineNumber = lineNumber,
          className = resolvedClass,
          enabled = true,
          verified = false
        )
        list.add(bp)
        list.sortBy { it.lineNumber }
        added = bp
      }
      updatedList = breakpointsByFile[normalizedPath]?.toList() ?: emptyList()
    }

    saveForCurrentProject()
    notifyObservers(normalizedPath, updatedList)

    if (added != null) {
      activeSessionSync?.onBreakpointAdded(added!!)
    } else {
      activeSessionSync?.onBreakpointRemoved(normalizedPath, lineNumber)
    }

    return added
  }

  /**
   * Updates the verified status of a breakpoint (called by [JdwpDebugSession]).
   */
  fun setBreakpointVerified(filePath: String, lineNumber: Int, verified: Boolean) {
    val normalizedPath = normalizePath(filePath)
    val updatedList: List<Breakpoint>
    synchronized(lock) {
      val list = breakpointsByFile[normalizedPath] ?: return
      val idx = list.indexOfFirst { it.lineNumber == lineNumber }
      if (idx < 0) return
      list[idx] = list[idx].copy(verified = verified)
      updatedList = list.toList()
    }
    notifyObservers(normalizedPath, updatedList)
  }

  /**
   * Marks all breakpoints unverified (e.g. when a debug session stops).
   */
  fun clearVerificationStates() {
    val changedFiles = mutableListOf<Pair<String, List<Breakpoint>>>()
    synchronized(lock) {
      for ((path, list) in breakpointsByFile) {
        var changed = false
        for (i in list.indices) {
          if (list[i].verified) {
            list[i] = list[i].copy(verified = false)
            changed = true
          }
        }
        if (changed) {
          changedFiles.add(path to list.toList())
        }
      }
    }
    changedFiles.forEach { (path, list) -> notifyObservers(path, list) }
  }

  fun getBreakpointsForFile(file: File): List<Breakpoint> {
    val normalizedPath = normalizePath(file.absolutePath)
    synchronized(lock) {
      return breakpointsByFile[normalizedPath]?.toList() ?: emptyList()
    }
  }

  /**
   * Returns 0-based line -> [BreakpointState] map ready to apply to [com.itsaky.androidide.editor.ui.IDEEditor].
   */
  fun getEditorBreakpointMap(file: File): Map<Int, BreakpointState> {
    return getBreakpointsForFile(file).associate { bp ->
      val state = when {
        !bp.enabled -> BreakpointState.DISABLED
        bp.verified -> BreakpointState.VERIFIED
        else -> BreakpointState.UNVERIFIED
      }
      (bp.lineNumber - 1).coerceAtLeast(0) to state
    }
  }

  fun getAllBreakpoints(): List<Breakpoint> {
    synchronized(lock) {
      return breakpointsByFile.values.flatten()
    }
  }

  private fun notifyObservers(filePath: String, list: List<Breakpoint>) {
    for (observer in observers) {
      observer.onBreakpointsChanged(filePath, list)
    }
  }

  private fun storeFileFor(projectDir: File): File {
    return File(File(projectDir, ".androidide"), "breakpoints.json")
  }

  private fun normalizePath(path: String): String {
    return try {
      File(path).canonicalPath
    } catch (_: Throwable) {
      File(path).absolutePath
    }
  }

  companion object {
    private val PACKAGE_REGEX = Regex("""^\s*package\s+([a-zA-Z0-9_.]+)\s*;?""", RegexOption.MULTILINE)
    private val CLASS_REGEX = Regex("""\b(?:class|interface|object|enum\s+class)\s+([A-Za-z_][A-Za-z0-9_]*)""")

    /**
     * Resolves the JVM binary class name for a `.java` or `.kt` source file by inspecting its
     * `package` declaration and primary class/file name.
     */
    fun resolveJvmClassName(file: File): String? {
      val ext = file.extension.lowercase()
      if (ext != "java" && ext != "kt") {
        return null
      }

      val content = if (file.exists() && file.isFile) {
        runCatching { file.readText() }.getOrNull()
      } else {
        null
      }

      val pkg = content?.let { PACKAGE_REGEX.find(it)?.groupValues?.getOrNull(1) }
      val fileBaseName = file.nameWithoutExtension
      val simpleClassName = if (ext == "kt" && content != null) {
        val declared = CLASS_REGEX.find(content)?.groupValues?.getOrNull(1)
        declared ?: "${fileBaseName}Kt"
      } else {
        fileBaseName
      }

      return if (!pkg.isNullOrBlank()) "$pkg.$simpleClassName" else simpleClassName
    }
  }
}
