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

package com.itsaky.androidide.lsp.java.parser.ts

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.eventbus.events.editor.DocumentCloseEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentOpenEvent
import com.itsaky.androidide.lsp.api.IServerSettings
import com.itsaky.androidide.lsp.java.compiler.CompletionInfo
import com.itsaky.androidide.lsp.java.compiler.JavaCompilerConfig
import com.itsaky.androidide.lsp.java.compiler.JavaCompilerImpl
import com.itsaky.androidide.lsp.java.compiler.JavaCompilerService
import com.itsaky.androidide.lsp.java.compiler.SourceFileObject
import com.itsaky.androidide.lsp.java.models.CompilationRequest
import com.itsaky.androidide.lsp.java.models.PartialReparseRequest
import com.itsaky.androidide.lsp.java.providers.CompletionProvider
import com.itsaky.androidide.lsp.java.providers.snippet.JavaSnippetRepository
import com.itsaky.androidide.lsp.models.CompletionParams
import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.preferences.internal.EditorPreferences
import com.itsaky.androidide.progress.ICancelChecker
import com.itsaky.androidide.projects.FileManager
import com.itsaky.androidide.treesitter.TSNode
import com.itsaky.androidide.treesitter.TSParser
import com.itsaky.androidide.treesitter.TSQuery
import com.itsaky.androidide.treesitter.TSQueryCapture
import com.itsaky.androidide.treesitter.TSQueryCursor
import com.itsaky.androidide.treesitter.TSQueryMatch
import com.itsaky.androidide.treesitter.TSTree
import com.itsaky.androidide.utils.Environment
import com.itsaky.androidide.utils.VMUtils
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import jdkx.tools.JavaFileObject
import openjdk.tools.javac.util.Context
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Repeatable benchmark measuring p50/p95 latencies, parse counts, and query compilations
 * for [JavaCompilerImpl.parse] and [CompletionProvider.compileAndComplete] on a fixed
 * Java source set.
 */
class CompletionParseBenchmarkTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private val openedFiles = mutableListOf<Path>()

  @Before
  fun setUp() {
    if (Environment.ANDROID_JAR == null) {
      Environment.ANDROID_JAR = tempFolder.newFile("android-bench-stub.jar")
    }
    if (Environment.JAVA_HOME == null) {
      Environment.JAVA_HOME = java.io.File(requireNotNull(System.getProperty("java.home")))
    }
    TSJavaParser.resetForTesting()
    TSMethodPruner.resetQueryForTesting()
  }

  @After
  fun tearDown() {
    for (file in openedFiles) {
      FileManager.onDocumentClose(DocumentCloseEvent(file, Range.NONE))
    }
    TSJavaParser.resetForTesting()
    TSMethodPruner.resetQueryForTesting()
    unmockkAll()
  }

  private fun buildFixedJavaSource(className: String, methodCount: Int = 20): String {
    return buildString {
      appendLine("public class $className {")
      for (i in 1..methodCount) {
        appendLine("  public int method$i(int x) {")
        appendLine("    int sum = x + $i;")
        appendLine("    String label = \"item_\" + sum;")
        appendLine("    return label.length() + sum;")
        appendLine("  }")
      }
      appendLine("}")
    }
  }

  private fun findMethodBodyRanges(source: String): List<Pair<Int, Int>> {
    val ranges = mutableListOf<Pair<Int, Int>>()
    var depth = 0
    var start = -1
    for (i in source.indices) {
      when (source[i]) {
        '{' -> {
          depth++
          if (depth == 2) start = i
        }
        '}' -> {
          if (depth == 2 && start >= 0) {
            ranges.add(start to (i + 1))
            start = -1
          }
          depth--
        }
      }
    }
    return ranges
  }

  private fun percentileMs(samplesNanos: List<Long>, p: Double): Double {
    val sorted = samplesNanos.sorted()
    val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
    return sorted[idx] / 1_000_000.0
  }

  @Test
  fun benchmarkJavaCompilerImplParse_baselineVsPostFix() {
    mockkStatic(VMUtils::class)
    every { VMUtils.isJvm() } returns false

    val files = (1..5).map { idx ->
      val content = buildFixedJavaSource("BenchSource$idx", methodCount = 20)
      val file = tempFolder.newFile("BenchSource$idx.java")
      file.writeText(content)
      file.toPath() to content
    }

    val parseCalls = AtomicInteger(0)
    val queryCreateCalls = AtomicInteger(0)

    fun configureTreeSitter(simulateNativeParseMicros: Long, simulateQueryCreateMicros: Long) {
      parseCalls.set(0)
      queryCreateCalls.set(0)

      TSMethodPruner.resetQueryForTesting(
        queryFactory = {
          queryCreateCalls.incrementAndGet()
          if (simulateQueryCreateMicros > 0) {
            val end = System.nanoTime() + simulateQueryCreateMicros * 1_000L
            while (System.nanoTime() < end) { /* busy wait for deterministic native cost */ }
          }
          mockk<TSQuery>(relaxed = true).also { q ->
            every { q.canAccess() } returns true
          }
        },
        cursorFactory = {
          var matches: Iterator<TSQueryMatch> = emptyList<TSQueryMatch>().iterator()
          mockk<TSQueryCursor>(relaxed = true).also { cursor ->
            every { cursor.exec(any(), any()) } answers {
              val root = secondArg<TSNode>()
              val ranges = findMethodBodyRanges(root.nodeString ?: "")
              matches = ranges.mapIndexed { idx, (start, end) ->
                val node = mockk<TSNode>(relaxed = true).also { n ->
                  every { n.startByte } returns start * 2
                  every { n.endByte } returns end * 2
                }
                val capture = mockk<TSQueryCapture>(relaxed = true).also { c ->
                  every { c.node } returns node
                }
                mockk<TSQueryMatch>(relaxed = true).also { m ->
                  every { m.captures } returns arrayOf(capture)
                  every { m.id } returns idx
                }
              }.iterator()
            }
            every { cursor.nextMatch() } answers {
              if (matches.hasNext()) matches.next() else null
            }
          }
        }
      )

      TSJavaParser.resetForTesting {
        mockk<TSParser>(relaxed = true).also { parser ->
          every { parser.isParsing } returns false
          every { parser.parseString(any<String>()) } answers {
            parseCalls.incrementAndGet()
            if (simulateNativeParseMicros > 0) {
              val end = System.nanoTime() + simulateNativeParseMicros * 1_000L
              while (System.nanoTime() < end) { /* busy wait for deterministic native cost */ }
            }
            val src = firstArg<String>()
            val closed = AtomicBoolean(false)
            val root = mockk<TSNode>(relaxed = true).also { n ->
              every { n.canAccess() } answers { !closed.get() }
              every { n.nodeString } returns src
            }
            mockk<TSTree>(relaxed = true).also { t ->
              every { t.canAccess() } answers { !closed.get() }
              every { t.rootNode } answers {
                check(!closed.get()) { "Closed tree accessed" }
                root
              }
              every { t.close() } answers { closed.set(true) }
            }
          }
        }
      }
    }

    val parseMethod = JavaCompilerImpl::class.java.getDeclaredMethod(
      "parse",
      JavaFileObject::class.java,
      CharSequence::class.java
    ).apply { isAccessible = true }

    val iterations = 15
    val totalCalls = iterations * files.size

    // Baseline simulation: changing timestamp per call (as Instant.now() caused) + fresh query per call
    configureTreeSitter(simulateNativeParseMicros = 1_500, simulateQueryCreateMicros = 400)
    val baselineLatencies = ArrayList<Long>(totalCalls)
    val baseContext = Context()
    val baseConfig = JavaCompilerConfig.instance(baseContext)
    val baseCompiler = JavaCompilerImpl(baseContext)
    var syntheticMillis = 1_700_000_000_000L

    for (iter in 0 until iterations) {
      for ((path, content) in files) {
        syntheticMillis += 10
        val fileObj = SourceFileObject(path, content, Instant.ofEpochMilli(syntheticMillis))
        baseConfig.files = setOf(fileObj)
        baseConfig.completionInfo = CompletionInfo(Position(2, 10, content.indexOf("int sum")))
        TSMethodPruner.resetQueryForTesting(
          queryFactory = TSMethodPruner.queryFactory,
          cursorFactory = TSMethodPruner.cursorFactory
        )
        val t0 = System.nanoTime()
        parseMethod.invoke(baseCompiler, fileObj, content)
        baselineLatencies.add(System.nanoTime() - t0)
      }
    }
    val baselineParseCount = parseCalls.get()
    val baselineQueryCount = queryCreateCalls.get()

    // Post-fix: stable timestamp + TSParseCache reuse + hoisted TSQuery
    configureTreeSitter(simulateNativeParseMicros = 1_500, simulateQueryCreateMicros = 400)
    val postFixLatencies = ArrayList<Long>(totalCalls)
    val fixContext = Context()
    val fixConfig = JavaCompilerConfig.instance(fixContext)
    val fixCompiler = JavaCompilerImpl(fixContext)
    val stableTimestamp = Instant.ofEpochMilli(1_700_000_000_000L)

    for (iter in 0 until iterations) {
      for ((path, content) in files) {
        val fileObj = SourceFileObject(path, content, stableTimestamp)
        fixConfig.files = setOf(fileObj)
        fixConfig.completionInfo = CompletionInfo(Position(2, 10, content.indexOf("int sum")))
        val t0 = System.nanoTime()
        parseMethod.invoke(fixCompiler, fileObj, content)
        postFixLatencies.add(System.nanoTime() - t0)
      }
    }
    val postFixParseCount = parseCalls.get()
    val postFixQueryCount = queryCreateCalls.get()

    val baselineP50 = percentileMs(baselineLatencies, 0.50)
    val baselineP95 = percentileMs(baselineLatencies, 0.95)
    val postFixP50 = percentileMs(postFixLatencies, 0.50)
    val postFixP95 = percentileMs(postFixLatencies, 0.95)

    println(
      "[BENCHMARK JavaCompilerImpl.parse] calls=$totalCalls | " +
        "baseline(p50=${"%.3f".format(baselineP50)}ms, p95=${"%.3f".format(baselineP95)}ms, parses=$baselineParseCount, queries=$baselineQueryCount) | " +
        "postFix(p50=${"%.3f".format(postFixP50)}ms, p95=${"%.3f".format(postFixP95)}ms, parses=$postFixParseCount, queries=$postFixQueryCount)"
    )

    assertThat(baselineParseCount).isEqualTo(totalCalls)
    assertThat(baselineQueryCount).isEqualTo(totalCalls)
    assertThat(postFixParseCount).isEqualTo(files.size)
    assertThat(postFixQueryCount).isEqualTo(1)
    assertThat(postFixP50).isLessThan(baselineP50)
    assertThat(postFixP95).isLessThan(baselineP95)
  }

  @Test
  fun benchmarkCompletionProviderCompileAndComplete_baselineVsPostFix() {
    mockkObject(EditorPreferences)
    every { EditorPreferences.tabSize } returns 4
    mockkObject(JavaSnippetRepository)
    every { JavaSnippetRepository.snippets } returns emptyMap()

    val content = buildFixedJavaSource("CompletionBench", methodCount = 25)
    val file = tempFolder.newFile("CompletionBench.java")
    file.writeText(content)
    val path = file.toPath()
    openedFiles.add(path)
    FileManager.onDocumentOpen(DocumentOpenEvent(path, content, 1))

    val cursorIdx = content.indexOf("label.length()")
    val params = CompletionParams(Position(4, 11, cursorIdx), path, ICancelChecker.NOOP).apply {
      prefix = "label"
    }

    val iterations = 15

    // Baseline: using fresh Instant.now() per request (the old CompletionProvider.compileAndComplete behavior)
    val baselineCompiler = JavaCompilerService(null)
    val baselineLatencies = ArrayList<Long>(iterations)
    var baselineCompiles = 0
    val needsCompMethod = JavaCompilerService::class.java.getDeclaredMethod(
      "needsCompilation",
      Collection::class.java
    ).apply { isAccessible = true }

    for (i in 0 until iterations) {
      val source = SourceFileObject(path, content, Instant.ofEpochMilli(1_700_000_000_000L + i + 1))
      val req = CompilationRequest(listOf(source), PartialReparseRequest(cursorIdx.toLong(), content))
      if (needsCompMethod.invoke(baselineCompiler, req.sources) == true) {
        baselineCompiles++
      }
      val t0 = System.nanoTime()
      baselineCompiler.compile(req).get { it.roots.size }
      baselineLatencies.add(System.nanoTime() - t0)
    }
    baselineCompiler.close()

    // Post-fix: real CompletionProvider.compileAndComplete using FileManager.INSTANCE.getLastModified(file)
    val postFixCompiler = JavaCompilerService(null)
    val provider = CompletionProvider()
    provider.reset(postFixCompiler, mockk<IServerSettings>(relaxed = true), null, null)
    val compileAndCompleteMethod = CompletionProvider::class.java.getDeclaredMethod(
      "compileAndComplete",
      String::class.java,
      CompletionParams::class.java,
      PartialReparseRequest::class.java
    ).apply { isAccessible = true }

    val postFixLatencies = ArrayList<Long>(iterations)
    var postFixCompiles = 0
    val stableSource = SourceFileObject(path, content, FileManager.getLastModified(path))

    for (i in 0 until iterations) {
      if (needsCompMethod.invoke(postFixCompiler, listOf(stableSource)) == true) {
        postFixCompiles++
      }
      val t0 = System.nanoTime()
      compileAndCompleteMethod.invoke(
        provider,
        content,
        params,
        PartialReparseRequest(cursorIdx.toLong(), content)
      )
      postFixLatencies.add(System.nanoTime() - t0)
    }
    postFixCompiler.close()

    val baselineP50 = percentileMs(baselineLatencies, 0.50)
    val baselineP95 = percentileMs(baselineLatencies, 0.95)
    val postFixP50 = percentileMs(postFixLatencies, 0.50)
    val postFixP95 = percentileMs(postFixLatencies, 0.95)

    println(
      "[BENCHMARK CompletionProvider.compileAndComplete] calls=$iterations | " +
        "baseline(p50=${"%.3f".format(baselineP50)}ms, p95=${"%.3f".format(baselineP95)}ms, compiles=$baselineCompiles) | " +
        "postFix(p50=${"%.3f".format(postFixP50)}ms, p95=${"%.3f".format(postFixP95)}ms, compiles=$postFixCompiles)"
    )

    assertThat(baselineCompiles).isEqualTo(iterations)
    assertThat(postFixCompiles).isEqualTo(1)
    assertThat(postFixP50).isLessThan(baselineP50)
  }
}
