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

package com.itsaky.androidide.activities.editor

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup.LayoutParams
import androidx.annotation.DrawableRes
import androidx.appcompat.view.menu.MenuBuilder
import androidx.collection.MutableIntObjectMap
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.GravityCompat
import com.blankj.utilcode.util.ImageUtils
import com.itsaky.androidide.R.string
import com.itsaky.androidide.actions.ActionData
import com.itsaky.androidide.actions.ActionItem.Location.EDITOR_TOOLBAR
import com.itsaky.androidide.actions.ActionsRegistry.Companion.getInstance
import com.itsaky.androidide.actions.FillMenuParams
import com.itsaky.androidide.activities.editor.EditorCloseFlowHelper.CloseDecision
import com.itsaky.androidide.activities.editor.EditorCloseFlowHelper.CloseOutcome
import com.itsaky.androidide.debugger.BreakpointManager
import com.itsaky.androidide.debugger.model.Breakpoint
import com.itsaky.androidide.debugger.model.DebugSessionState
import com.itsaky.androidide.editor.language.treesitter.JavaLanguage
import com.itsaky.androidide.editor.language.treesitter.JsonLanguage
import com.itsaky.androidide.editor.language.treesitter.KotlinLanguage
import com.itsaky.androidide.editor.language.treesitter.LogLanguage
import com.itsaky.androidide.editor.language.treesitter.TSLanguageRegistry
import com.itsaky.androidide.editor.language.treesitter.XMLLanguage
import com.itsaky.androidide.editor.schemes.IDEColorSchemeProvider
import com.itsaky.androidide.editor.ui.BreakpointState
import com.itsaky.androidide.editor.ui.IDEEditor
import com.itsaky.androidide.editor.ui.OnBreakpointToggleListener
import com.itsaky.androidide.eventbus.events.editor.DocumentChangeEvent
import com.itsaky.androidide.eventbus.events.file.FileCreationEvent
import com.itsaky.androidide.eventbus.events.file.FileDeletionEvent
import com.itsaky.androidide.eventbus.events.file.FileRenameEvent
import com.itsaky.androidide.flashbar.Flashbar
import com.itsaky.androidide.interfaces.IEditorHandler
import com.itsaky.androidide.lookup.Lookup
import com.itsaky.androidide.models.FileExtension
import com.itsaky.androidide.models.OpenedFile
import com.itsaky.androidide.models.OpenedFilesCache
import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.models.SaveResult
import com.itsaky.androidide.preferences.internal.EditorPreferences
import com.itsaky.androidide.projects.IProjectManager
import com.itsaky.androidide.projects.internal.ProjectManagerImpl
import com.itsaky.androidide.services.debugger.DebuggerService
import com.itsaky.androidide.services.debugger.IDebuggerService
import com.itsaky.androidide.tasks.executeAsync
import com.itsaky.androidide.ui.CodeEditorView
import com.itsaky.androidide.ui.QuickOpenDialog
import com.itsaky.androidide.utils.DURATION_INDEFINITE
import com.itsaky.androidide.utils.DialogUtils.newThreeButtonDialog
import com.itsaky.androidide.utils.DirtyBufferSnapshot
import com.itsaky.androidide.utils.EditorAutoSavePolicy
import com.itsaky.androidide.utils.EditorDraftStore
import com.itsaky.androidide.utils.EditorPersistenceManager
import com.itsaky.androidide.utils.IntentUtils.openImage
import com.itsaky.androidide.utils.PausePersistenceAction
import com.itsaky.androidide.utils.ProjectFileIndex
import com.itsaky.androidide.utils.UniqueNameBuilder
import com.itsaky.androidide.utils.UnsavedCloseAction
import com.itsaky.androidide.utils.errorIcon
import com.itsaky.androidide.utils.flashSuccess
import com.itsaky.androidide.utils.flashbarBuilder
import com.itsaky.androidide.utils.showOnUiThread
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.collections.set
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * Base class for EditorActivity. Handles logic for working with file editors.
 *
 * @author Akash Yadav
 */
open class EditorHandlerActivity : ProjectHandlerActivity(), IEditorHandler {

  protected val isOpenedFilesSaved = AtomicBoolean(false)
  private var saveErrorFlashbar: Flashbar? = null
  private val draftDebounceJobs = ConcurrentHashMap<String, Job>()

  companion object {
    private const val DRAFT_DEBOUNCE_DELAY_MS = 1500L
  }

  private var debuggerSnapshotJob: kotlinx.coroutines.Job? = null
  private val breakpointObserver =
    object : BreakpointManager.BreakpointObserver {
      override fun onBreakpointsChanged(filePath: String, breakpoints: List<Breakpoint>) {
        runOnUiThread {
          val targetFile = File(filePath)
          val editorView = getEditorForFile(targetFile) ?: return@runOnUiThread
          val markerMap =
            breakpoints.associate { bp ->
              val state =
                when {
                  !bp.enabled -> BreakpointState.DISABLED
                  bp.verified -> BreakpointState.VERIFIED
                  else -> BreakpointState.UNVERIFIED
                }
              (bp.lineNumber - 1).coerceAtLeast(0) to state
            }
          editorView.editor?.setBreakpoints(markerMap)
        }
      }
    }

