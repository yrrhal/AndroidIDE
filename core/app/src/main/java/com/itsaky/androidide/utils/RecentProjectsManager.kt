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

import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import com.google.gson.reflect.TypeToken
import com.itsaky.androidide.models.RecentProject
import com.itsaky.androidide.preferences.internal.GeneralPreferences
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException

/**
 * Manages persisted recent project history using JSON serialization in [GeneralPreferences].
 */
class RecentProjectsManager(
  private val storage: Storage = PreferencesStorage,
  private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
  private val gson: Gson = Gson()
) {

  interface Storage {
    fun readJson(): String?
    fun writeJson(json: String)
  }

  private object PreferencesStorage : Storage {
    override fun readJson(): String? = GeneralPreferences.recentProjectsJson
    override fun writeJson(json: String) {
      GeneralPreferences.recentProjectsJson = json
    }
  }

  companion object {
    const val DEFAULT_MAX_ENTRIES = 15

    private val log = LoggerFactory.getLogger(RecentProjectsManager::class.java)
    private val listType = object : TypeToken<List<RecentProject>>() {}.type

    @JvmStatic
    val instance: RecentProjectsManager by lazy { RecentProjectsManager() }

    @JvmStatic
    fun normalizePath(file: File): String {
      return try {
        file.canonicalPath
      } catch (_: IOException) {
        file.absolutePath
      }.trimEnd(File.separatorChar).ifEmpty { File.separator }
    }

    @JvmStatic
    fun normalizePath(path: String): String {
      val trimmed = path.trim()
      if (trimmed.isEmpty()) {
        return ""
      }
      return normalizePath(File(trimmed))
    }

    /**
     * Formats a project path for display by shortening the external storage prefix when possible.
     */
    @JvmStatic
    @JvmOverloads
    fun formatReadablePath(
      path: String,
      externalStoragePath: String? = runCatching {
        FileUtil.getExternalStorageDir()
      }.getOrNull()
    ): String {
      val normalized = path.trimEnd(File.separatorChar)
      val extRoot = externalStoragePath?.trimEnd(File.separatorChar)
      if (!extRoot.isNullOrEmpty() && normalized.startsWith("$extRoot${File.separator}")) {
        return normalized.removePrefix("$extRoot${File.separator}")
      }
      return normalized.ifEmpty { path }
    }
  }

  @Synchronized
  fun getRecentProjects(): List<RecentProject> {
    val raw = storage.readJson()
    if (raw.isNullOrBlank()) {
      return emptyList()
    }

    return try {
      val parsed: List<RecentProject>? = gson.fromJson(raw, listType)
      parsed
        .orEmpty()
        .filter { !it.path.isNullOrBlank() }
        .distinctBy { normalizePath(it.path) }
        .sortedByDescending { it.lastOpenedAt }
        .take(maxEntries)
    } catch (err: JsonSyntaxException) {
      log.warn("Failed to parse recent projects JSON; resetting list", err)
      emptyList()
    } catch (err: Exception) {
      log.warn("Unexpected error reading recent projects", err)
      emptyList()
    }
  }

  @Synchronized
  fun recordProject(
    dir: File,
    timestamp: Long = System.currentTimeMillis()
  ): List<RecentProject> {
    val normalizedPath = normalizePath(dir)
    if (normalizedPath.isBlank()) {
      return getRecentProjects()
    }

    val projectName = dir.name.ifBlank { File(normalizedPath).name.ifBlank { normalizedPath } }
    val updated = getRecentProjects()
      .filterNot { normalizePath(it.path) == normalizedPath }
      .toMutableList()

    updated.add(0, RecentProject(name = projectName, path = normalizedPath, lastOpenedAt = timestamp))
    val bounded = updated
      .sortedByDescending { it.lastOpenedAt }
      .take(maxEntries)

    save(bounded)
    return bounded
  }

  @Synchronized
  fun removeProject(path: String): List<RecentProject> {
    val normalizedTarget = normalizePath(path)
    val updated = getRecentProjects()
      .filterNot { normalizePath(it.path) == normalizedTarget || it.path == path }
    save(updated)
    return updated
  }

  private fun save(projects: List<RecentProject>) {
    storage.writeJson(gson.toJson(projects, listType))
  }
}
