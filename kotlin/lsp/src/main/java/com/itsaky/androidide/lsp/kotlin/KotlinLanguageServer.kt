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

package com.itsaky.androidide.lsp.kotlin

import androidx.annotation.RestrictTo
import com.itsaky.androidide.eventbus.events.editor.DocumentChangeEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentCloseEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentOpenEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentSelectedEvent
import com.itsaky.androidide.lsp.api.ILanguageClient
import com.itsaky.androidide.lsp.api.ILanguageServer
import com.itsaky.androidide.lsp.api.IServerSettings
import com.itsaky.androidide.lsp.kotlin.actions.KotlinCodeActionsMenu
import com.itsaky.androidide.lsp.kotlin.compiler.KotlinCompilerProvider
import com.itsaky.androidide.lsp.kotlin.compiler.KotlinCompilerService
import com.itsaky.androidide.lsp.kotlin.models.KotlinServerSettings
import com.itsaky.androidide.lsp.kotlin.providers.KotlinCompletionProvider
import com.itsaky.androidide.lsp.kotlin.providers.KotlinDefinitionProvider
import com.itsaky.androidide.lsp.kotlin.providers.KotlinDiagnosticProvider
import com.itsaky.androidide.lsp.kotlin.providers.KotlinFormatProvider
import com.itsaky.androidide.lsp.kotlin.providers.KotlinReferenceProvider
import com.itsaky.androidide.lsp.kotlin.providers.KotlinSelectionProvider
import com.itsaky.androidide.lsp.kotlin.providers.KotlinSignatureProvider
import com.itsaky.androidide.lsp.kotlin.utils.AnalyzeTimer
import com.itsaky.androidide.lsp.models.CodeFormatResult
import com.itsaky.androidide.lsp.models.CompletionParams
import com.itsaky.androidide.lsp.models.CompletionResult
import com.itsaky.androidide.lsp.models.DefinitionParams
import com.itsaky.androidide.lsp.models.DefinitionResult
import com.itsaky.androidide.lsp.models.DiagnosticResult
import com.itsaky.androidide.lsp.models.ExpandSelectionParams
import com.itsaky.androidide.lsp.models.FailureType
import com.itsaky.androidide.lsp.models.FormatCodeParams
import com.itsaky.androidide.lsp.models.LSPFailure
import com.itsaky.androidide.lsp.models.ReferenceParams
import com.itsaky.androidide.lsp.models.ReferenceResult
import com.itsaky.androidide.lsp.models.SignatureHelp
import com.itsaky.androidide.lsp.models.SignatureHelpParams
import com.itsaky.androidide.lsp.util.LSPEditorActions
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.projects.FileManager
import com.itsaky.androidide.projects.IProjectManager
import com.itsaky.androidide.projects.IWorkspace
import com.itsaky.androidide.projects.ModuleProject
import com.itsaky.androidide.utils.DocumentUtils
import com.itsaky.androidide.utils.VMUtils
import java.nio.file.Path
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.slf4j.LoggerFactory

