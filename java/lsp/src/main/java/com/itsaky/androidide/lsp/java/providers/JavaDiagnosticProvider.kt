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
import com.itsaky.androidide.projects.ModuleProject
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Code analyzer for java source code.
 *
 * @author Akash Yadav
 */
class JavaDiagnosticProvider internal constructor(
  private val compilerFactory: (ModuleProject) -> JavaCompilerService = { JavaCompilerService(it) },
  private val moduleFinder: (Path) -> ModuleProject? = { file ->
    IProjectManager.getInstance().getWorkspace()?.findModuleForFile(file, false)
  },
  private val lastModifiedProvider: (Path) -> Instant = FileManager::getLastModified,
  private val clock: () -> Instant = Instant::now,
  private val diagnosticsFinder: (CompileTask, Path) -> List<DiagnosticItem> = ::findDiagnostics
) {

  constructor() : this(compilerFactory = { JavaCompilerService(it) })

  internal constructor(compilerFactory: (ModuleProject) -> JavaCompilerService) : this(
    compilerFactory = compilerFactory,
    moduleFinder = { file ->
      IProjectManager.getInstance().getWorkspace()?.findModuleForFile(file, false)
    }
  )

  private data class CachedDiagnostics(
    val result: DiagnosticResult,
    val analyzedAt: Instant
  )

  private val cachedDiagnostics = ConcurrentHashMap<Path, CachedDiagnostics>()
  private val analyzing = AtomicBoolean(false)
  private val closed = AtomicBoolean(false)

  private val compilerLock = Any()
  private val compilers = ConcurrentHashMap<ModuleProject, JavaCompilerService>()

  private val activeLock = Any()
  private var activeJob: Job? = null
  private var activeWorkerThread: Thread? = null

  private val executor = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "JavaAnalyzerThread").apply {
      isDaemon = true
    }
  }
  private val analysisDispatcher = executor.asCoroutineDispatcher()

  companion object {

    private val log = LoggerFactory.getLogger(JavaDiagnosticProvider::class.java)
  }

  suspend fun analyze(file: Path): DiagnosticResult {
    abortIfCancelled()
    currentCoroutineContext().ensureActive()

    if (closed.get()) {
      return DiagnosticResult.NO_UPDATE
    }

    log.debug("Analyzing: {}", file)

    val key = file.normalize()
    val modifiedAt = lastModifiedProvider(file)
    val cached = cachedDiagnostics[key]

    if (cached != null && cached.analyzedAt.isAfter(modifiedAt)) {
      log.debug("Using cached analyze results...")
      return cached.result
    }

    val module = moduleFinder(file) ?: return DiagnosticResult.NO_UPDATE

    val job = Job(currentCoroutineContext()[Job])
    synchronized(activeLock) {
      if (closed.get()) {
        job.cancel()
        return DiagnosticResult.NO_UPDATE
      }
      cancelActiveLocked()
      activeJob = job
      analyzing.set(true)
    }

    return try {
      withContext(analysisDispatcher + job) {
        clearStaleCancellation()

        val shouldRun = synchronized(activeLock) {
          if (closed.get() || activeJob !== job || !job.isActive) {
            false
          } else {
            activeWorkerThread = Thread.currentThread()
            true
          }
        }
        if (!shouldRun) {
          return@withContext DiagnosticResult.NO_UPDATE
        }

        val startedAt = clock()
        var compiler: JavaCompilerService? = null
        try {
          compiler = getOrCreateCompiler(module)
          compiler.compile(file).get { task -> doAnalyze(file, task, startedAt) }
        } catch (err: Throwable) {
          if (CancelChecker.isCancelled(err)) {
            log.error("Analyze request cancelled")
          } else {
            log.warn("Unable to analyze file", err)
            compiler?.let { evictCompiler(module, it) }
          }
          DiagnosticResult.NO_UPDATE
        } finally {
          synchronized(activeLock) {
            if (activeJob === job) {
              activeWorkerThread = null
              activeJob = null
              analyzing.set(false)
            }
          }
          clearStaleCancellation()
        }
      }
    } catch (_: CancellationException) {
      DiagnosticResult.NO_UPDATE
    } catch (err: RejectedExecutionException) {
      log.debug("Diagnostic analyzer executor is shut down", err)
      DiagnosticResult.NO_UPDATE
    } finally {
      job.complete()
      synchronized(activeLock) {
        if (activeJob === job) {
          activeWorkerThread = null
          activeJob = null
          analyzing.set(false)
        }
      }
    }
  }

  fun isAnalyzing(): Boolean {
    return this.analyzing.get()
  }

  fun cancel() {
    synchronized(activeLock) {
      cancelActiveLocked()
    }
  }

  fun clearTimestamp(file: Path) {
    cachedDiagnostics.remove(file.normalize())
  }

  fun destroyCompilers() {
    cancel()
    val toDestroy: List<JavaCompilerService>
    synchronized(compilerLock) {
      toDestroy = compilers.values.toList()
      compilers.clear()
    }
    cachedDiagnostics.clear()
    toDestroy.forEach { it.destroy() }
  }

  fun shutdown() {
    closed.set(true)
    destroyCompilers()
    analysisDispatcher.close()
    executor.shutdownNow()
  }

  internal fun getOrCreateCompiler(module: ModuleProject): JavaCompilerService {
    synchronized(compilerLock) {
      val cached = compilers[module]
      if (cached != null && cached.module != null) {
        return cached
      }
      val newInstance = compilerFactory(module)
      compilers[module] = newInstance
      return newInstance
    }
  }

  internal fun getCachedCompiler(module: ModuleProject): JavaCompilerService? {
    return compilers[module]
  }

  internal fun isExecutorShutdown(): Boolean {
    return executor.isShutdown
  }

  private fun evictCompiler(module: ModuleProject, compiler: JavaCompilerService) {
    val removed = synchronized(compilerLock) {
      compilers.remove(module, compiler)
    }
    if (removed) {
      compiler.destroy()
    }
  }

  private fun cancelActiveLocked() {
    val job = activeJob
    val workerThread = activeWorkerThread
    if (job != null || workerThread != null) {
      log.debug("Cancelling currently analyzing job...")
      workerThread?.let { ProgressManager.instance.cancel(it) }
      job?.cancel()
    }
  }

  private fun clearStaleCancellation() {
    try {
      abortIfCancelled()
    } catch (_: CancellationException) {
      // Drained stale cancellation state from a previous cancelled job on this worker thread.
    }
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
}
