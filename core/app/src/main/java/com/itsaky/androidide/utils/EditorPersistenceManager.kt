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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory

/** Action to take when closing one or more modified editor buffers. */
enum class UnsavedCloseAction {
  SHOW_PROMPT,
  AUTO_SAVE_AND_CLOSE,
  PERSIST_DIRECT_ON_DESTROY,
  PERSIST_DRAFT_ON_DESTROY,
}

/** Action to take for dirty buffers when the editor activity pauses. */
enum class PausePersistenceAction {
  AUTO_SAVE_DIRECT,
  SAVE_DRAFT,
}

/** Decision rules for [com.itsaky.androidide.preferences.internal.EditorPreferences.autoSave]. */
object EditorAutoSavePolicy {

  fun resolveCloseAction(isDestroying: Boolean, autoSaveEnabled: Boolean): UnsavedCloseAction {
    return when {
      isDestroying && autoSaveEnabled -> UnsavedCloseAction.PERSIST_DIRECT_ON_DESTROY
      isDestroying -> UnsavedCloseAction.PERSIST_DRAFT_ON_DESTROY
      autoSaveEnabled -> UnsavedCloseAction.AUTO_SAVE_AND_CLOSE
      else -> UnsavedCloseAction.SHOW_PROMPT
    }
  }

  fun resolvePauseAction(autoSaveEnabled: Boolean): PausePersistenceAction {
    return if (autoSaveEnabled) {
      PausePersistenceAction.AUTO_SAVE_DIRECT
    } else {
      PausePersistenceAction.SAVE_DRAFT
    }
  }
}

/**
 * Immutable snapshot of a dirty editor buffer captured before background persistence or buffer
 * teardown.
 */
data class DirtyBufferSnapshot(
  val file: File,
  val content: String,
  val diskLastModified: Long,
  val sequence: Long,
  val editRevision: Long = 0L,
)

/**
 * Application-scoped persistence coordinator that serializes per-file writes and draft updates so
 * activity teardown never cancels in-flight writes and stale snapshots never overwrite newer saves.
 */
