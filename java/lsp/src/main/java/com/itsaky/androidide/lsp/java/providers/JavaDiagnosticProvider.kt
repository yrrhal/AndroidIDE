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
package com.itsaky.androidide.lsp.java.providers

import com.itsaky.androidide.lsp.java.compiler.CompileTask
import com.itsaky.androidide.lsp.java.compiler.JavaCompilerService
import com.itsaky.androidide.lsp.java.providers.DiagnosticsProvider.findDiagnostics
import com.itsaky.androidide.lsp.java.utils.CancelChecker
import com.itsaky.androidide.lsp.models.DiagnosticItem
import com.itsaky.androidide.lsp.models.DiagnosticResult
import com.itsaky.androidide.progress.ProgressManager
import com.itsaky.androidide.progress.ProgressManager.Companion.abortIfCancelled
import com.itsaky.androidide.projects.FileManager
import com.itsaky.androidide.projects.IProjectManager
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Code analyzer for java source code.
 *
 * @author Akash Yadav
 */
class JavaDiagnosticProvider internal constructor(
  private val compilerFactory: (Path) -> CompilerSession?,
  private val lastModifiedProvider: (Path) -> Instant,
  private val clock: () -> Instant,
  private val diagnosticsFinder: (CompileTask, Path) -> List<DiagnosticItem>
) {

  internal interface CompilerSession {
    fun compile(file: Path, action: (CompileTask) -> DiagnosticResult): DiagnosticResult
    fun destroy()
  }

  constructor() : this(
    compilerFactory = { file ->
      IProjectManager.getInstance().getWorkspace()?.findModuleForFile(file, false)
        ?.let { module ->
          val compiler = JavaCompilerService(module)
          object : CompilerSession {
            override fun compile(
              file: Path,
              action: (CompileTask) -> DiagnosticResult
            ): DiagnosticResult {
              return compiler.compile(file).get { task -> action(task) }
            }

            override fun destroy() {
              compiler.destroy()
            }
          }
        }
    },
    lastModifiedProvider = FileManager::getLastModified,
    clock = Instant::now,
    diagnosticsFinder = ::findDiagnostics
  )

  private data class CachedDiagnostics(
    val result: DiagnosticResult,
    val analyzedAt: Instant
  )

  private val cachedDiagnostics = ConcurrentHashMap<Path, CachedDiagnostics>()
  private val analyzing = AtomicBoolean(false)
  private val analyzingThread = AtomicReference<AnalyzingThread?>(null)

  companion object {

    private val log = LoggerFactory.getLogger(JavaDiagnosticProvider::class.java)
  }

  fun analyze(file: Path): DiagnosticResult {
    abortIfCancelled()

    log.debug("Analyzing: {}", file)

    val key = file.normalize()
    val modifiedAt = lastModifiedProvider(file)
    val cached = cachedDiagnostics[key]

    if (cached != null && cached.analyzedAt.isAfter(modifiedAt)) {
      log.debug("Using cached analyze results...")
      return cached.result
    }

    val compiler = compilerFactory(file) ?: return DiagnosticResult.NO_UPDATE

    val previousThread = analyzingThread.getAndSet(null)
    if (previousThread != null && analyzing.get()) {
      log.debug("Cancelling currently analyzing thread...")
      previousThread.cancel()
    }

    val thread = AnalyzingThread(compiler, file)
    analyzingThread.set(thread)
    analyzing.set(true)

    try {
      thread.start()
      thread.join()
    } finally {
      analyzingThread.compareAndSet(thread, null)
    }

    return thread.result
  }

  fun isAnalyzing(): Boolean {
    return this.analyzing.get()
  }

  fun cancel() {
    this.analyzingThread.get()?.cancel()
  }

  fun clearTimestamp(file: Path) {
    cachedDiagnostics.remove(file.normalize())
  }

  private fun doAnalyze(file: Path, task: CompileTask, startedAt: Instant): DiagnosticResult {
    val key = file.normalize()
    val result =
      if (!isTaskValid(task)) {
        // Do not use Collections.emptyList ()
        // The returned list is accessed and the list returned by Collections.emptyList()
        // throws exception when trying to access.
        log.info("Using cached diagnostics")
        cachedDiagnostics[key]?.result ?: DiagnosticResult.NO_UPDATE
      } else {
        DiagnosticResult(
          file,
          diagnosticsFinder(task, file).sortedBy {
            it.range
          }
        ).also { validResult ->
          cachedDiagnostics[key] = CachedDiagnostics(validResult, startedAt)
        }
      }
    return result.also {
      log.info("Analyze file completed. Found {} diagnostic items", result.diagnostics.size)
    }
  }

  private fun isTaskValid(task: CompileTask?): Boolean {
    abortIfCancelled()
    return task?.task != null && task.roots != null && task.roots.size > 0
  }

  internal inner class AnalyzingThread(val compiler: CompilerSession, val file: Path) :
    Thread("JavaAnalyzerThread") {

    @Volatile
    var result: DiagnosticResult = DiagnosticResult.NO_UPDATE

    fun cancel() {
      ProgressManager.instance.cancel(this)
    }

    override fun run() {
      val startedAt = clock()
      result =
        try {
          compiler.compile(file) { task -> doAnalyze(file, task, startedAt) }
        } catch (err: Throwable) {
          if (CancelChecker.isCancelled(err)) {
            log.error("Analyze request cancelled")
          } else {
            log.warn("Unable to analyze file", err)
          }
          DiagnosticResult.NO_UPDATE
        } finally {
          compiler.destroy()
          analyzing.set(false)
        }
    }
  }
}