  override fun doOpenFile(file: File, selection: Range?) {
    openFileAndSelect(file, selection)
  }

  override fun doCloseAll(runAfter: () -> Unit) {
    closeAll(runAfter)
  }

  override fun doShowQuickOpenDialog() {
    showQuickOpenDialog()
  }

  fun showQuickOpenDialog() {
    val projectDir =
      try {
        IProjectManager.getInstance().projectDir
      } catch (_: Throwable) {
        null
      } ?: return

    if (!projectDir.exists() || !projectDir.isDirectory) {
      return
    }

    val openedFilePaths = editorViewModel.getOpenedFiles().mapTo(HashSet()) { it.absolutePath }
    val recentFilePaths = editorViewModel.getRecentFiles()

    QuickOpenDialog.show(
      activity = this,
      projectDir = projectDir,
      fileCache = editorViewModel.projectFileCache,
      openedFiles = openedFilePaths,
      recentFiles = recentFilePaths,
      onFileSelected = { file -> openFile(file) },
    )
  }

  override fun provideCurrentEditor(): CodeEditorView? {
    return getCurrentEditor()
  }

  override fun provideEditorAt(index: Int): CodeEditorView? {
    return getEditorAtIndex(index)
  }

  override fun preDestroy() {
    saveErrorFlashbar?.dismiss()
    saveErrorFlashbar = null
    debuggerSnapshotJob?.cancel()
    debuggerSnapshotJob = null
    Lookup.getDefault()
      .lookup(IDebuggerService.KEY_DEBUGGER_SERVICE)
      ?.breakpointManager
      ?.removeObserver(breakpointObserver)
    super.preDestroy()
    TSLanguageRegistry.instance.destroy()
    editorViewModel.removeAllFiles()
  }

  override fun onDebuggerServiceConnected(service: DebuggerService) {
    super.onDebuggerServiceConnected(service)
    service.breakpointManager.addObserver(breakpointObserver)
    syncAllOpenEditorBreakpoints(service.breakpointManager)

    debuggerSnapshotJob?.cancel()
    debuggerSnapshotJob =
      editorActivityScope.launch {
        service.sessionSnapshot.collect { snapshot ->
          withContext(Dispatchers.Main) {
            if (
              snapshot.state == DebugSessionState.PAUSED &&
                !snapshot.pausedFilePath.isNullOrBlank() &&
                snapshot.pausedLineNumber != null &&
                snapshot.pausedLineNumber > 0
            ) {
              val pausedFile = File(snapshot.pausedFilePath)
              val zeroLine = (snapshot.pausedLineNumber - 1).coerceAtLeast(0)
              clearPausedLineInAllEditors()
              if (pausedFile.exists()) {
                val pos = Position(zeroLine, 0)
                openFileAndSelect(pausedFile, Range(pos, pos))
                getEditorForFile(pausedFile)?.editor?.setPausedLine(zeroLine)
              }
              content.bottomSheet.showDebuggerTab()
            } else {
              clearPausedLineInAllEditors()
            }
          }
        }
      }
  }

  private fun clearPausedLineInAllEditors() {
    for (i in 0 until editorViewModel.getOpenedFileCount()) {
      getEditorAtIndex(i)?.editor?.clearPausedLine()
    }
  }