class EditorPersistenceManager(
  private val scope: CoroutineScope =
    CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineName("EditorPersistenceManager"))
) {

  companion object {
    private val log = LoggerFactory.getLogger(EditorPersistenceManager::class.java)

    @JvmStatic val instance: EditorPersistenceManager = EditorPersistenceManager()
  }

  private val fileMutexes = ConcurrentHashMap<String, Mutex>()
  private val fileSequences = ConcurrentHashMap<String, AtomicLong>()
  private val lastPersistedSequence = ConcurrentHashMap<String, Long>()

  private fun mutexFor(file: File): Mutex {
    return fileMutexes.computeIfAbsent(file.absolutePath) { Mutex() }
  }

  /** Allocates a monotonic per-file sequence number for ordering concurrent snapshots and saves. */
  fun nextSequence(file: File): Long {
    return fileSequences.computeIfAbsent(file.absolutePath) { AtomicLong(0L) }.incrementAndGet()
  }

  /**
   * Serializes a live editor save for [file], recording its sequence so any older queued snapshot
   * is ignored and deleting any crash-recovery draft once the write succeeds.
   */
  suspend fun <T> withFileWriteLock(
    file: File,
    draftStore: EditorDraftStore?,
    action: suspend () -> T,
  ): T {
    val path = file.absolutePath
    val sequence = nextSequence(file)
    return mutexFor(file).withLock {
      val result = action()
      updateLastPersistedSequence(path, sequence)
      runCatching { draftStore?.deleteDraft(file) }
        .onFailure { err -> log.warn("Failed to delete draft after saving {}", path, err) }
      result
    }
  }

  /**
   * Persists a single [snapshot] either directly to its source file ([writeDirectly] = true) or to
   * [draftStore] ([writeDirectly] = false), skipping if a newer save or discard has already been
   * recorded for the same file.
   *
   * @return `true` if the snapshot was persisted, `false` if skipped as stale or failed.
   */
  suspend fun persistSnapshot(
    snapshot: DirtyBufferSnapshot,
    draftStore: EditorDraftStore?,
    writeDirectly: Boolean,
  ): Boolean {
    val path = snapshot.file.absolutePath
    return mutexFor(snapshot.file).withLock {
      val latest = lastPersistedSequence[path] ?: 0L
      if (latest > snapshot.sequence) {
        log.debug(
          "Skipping stale snapshot for {} (snapshotSeq={}, latestSeq={})",
          path,
          snapshot.sequence,
          latest,
        )
        return@withLock false
      }

      if (writeDirectly) {
        try {
          EditorDraftStore.atomicWriteText(snapshot.file, snapshot.content)
          updateLastPersistedSequence(path, snapshot.sequence)
          runCatching { draftStore?.deleteDraft(snapshot.file) }
            .onFailure { err ->
              log.warn("Failed to delete draft after direct auto-save for {}", path, err)
            }
          true
        } catch (err: Throwable) {
          log.error("Failed to auto-save file {}", path, err)
          // Fall back to writing a crash-safe draft if direct write fails
          if (draftStore != null) {
            runCatching {
                draftStore.writeDraft(snapshot.file, snapshot.content, snapshot.diskLastModified)
              }
              .onFailure { draftErr ->
                log.error("Failed to write fallback draft for {}", path, draftErr)
              }
          }
          false
        }
      } else {
        if (draftStore == null) {
          return@withLock false
        }
        try {
          draftStore.writeDraft(snapshot.file, snapshot.content, snapshot.diskLastModified)
          true
        } catch (err: Throwable) {
          log.error("Failed to write draft for {}", path, err)
          false
        }
      }
    }
  }

  /** Launches an application-scoped background job to persist [snapshots]. */
  fun persistSnapshotsAsync(
    snapshots: List<DirtyBufferSnapshot>,
    draftStore: EditorDraftStore?,
    writeDirectly: Boolean,
    onFilePersisted: ((DirtyBufferSnapshot, Long) -> Unit)? = null,
  ): Job {
    return scope.launch {
      for (snapshot in snapshots) {
        val persisted = persistSnapshot(snapshot, draftStore, writeDirectly)
        if (persisted && writeDirectly) {
          onFilePersisted?.invoke(snapshot, snapshot.file.lastModified())
        }
      }
    }
  }

  /**
   * Deletes any draft for [file] and advances the persisted sequence so any older in-flight draft
   * snapshot cannot resurrect the deleted draft.
   */
  fun deleteDraftAsync(file: File, draftStore: EditorDraftStore?): Job {
    val path = file.absolutePath
    val sequence = nextSequence(file)
    return scope.launch {
      mutexFor(file).withLock {
        updateLastPersistedSequence(path, sequence)
        runCatching { draftStore?.deleteDraft(file) }
          .onFailure { err -> log.warn("Failed to delete draft for {}", path, err) }
      }
    }
  }

  /** Migrates any draft from [oldFile] to [newFile] in the background. */
  fun renameDraftAsync(oldFile: File, newFile: File, draftStore: EditorDraftStore?): Job {
    return scope.launch {
      if (draftStore == null) return@launch
      mutexFor(oldFile).withLock {
        mutexFor(newFile).withLock {
          runCatching { draftStore.renameDraft(oldFile, newFile) }
            .onFailure { err ->
              log.warn(
                "Failed to rename draft from {} to {}",
                oldFile.absolutePath,
                newFile.absolutePath,
                err,
              )
            }
        }
      }
    }
  }

  private fun updateLastPersistedSequence(path: String, sequence: Long) {
    lastPersistedSequence.compute(path) { _, existing ->
      if (existing == null || sequence > existing) sequence else existing
    }
  }
}
