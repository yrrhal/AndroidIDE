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

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.eventbus.events.editor.ChangeType
import com.itsaky.androidide.eventbus.events.editor.DocumentChangeEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentOpenEvent
import com.itsaky.androidide.lsp.java.JavaCompilerProvider
import com.itsaky.androidide.lsp.java.JavaLSPTest
import com.itsaky.androidide.lsp.java.JavaLanguageServer
import com.itsaky.androidide.lsp.java.compiler.JavaCompilerService
import com.itsaky.androidide.lsp.java.compiler.SynchronizedTask
import com.itsaky.androidide.lsp.java.models.CompilationRequest
import com.itsaky.androidide.lsp.models.CompletionParams
import com.itsaky.androidide.lsp.models.DiagnosticResult
import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.progress.ICancelChecker
import com.itsaky.androidide.progress.ProgressManager.Companion.abortIfCancelled
import com.itsaky.androidide.projects.FileManager
import com.itsaky.androidide.projects.IProjectManager
import com.itsaky.androidide.projects.util.BootClasspathProvider
import com.itsaky.androidide.projects.util.findAppModule
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class JavaDiagnosticProviderTest {

  @Before
  fun setup() {
    JavaLSPTest.setup()
  }

  private fun openTestFile(): Pair<Path, String> {
    JavaLSPTest.openFile("completion/MembersCompletionTest")
    val file = JavaLSPTest.file!!
    val content = file.toFile().readText()
    FileManager.onDocumentOpen(DocumentOpenEvent(file, content, 1))
    return file to content
  }

  private fun modifyFile(file: Path, newContent: String, version: Int) {
    Thread.sleep(5)
    FileManager.onDocumentContentChange(
      DocumentChangeEvent(file, newContent, newContent, version, ChangeType.INSERT, 0, Range.NONE)
    )
  }

  private fun getField(target: Any, name: String): Any? {
    val field = JavaCompilerService::class.java.getDeclaredField(name)
    field.isAccessible = true
    return field.get(target)
  }

  @Test
  fun `cache hit returns cached diagnostics without creating compiler`() = runBlocking {
    val (file, _) = openTestFile()
    val creationCount = AtomicInteger(0)
    val provider = JavaDiagnosticProvider { module ->
      creationCount.incrementAndGet()
      JavaCompilerService(module)
    }

    try {
      val first = provider.analyze(file)
      assertThat(creationCount.get()).isEqualTo(1)
      assertThat(first).isNotEqualTo(DiagnosticResult.NO_UPDATE)

      val second = provider.analyze(file)
      assertThat(creationCount.get()).isEqualTo(1)
      assertThat(second).isSameInstanceAs(first)
    } finally {
      provider.shutdown()
    }
  }

  @Test
  fun `compiler construction and compile defer classpath and bootclasspath materialization`() {
    val (file, _) = openTestFile()
    val module = findAppModule()!!

    val compiler = JavaCompilerService(module)
    try {
      // Neither classPathClasses nor bootClasspathClasses should be materialized on construction.
      assertThat(getField(compiler, "classPathClasses")).isNull()
      assertThat(getField(compiler, "bootClasspathClasses")).isNull()

      // Compiling a file for diagnostics must not materialize class-name sets either.
      val diagnosticsCount = compiler.compile(file).get { task -> task.diagnostics.size }
      assertThat(diagnosticsCount).isAtLeast(0)
      assertThat(getField(compiler, "classPathClasses")).isNull()
      assertThat(getField(compiler, "bootClasspathClasses")).isNull()

      // Copying a lazy compiler keeps the copy lazy as well.
      val lazyCopy = compiler.copy()
      try {
        assertThat(getField(lazyCopy, "classPathClasses")).isNull()
        assertThat(getField(lazyCopy, "bootClasspathClasses")).isNull()
      } finally {
        lazyCopy.destroy()
      }

      // Calling publicTopLevelTypes() materializes and returns source, classpath, and bootclasspath
      // types.
      val types = compiler.publicTopLevelTypes()
      assertThat(getField(compiler, "classPathClasses")).isNotNull()
      assertThat(getField(compiler, "bootClasspathClasses")).isNotNull()
      assertThat(types).isNotEmpty()
      assertThat(types).contains("com.itsaky.test.app.MainActivity")
      assertThat(types).contains("java.lang.String")

      // Copying an already-materialized compiler shares the materialized sets.
      val warmCopy = compiler.copy()
      try {
        assertThat(getField(warmCopy, "classPathClasses"))
          .isSameInstanceAs(getField(compiler, "classPathClasses"))
        assertThat(getField(warmCopy, "bootClasspathClasses"))
          .isSameInstanceAs(getField(compiler, "bootClasspathClasses"))
      } finally {
        warmCopy.destroy()
      }
    } finally {
      compiler.destroy()
    }
  }

  @Test
  fun `consecutive diagnostic runs reuse shared per-module compiler with completion`() =
    runBlocking {
      val (file, content) = openTestFile()
      val module = findAppModule()!!
      JavaCompilerProvider.getInstance().destroy()
      val provider = JavaDiagnosticProvider()

      try {
        val completionCompiler = JavaCompilerProvider.get(module)

        val first = provider.analyze(file)
        val sharedCompiler1 = JavaCompilerProvider.getInstance().getCached(module)
        assertThat(first).isNotEqualTo(DiagnosticResult.NO_UPDATE)
        assertThat(sharedCompiler1).isNotNull()
        assertThat(sharedCompiler1).isSameInstanceAs(completionCompiler)

        // Edit the file and analyze again: must reuse the same shared compiler instance.
        modifyFile(file, "$content\n// edit 1", 2)
        val second = provider.analyze(file)
        val sharedCompiler2 = JavaCompilerProvider.getInstance().getCached(module)
        assertThat(second).isNotEqualTo(DiagnosticResult.NO_UPDATE)
        assertThat(sharedCompiler2).isSameInstanceAs(completionCompiler)

        // Diagnostics should never materialize class-name sets on the shared compiler.
        assertThat(getField(sharedCompiler1!!, "classPathClasses")).isNull()
        assertThat(getField(sharedCompiler1, "bootClasspathClasses")).isNull()
      } finally {
        provider.shutdown()
      }
    }

  @Test
  fun `unrecoverable compilation error evicts and destroys compiler`() = runBlocking {
    val (file, content) = openTestFile()
    val creationCount = AtomicInteger(0)
    val destroyedCount = AtomicInteger(0)
    var currentCompiler: JavaCompilerService? = null

    val provider =
      JavaDiagnosticProvider(
        compilerProvider = { m ->
          val existing = currentCompiler
          if (existing != null) {
            existing
          } else {
            val index = creationCount.incrementAndGet()
            object : JavaCompilerService(m) {
                override fun compile(request: CompilationRequest): SynchronizedTask {
                  if (index == 1) {
                    throw IllegalStateException("Simulated unrecoverable javac failure")
                  }
                  return super.compile(request)
                }

                override fun destroy() {
                  destroyedCount.incrementAndGet()
                  super.destroy()
                }
              }
              .also { currentCompiler = it }
          }
        },
        compilerEvictor = { _, compiler ->
          if (currentCompiler === compiler) {
            currentCompiler = null
            compiler.destroy()
          }
        },
      )

    try {
      val failedResult = provider.analyze(file)
      assertThat(failedResult).isEqualTo(DiagnosticResult.NO_UPDATE)
      assertThat(creationCount.get()).isEqualTo(1)
      assertThat(destroyedCount.get()).isEqualTo(1)
      assertThat(currentCompiler).isNull()

      // Next analysis pass creates a fresh compiler and succeeds.
      modifyFile(file, "$content\n// after failure", 2)
      val recovered = provider.analyze(file)
      assertThat(recovered).isNotEqualTo(DiagnosticResult.NO_UPDATE)
      assertThat(creationCount.get()).isEqualTo(2)
      assertThat(currentCompiler).isNotNull()
    } finally {
      provider.shutdown()
      currentCompiler?.destroy()
    }
  }

  @Test
  fun `setupWorkspace and shutdown destroy and evict shared compilers`() = runBlocking {
    val (file, _) = openTestFile()
    val workspace = IProjectManager.getInstance().getWorkspace()!!
    val module = findAppModule()!!

    val server = JavaLanguageServer()
    val diagnosticProvider = server.diagnosticProvider!!
    try {
      val result = server.analyze(file)
      assertThat(result).isNotEqualTo(DiagnosticResult.NO_UPDATE)

      val compilerBeforeReload = JavaCompilerProvider.getInstance().getCached(module)
      assertThat(compilerBeforeReload).isNotNull()

      // Workspace reload must destroy and evict cached compilers.
      server.setupWorkspace(workspace)
      assertThat(JavaCompilerProvider.getInstance().getCached(module)).isNull()

      // Next analysis creates a new compiler instance.
      val resultAfterReload = server.analyze(file)
      assertThat(resultAfterReload).isNotEqualTo(DiagnosticResult.NO_UPDATE)
      val compilerAfterReload = JavaCompilerProvider.getInstance().getCached(module)
      assertThat(compilerAfterReload).isNotNull()
      assertThat(compilerAfterReload).isNotSameInstanceAs(compilerBeforeReload)
    } finally {
      server.shutdown()
    }

    assertThat(JavaCompilerProvider.getInstance().getCached(module)).isNull()
    assertThat(diagnosticProvider.isExecutorShutdown()).isTrue()
  }

  @Test
  fun `completion cancels in-flight diagnostics on shared compiler without deadlock`() =
    runBlocking {
      val (file, _) = openTestFile()
      val module = findAppModule()!!
      val compileStarted = CountDownLatch(1)
      val compileCancelled = AtomicBoolean(false)

      val server = JavaLanguageServer()
      val sharedCompiler = JavaCompilerProvider.get(module)
      val diagnosticProvider =
        JavaDiagnosticProvider(
          compilerProvider = { sharedCompiler },
          compilerEvictor = { m, c -> JavaCompilerProvider.getInstance().destroy(m, c) },
        )

      try {
        // Hold the shared compiler's SynchronizedTask via a cooperative diagnostic-like run
        // and verify completion cancels diagnostics and acquires the shared compiler cleanly.
        val diagField = JavaLanguageServer::class.java.getDeclaredField("diagnosticProvider")
        diagField.isAccessible = true
        val originalDiag = diagField.get(server) as JavaDiagnosticProvider
        originalDiag.shutdown()
        diagField.set(server, diagnosticProvider)

        val blockingDiagnostic =
          JavaDiagnosticProvider(
            compilerProvider = {
              object : JavaCompilerService(module) {
                override fun compile(request: CompilationRequest): SynchronizedTask {
                  // Acquire the shared compiler's SynchronizedTask semaphore just like real work.
                  sharedCompiler.synchronizedTask.post {
                    compileStarted.countDown()
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                    while (System.nanoTime() < deadline) {
                      try {
                        abortIfCancelled()
                      } catch (err: Throwable) {
                        compileCancelled.set(true)
                        throw err
                      }
                      Thread.sleep(10)
                    }
                  }
                  return sharedCompiler.synchronizedTask
                }
              }
            }
          )
        diagField.set(server, blockingDiagnostic)

        try {
          val analyzeDeferred = async(Dispatchers.Default) { server.analyze(file) }
          assertThat(compileStarted.await(5, TimeUnit.SECONDS)).isTrue()

          val completionResult =
            withTimeout(5_000) {
              async(Dispatchers.Default) {
                  server.complete(
                    CompletionParams(Position(1, 0, 0), file, ICancelChecker.Default()).apply {
                      prefix = ""
                    }
                  )
                }
                .await()
            }

          assertThat(completionResult).isNotNull()
          val diagResult = withTimeout(5_000) { analyzeDeferred.await() }
          assertThat(diagResult).isEqualTo(DiagnosticResult.NO_UPDATE)
          assertThat(compileCancelled.get()).isTrue()
        } finally {
          blockingDiagnostic.shutdown()
        }
      } finally {
        diagnosticProvider.shutdown()
        server.shutdown()
      }
    }

  @Test
  fun `getBootClasspathClasses lazily re-indexes after BootClasspathProvider dropAll`() {
    val module = findAppModule()!!
    val bootPaths = module.bootClassPaths.map { it.path }
    BootClasspathProvider.dropAll(bootPaths)

    val compiler = JavaCompilerService(module)
    try {
      val types = compiler.publicTopLevelTypes()
      assertThat(types).contains("java.lang.String")
    } finally {
      compiler.destroy()
    }
  }

  @Test
  fun `analyze suspends caller dispatcher cancels cleanly and does not block completion`() =
    runBlocking {
      val (file, _) = openTestFile()
      val compileStarted = CountDownLatch(1)
      val compileCancelled = AtomicBoolean(false)

      val provider = JavaDiagnosticProvider { m ->
        object : JavaCompilerService(m) {
          override fun compile(request: CompilationRequest): SynchronizedTask {
            compileStarted.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (System.nanoTime() < deadline) {
              try {
                abortIfCancelled()
              } catch (err: Throwable) {
                compileCancelled.set(true)
                throw err
              }
              Thread.sleep(10)
            }
            return super.compile(request)
          }
        }
      }

      val singleCallerDispatcher =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "SingleCallerDispatcherThread").apply { isDaemon = true }
          }
          .asCoroutineDispatcher()

      try {
        // Launch analyze on a 1-thread caller dispatcher; if analyze blocked the caller thread
        // (e.g. via Thread.join), the sibling coroutine on the same 1-thread dispatcher could
        // never run until analyze finished.
        val analyzeDeferred = async(singleCallerDispatcher) { provider.analyze(file) }

        assertThat(compileStarted.await(5, TimeUnit.SECONDS)).isTrue()

        val callerThreadFree = CountDownLatch(1)
        val siblingJob = launch(singleCallerDispatcher) { callerThreadFree.countDown() }
        assertThat(callerThreadFree.await(2, TimeUnit.SECONDS)).isTrue()
        siblingJob.join()

        // Concurrent completion on JavaLanguageServer must not block on diagnostics.
        val completionResult =
          withTimeout(5_000) {
            async(Dispatchers.Default) {
                JavaLSPTest.server.complete(
                  CompletionParams(Position(1, 0, 0), file, ICancelChecker.Default()).apply {
                    prefix = ""
                  }
                )
              }
              .await()
          }
        assertThat(completionResult).isNotNull()

        // Cancelling diagnostics aborts cooperatively and returns NO_UPDATE.
        provider.cancel()
        val cancelledResult = withTimeout(5_000) { analyzeDeferred.await() }
        assertThat(cancelledResult).isEqualTo(DiagnosticResult.NO_UPDATE)
        assertThat(compileCancelled.get()).isTrue()
        assertThat(provider.isAnalyzing()).isFalse()
      } finally {
        provider.shutdown()
        singleCallerDispatcher.close()
      }
    }

  private fun totalAllocatedBytes(): Long {
    val mf = Class.forName("java.lang.management.ManagementFactory")
    val bean = mf.getMethod("getThreadMXBean").invoke(null)
    val mxBeanInterface = Class.forName("com.sun.management.ThreadMXBean")
    val allIds = mxBeanInterface.getMethod("getAllThreadIds").invoke(bean) as LongArray
    val getAlloc = mxBeanInterface.getMethod("getThreadAllocatedBytes", LongArray::class.java)
    val bytes = getAlloc.invoke(bean, allIds) as LongArray
    return bytes.filter { it > 0 }.sum()
  }

  @Test
  fun `benchmark warm diagnostic reuse and cache hits`() = runBlocking {
    val (file, content) = openTestFile()
    JavaCompilerProvider.getInstance().destroy()
    val creationCount = AtomicInteger(0)
    var sharedCompiler: JavaCompilerService? = null
    val provider = JavaDiagnosticProvider { m ->
      sharedCompiler
        ?: JavaCompilerService(m).also {
          creationCount.incrementAndGet()
          sharedCompiler = it
        }
    }

    try {
      // Warmup
      repeat(2) { i ->
        modifyFile(file, "$content\n// warmup $i", i + 2)
        provider.analyze(file)
      }
      assertThat(creationCount.get()).isEqualTo(1)

      // Cache-hit benchmark (10 iterations on unmodified file)
      val cacheHitLatenciesUs = mutableListOf<Long>()
      val cacheHitAllocBytes = mutableListOf<Long>()
      repeat(10) {
        val allocBefore = totalAllocatedBytes()
        val t0 = System.nanoTime()
        val res = provider.analyze(file)
        val elapsedUs = (System.nanoTime() - t0) / 1_000
        val allocDelta = (totalAllocatedBytes() - allocBefore).coerceAtLeast(0)
        assertThat(res).isNotEqualTo(DiagnosticResult.NO_UPDATE)
        cacheHitLatenciesUs.add(elapsedUs)
        cacheHitAllocBytes.add(allocDelta)
      }
      assertThat(creationCount.get()).isEqualTo(1)

      // Edited-file benchmark (10 iterations with file modified each pass)
      val editedLatenciesMs = mutableListOf<Double>()
      val editedAllocKb = mutableListOf<Long>()
      repeat(10) { i ->
        modifyFile(file, "$content\n// edit $i", i + 10)
        val allocBefore = totalAllocatedBytes()
        val t0 = System.nanoTime()
        val res = provider.analyze(file)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        val allocDeltaKb = ((totalAllocatedBytes() - allocBefore).coerceAtLeast(0)) / 1024
        assertThat(res).isNotEqualTo(DiagnosticResult.NO_UPDATE)
        editedLatenciesMs.add(elapsedMs)
        editedAllocKb.add(allocDeltaKb)
      }

      // Still only 1 compiler created, and zero classpath/bootclasspath sets materialized!
      assertThat(creationCount.get()).isEqualTo(1)
      val cached = sharedCompiler!!
      assertThat(getField(cached, "classPathClasses")).isNull()
      assertThat(getField(cached, "bootClasspathClasses")).isNull()

      fun medianLong(list: List<Long>): Long = list.sorted()[list.size / 2]
      fun medianDouble(list: List<Double>): Double = list.sorted()[list.size / 2]

      println(
        "AFTER_BENCHMARK cache_hit_median_us=${medianLong(cacheHitLatenciesUs)} " +
          "cache_hit_median_alloc_bytes=${medianLong(cacheHitAllocBytes)}"
      )
      println(
        "AFTER_BENCHMARK edited_median_ms=${"%.2f".format(medianDouble(editedLatenciesMs))} " +
          "edited_median_alloc_kb=${medianLong(editedAllocKb)}"
      )
    } finally {
      provider.shutdown()
      sharedCompiler?.destroy()
    }
  }
}
