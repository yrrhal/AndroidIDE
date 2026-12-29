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
import com.itsaky.androidide.lsp.java.compiler.CompileTask
import com.itsaky.androidide.lsp.models.DiagnosticItem
import com.itsaky.androidide.lsp.models.DiagnosticResult
import com.itsaky.androidide.lsp.models.DiagnosticSeverity
import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.progress.ProgressManager
import openjdk.source.tree.CompilationUnitTree
import openjdk.tools.javac.api.JavacTaskImpl
import org.junit.Test
import org.mockito.kotlin.mock
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Instant
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class JavaDiagnosticProviderTest {

  private val fileA: Path = Paths.get("/workspace/src/FileA.java")
  private val fileB: Path = Paths.get("/workspace/src/FileB.java")

  @Test
  fun testPerFileCacheIsolationAcrossTwoFiles() {
    val baseTime = Instant.parse("2026-01-01T00:00:00Z")
    val lastModified = mutableMapOf(
      fileA to baseTime,
      fileB to baseTime
    )
    var now = baseTime.plusSeconds(10)
    val compileCounts = mutableMapOf<Path, Int>()

    val diagA = diagnosticItem("Error in A", 1)
    val diagB = diagnosticItem("Error in B", 2)

    val provider = JavaDiagnosticProvider(
      compilerFactory = { file ->
        mockCompiler {
          compileCounts[file] = (compileCounts[file] ?: 0) + 1
          createCompileTask(valid = true)
        }
      },
      lastModifiedProvider = { file -> lastModified.getValue(file) },
      clock = { now },
      diagnosticsFinder = { _, file ->
        when (file) {
          fileA -> listOf(diagA)
          fileB -> listOf(diagB)
          else -> emptyList()
        }
      }
    )

    val resultA1 = provider.analyze(fileA)
    now = now.plusSeconds(5)
    val resultB1 = provider.analyze(fileB)

    assertThat(resultA1).isEqualTo(DiagnosticResult(fileA, listOf(diagA)))
    assertThat(resultB1).isEqualTo(DiagnosticResult(fileB, listOf(diagB)))
    assertThat(compileCounts[fileA]).isEqualTo(1)
    assertThat(compileCounts[fileB]).isEqualTo(1)

    // Re-analyzing unmodified fileA must return fileA's cached diagnostics (not fileB's)
    // and must not recompile.
    val resultA2 = provider.analyze(fileA)
    val resultB2 = provider.analyze(fileB)

    assertThat(resultA2).isEqualTo(DiagnosticResult(fileA, listOf(diagA)))
    assertThat(resultB2).isEqualTo(DiagnosticResult(fileB, listOf(diagB)))
    assertThat(compileCounts[fileA]).isEqualTo(1)
    assertThat(compileCounts[fileB]).isEqualTo(1)
  }

  @Test
  fun testCancelledAnalysisDoesNotPoisonTimestamp() {
    val baseTime = Instant.parse("2026-01-01T00:00:00Z")
    var now = baseTime.plusSeconds(10)
    val attempts = AtomicInteger(0)
    val diagA = diagnosticItem("Recovered diagnostic", 3)

    val provider = JavaDiagnosticProvider(
      compilerFactory = {
        mockCompiler {
          if (attempts.incrementAndGet() == 1) {
            throw CancellationException("Cancelled by completion")
          }
          createCompileTask(valid = true)
        }
      },
      lastModifiedProvider = { baseTime },
      clock = { now },
      diagnosticsFinder = { _, _ -> listOf(diagA) }
    )

    val cancelled = provider.analyze(fileA)
    assertThat(cancelled).isEqualTo(DiagnosticResult.NO_UPDATE)
    assertThat(attempts.get()).isEqualTo(1)

    // Subsequent analysis of the unmodified file must NOT hit a poisoned timestamp.
    now = now.plusSeconds(5)
    val recovered = provider.analyze(fileA)
    assertThat(recovered).isEqualTo(DiagnosticResult(fileA, listOf(diagA)))
    assertThat(attempts.get()).isEqualTo(2)
  }

  @Test
  fun testCancelledAnalysisAfterEditPreservesPreviousCacheAndDoesNotUpdateTimestamp() {
    val baseTime = Instant.parse("2026-01-01T00:00:00Z")
    var modifiedAt = baseTime
    var now = baseTime.plusSeconds(10)
    val attempts = AtomicInteger(0)
    val initialDiag = diagnosticItem("Initial error", 1)
    val updatedDiag = diagnosticItem("Updated error", 2)

    val provider = JavaDiagnosticProvider(
      compilerFactory = {
        mockCompiler {
          when (attempts.incrementAndGet()) {
            1 -> createCompileTask(valid = true)
            2 -> throw CancellationException("Cancelled during re-analysis")
            else -> createCompileTask(valid = true)
          }
        }
      },
      lastModifiedProvider = { modifiedAt },
      clock = { now },
      diagnosticsFinder = { _, _ ->
        if (attempts.get() == 1) listOf(initialDiag) else listOf(updatedDiag)
      }
    )

    // First valid analysis caches initialDiag at t+10.
    assertThat(provider.analyze(fileA)).isEqualTo(DiagnosticResult(fileA, listOf(initialDiag)))

    // User edits file at t+20; analysis at t+30 is cancelled.
    modifiedAt = baseTime.plusSeconds(20)
    now = baseTime.plusSeconds(30)
    assertThat(provider.analyze(fileA)).isEqualTo(DiagnosticResult.NO_UPDATE)
    assertThat(attempts.get()).isEqualTo(2)

    // Next timer tick at t+40 without any further edit must still recompile
    // because the cached timestamp remained at t+10 (< t+20).
    now = baseTime.plusSeconds(40)
    assertThat(provider.analyze(fileA)).isEqualTo(DiagnosticResult(fileA, listOf(updatedDiag)))
    assertThat(attempts.get()).isEqualTo(3)
  }

  @Test
  fun testCompilerFailureDoesNotPoisonTimestamp() {
    val baseTime = Instant.parse("2026-01-01T00:00:00Z")
    var now = baseTime.plusSeconds(10)
    val attempts = AtomicInteger(0)
    val diagA = diagnosticItem("After failure", 4)

    val provider = JavaDiagnosticProvider(
      compilerFactory = {
        mockCompiler {
          if (attempts.incrementAndGet() == 1) {
            throw RuntimeException("Compiler crash")
          }
          createCompileTask(valid = true)
        }
      },
      lastModifiedProvider = { baseTime },
      clock = { now },
      diagnosticsFinder = { _, _ -> listOf(diagA) }
    )

    assertThat(provider.analyze(fileA)).isEqualTo(DiagnosticResult.NO_UPDATE)
    assertThat(attempts.get()).isEqualTo(1)

    now = now.plusSeconds(5)
    assertThat(provider.analyze(fileA)).isEqualTo(DiagnosticResult(fileA, listOf(diagA)))
    assertThat(attempts.get()).isEqualTo(2)
  }

  @Test
  fun testInvalidCompileTaskDoesNotCacheNoUpdateOrBumpTimestamp() {
    val baseTime = Instant.parse("2026-01-01T00:00:00Z")
    var modifiedAt = baseTime
    var now = baseTime.plusSeconds(10)
    val attempts = AtomicInteger(0)
    val validDiag = diagnosticItem("Valid diagnostic", 5)

    val provider = JavaDiagnosticProvider(
      compilerFactory = {
        mockCompiler {
          when (attempts.incrementAndGet()) {
            1 -> createCompileTask(valid = false)
            2 -> createCompileTask(valid = true)
            3 -> createCompileTask(valid = false)
            else -> createCompileTask(valid = true)
          }
        }
      },
      lastModifiedProvider = { modifiedAt },
      clock = { now },
      diagnosticsFinder = { _, _ -> listOf(validDiag) }
    )

    // No prior cache + invalid task -> returns NO_UPDATE without caching it.
    assertThat(provider.analyze(fileA)).isEqualTo(DiagnosticResult.NO_UPDATE)
    assertThat(attempts.get()).isEqualTo(1)

    // Subsequent run without edits must recompile and succeed.
    now = baseTime.plusSeconds(20)
    assertThat(provider.analyze(fileA)).isEqualTo(DiagnosticResult(fileA, listOf(validDiag)))
    assertThat(attempts.get()).isEqualTo(2)

    // File edited -> invalid task falls back to prior cached result for fileA
    // without advancing the cached timestamp.
    modifiedAt = baseTime.plusSeconds(30)
    now = baseTime.plusSeconds(40)
    assertThat(provider.analyze(fileA)).isEqualTo(DiagnosticResult(fileA, listOf(validDiag)))
    assertThat(attempts.get()).isEqualTo(3)

    // Next run without further edits must still recompile because timestamp stayed at t+20.
    now = baseTime.plusSeconds(50)
    assertThat(provider.analyze(fileA)).isEqualTo(DiagnosticResult(fileA, listOf(validDiag)))
    assertThat(attempts.get()).isEqualTo(4)
  }

  @Test
  fun testEditDuringCompilationTriggersFreshAnalysis() {
    val baseTime = Instant.parse("2026-01-01T00:00:00Z")
    var modifiedAt = baseTime
    var now = baseTime.plusSeconds(10)
    val attempts = AtomicInteger(0)
    val firstDiag = diagnosticItem("Stale diagnostic", 1)
    val secondDiag = diagnosticItem("Fresh diagnostic", 2)

    val provider = JavaDiagnosticProvider(
      compilerFactory = {
        mockCompiler {
          val attempt = attempts.incrementAndGet()
          if (attempt == 1) {
            // Simulate user editing the file while compilation is in flight.
            modifiedAt = baseTime.plusSeconds(15)
            now = baseTime.plusSeconds(20)
          }
          createCompileTask(valid = true)
        }
      },
      lastModifiedProvider = { modifiedAt },
      clock = { now },
      diagnosticsFinder = { _, _ ->
        if (attempts.get() == 1) listOf(firstDiag) else listOf(secondDiag)
      }
    )

    // First run captures pre-compile timestamp t+10, while file is edited at t+15.
    assertThat(provider.analyze(fileA)).isEqualTo(DiagnosticResult(fileA, listOf(firstDiag)))
    assertThat(attempts.get()).isEqualTo(1)

    // Because cached timestamp is t+10 (< t+15), next analyze must recompile.
    assertThat(provider.analyze(fileA)).isEqualTo(DiagnosticResult(fileA, listOf(secondDiag)))
    assertThat(attempts.get()).isEqualTo(2)
  }

  @Test
  fun testClearTimestampEvictsOnlyTargetFile() {
    val baseTime = Instant.parse("2026-01-01T00:00:00Z")
    val now = baseTime.plusSeconds(10)
    val compileCounts = mutableMapOf<Path, Int>()
    val diagA = diagnosticItem("Diag A", 1)
    val diagB = diagnosticItem("Diag B", 2)

    val provider = JavaDiagnosticProvider(
      compilerFactory = { file ->
        mockCompiler {
          compileCounts[file] = (compileCounts[file] ?: 0) + 1
          createCompileTask(valid = true)
        }
      },
      lastModifiedProvider = { baseTime },
      clock = { now },
      diagnosticsFinder = { _, file ->
        if (file == fileA) listOf(diagA) else listOf(diagB)
      }
    )

    provider.analyze(fileA)
    provider.analyze(fileB)
    assertThat(compileCounts[fileA]).isEqualTo(1)
    assertThat(compileCounts[fileB]).isEqualTo(1)

    provider.clearTimestamp(fileA)

    // fileA must be recompiled, while fileB must still be served from cache.
    assertThat(provider.analyze(fileA)).isEqualTo(DiagnosticResult(fileA, listOf(diagA)))
    assertThat(provider.analyze(fileB)).isEqualTo(DiagnosticResult(fileB, listOf(diagB)))
    assertThat(compileCounts[fileA]).isEqualTo(2)
    assertThat(compileCounts[fileB]).isEqualTo(1)
  }

  @Test
  fun testCrossThreadCancelStopsAnalysisAndLeavesCacheClean() {
    val baseTime = Instant.parse("2026-01-01T00:00:00Z")
    val now = baseTime.plusSeconds(10)
    val compileStarted = CountDownLatch(1)
    val allowFinish = CountDownLatch(1)
    val attempts = AtomicInteger(0)
    val diagA = diagnosticItem("After cancel", 1)

    val provider = JavaDiagnosticProvider(
      compilerFactory = {
        mockCompiler {
          if (attempts.incrementAndGet() == 1) {
            compileStarted.countDown()
            allowFinish.await(5, TimeUnit.SECONDS)
            ProgressManager.abortIfCancelled()
          }
          createCompileTask(valid = true)
        }
      },
      lastModifiedProvider = { baseTime },
      clock = { now },
      diagnosticsFinder = { _, _ -> listOf(diagA) }
    )

    val resultRef = AtomicReference<DiagnosticResult>()
    val caller = Thread {
      resultRef.set(provider.analyze(fileA))
    }
    caller.start()

    assertThat(compileStarted.await(5, TimeUnit.SECONDS)).isTrue()
    assertThat(provider.isAnalyzing()).isTrue()

    provider.cancel()
    allowFinish.countDown()
    caller.join(5000)

    assertThat(resultRef.get()).isEqualTo(DiagnosticResult.NO_UPDATE)
    assertThat(provider.isAnalyzing()).isFalse()

    // Verify timestamp was not poisoned by the cancelled run.
    assertThat(provider.analyze(fileA)).isEqualTo(DiagnosticResult(fileA, listOf(diagA)))
    assertThat(attempts.get()).isEqualTo(2)
  }

  private fun mockCompiler(onCompile: () -> CompileTask): JavaDiagnosticProvider.CompilerSession {
    return object : JavaDiagnosticProvider.CompilerSession {
      override fun compile(
        file: Path,
        action: (CompileTask) -> DiagnosticResult
      ): DiagnosticResult {
        return action(onCompile())
      }

      override fun destroy() {}
    }
  }

  private fun createCompileTask(valid: Boolean): CompileTask {
    val compileTask = mock<CompileTask>()
    if (valid) {
      setField(compileTask, "task", mock<JavacTaskImpl>())
      setField(compileTask, "roots", listOf(mock<CompilationUnitTree>()))
    } else {
      setField(compileTask, "task", null)
      setField(compileTask, "roots", emptyList<CompilationUnitTree>())
    }
    return compileTask
  }

  private fun setField(target: Any, fieldName: String, value: Any?) {
    val field = CompileTask::class.java.getDeclaredField(fieldName)
    field.isAccessible = true
    field.set(target, value)
  }

  private fun diagnosticItem(message: String, line: Int): DiagnosticItem {
    return DiagnosticItem(
      message = message,
      code = "test.code",
      range = Range(Position(line, 0), Position(line, 5)),
      source = "javac",
      severity = DiagnosticSeverity.ERROR
    )
  }
}
