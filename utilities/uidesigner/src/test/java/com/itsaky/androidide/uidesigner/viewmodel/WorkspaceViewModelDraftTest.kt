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

package com.itsaky.androidide.uidesigner.viewmodel

import androidx.lifecycle.SavedStateHandle
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.uidesigner.createLayout
import com.itsaky.androidide.uidesigner.createView
import com.itsaky.androidide.uidesigner.requiresActivity
import com.itsaky.androidide.uidesigner.undo.ViewAddedAction
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WorkspaceViewModelDraftTest {

  @Test
  fun `small draft is persisted inline in SavedStateHandle across process recreation`() {
    requiresActivity {
      val savedState = SavedStateHandle()
      val vm = WorkspaceViewModel(savedState)
      val xml = "<LinearLayout xmlns:android=\"http://schemas.android.com/apk/res/android\" />"

      vm.saveDraftXml(this, xml)

      assertThat(vm.hasDraft()).isTrue()
      assertThat(vm.readDraftXml()).isEqualTo(xml)

      // Simulate process recreation by constructing a new ViewModel from the saved state map
      val restoredState =
        SavedStateHandle(savedState.keys().associateWith { savedState.get<Any?>(it) })
      val restoredVm = WorkspaceViewModel(restoredState)
      assertThat(restoredVm.hasDraft()).isTrue()
      assertThat(restoredVm.readDraftXml()).isEqualTo(xml)

      restoredVm.clearDraft()
      assertThat(restoredVm.hasDraft()).isFalse()
      assertThat(restoredVm.readDraftXml()).isNull()
    }
  }

  @Test
  fun `large draft spills to private cache file and is deleted on clearDraft`() {
    requiresActivity {
      val savedState = SavedStateHandle()
      val vm = WorkspaceViewModel(savedState)
      val largeXml =
        "<LinearLayout>" +
          "a".repeat(WorkspaceViewModel.MAX_INLINE_DRAFT_BYTES + 1024) +
          "</LinearLayout>"

      vm.saveDraftXml(this, largeXml)

      val draftDir = File(cacheDir, WorkspaceViewModel.DRAFT_CACHE_DIR_NAME)
      val cacheFiles = draftDir.listFiles().orEmpty()
      assertThat(cacheFiles).isNotEmpty()

      // Simulate process recreation from SavedStateHandle
      val restoredState =
        SavedStateHandle(savedState.keys().associateWith { savedState.get<Any?>(it) })
      val restoredVm = WorkspaceViewModel(restoredState)
      assertThat(restoredVm.hasDraft()).isTrue()
      assertThat(restoredVm.readDraftXml()).isEqualTo(largeXml)

      // Clearing draft deletes the spill cache file
      restoredVm.clearDraft()
      assertThat(restoredVm.hasDraft()).isFalse()
      assertThat(restoredVm.readDraftXml()).isNull()
      assertThat(cacheFiles.all { !it.exists() }).isTrue()
    }
  }

  @Test
  fun `saving small draft after large draft removes stale cache file`() {
    requiresActivity {
      val savedState = SavedStateHandle()
      val vm = WorkspaceViewModel(savedState)
      val largeXml =
        "<LinearLayout>" +
          "b".repeat(WorkspaceViewModel.MAX_INLINE_DRAFT_BYTES + 512) +
          "</LinearLayout>"
      vm.saveDraftXml(this, largeXml)

      val draftDir = File(cacheDir, WorkspaceViewModel.DRAFT_CACHE_DIR_NAME)
      val spilledFiles = draftDir.listFiles().orEmpty().toList()
      assertThat(spilledFiles).isNotEmpty()

      val smallXml = "<FrameLayout />"
      vm.saveDraftXml(this, smallXml)

      assertThat(vm.readDraftXml()).isEqualTo(smallXml)
      assertThat(spilledFiles.all { !it.exists() }).isTrue()
    }
  }

  @Test
  fun `resetUndoManager clears undo and redo stacks and detached view references`() {
    requiresActivity {
      val vm = WorkspaceViewModel(SavedStateHandle())
      val parent = createLayout()
      val child = createView(parent = parent)
      parent.addChild(child)

      vm.view = child
      vm.addAttrMode = true
      vm.undoManager.push(ViewAddedAction(child, parent))
      assertThat(vm.undoManager.canUndo()).isTrue()

      vm.resetUndoManager()

      assertThat(vm.undoManager.canUndo()).isFalse()
      assertThat(vm.undoManager.canRedo()).isFalse()
      assertThat(vm.view).isNull()
      assertThat(vm.selectedAttr).isNull()
      assertThat(vm.addAttrMode).isFalse()
    }
  }
}
