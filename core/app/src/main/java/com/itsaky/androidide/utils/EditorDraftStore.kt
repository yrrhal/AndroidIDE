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
import com.google.gson.GsonBuilder
import com.google.gson.annotations.SerializedName
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import org.slf4j.LoggerFactory

/** Serialized representation of an unsaved editor buffer draft. */
data class EditorDraft(
  @SerializedName("filePath") val filePath: String,
  @SerializedName("diskLastModified") val diskLastModified: Long,
  @SerializedName("savedAt") val savedAt: Long,
  @SerializedName("content") val content: String,
)

/** Outcome of attempting to load a crash-recovery draft for a source file. */
sealed class DraftLoadResult {
  data class Valid(val draft: EditorDraft) : DraftLoadResult()

  data class Stale(val draft: EditorDraft, val currentDiskLastModified: Long) : DraftLoadResult()

  object NotFound : DraftLoadResult()
}

/** Crash-safe atomic draft store backed by `<projectCacheDir>/editor/drafts/`. */
class EditorDraftStore(val draftsDir: File) {

  companion object {
    private const val DRAFT_EXTENSION = ".draft.json"
    private val log = LoggerFactory.getLogger(EditorDraftStore::class.java)
    private val gson: Gson = GsonBuilder().create()

    internal fun hashPath(absolutePath: String): String {
      val digest =
        MessageDigest.getInstance("SHA-256")
          .digest(absolutePath.toByteArray(StandardCharsets.UTF_8))
      return buildString(digest.size * 2) {
        for (b in digest) {
          val hex = Integer.toHexString(0xff and b.toInt())
          if (hex.length == 1) append('0')
          append(hex)
        }
      }
    }

    internal fun atomicWriteText(targetFile: File, text: String) {
      val parent = targetFile.parentFile
      if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
        throw IOException("Failed to create parent directory: ${parent.absolutePath}")
      }

      val tempFile =
        File(
          parent ?: targetFile.absoluteFile.parentFile,
          ".${targetFile.name}.${UUID.randomUUID()}.tmp",
        )

      try {
        FileOutputStream(tempFile).use { fos ->
          fos.write(text.toByteArray(StandardCharsets.UTF_8))
          fos.flush()
          try {
            fos.fd.sync()
          } catch (_: IOException) {
            // Best-effort fsync; some filesystems do not support sync on regular files.
          }
        }

        val sourcePath = tempFile.toPath()
        val targetPath = targetFile.toPath()
        try {
          Files.move(
            sourcePath,
            targetPath,
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
          )
        } catch (_: AtomicMoveNotSupportedException) {
          Files.move(sourcePath, targetPath, StandardCopyOption.REPLACE_EXISTING)
        }
      } catch (err: Throwable) {
        tempFile.delete()
        throw err
      }
    }
  }

  /** Returns the deterministic draft file path corresponding to [sourceFile]. */
  fun draftFileFor(sourceFile: File): File {
    val hash = hashPath(sourceFile.absolutePath)
    return File(draftsDir, "$hash$DRAFT_EXTENSION")
  }

  /**
   * Atomically writes a draft for [sourceFile] containing [content] and on-disk [diskLastModified]
   * metadata.
   */
  fun writeDraft(
    sourceFile: File,
    content: String,
    diskLastModified: Long = sourceFile.lastModified(),
    savedAt: Long = System.currentTimeMillis(),
  ): File {
    val draft =
      EditorDraft(
        filePath = sourceFile.absolutePath,
        diskLastModified = diskLastModified,
        savedAt = savedAt,
        content = content,
      )
    val targetFile = draftFileFor(sourceFile)
    atomicWriteText(targetFile, gson.toJson(draft))
    return targetFile
  }

  /**
   * Reads a draft for [sourceFile] and validates its freshness against [sourceFile]'s current
   * on-disk `lastModified` timestamp.
   */
  fun readDraft(sourceFile: File): DraftLoadResult {
    val draftFile = draftFileFor(sourceFile)
    if (!draftFile.exists() || draftFile.length() == 0L) {
      return DraftLoadResult.NotFound
    }

    val draft =
      try {
        draftFile.bufferedReader(StandardCharsets.UTF_8).use { reader ->
          gson.fromJson(reader, EditorDraft::class.java)
        }
      } catch (err: Throwable) {
        log.warn("Failed to parse editor draft for {}", sourceFile.absolutePath, err)
        return DraftLoadResult.NotFound
      } ?: return DraftLoadResult.NotFound

    if (draft.filePath != sourceFile.absolutePath) {
      log.warn(
        "Ignoring editor draft with mismatched path: expected={}, actual={}",
        sourceFile.absolutePath,
        draft.filePath,
      )
      return DraftLoadResult.NotFound
    }

    if (sourceFile.exists()) {
      val currentDiskLastModified = sourceFile.lastModified()
      if (currentDiskLastModified > draft.diskLastModified) {
        return DraftLoadResult.Stale(draft, currentDiskLastModified)
      }
    }

    return DraftLoadResult.Valid(draft)
  }

  /** Deletes the draft associated with [sourceFile], if present. */
  fun deleteDraft(sourceFile: File): Boolean {
    val draftFile = draftFileFor(sourceFile)
    return if (draftFile.exists()) {
      draftFile.delete()
    } else {
      false
    }
  }

  /** Migrates an existing draft from [oldFile] to [newFile] after a file rename. */
  fun renameDraft(oldFile: File, newFile: File) {
    val oldDraftFile = draftFileFor(oldFile)
    if (!oldDraftFile.exists() || oldDraftFile.length() == 0L) {
      return
    }

    val draft =
      try {
        oldDraftFile.bufferedReader(StandardCharsets.UTF_8).use { reader ->
          gson.fromJson(reader, EditorDraft::class.java)
        }
      } catch (err: Throwable) {
        log.warn("Failed to read draft during rename from {} to {}", oldFile, newFile, err)
        oldDraftFile.delete()
        return
      }
        ?: run {
          oldDraftFile.delete()
          return
        }

    writeDraft(
      sourceFile = newFile,
      content = draft.content,
      diskLastModified = if (newFile.exists()) newFile.lastModified() else draft.diskLastModified,
      savedAt = draft.savedAt,
    )
    oldDraftFile.delete()
  }
}
