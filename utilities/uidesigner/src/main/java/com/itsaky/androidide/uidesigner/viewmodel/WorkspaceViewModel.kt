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

import android.content.Context
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.itsaky.androidide.uidesigner.models.UiAttribute
import com.itsaky.androidide.uidesigner.undo.UndoManager
import java.io.File
import java.util.UUID
import org.slf4j.LoggerFactory

internal class WorkspaceViewModel
@JvmOverloads
constructor(private val savedStateHandle: SavedStateHandle = SavedStateHandle()) : ViewModel() {
  internal val _drawerOpened = MutableLiveData(false)
  internal val _errTitle = MutableLiveData("")
  internal val _errText = MutableLiveData("")
  internal val _errDetails = MutableLiveData<String?>(null)
  internal val _workspaceScreen = MutableLiveData(SCREEN_WORKSPACE)
  internal val _view = MutableLiveData<com.itsaky.androidide.inflater.IView>(null)
  internal val _selectedAttr = MutableLiveData<UiAttribute>(null)
  internal val _addAttrMode = MutableLiveData(false)
  internal val _undoManager = MutableLiveData(UndoManager())
  internal val _currentDestination = MutableLiveData(0)
  internal val _layoutHasError = MutableLiveData(false)
  private val _file =
    MutableLiveData<File?>().apply {
      savedStateHandle.get<String>(KEY_FILE_PATH)?.let { value = File(it) }
    }

  internal var isExitingCleanly: Boolean = false

  companion object {
    private val log = LoggerFactory.getLogger(WorkspaceViewModel::class.java)

    const val SCREEN_WORKSPACE = 0
    const val SCREEN_ERROR = 1

    internal const val MAX_INLINE_DRAFT_BYTES = 64 * 1024
    internal const val DRAFT_CACHE_DIR_NAME = "uidesigner_drafts"

    private const val KEY_FILE_PATH = "uidesigner.file_path"
    private const val KEY_HAS_DRAFT = "uidesigner.has_draft"
    private const val KEY_DRAFT_XML = "uidesigner.draft_xml"
    private const val KEY_DRAFT_CACHE_PATH = "uidesigner.draft_cache_path"
  }

  val undoManager: UndoManager
    get() = this._undoManager.value!!

  val hasFile: Boolean
    get() = _file.value != null

  val fileOrNull: File?
    get() = _file.value

  var file: File
    get() = _file.value!!
    set(value) {
      _file.value = value
      savedStateHandle[KEY_FILE_PATH] = value.absolutePath
    }

  var drawerOpened: Boolean
    get() = this._drawerOpened.value!!
    set(value) {
      this._drawerOpened.value = value
    }

  var errTitle: String
    get() = _errTitle.value ?: ""
    set(value) {
      _errTitle.value = value
    }

  var errText: String
    get() = _errText.value ?: ""
    set(value) {
      _errText.value = value
      workspaceScreen = SCREEN_ERROR
    }

  var errDetails: String?
    get() = _errDetails.value
    set(value) {
      _errDetails.value = value
    }

  var workspaceScreen: Int
    get() = _workspaceScreen.value ?: SCREEN_WORKSPACE
    set(value) {
      _workspaceScreen.value = value
    }

  var view: com.itsaky.androidide.inflater.IView?
    get() = this._view.value
    set(value) {
      this._view.value = value
    }

  var selectedAttr: UiAttribute?
    get() = this._selectedAttr.value
    set(value) {
      this._selectedAttr.value = value
    }

  var addAttrMode: Boolean
    get() = this._addAttrMode.value ?: false
    set(value) {
      this._addAttrMode.value = value
    }

  var currentDestination: Int
    get() = this._currentDestination.value ?: 0
    set(value) {
      this._currentDestination.value = value
    }

  var layoutHasError: Boolean
    get() = _layoutHasError.value ?: false
    set(value) {
      _layoutHasError.value = value
    }

  fun setWorkspaceError(
    title: String,
    message: String,
    details: String? = null,
    hasError: Boolean = true,
  ) {
    _layoutHasError.value = hasError
    _errTitle.value = title
    _errDetails.value = details?.takeIf { it.isNotBlank() }
    _errText.value = message
    workspaceScreen = SCREEN_ERROR
  }

  fun clearError() {
    _layoutHasError.value = false
    _errTitle.value = ""
    _errText.value = ""
    _errDetails.value = null
  }

  fun resetUndoManager() {
    _undoManager.value?.clear()
    _undoManager.value = UndoManager()
    _view.value = null
    _selectedAttr.value = null
    _addAttrMode.value = false
  }

  fun hasDraft(): Boolean {
    return savedStateHandle.get<Boolean>(KEY_HAS_DRAFT) == true
  }

  fun saveDraftXml(context: Context, xml: String) {
    val bytes = xml.toByteArray(Charsets.UTF_8)
    savedStateHandle[KEY_HAS_DRAFT] = true

    if (bytes.size <= MAX_INLINE_DRAFT_BYTES) {
      deleteDraftCacheFile()
      savedStateHandle[KEY_DRAFT_CACHE_PATH] = null
      savedStateHandle[KEY_DRAFT_XML] = xml
      return
    }

    try {
      val draftDir = File(context.cacheDir, DRAFT_CACHE_DIR_NAME)
      if (!draftDir.exists() && !draftDir.mkdirs()) {
        log.error("Failed to create draft cache directory: {}", draftDir)
        return
      }
      val existingPath = savedStateHandle.get<String>(KEY_DRAFT_CACHE_PATH)
      val cacheFile =
        if (!existingPath.isNullOrBlank()) {
          File(existingPath)
        } else {
          File(draftDir, "draft_${UUID.randomUUID()}.xml")
        }
      cacheFile.writeBytes(bytes)
      savedStateHandle[KEY_DRAFT_CACHE_PATH] = cacheFile.absolutePath
      savedStateHandle[KEY_DRAFT_XML] = null
    } catch (err: Throwable) {
      log.error("Failed to spill XML draft snapshot to private cache file", err)
    }
  }

  fun readDraftXml(): String? {
    if (!hasDraft()) {
      return null
    }

    savedStateHandle.get<String>(KEY_DRAFT_XML)?.let {
      return it
    }

    val cachePath = savedStateHandle.get<String>(KEY_DRAFT_CACHE_PATH) ?: return null
    val cacheFile = File(cachePath)
    if (!cacheFile.exists() || !cacheFile.isFile) {
      return null
    }

    return try {
      cacheFile.readText(Charsets.UTF_8)
    } catch (err: Throwable) {
      log.error("Failed to read XML draft snapshot from private cache file: {}", cacheFile, err)
      null
    }
  }

  fun clearDraft() {
    deleteDraftCacheFile()
    savedStateHandle.remove<Boolean>(KEY_HAS_DRAFT)
    savedStateHandle.remove<String>(KEY_DRAFT_XML)
    savedStateHandle.remove<String>(KEY_DRAFT_CACHE_PATH)
  }

  private fun deleteDraftCacheFile() {
    val cachePath = savedStateHandle.get<String>(KEY_DRAFT_CACHE_PATH) ?: return
    val cacheFile = File(cachePath)
    if (cacheFile.exists() && !cacheFile.delete()) {
      log.warn("Unable to delete XML draft cache file: {}", cacheFile)
    }
  }

  override fun onCleared() {
    super.onCleared()
    deleteDraftCacheFile()
  }

  fun notifyAttrUpdated() {
    val attr = this.selectedAttr ?: return
    val view = this.view ?: return

    if (addAttrMode && attr.value.isNotBlank()) {
      // if we were adding a new attribute, then add the attribute to the view.
      view.addAttribute(attr)
      addAttrMode = false
      selectedAttr = null
      return
    }

    val existing = view.findAttribute(attr.name, attr.namespace?.uri)
    if (existing !is UiAttribute) {
      return
    }

    if (existing.value.isBlank()) {
      // the user left the value field blank, remove the attribute
      view.removeAttribute(existing)
      selectedAttr = null
      return
    }

    if (existing.value == attr.value) {
      // value of the attribute is same as before
      selectedAttr = null
      return
    }

    // the user was updating the value af the attribute, so update it in the view
    view.updateAttribute(existing.copyAttr(view = view, value = attr.value))
    this.selectedAttr = null
  }
}
