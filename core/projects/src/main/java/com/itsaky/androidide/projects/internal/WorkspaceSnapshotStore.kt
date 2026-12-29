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

package com.itsaky.androidide.projects.internal

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.itsaky.androidide.builder.model.DefaultProjectSyncIssues
import com.itsaky.androidide.tooling.api.models.BuildVariantInfo
import com.itsaky.androidide.tooling.api.models.ProjectSnapshot
import com.itsaky.androidide.tooling.api.util.FileTypeAdapter
import com.itsaky.androidide.tooling.api.util.ToolingApiLauncher
import com.itsaky.androidide.utils.Environment
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import org.slf4j.LoggerFactory

/** Versioned disk envelope for a persisted workspace snapshot. */
internal data class WorkspaceSnapshotBundle(
  val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
  val projectDir: String,
  val rootProjectSnapshot: ProjectSnapshot,
  val subProjectSnapshots: List<ProjectSnapshot>,
  val syncIssues: DefaultProjectSyncIssues,
  val variantSelections: Map<String, BuildVariantInfo> = emptyMap(),
  val savedAtMillis: Long = System.currentTimeMillis(),
) {
  companion object {
    const val CURRENT_SCHEMA_VERSION = 1
  }
}

/**
 * Persists and loads [WorkspaceSnapshotBundle] files in internal AndroidIDE storage outside user
 * project directories.
 */
internal class WorkspaceSnapshotStore(
  private val cacheDirProvider: () -> File? = {
    Environment.ANDROIDIDE_HOME?.let { File(it, CACHE_DIR_NAME) }
  }
) {

  private val gson: Gson =
    GsonBuilder()
      .apply {
        ToolingApiLauncher.configureGson(this)
        registerTypeHierarchyAdapter(File::class.java, FileTypeAdapter())
      }
      .create()

  fun cacheFileFor(projectDir: File): File? {
    val cacheDir = cacheDirProvider() ?: return null
    val canonicalPath = projectDir.canonicalPath
    val key = sha256Hex(canonicalPath)
    return File(cacheDir, "$key.json")
  }

  fun save(projectDir: File, bundle: WorkspaceSnapshotBundle): Boolean {
    val targetFile =
      try {
        cacheFileFor(projectDir)
      } catch (e: Exception) {
        log.warn("Unable to resolve cache file path for project '{}'", projectDir, e)
        return false
      } ?: return false

    val cacheDir = targetFile.parentFile ?: return false
    var tempFile: File? = null
    return try {
      if (!cacheDir.exists() && !cacheDir.mkdirs()) {
        log.warn("Unable to create workspace snapshot cache directory: {}", cacheDir)
        return false
      }

      tempFile = File.createTempFile("${targetFile.name}.", ".tmp", cacheDir)
      val json = gson.toJson(bundle)
      tempFile.writeText(json, StandardCharsets.UTF_8)

      try {
        Files.move(
          tempFile.toPath(),
          targetFile.toPath(),
          StandardCopyOption.REPLACE_EXISTING,
          StandardCopyOption.ATOMIC_MOVE,
        )
      } catch (_: AtomicMoveNotSupportedException) {
        Files.move(tempFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
      }
      true
    } catch (e: Exception) {
      log.warn("Failed to persist workspace snapshot for '{}'", projectDir, e)
      false
    } finally {
      if (tempFile != null && tempFile.exists()) {
        tempFile.delete()
      }
    }
  }

  fun load(projectDir: File): WorkspaceSnapshotBundle? {
    val canonicalPath =
      try {
        projectDir.canonicalPath
      } catch (e: Exception) {
        log.warn("Unable to resolve canonical path for project '{}'", projectDir, e)
        return null
      }

    val targetFile =
      try {
        cacheFileFor(projectDir)
      } catch (e: Exception) {
        log.warn("Unable to resolve cache file path for project '{}'", projectDir, e)
        return null
      } ?: return null

    if (!targetFile.isFile) {
      return null
    }

    return try {
      val json = targetFile.readText(StandardCharsets.UTF_8)
      val bundle = gson.fromJson(json, WorkspaceSnapshotBundle::class.java)
      if (!isValidBundle(bundle, canonicalPath)) {
        log.warn(
          "Invalid or incompatible workspace snapshot cache '{}'; deleting cache file",
          targetFile,
        )
        deleteFileQuietly(targetFile)
        null
      } else {
        bundle
      }
    } catch (e: Exception) {
      log.warn(
        "Failed to parse workspace snapshot cache '{}'; deleting corrupt cache file",
        targetFile,
        e,
      )
      deleteFileQuietly(targetFile)
      null
    }
  }

  fun delete(projectDir: File): Boolean {
    val targetFile =
      try {
        cacheFileFor(projectDir)
      } catch (_: Exception) {
        null
      } ?: return false
    return deleteFileQuietly(targetFile)
  }

  private fun isValidBundle(
    bundle: WorkspaceSnapshotBundle?,
    expectedCanonicalProjectDir: String,
  ): Boolean {
    if (bundle == null) {
      return false
    }
    if (bundle.schemaVersion != WorkspaceSnapshotBundle.CURRENT_SCHEMA_VERSION) {
      return false
    }
    @Suppress("SENSELESS_COMPARISON")
    if (bundle.projectDir == null || bundle.projectDir != expectedCanonicalProjectDir) {
      return false
    }
    @Suppress("SENSELESS_COMPARISON")
    if (
      bundle.rootProjectSnapshot == null ||
        bundle.subProjectSnapshots == null ||
        bundle.syncIssues == null ||
        bundle.variantSelections == null
    ) {
      return false
    }
    @Suppress("SENSELESS_COMPARISON")
    if (bundle.rootProjectSnapshot.metadata == null || bundle.rootProjectSnapshot.type == null) {
      return false
    }
    @Suppress("SENSELESS_COMPARISON")
    if (bundle.subProjectSnapshots.any { it == null || it.metadata == null || it.type == null }) {
      return false
    }
    return true
  }

  private fun deleteFileQuietly(file: File): Boolean {
    return try {
      !file.exists() || file.delete()
    } catch (e: Exception) {
      log.warn("Failed to delete workspace snapshot cache file '{}'", file, e)
      false
    }
  }

  companion object {
    internal const val CACHE_DIR_NAME = "workspace-snapshots"
    private val log = LoggerFactory.getLogger(WorkspaceSnapshotStore::class.java)

    internal fun sha256Hex(input: String): String {
      val digest =
        MessageDigest.getInstance("SHA-256").digest(input.toByteArray(StandardCharsets.UTF_8))
      val chars = CharArray(digest.size * 2)
      val hex = "0123456789abcdef"
      for (i in digest.indices) {
        val v = digest[i].toInt() and 0xFF
        chars[i * 2] = hex[v ushr 4]
        chars[i * 2 + 1] = hex[v and 0x0F]
      }
      return String(chars)
    }
  }
}
