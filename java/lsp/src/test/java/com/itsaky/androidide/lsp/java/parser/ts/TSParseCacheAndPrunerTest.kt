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
import com.itsaky.androidide.eventbus.events.file.FileDeletionEvent
import com.itsaky.androidide.eventbus.events.file.FileRenameEvent
import com.itsaky.androidide.javac.services.compiler.ReusableContext
import com.itsaky.androidide.lsp.api.IServerSettings
import com.itsaky.androidide.lsp.java.compiler.CompletionInfo
import com.itsaky.androidide.lsp.java.compiler.JavaCompilerConfig
import com.itsaky.androidide.lsp.java.compiler.JavaCompilerImpl
import com.itsaky.androidide.lsp.java.compiler.JavaCompilerService
import com.itsaky.androidide.lsp.java.compiler.SourceFileObject
import com.itsaky.androidide.lsp.java.models.CompilationRequest
import com.itsaky.androidide.lsp.java.providers.CompletionProvider
import com.itsaky.androidide.lsp.models.CompletionParams
import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.progress.ICancelChecker
import com.itsaky.androidide.projects.FileManager
import com.itsaky.androidide.treesitter.TSLanguage
import com.itsaky.androidide.treesitter.TSNode
import com.itsaky.androidide.treesitter.TSParser
import com.itsaky.androidide.treesitter.TSQuery
import com.itsaky.androidide.treesitter.TSQueryCapture
import com.itsaky.androidide.treesitter.TSQueryCursor
import com.itsaky.androidide.treesitter.TSQueryMatch
import com.itsaky.androidide.treesitter.TSTree
import com.itsaky.androidide.treesitter.java.TSLanguageJava
import com.itsaky.androidide.utils.Environment
import com.itsaky.androidide.utils.VMUtils
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import jdkx.tools.JavaFileObject
import openjdk.tools.javac.util.Context
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class TSParseCacheAndPrunerTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private val parseCalls = AtomicInteger(0)
  private val queryCreateCalls = AtomicInteger(0)
  private val cursorCreateCalls = AtomicInteger(0)
  private val cursorCloseCalls = AtomicInteger(0)
  private val createdTrees = CopyOnWriteArrayList<TrackedTree>()
  private val openedFiles = mutableListOf<Path>()

  private class TrackedTree(
    val tree: TSTree,
    val closedCount: AtomicInteger = AtomicInteger(0),
    val isClosed: AtomicBoolean = AtomicBoolean(false),
    val rootNode: TSNode
  )

  @Before
  fun setUp() {
    parseCalls.set(0)
    queryCreateCalls.set(0)
    cursorCreateCalls.set(0)
    cursorCloseCalls.set(0)
    createdTrees.clear()
    openedFiles.clear()

    TSMethodPruner.resetQueryForTesting()
    setupTreeSitterMocks()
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

  private fun setupTreeSitterMocks() {
    TSMethodPruner.resetQueryForTesting(
      queryFactory = {
        queryCreateCalls.incrementAndGet()
        val queryClosed = AtomicBoolean(false)
        mockk<TSQuery>(relaxed = true).also { query ->
          every { query.canAccess() } answers { !queryClosed.get() }
          every { query.close() } answers { queryClosed.set(true) }
        }
      },
      cursorFactory = {
        cursorCreateCalls.incrementAndGet()
        var matches: Iterator<TSQueryMatch> = emptyList<TSQueryMatch>().iterator()
        val cursorClosed = AtomicBoolean(false)
        mockk<TSQueryCursor>(relaxed = true).also { cursor ->
          every { cursor.exec(any(), any()) } answers {
            val query = firstArg<TSQuery>()
            val root = secondArg<TSNode>()
            check(query.canAccess()) { "Attempted to execute a closed TSQuery" }
            check(root.canAccess()) { "Attempted to query a closed TSNode/TSTree" }
            val methodRanges = findMethodBodyRanges(root.nodeString ?: "")
            matches = methodRanges.mapIndexed { idx, (start, end) ->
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
          every { cursor.close() } answers {
            if (cursorClosed.compareAndSet(false, true)) {
              cursorCloseCalls.incrementAndGet()
            }
          }
        }
      }
    )

    TSJavaParser.resetForTesting {
      mockk<TSParser>(relaxed = true).also { parser ->
        every { parser.isParsing } returns false
        every { parser.parseString(any<String>()) } answers {
          parseCalls.incrementAndGet()
          val source = firstArg<String>()
          createTrackedTree(source).tree
        }
      }
    }
  }

  private fun createTrackedTree(source: String): TrackedTree {
    val closedCount = AtomicInteger(0)
    val isClosed = AtomicBoolean(false)

    val rootNode = mockk<TSNode>(relaxed = true).also { node ->
      every { node.canAccess() } answers { !isClosed.get() }
      every { node.nodeString } returns source
    }

    val tree = mockk<TSTree>(relaxed = true).also { t ->
      every { t.canAccess() } answers { !isClosed.get() }
      every { t.rootNode } answers {
        check(!isClosed.get()) { "Attempted to access rootNode on closed TSTree" }
        rootNode
      }
      every { t.close() } answers {
        isClosed.set(true)
        closedCount.incrementAndGet()
      }
    }

    return TrackedTree(tree, closedCount, isClosed, rootNode).also {
      createdTrees.add(it)
    }
  }

  /**
   * Finds `{ ... }` ranges for method declarations (nested inside the top-level class body)
   * so tests exercise real TSMethodPruner byte-offset math without needing Android Bionic .so.
   */
  private fun findMethodBodyRanges(source: String): List<Pair<Int, Int>> {
    val ranges = mutableListOf<Pair<Int, Int>>()
    var depth = 0
    var methodBodyStart = -1
    for (i in source.indices) {
      when (source[i]) {
        '{' -> {
          depth++
          if (depth == 2) {
            methodBodyStart = i
          }
        }
        '}' -> {
          if (depth == 2 && methodBodyStart >= 0) {
            ranges.add(methodBodyStart to (i + 1))
            methodBodyStart = -1
          }
          depth--
        }
      }
    }
    return ranges
  }

  private fun createJavaFile(name: String, content: String): Path {
    val file = tempFolder.newFile(name)
    file.writeText(content)
    return file.toPath()
  }

  @Test
  fun repeatedParse_sameTimestampAndContents_hitsCacheAndPrunesWithoutClosedTreeError() {
    val source = """
      class Sample {
        void first() { int a = 1; }
        void second() { int b = 2; }
      }
    """.trimIndent()
    val path = createJavaFile("Sample.java", source)
    val timestamp = Instant.ofEpochMilli(1_700_000_000_000L)
    val file1 = SourceFileObject(path, source, timestamp)
    val file2 = SourceFileObject(path, source, timestamp)

    val cursorInFirst = source.indexOf("int a")

    val pruned1 = TSJavaParser.withParseResult(file1, source) { result ->
      val sb = StringBuilder(source)
      TSMethodPruner.prune(sb, result.tree, cursorInFirst)
      sb.toString()
    }

    val pruned2 = TSJavaParser.withParseResult(file2, source) { result ->
      assertThat(result.tree.canAccess()).isTrue()
      val sb = StringBuilder(source)
      TSMethodPruner.prune(sb, result.tree, cursorInFirst)
      sb.toString()
    }

    assertThat(parseCalls.get()).isEqualTo(1)
    assertThat(createdTrees).hasSize(1)
    assertThat(createdTrees[0].closedCount.get()).isEqualTo(0)
    assertThat(pruned1).isEqualTo(pruned2)
    assertThat(pruned1).contains("int a = 1;")
    assertThat(pruned1).doesNotContain("int b = 2;")
  }

  @Test
  fun parse_sameTimestampDifferentContents_missesCacheAndReparsesAndClosesOldTreeOnce() {
    val source1 = """
      class CursorMove {
        void first() { int a = 1; }
        void second() { int b = 2 }
      }
    """.trimIndent()
    // Simulate cursor moving to second() where CompletionProvider inserts ';' at end of line
    val source2 = """
      class CursorMove {
        void first() { int a = 1; }
        void second() { int b = 2; }
      }
    """.trimIndent()
    val path = createJavaFile("CursorMove.java", source1)
    val timestamp = Instant.ofEpochMilli(1_700_000_000_000L)

    val file1 = SourceFileObject(path, source1, timestamp)
    val file2 = SourceFileObject(path, source2, timestamp)

    val result1 = TSJavaParser.parse(file1)
    val result2 = TSJavaParser.parse(file2)

    assertThat(parseCalls.get()).isEqualTo(2)
    assertThat(result1.contentHash).isNotEqualTo(result2.contentHash)
    assertThat(createdTrees).hasSize(2)
    // Replaced tree is closed exactly once; new cached tree remains open
    assertThat(createdTrees[0].closedCount.get()).isEqualTo(1)
    assertThat(createdTrees[1].closedCount.get()).isEqualTo(0)
  }

  @Test
  fun evictionAndClose_eachCachedTreeClosedExactlyOnce() {
    val timestamp = Instant.ofEpochMilli(1_700_000_000_000L)
    // Cache maxSize is 15; insert 20 distinct files so 5 are evicted via LRU
    for (i in 1..20) {
      val content = "class File$i { void m() { int x = $i; } }"
      val path = createJavaFile("File$i.java", content)
      TSJavaParser.parse(SourceFileObject(path, content, timestamp))
    }

    assertThat(createdTrees).hasSize(20)
    // First 5 evicted -> closed exactly once
    for (i in 0 until 5) {
      assertThat(createdTrees[i].closedCount.get()).isEqualTo(1)
    }
    // Remaining 15 still cached -> open
    for (i in 5 until 20) {
      assertThat(createdTrees[i].closedCount.get()).isEqualTo(0)
    }

    // Closing TSJavaParser evicts all remaining entries and closes each tree exactly once
    TSJavaParser.close()
    for (tracked in createdTrees) {
      assertThat(tracked.closedCount.get()).isEqualTo(1)
    }
  }

  @Test
  fun onFileDeletedAndRenamed_closeRemovedTreeOnceAndDoNotReinsertClosedTree() {
    val content = "class RenameMe { void f() { int x = 1; } }"
    val oldPath = createJavaFile("RenameMe.java", content)
    val newPath = createJavaFile("Renamed.java", content)
    val timestamp = Instant.ofEpochMilli(1_700_000_000_000L)

    TSJavaParser.parse(SourceFileObject(oldPath, content, timestamp))
    assertThat(createdTrees).hasSize(1)
    assertThat(createdTrees[0].closedCount.get()).isEqualTo(0)

    TSJavaParser.onFileRenamed(FileRenameEvent(oldPath.toFile(), newPath.toFile()))
    assertThat(createdTrees[0].closedCount.get()).isEqualTo(1)

    // Parsing newPath must produce a fresh live tree, NOT a closed tree from rename
    TSJavaParser.withParseResult(SourceFileObject(newPath, content, timestamp), content) { res ->
      assertThat(res.tree.canAccess()).isTrue()
    }
    assertThat(createdTrees).hasSize(2)
    assertThat(createdTrees[1].closedCount.get()).isEqualTo(0)

    TSJavaParser.onFileDeleted(FileDeletionEvent(newPath.toFile()))
    assertThat(createdTrees[1].closedCount.get()).isEqualTo(1)
  }

  @Test
  fun concurrentDeleteDuringWithParseResult_waitsUntilPruningCompletes() {
    val content = "class Concurrent { void a() { int x = 1; } void b() { int y = 2; } }"
    val path = createJavaFile("Concurrent.java", content)
    val timestamp = Instant.ofEpochMilli(1_700_000_000_000L)
    val file = SourceFileObject(path, content, timestamp)

    // Warm the cache
    TSJavaParser.parse(file)
    assertThat(createdTrees).hasSize(1)

    val enteredBorrow = CountDownLatch(1)
    val deleteCompleted = CountDownLatch(1)
    val treeClosedDuringBorrow = AtomicBoolean(false)

    val deleteThread = Thread {
      enteredBorrow.await(5, TimeUnit.SECONDS)
      TSJavaParser.onFileDeleted(FileDeletionEvent(path.toFile()))
      deleteCompleted.countDown()
    }
    deleteThread.start()

    TSJavaParser.withParseResult(file, content) { result ->
      enteredBorrow.countDown()
      // Give the delete thread time to attempt cache removal while we hold the borrow lock
      Thread.sleep(50)
      if (!result.tree.canAccess()) {
        treeClosedDuringBorrow.set(true)
      }
      val sb = StringBuilder(content)
      TSMethodPruner.prune(sb, result.tree, content.indexOf("int x"))
      assertThat(result.tree.canAccess()).isTrue()
    }

    assertThat(deleteCompleted.await(5, TimeUnit.SECONDS)).isTrue()
    assertThat(treeClosedDuringBorrow.get()).isFalse()
    assertThat(createdTrees[0].closedCount.get()).isEqualTo(1)
  }

  @Test
  fun methodPruner_compilesQueryOnceAcrossMultiFileBatchAndCreatesCursorPerCall() {
    val timestamp = Instant.ofEpochMilli(1_700_000_000_000L)
    val fileCount = 5
    for (i in 1..fileCount) {
      val source = """
        class Batch$i {
          void keep() { int keepVar = $i; }
          void drop() { int dropVar = ${i * 10}; }
        }
      """.trimIndent()
      val path = createJavaFile("Batch$i.java", source)
      val file = SourceFileObject(path, source, timestamp)

      val pruned = TSJavaParser.withParseResult(file, source) { result ->
        val sb = StringBuilder(source)
        TSMethodPruner.prune(sb, result.tree, source.indexOf("keepVar"))
        sb.toString()
      }

      assertThat(pruned).contains("int keepVar = $i;")
      assertThat(pruned).doesNotContain("dropVar")
      assertThat(pruned).contains("{")
      assertThat(pruned).contains("}")
    }

    assertThat(queryCreateCalls.get()).isEqualTo(1)
    assertThat(cursorCreateCalls.get()).isEqualTo(fileCount)
    assertThat(cursorCloseCalls.get()).isEqualTo(fileCount)
  }

  @Test
  fun javaCompilerImplParse_reusesCachedTreeWithoutClosingIt() {
    mockkStatic(VMUtils::class)
    every { VMUtils.isJvm() } returns false

    val source = """
      class CompilerParseTest {
        void alpha() { int a = 1; }
        void beta() { int b = 2; }
      }
    """.trimIndent()
    val path = createJavaFile("CompilerParseTest.java", source)
    val timestamp = Instant.ofEpochMilli(1_700_000_000_000L)
    val file = SourceFileObject(path, source, timestamp)

    val context = Context()
    val config = JavaCompilerConfig.instance(context)
    config.files = setOf(file)
    config.completionInfo = CompletionInfo(Position(1, 20, source.indexOf("int a")))

    val compiler = JavaCompilerImpl(context)
    val parseMethod = JavaCompilerImpl::class.java.getDeclaredMethod(
      "parse",
      JavaFileObject::class.java,
      CharSequence::class.java
    ).apply { isAccessible = true }

    val unit1 = parseMethod.invoke(compiler, file, source)
    val unit2 = parseMethod.invoke(compiler, file, source)

    assertThat(unit1).isNotNull()
    assertThat(unit2).isNotNull()
    assertThat(parseCalls.get()).isEqualTo(1)
    assertThat(queryCreateCalls.get()).isEqualTo(1)
    assertThat(createdTrees).hasSize(1)
    assertThat(createdTrees[0].closedCount.get()).isEqualTo(0)
  }

  @Test
  fun completionProvider_usesStableFileManagerTimestampAndPreservesNeedsCompilation() {
    val source = """
      class StableTimestamp {
        void first() {
          String s = "hello";
          s
        }
        void second() {
          int n = 42;
          n
        }
      }
    """.trimIndent()
    val path = createJavaFile("StableTimestamp.java", source)
    openedFiles.add(path)
    FileManager.onDocumentOpen(DocumentOpenEvent(path, source, 1))
    val expectedModified = FileManager.getLastModified(path).toEpochMilli()

    if (Environment.ANDROID_JAR == null) {
      Environment.ANDROID_JAR = tempFolder.newFile("android-stub.jar")
    }
    val capturedRequests = mutableListOf<CompilationRequest>()
    val mockCompiler = mockk<JavaCompilerService>(relaxed = true).apply {
      compiler = mockk(relaxed = true)
    }
    val requestSlot = slot<CompilationRequest>()
    val syncTask = com.itsaky.androidide.lsp.java.compiler.SynchronizedTask().apply {
      setTask(mockk(relaxed = true))
    }
    every { mockCompiler.synchronizedTask } returns syncTask
    every { mockCompiler.compile(capture(requestSlot)) } answers {
      capturedRequests.add(requestSlot.captured)
      syncTask
    }

    val provider = CompletionProvider()
    provider.reset(mockCompiler, mockk<IServerSettings>(relaxed = true), null, null)

    val cursorInFirst = source.indexOf("s\n") + 1
    val params1 = CompletionParams(Position(3, 5, cursorInFirst), path, ICancelChecker.NOOP).apply {
      prefix = "s"
    }

    provider.complete(params1)
    Thread.sleep(15) // Ensure Instant.now() would have advanced if still used
    provider.complete(params1)

    assertThat(capturedRequests).hasSize(2)
    val source1 = capturedRequests[0].sources.single()
    val source2 = capturedRequests[1].sources.single()

    assertThat(source1.lastModified).isEqualTo(expectedModified)
    assertThat(source2.lastModified).isEqualTo(expectedModified)
    assertThat(source1).isEqualTo(source2)

    // Verify JavaCompilerService.needsCompilation behavior with real cachedModified semantics:
    // 1) Identical fixed buffer + same timestamp -> no recompilation needed
    // 2) Cursor moved to another line (different fixed buffer, same timestamp) -> recompilation IS needed
    val cursorInSecond = source.indexOf("n\n") + 1
    val params2 = CompletionParams(Position(7, 5, cursorInSecond), path, ICancelChecker.NOOP).apply {
      prefix = "n"
    }
    provider.complete(params2)
    val source3 = capturedRequests[2].sources.single()

    assertThat(source3.lastModified).isEqualTo(expectedModified)
    assertThat(source3).isNotEqualTo(source1)

    val realCompilerService = JavaCompilerService(null)
    val needsCompilationMethod = JavaCompilerService::class.java.getDeclaredMethod(
      "needsCompilation",
      Collection::class.java
    ).apply { isAccessible = true }
    val updateCacheMethod = JavaCompilerService::class.java.getDeclaredMethod(
      "updateModificationCache",
      CompilationRequest::class.java
    ).apply { isAccessible = true }

    updateCacheMethod.invoke(realCompilerService, capturedRequests[0])
    assertThat(needsCompilationMethod.invoke(realCompilerService, listOf(source2))).isEqualTo(false)
    assertThat(needsCompilationMethod.invoke(realCompilerService, listOf(source3))).isEqualTo(true)
  }
}