/** On-device [ILanguageServer] implementation for Kotlin (`.kt` and `.kts`) files. */
class KotlinLanguageServer
internal constructor(
  private val mainDispatcher: CoroutineDispatcher,
  private val analyzeRunner: (suspend (Path) -> DiagnosticResult)?,
) : ILanguageServer {

  constructor() : this(Dispatchers.Main, null)

  private val completionProvider = KotlinCompletionProvider()
  private val diagnosticProvider = KotlinDiagnosticProvider()
  private val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val analysisJob = AtomicReference<Job?>(null)

  override var client: ILanguageClient? = null
    private set

  private var _settings: IServerSettings? = null

  @Volatile private var selectedFile: Path? = null

  private val timer = AnalyzeTimer(serverScope) { analyzeSelected() }

  internal val currentAnalysisJob: Job?
    get() = analysisJob.get()

  internal val isServerScopeActive: Boolean
    get() = serverScope.isActive

  val settings: IServerSettings
    get() = _settings ?: KotlinServerSettings.getInstance().also { _settings = it }

  override val serverId: String = SERVER_ID

  companion object {
    const val SERVER_ID = "ide.lsp.kotlin"
    private val log = LoggerFactory.getLogger(KotlinLanguageServer::class.java)
  }

  init {
    applySettings(KotlinServerSettings.getInstance())
    if (!EventBus.getDefault().isRegistered(this)) {
      EventBus.getDefault().register(this)
    }
  }

  override fun shutdown() {
    cancelActiveAnalysis()
    timer.cancel()
    serverScope.cancel()
    diagnosticProvider.clearAllTimestamps()
    KotlinCompilerProvider.getInstance().destroy()
    if (EventBus.getDefault().isRegistered(this)) {
      EventBus.getDefault().unregister(this)
    }
    selectedFile = null
  }

  override fun connectClient(client: ILanguageClient?) {
    this.client = client
  }

  override fun applySettings(settings: IServerSettings?) {
    this._settings = settings
  }

  override fun setupWorkspace(workspace: IWorkspace) {
    LSPEditorActions.ensureActionsMenuRegistered(KotlinCodeActionsMenu)

    // Destroy previous compiler sessions and pre-register module compilers
    KotlinCompilerProvider.getInstance().destroy()
    diagnosticProvider.clearAllTimestamps()

    for (subModule in workspace.getSubProjects()) {
      if (subModule !is ModuleProject || subModule.path == workspace.getRootProject().path) {
        continue
      }
      // Lazily register compiler service for each module (environment initialized on first use)
      KotlinCompilerProvider.get(subModule)
    }

    startOrRestartAnalyzeTimer()
  }

  override fun complete(params: CompletionParams?): CompletionResult {
    if (
      params == null ||
        !settings.completionsEnabled() ||
        !completionProvider.canComplete(params.file)
    ) {
      return CompletionResult.EMPTY
    }

    if (diagnosticProvider.isAnalyzing()) {
      log.debug("Cancelling Kotlin diagnostics due to completion request")
      diagnosticProvider.cancel()
    }

    val compiler = getCompiler(params.file)
    return completionProvider.complete(compiler, settings, params)
  }

  override suspend fun findReferences(params: ReferenceParams): ReferenceResult {
    if (!settings.referencesEnabled() || !DocumentUtils.isKotlinFile(params.file)) {
      return ReferenceResult(emptyList())
    }
    val compiler = getCompiler(params.file)
    return KotlinReferenceProvider(compiler, params.cancelChecker).findReferences(params)
  }

  override suspend fun findDefinition(params: DefinitionParams): DefinitionResult {
    if (!settings.definitionsEnabled() || !DocumentUtils.isKotlinFile(params.file)) {
      return DefinitionResult(emptyList())
    }
    val compiler = getCompiler(params.file)
    return KotlinDefinitionProvider(compiler, params.cancelChecker).findDefinition(params)
  }

  override suspend fun expandSelection(params: ExpandSelectionParams): Range {
    if (!settings.smartSelectionsEnabled() || !DocumentUtils.isKotlinFile(params.file)) {
      return params.selection
    }
    val compiler = getCompiler(params.file)
    return KotlinSelectionProvider(compiler).expandSelection(params)
  }

  override suspend fun signatureHelp(params: SignatureHelpParams): SignatureHelp {
    if (!settings.signatureHelpEnabled() || !DocumentUtils.isKotlinFile(params.file)) {
      return KotlinSignatureProvider.EMPTY_SIGNATURE_HELP
    }
    val compiler = getCompiler(params.file)
    return KotlinSignatureProvider(compiler, params.cancelChecker).signatureHelp(params)
  }

  override suspend fun analyze(file: Path): DiagnosticResult {
    if (
      !settings.diagnosticsEnabled() ||
        !settings.codeAnalysisEnabled() ||
        !DocumentUtils.isKotlinFile(file)
    ) {
      return DiagnosticResult.NO_UPDATE
    }
    val compiler = getCompiler(file)
    return diagnosticProvider.analyze(compiler, file)
  }

  override fun formatCode(params: FormatCodeParams?): CodeFormatResult {
    return KotlinFormatProvider(settings).format(params)
  }

  override fun handleFailure(failure: LSPFailure?): Boolean {
    if (failure == null) {
      return false
    }
    return when (failure.type) {
      FailureType.COMPLETION -> {
        if (
          failure.error is CancellationException || failure.error?.cause is CancellationException
        ) {
          return true
        }
        KotlinCompilerProvider.getInstance().destroy()
        true
      }
    }
  }

  @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
  fun getCompiler(file: Path?): KotlinCompilerService {
    if (!DocumentUtils.isKotlinFile(file)) {
      return KotlinCompilerService.NO_MODULE_COMPILER
    }
    val workspace =
      IProjectManager.getInstance().getWorkspace()
        ?: return KotlinCompilerService.NO_MODULE_COMPILER
    val module =
      workspace.findModuleForFile(file!!, false) ?: return KotlinCompilerService.NO_MODULE_COMPILER
    return KotlinCompilerProvider.get(module)
  }

  private fun startOrRestartAnalyzeTimer() {
    if (VMUtils.isJvm()) {
      return
    }
    if (!timer.isStarted) {
      timer.start()
    } else {
      timer.restart()
    }
  }

  @Subscribe(threadMode = ThreadMode.ASYNC)
  @Suppress("unused")
  fun onContentChange(event: DocumentChangeEvent) {
    if (!DocumentUtils.isKotlinFile(event.changedFile)) {
      return
    }

    cancelActiveAnalysis()
    diagnosticProvider.clearTimestamp(event.changedFile)
    KotlinCompilerService.NO_MODULE_COMPILER.onDocumentChange(event)
    val module =
      IProjectManager.getInstance().getWorkspace()?.findModuleForFile(event.changedFile, false)
    if (module != null) {
      KotlinCompilerProvider.get(module).onDocumentChange(event)
    }
    startOrRestartAnalyzeTimer()
  }

  @Subscribe(threadMode = ThreadMode.ASYNC)
  @Suppress("unused")
  fun onFileSelected(event: DocumentSelectedEvent) {
    if (DocumentUtils.isKotlinFile(event.selectedFile)) {
      selectedFile = event.selectedFile
    }
  }

  @Subscribe(threadMode = ThreadMode.ASYNC)
  @Suppress("unused")
  fun onFileOpened(event: DocumentOpenEvent) {
    if (DocumentUtils.isKotlinFile(event.openedFile)) {
      selectedFile = event.openedFile
      diagnosticProvider.clearTimestamp(event.openedFile)
      startOrRestartAnalyzeTimer()
    }
  }

  @Subscribe(threadMode = ThreadMode.ASYNC)
  @Suppress("unused")
  fun onFileClosed(event: DocumentCloseEvent) {
    diagnosticProvider.clearTimestamp(event.closedFile)

    if (FileManager.getActiveDocumentCount() == 0) {
      selectedFile = null
      cancelActiveAnalysis()
      timer.cancel()
    }
  }

  private fun cancelActiveAnalysis() {
    analysisJob.getAndSet(null)?.cancel()
    diagnosticProvider.cancel()
  }

  internal fun analyzeSelected() {
    val file = selectedFile ?: return
    val currentClient = client ?: return
    if (!serverScope.isActive) {
      return
    }

    var launchedJob: Job? = null
    launchedJob =
      serverScope.launch(start = CoroutineStart.LAZY) {
        val result = analyzeRunner?.invoke(file) ?: analyze(file)
        if (isActive && result !== DiagnosticResult.NO_UPDATE) {
          withContext(mainDispatcher) {
            if (isActive) {
              currentClient.publishDiagnostics(result)
            }
          }
        }
      }
    val previous = analysisJob.getAndSet(launchedJob)
    previous?.cancel()
    diagnosticProvider.cancel()
    launchedJob.invokeOnCompletion { analysisJob.compareAndSet(launchedJob, null) }
    launchedJob.start()
  }
}