  private fun syncAllOpenEditorBreakpoints(manager: BreakpointManager) {
    for (i in 0 until editorViewModel.getOpenedFileCount()) {
      val editorView = getEditorAtIndex(i) ?: continue
      val f = editorView.file ?: continue
      editorView.editor?.setBreakpoints(manager.getEditorBreakpointMap(f))
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    mBuildEventListener.setActivity(this)
    super.onCreate(savedInstanceState)

    editorViewModel._displayedFile.observe(this) {
      this.content.editorContainer.displayedChild = it
    }
    editorViewModel._startDrawerOpened.observe(this) { opened ->
      this.binding.editorDrawerLayout.apply {
        if (opened) openDrawer(GravityCompat.START) else closeDrawer(GravityCompat.START)
      }
    }

    editorViewModel._filesModified.observe(this) { invalidateOptionsMenu() }
    editorViewModel._filesSaving.observe(this) { invalidateOptionsMenu() }

    editorViewModel.observeFiles(this) {
      // rewrite the cached files index if there are any opened files
      val currentFile =
        getCurrentEditor()?.editor?.file?.absolutePath
          ?: run {
            editorViewModel.writeOpenedFiles(null)
            editorViewModel.openedFilesCache = null
            return@observeFiles
          }
      getOpenedFiles().also {
        val cache = OpenedFilesCache(currentFile, it)
        editorViewModel.writeOpenedFiles(cache)
        editorViewModel.openedFilesCache = cache
      }
    }

    executeAsync {
      TSLanguageRegistry.instance.register(JavaLanguage.TS_TYPE, JavaLanguage.FACTORY)
      TSLanguageRegistry.instance.register(KotlinLanguage.TS_TYPE_KT, KotlinLanguage.FACTORY)
      TSLanguageRegistry.instance.register(KotlinLanguage.TS_TYPE_KTS, KotlinLanguage.FACTORY)
      TSLanguageRegistry.instance.register(LogLanguage.TS_TYPE, LogLanguage.FACTORY)
      TSLanguageRegistry.instance.register(JsonLanguage.TS_TYPE, JsonLanguage.FACTORY)
      TSLanguageRegistry.instance.register(XMLLanguage.TS_TYPE, XMLLanguage.FACTORY)
      IDEColorSchemeProvider.initIfNeeded()
    }
  }

  override fun onPause() {
    super.onPause()

    // Flush dirty buffers on pause via an application-scoped job so activity teardown
    // does not cancel in-flight writes.
    persistDirtyBuffersOnPause()

    // if the user manually closes the project, this will be true
    // in this case, don't overwrite the already saved cache
    if (!isOpenedFilesSaved.get()) {
      saveOpenedFiles()
    }
  }

  override fun onResume() {
    super.onResume()
    isOpenedFilesSaved.set(false)
  }

  override fun saveOpenedFiles() {
    writeOpenedFilesCache(getOpenedFiles(), getCurrentEditor()?.editor?.file)
  }

  private fun writeOpenedFilesCache(openedFiles: List<OpenedFile>, selectedFile: File?) {
    if (selectedFile == null || openedFiles.isEmpty()) {
      editorViewModel.writeOpenedFiles(null)
      editorViewModel.openedFilesCache = null
      log.debug("[onPause] No opened files. Opened files cache reset to null.")
      isOpenedFilesSaved.set(true)
      return
    }

    val cache = OpenedFilesCache(selectedFile = selectedFile.absolutePath, allFiles = openedFiles)

    editorViewModel.writeOpenedFiles(cache)
    editorViewModel.openedFilesCache = if (!isDestroying) cache else null
    log.debug("[onPause] Opened files cache reset to {}", editorViewModel.openedFilesCache)
    isOpenedFilesSaved.set(true)
  }

  override fun onStart() {
    super.onStart()

    try {
      editorViewModel.getOrReadOpenedFilesCache(this::onReadOpenedFilesCache)
      editorViewModel.openedFilesCache = null
    } catch (err: Throwable) {
      log.error("Failed to reopen recently opened files", err)
    }
  }

  private fun onReadOpenedFilesCache(cache: OpenedFilesCache?) {
    if (cache == null) {
      openStartupEntryFileIfNeeded()
      return
    }
    cache.allFiles.forEach { file -> openFile(File(file.filePath), file.selection) }
    openFile(File(cache.selectedFile))
  }

  private fun openStartupEntryFileIfNeeded() {
    if (editorViewModel.getOpenedFileCount() > 0) {
      return
    }

    val projectDir =
      try {
        IProjectManager.getInstance().projectDir
      } catch (_: Throwable) {
        null
      } ?: return

    if (!projectDir.exists() || !projectDir.isDirectory) {
      return
    }

    val projectDirPath = projectDir.absolutePath
    if (!editorViewModel.shouldAttemptEntryFileOpen(projectDirPath)) {
      return
    }
    editorViewModel.markEntryFileOpenAttempted(projectDirPath)

    editorActivityScope.launch(Dispatchers.IO) {
      val entryFile = ProjectFileIndex.findEntryFile(projectDir) ?: return@launch
      withContext(Dispatchers.Main) {
        if (
          !isFinishing && !isDestroyed && !isDestroying && editorViewModel.getOpenedFileCount() == 0
        ) {
          openFile(entryFile)
        }
      }
    }
  }

  override fun onPrepareOptionsMenu(menu: Menu): Boolean {
    prepareOptionsMenu(menu)
    return true
  }

  @SuppressLint("RestrictedApi")
  override fun onCreateOptionsMenu(menu: Menu): Boolean {
    if (menu is MenuBuilder) {
      menu.setOptionalIconsVisible(true)
    }

    val data = createToolbarActionData()
    getInstance().fillMenu(FillMenuParams(data, EDITOR_TOOLBAR, menu))
    return true
  }

  open fun prepareOptionsMenu(menu: Menu) {
    val data = createToolbarActionData()
    val actions = getInstance().getActions(EDITOR_TOOLBAR)
    actions.forEach { (_, action) ->
      menu.findItem(action.itemId)?.let { item ->
        action.prepare(data)

        item.isVisible = action.visible
        item.isEnabled = action.enabled
        item.title = action.label

        item.icon =
          action.icon?.apply {
            colorFilter = action.createColorFilter(data)
            alpha = if (action.enabled) 255 else 76
          }

        var showAsAction = action.getShowAsActionFlags(data)
        if (showAsAction == -1) {
          showAsAction =
            if (action.icon != null) {
              MenuItem.SHOW_AS_ACTION_IF_ROOM
            } else {
              MenuItem.SHOW_AS_ACTION_NEVER
            }
        }

        if (!action.enabled) {
          showAsAction = MenuItem.SHOW_AS_ACTION_NEVER
        }

        item.setShowAsAction(showAsAction)

        action.createActionView(data)?.let { item.actionView = it }
      }
    }
    content.editorToolbar.updateMenuDisplay()
  }

  private fun createToolbarActionData(): ActionData {
    val data = ActionData()
    val currentEditor = getCurrentEditor()

    data.put(Context::class.java, this)
    data.put(CodeEditorView::class.java, currentEditor)

    if (currentEditor != null) {
      data.put(IDEEditor::class.java, currentEditor.editor)
      data.put(File::class.java, currentEditor.file)
    }
    return data
  }

  override fun getCurrentEditor(): CodeEditorView? {
    return if (editorViewModel.getCurrentFileIndex() != -1) {
      getEditorAtIndex(editorViewModel.getCurrentFileIndex())
    } else null
  }

  override fun getEditorAtIndex(index: Int): CodeEditorView? {
    return _binding?.content?.editorContainer?.getChildAt(index) as CodeEditorView?
  }

  override fun openFileAndSelect(file: File, selection: Range?) {
    openFile(file, selection)

    getEditorForFile(file)?.editor?.also { editor ->
      editor.postInLifecycle {
        if (selection == null) {
          editor.setSelection(0, 0)
          return@postInLifecycle
        }

        editor.validateRange(selection)
        editor.setSelection(selection)
      }
    }
  }

  override fun openFile(file: File, selection: Range?): CodeEditorView? {
    val range = selection ?: Range.NONE
    if (ImageUtils.isImage(file)) {
      openImage(this, file)
      return null
    }

    val index = openFileAndGetIndex(file, range)
    val tab = content.tabs.getTabAt(index)
    if (tab != null && index >= 0 && !tab.isSelected) {
      tab.select()
    }

    if (index >= 0) {
      editorViewModel.recordRecentFile(file)
    }

    editorViewModel.startDrawerOpened = false
    editorViewModel.displayedFileIndex = index

    return try {
      getEditorAtIndex(index)
    } catch (th: Throwable) {
      log.error("Unable to get editor fragment at opened file index {}", index, th)
      null
    }
  }

  override fun openFileAndGetIndex(file: File, selection: Range?): Int {
    val openedFileIndex = findIndexOfEditorByFile(file)
    if (openedFileIndex != -1) {
      return openedFileIndex
    }

    if (!file.exists()) {
      return -1
    }

    val position = editorViewModel.getOpenedFileCount()

    log.info("Opening file at index {} file:{}", position, file)

    val editor = CodeEditorView(this, file, selection!!)
    editor.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    editor.editor?.apply {
      onBreakpointToggleListener = OnBreakpointToggleListener { bpFile, zeroBasedLine ->
        val debuggerService = Lookup.getDefault().lookup(IDebuggerService.KEY_DEBUGGER_SERVICE)
        if (debuggerService != null) {
          debuggerService.breakpointManager.toggleBreakpoint(bpFile, zeroBasedLine + 1)
        } else {
          toggleBreakpoint(zeroBasedLine)
        }
      }
      Lookup.getDefault()
        .lookup(IDebuggerService.KEY_DEBUGGER_SERVICE)
        ?.breakpointManager
        ?.getEditorBreakpointMap(file)
        ?.let { setBreakpoints(it) }
    }

    content.editorContainer.addView(editor)
    content.tabs.addTab(content.tabs.newTab())

    editorViewModel.addFile(file)
    editorViewModel.setCurrentFile(position, file)

    updateTabs()

    return position
  }

  override fun getEditorForFile(file: File): CodeEditorView? {
    for (i in 0 until editorViewModel.getOpenedFileCount()) {
      val editor = content.editorContainer.getChildAt(i) as? CodeEditorView
      if (file == editor?.file) return editor
    }
    return null
  }

  override fun findIndexOfEditorByFile(file: File?): Int {
    if (file == null) {
      log.error("Cannot find index of a null file.")
      return -1
    }

    for (i in 0 until editorViewModel.getOpenedFileCount()) {
      val opened: File = editorViewModel.getOpenedFile(i)
      if (opened == file) {
        return i
      }
    }

    return -1
  }

  override fun saveAllAsync(
    notify: Boolean,
    requestSync: Boolean,
    processResources: Boolean,
    progressConsumer: ((Int, Int) -> Unit)?,
    runAfter: (() -> Unit)?,
  ) {
    editorActivityScope.launch {
      saveAll(notify, requestSync, processResources, progressConsumer)
      runAfter?.invoke()
    }
  }

  override suspend fun saveAll(
    notify: Boolean,
    requestSync: Boolean,
    processResources: Boolean,
    progressConsumer: ((Int, Int) -> Unit)?,
  ): Boolean {
    val result = saveAllResult(progressConsumer)

    // don't bother to switch the context if we don't need to
    if (notify || (result.gradleSaved && requestSync)) {
      withContext(Dispatchers.Main) {
        if (notify) {
          if (result.hasFailures()) {
            showSaveFailureBanner(result)
          } else {
            dismissSaveFailureBanner()
            flashSuccess(string.all_saved)
          }
        }

        if (result.gradleSaved && requestSync) {
          editorViewModel.isSyncNeeded = true
        }
      }
    }

    if (processResources) {
      ProjectManagerImpl.getInstance().generateSources()
    }

    return result.gradleSaved
  }

  internal fun showSaveFailureBanner(result: SaveResult, onRetry: (() -> Unit)? = null) {
    if (!result.hasFailures()) {
      return
    }

    dismissSaveFailureBanner()

    val failedFiles = result.failedFiles.map { it.file }
    val failedList =
      EditorCloseFlowHelper.formatFileList(
        files = failedFiles,
        projectDir = currentProjectDirOrNull(),
        separator = ", ",
      )

    saveErrorFlashbar =
      flashbarBuilder(duration = DURATION_INDEFINITE)
        .errorIcon()
        .message(getString(string.msg_save_failed_files, failedList))
        .positiveActionText(string.retry)
        .positiveActionTapListener { bar ->
          bar.dismiss()
          if (onRetry != null) {
            onRetry()
          } else {
            saveAllAsync(notify = true)
          }
        }
        .negativeActionText(string.btn_close)
        .negativeActionTapListener(Flashbar::dismiss)
        .build()

    saveErrorFlashbar?.showOnUiThread()
  }

  internal fun dismissSaveFailureBanner() {
    saveErrorFlashbar?.dismiss()
    saveErrorFlashbar = null
  }

  private fun currentProjectDirOrNull(): File? {
    return try {
      ProjectManagerImpl.getInstance().projectDir
    } catch (_: Throwable) {
      null
    }
  }

  override suspend fun saveAllResult(progressConsumer: ((Int, Int) -> Unit)?): SaveResult {
    return performFileSave {
      val result = SaveResult()
      for (i in 0 until editorViewModel.getOpenedFileCount()) {
        saveResultInternal(i, result)
        progressConsumer?.invoke(i + 1, editorViewModel.getOpenedFileCount())
      }

      return@performFileSave result
    }
  }

  override suspend fun saveResult(index: Int, result: SaveResult) {
    performFileSave { saveResultInternal(index, result) }
  }

  private suspend fun saveEditorsResult(editors: List<CodeEditorView?>): SaveResult {
    return performFileSave {
      val result = SaveResult()
      for (editor in editors) {
        val file = editor?.file ?: continue
        cancelDebouncedDraftJob(file)
        val index = findIndexOfEditorByFile(file)
        if (index != -1) {
          saveResultInternal(index, result)
        }
      }
      return@performFileSave result
    }
  }

  private suspend fun saveResultInternal(index: Int, result: SaveResult): Boolean {
    if (index < 0 || index >= editorViewModel.getOpenedFileCount()) {
      return false
    }

    val frag = getEditorAtIndex(index) ?: return false
    val file = frag.file ?: return false
    val fileName = file.name

    run {
      // Must be called before frag.saveFile()
      // Otherwise, it'll always return false
      val modified = frag.isModified
      when (val outcome = frag.saveFile()) {
        is CodeEditorView.SaveFileResult.Failed -> {
          result.addFailedFile(outcome.file ?: file, outcome.error)
          return false
        }
        is CodeEditorView.SaveFileResult.Unmodified -> {
          return false
        }
        is CodeEditorView.SaveFileResult.Saved -> {
          val isGradle = fileName.endsWith(".gradle") || fileName.endsWith(".gradle.kts")
          val isXml: Boolean = fileName.endsWith(".xml")
          if (!result.gradleSaved) {
            result.gradleSaved = modified && isGradle
          }

          if (!result.xmlSaved) {
            result.xmlSaved = modified && isXml
          }
        }
      }
    }

    val hasUnsaved = hasUnsavedFiles()

    withContext(Dispatchers.Main) {
      editorViewModel.areFilesModified = hasUnsaved

      // set tab as unmodified
      val tab = content.tabs.getTabAt(index) ?: return@withContext
      if (tab.text!!.startsWith('*')) {
        tab.text = tab.text!!.substring(startIndex = 1)
      }
    }

    return true
  }

  private fun hasUnsavedFiles() =
    editorViewModel.getOpenedFiles().any { file -> getEditorForFile(file)?.isModified == true }

  private suspend inline fun <T : Any?> performFileSave(crossinline action: suspend () -> T): T {
    setFilesSaving(true)
    try {
      return action()
    } finally {
      setFilesSaving(false)
    }
  }

  private suspend fun setFilesSaving(saving: Boolean) {
    withContext(Dispatchers.Main.immediate) { editorViewModel.areFilesSaving = saving }
  }

  override fun areFilesModified(): Boolean {
    return editorViewModel.areFilesModified
  }

  override fun areFilesSaving(): Boolean {
    return editorViewModel.areFilesSaving
  }

  override fun closeFile(index: Int, runAfter: () -> Unit) {
    if (index < 0 || index >= editorViewModel.getOpenedFileCount()) {
      log.error("Invalid file index. Cannot close.")
      return
    }

    val opened = editorViewModel.getOpenedFile(index)
    log.info("Closing file: {}", opened)

    val editor = getEditorAtIndex(index)
    if (editor?.isModified == true) {
      log.info("File has been modified: {}", opened)
      notifyFilesUnsaved(listOf(editor)) {
        val currentIndex = findIndexOfEditorByFile(opened)
        if (currentIndex != -1) {
          closeFileInternal(currentIndex, runAfter)
        } else {
          runAfter()
        }
      }
      return
    }

    closeFileInternal(index, runAfter)
  }

  private fun closeFileInternal(index: Int, runAfter: () -> Unit) {
    if (index < 0 || index >= editorViewModel.getOpenedFileCount()) {
      log.error("Invalid file index. Cannot close.")
      return
    }

    val opened = editorViewModel.getOpenedFile(index)
    cancelDebouncedDraftJob(opened)

    val editor = getEditorAtIndex(index)
    editor?.close() ?: run { log.error("Cannot save file before close. Editor instance is null") }

    editorViewModel.removeFile(index)
    content.apply {
      tabs.removeTabAt(index)
      editorContainer.removeViewAt(index)
    }

    editorViewModel.areFilesModified = hasUnsavedFiles()

    updateTabs()
    runAfter()
  }

  override fun closeOthers() {
    if (editorViewModel.getOpenedFileCount() == 0) {
      return
    }

    val unsavedFiles =
      editorViewModel.getOpenedFiles().map(::getEditorForFile).filter {
        it != null && it.isModified
      }

    if (unsavedFiles.isNotEmpty()) {
      notifyFilesUnsaved(unsavedFiles) { closeOthersInternal() }
      return
    }

    closeOthersInternal()
  }

  private fun closeOthersInternal() {
    if (editorViewModel.getOpenedFileCount() <= 1) {
      return
    }

    val file = editorViewModel.getCurrentFile()
    var index = 0

    // keep closing the file at index 0
    // if openedFiles[0] == file, then keep closing files at index 1
    while (editorViewModel.getOpenedFileCount() > 1) {
      val editor = getEditorAtIndex(index)

      if (editor == null) {
        log.error("Unable to save file at index {}", index)
        break
      }

      // Index of files changes as we keep close files
      // So we compare the files instead of index
      if (file != editor.file) {
        closeFileInternal(index) {}
      } else {
        index = 1
      }
    }
  }

  override fun getUnsavedEditors(): List<CodeEditorView> {
    return editorViewModel.getOpenedFiles().mapNotNull(this::getEditorForFile).filter {
      it.isModified
    }
  }

  override fun confirmUnsavedProjectClose(
    unsavedEditors: List<CodeEditorView>,
    onConfirmClose: () -> Unit,
  ) {
    val relativePaths =
      EditorCloseFlowHelper.formatFileList(
        files = unsavedEditors.mapNotNull { it.file },
        projectDir = currentProjectDirOrNull(),
      )
    notifyFilesUnsaved(
      unsavedEditors = unsavedEditors,
      title = getString(string.title_confirm_project_close),
      message = getString(string.msg_confirm_project_close_unsaved, relativePaths),
      invokeAfter = onConfirmClose,
    )
  }

  override fun closeAll(runAfter: () -> Unit) {
    val unsavedFiles = getUnsavedEditors()

    if (unsavedFiles.isNotEmpty()) {
      // There are unsaved files
      notifyFilesUnsaved(unsavedFiles) { closeAllInternal(runAfter) }
      return
    }

    closeAllInternal(runAfter)
  }

  private fun closeAllInternal(runAfter: () -> Unit) {
    val count = editorViewModel.getOpenedFileCount()
    for (file in editorViewModel.getOpenedFiles()) {
      cancelDebouncedDraftJob(file)
    }

    // Close all files one by one
    for (i in 0 until count) {
      getEditorAtIndex(i)?.close() ?: run { log.error("Unable to close file at index {}", i) }
    }

    editorViewModel.removeAllFiles()
    content.apply {
      tabs.removeAllTabs()
      tabs.requestLayout()
      editorContainer.removeAllViews()
    }

    editorViewModel.areFilesModified = false

    runAfter()
  }

  private fun flushDirtyEditorsOnDestroy(unsavedEditors: List<CodeEditorView?>) {
    for (editor in unsavedEditors) {
      if (editor == null) continue
      val outcome = editor.flushToDisk()
      if (outcome is CodeEditorView.SaveFileResult.Failed) {
        log.error(
          "Failed to flush dirty file during destroy: {}",
          outcome.file?.absolutePath ?: editor.file?.absolutePath,
          outcome.error,
        )
      }
    }
    editorViewModel.areFilesModified = hasUnsavedFiles()
  }

  override fun getOpenedFiles() =
    editorViewModel.getOpenedFiles().mapNotNull {
      val editor = getEditorForFile(it)?.editor ?: return@mapNotNull null
      OpenedFile(it.absolutePath, editor.cursorLSPRange)
    }

  private fun notifyFilesUnsaved(
    unsavedEditors: List<CodeEditorView?>,
    title: String = getString(string.title_files_unsaved),
    message: String? = null,
    invokeAfter: () -> Unit,
  ) {
    val targetEditors = unsavedEditors.filterNotNull()
    when (EditorAutoSavePolicy.resolveCloseAction(isDestroying, EditorPreferences.autoSave)) {
      UnsavedCloseAction.PERSIST_DIRECT_ON_DESTROY -> {
        persistSnapshotsForEditors(targetEditors, writeDirectly = true)
        invokeAfter()
        return
      }
      UnsavedCloseAction.PERSIST_DRAFT_ON_DESTROY -> {
        if (getDraftStoreOrNull() != null) {
          persistSnapshotsForEditors(targetEditors, writeDirectly = false)
        } else {
          flushDirtyEditorsOnDestroy(targetEditors)
        }
        invokeAfter()
        return
      }
      UnsavedCloseAction.AUTO_SAVE_AND_CLOSE -> {
        editorActivityScope.launch {
          val result = saveEditorsResult(targetEditors)
          withContext(Dispatchers.Main) {
            if (result.gradleSaved) {
              editorViewModel.isSyncNeeded = true
            }
            if (!result.hasFailures()) {
              dismissSaveFailureBanner()
              invokeAfter()
            } else {
              showSaveFailureBanner(result) {
                notifyFilesUnsaved(targetEditors, title, message, invokeAfter)
              }
            }
          }
        }
        return
      }
      UnsavedCloseAction.SHOW_PROMPT -> {
        // Show confirmation dialog below
      }
    }

    val dialogMessage =
      message
        ?: run {
          val relativePaths =
            EditorCloseFlowHelper.formatFileList(
              files = targetEditors.mapNotNull { it.file },
              projectDir = currentProjectDirOrNull(),
            )
          getString(string.msg_files_unsaved, relativePaths)
        }
    val builder =
      newThreeButtonDialog(
        context = this,
        title = title,
        message = dialogMessage,
        positiveText = getString(string.save_and_close),
        negativeText = getString(string.discard_changes),
        neutralText = getString(android.R.string.cancel),
        positiveClickListener = { dialog, _ ->
          dialog.dismiss()
          editorActivityScope.launch {
            val outcome =
              EditorCloseFlowHelper.executeCloseDecision(
                decision = CloseDecision.SAVE_AND_CLOSE,
                saveAction = { saveEditorsResult(targetEditors) },
                discardAction = {},
              )

            withContext(Dispatchers.Main) {
              when (outcome) {
                is CloseOutcome.ProceedClose -> {
                  dismissSaveFailureBanner()
                  flashSuccess(string.all_saved)
                  invokeAfter()
                }
                is CloseOutcome.HaltedOnSaveFailure -> {
                  showSaveFailureBanner(outcome.saveResult) {
                    notifyFilesUnsaved(targetEditors, title, dialogMessage, invokeAfter)
                  }
                }
                is CloseOutcome.Cancelled -> Unit
              }
            }
          }
        },
        negativeClickListener = { dialog, _ ->
          dialog.dismiss()
          val draftStore = getDraftStoreOrNull()
          // Delete any crash-recovery drafts for explicitly discarded files, then close them
          for (editor in targetEditors) {
            editor.file?.let { file ->
              cancelDebouncedDraftJob(file)
              EditorPersistenceManager.instance.deleteDraftAsync(file, draftStore)
            }
            editor.markAsSaved()
          }
          editorViewModel.areFilesModified = hasUnsavedFiles()
          invokeAfter()
        },
        neutralClickListener = { dialog, _ -> dialog.dismiss() },
      )
    builder.show()
  }

  private fun persistDirtyBuffersOnPause() {
    val dirtyEditors =
      editorViewModel.getOpenedFiles().mapNotNull(::getEditorForFile).filter { it.isModified }

    if (dirtyEditors.isEmpty()) {
      return
    }

    val writeDirectly =
      EditorAutoSavePolicy.resolvePauseAction(EditorPreferences.autoSave) ==
        PausePersistenceAction.AUTO_SAVE_DIRECT
    persistSnapshotsForEditors(dirtyEditors, writeDirectly = writeDirectly)
  }

  private fun persistSnapshotsForEditors(editors: List<CodeEditorView>, writeDirectly: Boolean) {
    val snapshots =
      editors.mapNotNull { editor ->
        if (!editor.isModified) return@mapNotNull null
        editor.file?.let(::cancelDebouncedDraftJob)
        editor.snapshotForPersistence()
      }

    if (snapshots.isEmpty()) {
      return
    }

    val draftStore = getDraftStoreOrNull()
    EditorPersistenceManager.instance.persistSnapshotsAsync(
      snapshots = snapshots,
      draftStore = draftStore,
      writeDirectly = writeDirectly,
      onFilePersisted = { snapshot, savedLastModified ->
        if (!isDestroying && !isDestroyed) {
          runOnUiThread {
            if (isDestroying || isDestroyed || _binding == null) {
              return@runOnUiThread
            }
            onBackgroundAutoSaveCompleted(snapshot, savedLastModified)
          }
        }
      },
    )
  }

  private fun onBackgroundAutoSaveCompleted(
    snapshot: DirtyBufferSnapshot,
    savedLastModified: Long,
  ) {
    val index = findIndexOfEditorByFile(snapshot.file)
    if (index == -1) {
      return
    }

    val editor = getEditorAtIndex(index) ?: return
    if (editor.editRevision != snapshot.editRevision) {
      // Buffer was edited again after the snapshot was taken; keep modified state.
      return
    }

    editor.baseDiskLastModified = savedLastModified
    editor.markUnmodified()
    editorViewModel.areFilesModified = hasUnsavedFiles()

    val tab = content.tabs.getTabAt(index)
    val tabText = tab?.text
    if (tabText != null && tabText.startsWith('*')) {
      tab.text = tabText.substring(startIndex = 1)
    }

    val fileName = snapshot.file.name
    if (fileName.endsWith(".gradle") || fileName.endsWith(".gradle.kts")) {
      editorViewModel.isSyncNeeded = true
    }
  }

  private fun scheduleDebouncedDraftSave(file: File) {
    val path = file.absolutePath
    draftDebounceJobs[path]?.cancel()
    val job =
      editorActivityScope.launch {
        delay(DRAFT_DEBOUNCE_DELAY_MS)
        val snapshot =
          withContext(Dispatchers.Main) {
            if (isDestroying || isDestroyed || _binding == null) {
              return@withContext null
            }
            val editor = getEditorForFile(file) ?: return@withContext null
            if (!editor.isModified) {
              return@withContext null
            }
            editor.snapshotForPersistence()
          } ?: return@launch

        EditorPersistenceManager.instance.persistSnapshotsAsync(
          snapshots = listOf(snapshot),
          draftStore = getDraftStoreOrNull(),
          writeDirectly = false,
        )
      }
    draftDebounceJobs[path] = job
  }

  private fun cancelDebouncedDraftJob(file: File) {
    draftDebounceJobs.remove(file.absolutePath)?.cancel()
  }

  private fun getDraftStoreOrNull(): EditorDraftStore? {
    return runCatching { editorViewModel.getDraftStore() }.getOrNull()
  }

  internal fun onDraftRestored(file: File) {
    editorViewModel.areFilesModified = true
    val index = findIndexOfEditorByFile(file)
    if (index != -1) {
      val tab = content.tabs.getTabAt(index)
      if (tab != null && tab.text?.startsWith('*') != true) {
        tab.text = "*${tab.text}"
      }
    }
    invalidateOptionsMenu()
  }

  @Suppress("UNUSED_PARAMETER")
  @Subscribe(threadMode = ThreadMode.MAIN)
  fun onFileCreated(event: FileCreationEvent) {
    editorViewModel.projectFileCache.invalidate()
  }

  @Subscribe(threadMode = ThreadMode.MAIN)
  fun onFileDeleted(event: FileDeletionEvent) {
    editorViewModel.projectFileCache.invalidate()
    editorViewModel.onFileDeletedInRecents(event.file)
  }

  @Subscribe(threadMode = ThreadMode.MAIN)
  fun onFileRenamed(event: FileRenameEvent) {
    editorViewModel.projectFileCache.invalidate()
    editorViewModel.onFileRenamedInRecents(event.file, event.newFile)

    val index = findIndexOfEditorByFile(event.file)
    if (index < 0 || index >= content.tabs.tabCount) {
      return
    }

    cancelDebouncedDraftJob(event.file)
    EditorPersistenceManager.instance.renameDraftAsync(
      event.file,
      event.newFile,
      getDraftStoreOrNull(),
    )

    val editor = getEditorAtIndex(index) ?: return
    editorViewModel.updateFile(index, event.newFile)
    editor.updateFile(event.newFile)

    updateTabs()
  }

  @Subscribe(threadMode = ThreadMode.MAIN)
  fun onDocumentChange(event: DocumentChangeEvent) {
    // update content modification status
    editorViewModel.areFilesModified = true

    val file = event.file.toFile()
    val index = findIndexOfEditorByFile(file)
    if (index == -1) {
      return
    }

    getEditorAtIndex(index)?.incrementEditRevision()
    scheduleDebouncedDraftSave(file)

    val tab = content.tabs.getTabAt(index) ?: return
    if (tab.text?.startsWith('*') != true) {
      // mark as modified
      tab.text = "*${tab.text}"
    }
  }

  private fun updateTabs() {
    editorActivityScope.launch {
      val files = editorViewModel.getOpenedFiles()
      val dupliCount = mutableMapOf<String, Int>()
      val names = MutableIntObjectMap<Pair<String, @DrawableRes Int>>()
      val nameBuilder = UniqueNameBuilder<File>("", File.separator)

      files.forEach {
        var count = dupliCount[it.name] ?: 0
        dupliCount[it.name] = ++count
        nameBuilder.addPath(it, it.path)
      }

      for (index in 0 until content.tabs.tabCount) {
        val file = files.getOrNull(index) ?: continue
        val count = dupliCount[file.name] ?: 0

        val isModified = getEditorAtIndex(index)?.isModified ?: false
        var name = if (count > 1) nameBuilder.getShortPath(file) else file.name
        if (isModified) {
          name = "*${name}"
        }

        names[index] = name to FileExtension.Factory.forFile(file).icon
      }

      withContext(Dispatchers.Main) {
        names.forEach { index, (name, iconId) ->
          val tab = content.tabs.getTabAt(index) ?: return@forEach
          tab.icon = ResourcesCompat.getDrawable(resources, iconId, theme)
          tab.text = name
        }
      }
    }
  }
}
