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

import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EditorDraftAndAutoSaveTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private fun createStore(): EditorDraftStore {
    val draftsDir = File(tempFolder.root, "cache/editor/drafts")
    return EditorDraftStore(draftsDir)
  }

  private fun createSourceFile(
    name: String,
    content: String,
    lastModifiedMs: Long = 1_700_000_000_000L,
  ): File {
    val file = File(tempFolder.root, name)
    file.parentFile?.mkdirs()
    file.writeText(content)
    file.setLastModified(lastModifiedMs)
    return file
  }

  @Test
  fun `atomic draft write persists content and leaves no temp files`() {
    val store = createStore()
    val source =
      createSourceFile("src/Main.java", "class Main {}", lastModifiedMs = 1_700_000_000_000L)

    val draftContent = "class Main {\n  // unsaved edit ✨\n}\n"
    val draftFile =
      store.writeDraft(
        sourceFile = source,
        content = draftContent,
        diskLastModified = source.lastModified(),
        savedAt = 1_700_000_001_000L,
      )

    assertThat(draftFile.exists()).isTrue()
    val leftoverTemps =
      store.draftsDir.listFiles()?.filter { it.name.endsWith(".tmp") } ?: emptyList()
    assertThat(leftoverTemps).isEmpty()

    val loaded = store.readDraft(source)
    assertThat(loaded).isInstanceOf(DraftLoadResult.Valid::class.java)
    val valid = loaded as DraftLoadResult.Valid
    assertThat(valid.draft.filePath).isEqualTo(source.absolutePath)
    assertThat(valid.draft.content).isEqualTo(draftContent)
    assertThat(valid.draft.diskLastModified).isEqualTo(source.lastModified())

    // Overwriting an existing draft atomically replaces it with the newer content
    val updatedContent = "class Main {\n  // second edit\n}\n"
    store.writeDraft(source, updatedContent, diskLastModified = source.lastModified())
    val reloaded = store.readDraft(source) as DraftLoadResult.Valid
    assertThat(reloaded.draft.content).isEqualTo(updatedContent)
  }

  @Test
  fun `stale draft is detected when on-disk file is modified externally`() {
    val store = createStore()
    val initialTimestamp = 1_700_000_000_000L
    val source = createSourceFile("src/App.kt", "fun main() {}", lastModifiedMs = initialTimestamp)

    store.writeDraft(
      source,
      "fun main() { println(\"draft\") }",
      diskLastModified = initialTimestamp,
    )

    // Simulate external git checkout / external edit advancing lastModified
    val newerTimestamp = initialTimestamp + 10_000L
    source.writeText("fun main() { println(\"external\") }")
    source.setLastModified(newerTimestamp)

    val result = store.readDraft(source)
    assertThat(result).isInstanceOf(DraftLoadResult.Stale::class.java)
    val stale = result as DraftLoadResult.Stale
    assertThat(stale.draft.diskLastModified).isEqualTo(initialTimestamp)
    assertThat(stale.currentDiskLastModified).isEqualTo(newerTimestamp)
  }

  @Test
  fun `corrupt draft returns NotFound instead of throwing`() {
    val store = createStore()
    val source = createSourceFile("src/Broken.kt", "val x = 1")
    val draftFile = store.draftFileFor(source)
    draftFile.parentFile?.mkdirs()
    draftFile.writeText("{ not valid json")

    assertThat(store.readDraft(source)).isEqualTo(DraftLoadResult.NotFound)
  }

  @Test
  fun `draft is deleted on save and on explicit discard`() = runBlocking {
    val store = createStore()
    val manager = EditorPersistenceManager(CoroutineScope(SupervisorJob() + Dispatchers.IO))
    val source = createSourceFile("src/SaveCleanup.kt", "val v = 1")

    store.writeDraft(source, "val v = 2", diskLastModified = source.lastModified())
    assertThat(store.readDraft(source)).isInstanceOf(DraftLoadResult.Valid::class.java)

    // Manual save via withFileWriteLock deletes draft
    manager.withFileWriteLock(source, store) { source.writeText("val v = 2") }
    assertThat(store.readDraft(source)).isEqualTo(DraftLoadResult.NotFound)

    // Explicit discard via deleteDraftAsync deletes draft
    store.writeDraft(source, "val v = 3", diskLastModified = source.lastModified())
    assertThat(store.readDraft(source)).isInstanceOf(DraftLoadResult.Valid::class.java)

    manager.deleteDraftAsync(source, store).join()
    assertThat(store.readDraft(source)).isEqualTo(DraftLoadResult.NotFound)
  }

  @Test
  fun `stale snapshot does not overwrite newer manual save or resurrect deleted draft`() =
    runBlocking {
      val store = createStore()
      val manager = EditorPersistenceManager(CoroutineScope(SupervisorJob() + Dispatchers.IO))
      val source = createSourceFile("src/Race.kt", "initial")

      // Capture an earlier snapshot (e.g., from onPause or debounced change)
      val staleSnapshot =
        DirtyBufferSnapshot(
          file = source,
          content = "stale pause snapshot",
          diskLastModified = source.lastModified(),
          sequence = manager.nextSequence(source),
        )

      // A newer manual save completes first
      manager.withFileWriteLock(source, store) { source.writeText("newer manual save") }

      // Attempting to persist the stale snapshot directly must be skipped
      val persistedDirect = manager.persistSnapshot(staleSnapshot, store, writeDirectly = true)
      assertThat(persistedDirect).isFalse()
      assertThat(source.readText()).isEqualTo("newer manual save")

      // Attempting to persist the stale snapshot as a draft must also be skipped
      val persistedDraft = manager.persistSnapshot(staleSnapshot, store, writeDirectly = false)
      assertThat(persistedDraft).isFalse()
      assertThat(store.readDraft(source)).isEqualTo(DraftLoadResult.NotFound)
    }

  @Test
  fun `persistSnapshotsAsync writes directly when autoSave enabled and writes draft when disabled`() =
    runBlocking {
      val store = createStore()
      val manager = EditorPersistenceManager(CoroutineScope(SupervisorJob() + Dispatchers.IO))

      val directFile = createSourceFile("src/Direct.kt", "old direct")
      store.writeDraft(directFile, "old draft", diskLastModified = directFile.lastModified())

      val directSnapshot =
        DirtyBufferSnapshot(
          file = directFile,
          content = "new direct content",
          diskLastModified = directFile.lastModified(),
          sequence = manager.nextSequence(directFile),
          editRevision = 3L,
        )

      var callbackInvoked = false
      manager
        .persistSnapshotsAsync(
          snapshots = listOf(directSnapshot),
          draftStore = store,
          writeDirectly = true,
          onFilePersisted = { snap, _ -> callbackInvoked = (snap == directSnapshot) },
        )
        .join()

      assertThat(callbackInvoked).isTrue()
      assertThat(directFile.readText()).isEqualTo("new direct content")
      assertThat(store.readDraft(directFile)).isEqualTo(DraftLoadResult.NotFound)

      val draftOnlyFile = createSourceFile("src/DraftOnly.kt", "disk content")
      val draftSnapshot =
        DirtyBufferSnapshot(
          file = draftOnlyFile,
          content = "unsaved draft content",
          diskLastModified = draftOnlyFile.lastModified(),
          sequence = manager.nextSequence(draftOnlyFile),
        )

      manager
        .persistSnapshotsAsync(
          snapshots = listOf(draftSnapshot),
          draftStore = store,
          writeDirectly = false,
        )
        .join()

      assertThat(draftOnlyFile.readText()).isEqualTo("disk content")
      val loadedDraft = store.readDraft(draftOnlyFile) as DraftLoadResult.Valid
      assertThat(loadedDraft.draft.content).isEqualTo("unsaved draft content")
    }

  @Test
  fun `renameDraft migrates draft to new file path`() {
    val store = createStore()
    val oldFile = createSourceFile("src/OldName.kt", "class OldName")
    val newFile = File(tempFolder.root, "src/NewName.kt")

    store.writeDraft(
      oldFile,
      "class OldName { /* unsaved */ }",
      diskLastModified = oldFile.lastModified(),
    )
    assertThat(oldFile.renameTo(newFile)).isTrue()

    store.renameDraft(oldFile, newFile)

    assertThat(store.readDraft(oldFile)).isEqualTo(DraftLoadResult.NotFound)
    val loaded = store.readDraft(newFile)
    assertThat(loaded).isInstanceOf(DraftLoadResult.Valid::class.java)
    assertThat((loaded as DraftLoadResult.Valid).draft.content)
      .isEqualTo("class OldName { /* unsaved */ }")
  }

  @Test
  fun `EditorAutoSavePolicy resolves all autoSave and lifecycle decision paths`() {
    assertThat(
        EditorAutoSavePolicy.resolveCloseAction(isDestroying = false, autoSaveEnabled = false)
      )
      .isEqualTo(UnsavedCloseAction.SHOW_PROMPT)
    assertThat(
        EditorAutoSavePolicy.resolveCloseAction(isDestroying = false, autoSaveEnabled = true)
      )
      .isEqualTo(UnsavedCloseAction.AUTO_SAVE_AND_CLOSE)
    assertThat(EditorAutoSavePolicy.resolveCloseAction(isDestroying = true, autoSaveEnabled = true))
      .isEqualTo(UnsavedCloseAction.PERSIST_DIRECT_ON_DESTROY)
    assertThat(
        EditorAutoSavePolicy.resolveCloseAction(isDestroying = true, autoSaveEnabled = false)
      )
      .isEqualTo(UnsavedCloseAction.PERSIST_DRAFT_ON_DESTROY)

    assertThat(EditorAutoSavePolicy.resolvePauseAction(autoSaveEnabled = true))
      .isEqualTo(PausePersistenceAction.AUTO_SAVE_DIRECT)
    assertThat(EditorAutoSavePolicy.resolvePauseAction(autoSaveEnabled = false))
      .isEqualTo(PausePersistenceAction.SAVE_DRAFT)
  }
}
