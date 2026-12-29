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

package com.itsaky.androidide.editor.language.treesitter

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.treesitter.TSInputEdit
import com.itsaky.androidide.treesitter.TSLanguage
import com.itsaky.androidide.treesitter.TSParser
import com.itsaky.androidide.treesitter.TSPoint
import com.itsaky.androidide.treesitter.TSQuery
import com.itsaky.androidide.treesitter.TSQueryCursor
import com.itsaky.androidide.treesitter.TSTree
import com.itsaky.androidide.treesitter.TreeSitter
import com.itsaky.androidide.treesitter.java.TSLanguageJava
import com.itsaky.androidide.treesitter.json.TSLanguageJson
import com.itsaky.androidide.treesitter.predicate.SetDirectiveHandler
import com.itsaky.androidide.treesitter.xml.TSLanguageXml
import com.itsaky.androidide.utils.IntPair
import io.github.rosemoe.sora.editor.ts.TsAnalyzeManager
import io.github.rosemoe.sora.editor.ts.TsAnalyzeWorker
import io.github.rosemoe.sora.editor.ts.TsLanguageSpec
import io.github.rosemoe.sora.editor.ts.TsTheme
import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.text.ContentReference
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class TreeSitterIndentProviderTest {

  companion object {
    private const val INDENT_SIZE = 4
    private const val MINIMAL_HIGHLIGHT_QUERY = "(ERROR) @error"

    private val nativeAvailable: Boolean by lazy {
      try {
        TreeSitter.loadLibrary()
        TSLanguageJava.getInstance()
        TSLanguageJson.getInstance()
        TSLanguageXml.getInstance()
        true
      } catch (_: Throwable) {
        false
      }
    }

    private fun loadIndentsQueryScm(lang: String): String {
      val candidates = listOf(
        File("src/main/assets/editor/treesitter/$lang/indents.scm"),
        File("editor/impl/src/main/assets/editor/treesitter/$lang/indents.scm")
      )
      val file = candidates.firstOrNull { it.isFile }
        ?: error("Could not locate indents.scm for '$lang' from ${File(".").absolutePath}")
      return file.readText()
    }
  }

  // ---------------------------------------------------------------------------
  // Pure-JVM unit tests (always run even without native Tree-sitter libraries)
  // ---------------------------------------------------------------------------

  @Test
  fun `computeIndentByteRange bounds non-blank target line`() {
    val content = Content("line0\nline1_abc\nline2\n")
    val range = TreeSitterIndentProvider.computeIndentByteRange(
      content = content,
      positions = longArrayOf(IntPair.pack(1, 0))
    )
    assertThat(range).isNotNull()

    val line1Start = content.indexer.getCharPosition(1, 0).index
    val line1End = line1Start + content.getColumnCount(1) + 1 // includes '\n'
    assertThat(range!!.startByte).isEqualTo(line1Start shl 1)
    assertThat(range.endByte).isEqualTo(line1End shl 1)
  }

  @Test
  fun `computeIndentByteRange includes previousNonBlankLine for blank target line`() {
    val content = Content("class A {\n    void f() {\n\n\n    }\n}\n")
    // Line 3 is blank; previous non-blank line is line 1 ("    void f() {")
    val range = TreeSitterIndentProvider.computeIndentByteRange(
      content = content,
      positions = longArrayOf(IntPair.pack(3, 0))
    )
    assertThat(range).isNotNull()

    val line1Start = content.indexer.getCharPosition(1, 0).index
    val line3End = content.indexer.getCharPosition(3, 0).index + content.getColumnCount(3) + 1
    assertThat(range!!.startByte).isEqualTo(line1Start shl 1)
    assertThat(range.endByte).isEqualTo(line3End shl 1)
  }

  @Test
  fun `computeIndentByteRange spans multiple requested positions`() {
    val content = Content("a\n\nb\nc\nd\n")
    val range = TreeSitterIndentProvider.computeIndentByteRange(
      content = content,
      positions = longArrayOf(IntPair.pack(1, 0), IntPair.pack(3, 0))
    )
    assertThat(range).isNotNull()

    // Line 1 is blank so previousNonBlankLine(1) == 0; maxLine == 3
    val line0Start = content.indexer.getCharPosition(0, 0).index
    val line3End = content.indexer.getCharPosition(3, 0).index + content.getColumnCount(3) + 1
    assertThat(range!!.startByte).isEqualTo(line0Start shl 1)
    assertThat(range.endByte).isEqualTo(line3End shl 1)
  }

  @Test
  fun `computeIndentByteRange returns null for empty content or out of bounds lines`() {
    val empty = Content("")
    assertThat(
      TreeSitterIndentProvider.computeIndentByteRange(empty, longArrayOf(IntPair.pack(0, 0)))
    ).isNull()

    val content = Content("hello\nworld")
    assertThat(
      TreeSitterIndentProvider.computeIndentByteRange(content, longArrayOf(IntPair.pack(99, 0)))
    ).isNull()
  }

  // ---------------------------------------------------------------------------
  // Native Tree-sitter tests (run whenever host/device native libs are loaded)
  // ---------------------------------------------------------------------------

  @Test
  fun `short-circuits TSQuery EMPTY and closed query with zero parser allocations`() {
    assumeTrue("Native Tree-sitter library is not available on java.library.path", nativeAvailable)

    val source = "class Demo {\n    void run() {\n    }\n}\n"
    val content = Content(source)
    val tsSpec = TsLanguageSpec(TSLanguageJava.getInstance(), MINIMAL_HIGHLIGHT_QUERY)
    val langSpec = TreeSitterLanguageSpec(tsSpec, indentsQueryScm = "")
    assertThat(langSpec.indentsQuery).isEqualTo(TSQuery.EMPTY)

    val harness = createStaleHarness(tsSpec, content)
    val parserAllocations = AtomicInteger(0)
    val provider = TreeSitterIndentProvider(langSpec, harness.worker, INDENT_SIZE).apply {
      parserFactory = {
        parserAllocations.incrementAndGet()
        TSParser.create()
      }
    }

    try {
      // Simulate stale version so the old code would have allocated TSParser and re-parsed
      content.insert(1, 0, " ")
      assertThat(content.documentVersion).isNotEqualTo(harness.worker.document.version)

      val result = provider.getIndentsForLines(
        content = content,
        positions = longArrayOf(IntPair.pack(1, 0), IntPair.pack(2, 0)),
        default = -999
      )
      assertThat(result).isEqualTo(intArrayOf(-999, -999))
      assertThat(parserAllocations.get()).isEqualTo(0)
      assertThat(provider.lastQueryMatchCount).isEqualTo(0)
    } finally {
      provider.close()
      harness.close()
      langSpec.close()
    }
  }

  @Test
  fun `reuses persistent TSParser across repeated stale Enter keystrokes and closes on destroy`() {
    assumeTrue("Native Tree-sitter library is not available on java.library.path", nativeAvailable)

    val source = "class Demo {\n    void run() {\n        int x = 1;\n    }\n}\n"
    val content = Content(source)
    val tsSpec = TsLanguageSpec(TSLanguageJava.getInstance(), MINIMAL_HIGHLIGHT_QUERY)
    val langSpec = TreeSitterLanguageSpec(tsSpec, indentsQueryScm = loadIndentsQueryScm("java"))

    val harness = createStaleHarness(tsSpec, content)
    val parserAllocations = AtomicInteger(0)
    var createdParser: TSParser? = null
    val provider = TreeSitterIndentProvider(langSpec, harness.worker, INDENT_SIZE).apply {
      parserFactory = {
        parserAllocations.incrementAndGet()
        TSParser.create().also { createdParser = it }
      }
    }

    try {
      // Perform 3 consecutive stale edits without letting the background worker catch up
      repeat(3) { i ->
        val line = 2 + i
        val col = content.getColumnCount(line)
        val start = content.indexer.getCharPosition(line, col).fromThis()
        content.insert(line, col, "\n")
        val end = content.indexer.getCharPosition(line + 1, 0).fromThis()
        harness.recordInsert(start, end, "\n")

        val indents = provider.getIndentsForLines(
          content = content,
          positions = longArrayOf(IntPair.pack(line + 1, 0))
        )
        assertThat(indents[0]).isEqualTo(8)
      }

      assertThat(parserAllocations.get()).isEqualTo(1)
      assertThat(createdParser).isNotNull()
      assertThat(createdParser!!.canAccess()).isTrue()

      provider.close()
      assertThat(createdParser!!.canAccess()).isFalse()

      // Calling after close returns default safely without re-allocating
      val afterClose = provider.getIndentsForLines(
        content = content,
        positions = longArrayOf(IntPair.pack(2, 0)),
        default = -123
      )
      assertThat(afterClose).isEqualTo(intArrayOf(-123))
      assertThat(parserAllocations.get()).isEqualTo(1)
    } finally {
      provider.close()
      harness.close()
      langSpec.close()
    }
  }

  @Test
  fun `bounded query does not iterate unrelated subtrees on large Java file`() {
    assumeTrue("Native Tree-sitter library is not available on java.library.path", nativeAvailable)

    val source = generateLargeJavaFile(targetLines = 600)
    val content = Content(source)
    val tsSpec = TsLanguageSpec(TSLanguageJava.getInstance(), MINIMAL_HIGHLIGHT_QUERY)
    val langSpec = TreeSitterLanguageSpec(tsSpec, indentsQueryScm = loadIndentsQueryScm("java"))
    val harness = createStaleHarness(tsSpec, content)
    val provider = TreeSitterIndentProvider(langSpec, harness.worker, INDENT_SIZE)

    try {
      val targetLine = content.lineCount / 2
      provider.getIndentsForLines(
        content = content,
        positions = longArrayOf(IntPair.pack(targetLine, 0))
      )
      val boundedMatches = provider.lastQueryMatchCount

      // Count total unbounded matches across the entire AST
      val totalMatches = TSQueryCursor.create().use { cursor ->
        cursor.addPredicateHandler(SetDirectiveHandler())
        cursor.exec(langSpec.indentsQuery!!, harness.worker.document.tree!!.rootNode)
        var count = 0
        while (cursor.nextMatch() != null) {
          count++
        }
        count
      }

      assertThat(totalMatches).isGreaterThan(200)
      assertThat(boundedMatches).isGreaterThan(0)
      assertThat(boundedMatches).isLessThan(totalMatches / 20)
    } finally {
      provider.close()
      harness.close()
      langSpec.close()
    }
  }

  @Test
  fun `java xml and json fixtures produce identical indents to unbounded baseline`() {
    assumeTrue("Native Tree-sitter library is not available on java.library.path", nativeAvailable)

    val javaFixture = """
      package com.example;

      public class Sample {
          private int field = 1; // trailing comment

          public void method(
              int a,
              int b
          ) {
              if (a > 0) {
                  callSomething(
                      a,
                      b
                  );

              }
              switch (a) {
                  case 1:
                      // full line comment

                      break;
                  default:
                      /* block comment
                       * line 2
                       */
                      break;
              }
          }

          public void brokenSyntax( {
              int y = ;

          }
      }
    """.trimIndent() + "\n"

    val xmlFixture = """
      <?xml version="1.0" encoding="utf-8"?>
      <LinearLayout
          android:layout_width="match_parent"
          android:layout_height="match_parent">

          <TextView
              android:id="@+id/title"
              android:text="Hello" />

          <FrameLayout>
              <View />
          </FrameLayout>
      </LinearLayout>
    """.trimIndent() + "\n"

    val jsonFixture = """
      {
        "name": "androidide",
        "nested": {
          "items": [
            1,
            2,

            {
              "k": "v"
            }
          ]
        }
      }
    """.trimIndent() + "\n"

    assertFixtureMatchesBaseline(TSLanguageJava.getInstance(), "java", javaFixture)
    assertFixtureMatchesBaseline(TSLanguageXml.getInstance(), "xml", xmlFixture)
    assertFixtureMatchesBaseline(TSLanguageJson.getInstance(), "json", jsonFixture)
  }

  @Test
  fun `incremental edits with stale document version match fresh full parse`() {
    assumeTrue("Native Tree-sitter library is not available on java.library.path", nativeAvailable)

    val source = """
      public class Calc {
          public int add(int a, int b) {
              int sum = a + b;
              return sum;
          }
      }
    """.trimIndent() + "\n"

    val content = Content(source)
    val tsSpec = TsLanguageSpec(TSLanguageJava.getInstance(), MINIMAL_HIGHLIGHT_QUERY)
    val langSpec = TreeSitterLanguageSpec(tsSpec, indentsQueryScm = loadIndentsQueryScm("java"))
    val harness = createStaleHarness(tsSpec, content)
    val provider = TreeSitterIndentProvider(langSpec, harness.worker, INDENT_SIZE)

    try {
      // Edit 1: insert a nested if-block header
      val insertPos1 = content.indexer.getCharPosition(2, content.getColumnCount(2)).fromThis()
      val text1 = "\n        if (sum > 0) {"
      content.insert(2, content.getColumnCount(2), text1)
      val endPos1 = content.indexer.getCharPosition(3, content.getColumnCount(3)).fromThis()
      harness.recordInsert(insertPos1, endPos1, text1)

      // Edit 2: insert newline inside the if-block (simulating Enter)
      val insertPos2 = content.indexer.getCharPosition(3, content.getColumnCount(3)).fromThis()
      content.insert(3, content.getColumnCount(3), "\n")
      val endPos2 = content.indexer.getCharPosition(4, 0).fromThis()
      harness.recordInsert(insertPos2, endPos2, "\n")

      // Edit 3: delete a character and re-insert
      val delStart = content.indexer.getCharPosition(5, 8).fromThis()
      val delEnd = content.indexer.getCharPosition(5, 14).fromThis()
      content.delete(5, 8, 5, 14)
      harness.recordDelete(delStart, delEnd)

      assertThat(content.documentVersion).isGreaterThan(harness.worker.document.version)

      val positions = longArrayOf(
        IntPair.pack(3, 0),
        IntPair.pack(4, 0),
        IntPair.pack(5, 0)
      )
      val actual = provider.getIndentsForLines(content, positions)
      val expected = computeBaselineUnboundedIndents(
        provider = provider,
        language = TSLanguageJava.getInstance(),
        indentsQuery = langSpec.indentsQuery!!,
        content = content,
        positions = positions
      )
      assertThat(actual).isEqualTo(expected)
      // Inside `if (sum > 0) {`, blank line 4 should be indented to 12 spaces
      assertThat(actual[1]).isEqualTo(12)
    } finally {
      provider.close()
      harness.close()
      langSpec.close()
    }
  }

  @Test
  fun `concurrent background analysis and UI indent queries do not race or crash`() {
    assumeTrue("Native Tree-sitter library is not available on java.library.path", nativeAvailable)

    val content = Content(generateLargeJavaFile(targetLines = 200))
    val tsSpec = TsLanguageSpec(TSLanguageJava.getInstance(), MINIMAL_HIGHLIGHT_QUERY)
    val langSpec = TreeSitterLanguageSpec(tsSpec, indentsQueryScm = loadIndentsQueryScm("java"))
    val manager = TsAnalyzeManager(tsSpec, TsTheme(tsSpec.tsQuery))
    manager.reference = ContentReference(content)
    manager.rerun()

    val worker = manager.analyzeWorker!!
    // Wait briefly for initial parse to complete
    val deadline = System.currentTimeMillis() + 3000
    while (worker.document.tree == null && System.currentTimeMillis() < deadline) {
      Thread.sleep(5)
    }
    assertThat(worker.document.tree).isNotNull()

    val provider = TreeSitterIndentProvider(langSpec, worker, INDENT_SIZE)
    try {
      repeat(40) { i ->
        val line = (10 + i).coerceAtMost(content.lineCount - 2)
        val col = content.getColumnCount(line)
        val start = content.indexer.getCharPosition(line, col).fromThis()
        val inserted = if (i % 2 == 0) "\n" else " /* c */"
        content.insert(line, col, inserted)
        val end = if (i % 2 == 0) {
          content.indexer.getCharPosition(line + 1, 0).fromThis()
        } else {
          content.indexer.getCharPosition(line, col + inserted.length).fromThis()
        }
        manager.insert(start, end, inserted)

        val indents = provider.getIndentsForLines(
          content = content,
          positions = longArrayOf(IntPair.pack(line, 0), IntPair.pack(line + 1, 0))
        )
        assertThat(indents).hasLength(2)
      }
    } finally {
      provider.close()
      manager.destroy()
      langSpec.close()
    }
  }

  @Test
  fun `benchmark 5000 line Java file stale version achieves 5x p95 speedup and under 4ms p95`() {
    assumeTrue("Native Tree-sitter library is not available on java.library.path", nativeAvailable)

    val source = generateLargeJavaFile(targetLines = 5000)
    val content = Content(source)
    assertThat(content.lineCount).isAtLeast(5000)

    val tsSpec = TsLanguageSpec(TSLanguageJava.getInstance(), MINIMAL_HIGHLIGHT_QUERY)
    val langSpec = TreeSitterLanguageSpec(tsSpec, indentsQueryScm = loadIndentsQueryScm("java"))
    val harness = createStaleHarness(tsSpec, content)
    val provider = TreeSitterIndentProvider(langSpec, harness.worker, INDENT_SIZE)

    try {
      // Insert a newline in the middle of the 5,000-line file while document.version lags behind
      val editLine = 2500
      val editCol = content.getColumnCount(editLine)
      val startPos = content.indexer.getCharPosition(editLine, editCol).fromThis()
      content.insert(editLine, editCol, "\n")
      val endPos = content.indexer.getCharPosition(editLine + 1, 0).fromThis()
      harness.recordInsert(startPos, endPos, "\n")

      assertThat(content.documentVersion).isGreaterThan(harness.worker.document.version)
      val positions = longArrayOf(
        IntPair.pack(editLine, editCol),
        IntPair.pack(editLine + 1, 0)
      )

      // Verify exact equivalence first
      val baselineResult = runLegacyStaleIndentComputation(
        provider = provider,
        language = TSLanguageJava.getInstance(),
        indentsQuery = langSpec.indentsQuery!!,
        baseTree = harness.worker.document.tree!!,
        content = content,
        positions = positions
      )
      val optimizedResult = provider.getIndentsForLines(content, positions)
      assertThat(optimizedResult).isEqualTo(baselineResult)

      // Warmup
      repeat(5) {
        runLegacyStaleIndentComputation(
          provider,
          TSLanguageJava.getInstance(),
          langSpec.indentsQuery!!,
          harness.worker.document.tree!!,
          content,
          positions
        )
        provider.getIndentsForLines(content, positions)
      }

      val iterations = 30
      val baselineSamplesNs = LongArray(iterations)
      val optimizedSamplesNs = LongArray(iterations)

      for (i in 0 until iterations) {
        val t0 = System.nanoTime()
        runLegacyStaleIndentComputation(
          provider,
          TSLanguageJava.getInstance(),
          langSpec.indentsQuery!!,
          harness.worker.document.tree!!,
          content,
          positions
        )
        baselineSamplesNs[i] = System.nanoTime() - t0
      }

      for (i in 0 until iterations) {
        val t1 = System.nanoTime()
        provider.getIndentsForLines(content, positions)
        optimizedSamplesNs[i] = System.nanoTime() - t1
      }

      val baselineP50Ms = percentileMs(baselineSamplesNs, 50)
      val baselineP95Ms = percentileMs(baselineSamplesNs, 95)
      val optimizedP50Ms = percentileMs(optimizedSamplesNs, 50)
      val optimizedP95Ms = percentileMs(optimizedSamplesNs, 95)
      val speedup = baselineP95Ms / optimizedP95Ms

      println(
        "5,000-line Java stale-version indent benchmark ($iterations iterations): " +
          "baseline p50=%.2fms p95=%.2fms | optimized p50=%.2fms p95=%.2fms | p95 speedup=%.2fx"
            .format(baselineP50Ms, baselineP95Ms, optimizedP50Ms, optimizedP95Ms, speedup)
      )

      assertThat(optimizedP95Ms).isLessThan(4.0)
      assertThat(speedup).isAtLeast(5.0)
    } finally {
      provider.close()
      harness.close()
      langSpec.close()
    }
  }

  // ---------------------------------------------------------------------------
  // Test helpers
  // ---------------------------------------------------------------------------

  private fun assertFixtureMatchesBaseline(
    language: TSLanguage,
    langName: String,
    fixture: String
  ) {
    val content = Content(fixture)
    val tsSpec = TsLanguageSpec(language, MINIMAL_HIGHLIGHT_QUERY)
    val langSpec = TreeSitterLanguageSpec(tsSpec, indentsQueryScm = loadIndentsQueryScm(langName))
    val harness = createStaleHarness(tsSpec, content)
    val provider = TreeSitterIndentProvider(langSpec, harness.worker, INDENT_SIZE)

    try {
      for (line in 0 until content.lineCount) {
        val positionsAtStart = longArrayOf(IntPair.pack(line, 0))
        val actualStart = provider.getIndentsForLines(content, positionsAtStart)
        val expectedStart = computeBaselineUnboundedIndents(
          provider = provider,
          language = language,
          indentsQuery = langSpec.indentsQuery!!,
          content = content,
          positions = positionsAtStart
        )
        assertThat(actualStart)
          .isEqualTo(expectedStart)

        if (line + 1 < content.lineCount) {
          val eolCol = content.getColumnCount(line)
          val pairPositions = longArrayOf(
            IntPair.pack(line, eolCol),
            IntPair.pack(line + 1, 0)
          )
          val actualPair = provider.getIndentsForLines(content, pairPositions)
          val expectedPair = computeBaselineUnboundedIndents(
            provider = provider,
            language = language,
            indentsQuery = langSpec.indentsQuery!!,
            content = content,
            positions = pairPositions
          )
          assertThat(actualPair)
            .isEqualTo(expectedPair)
        }
      }
    } finally {
      provider.close()
      harness.close()
      langSpec.close()
    }
  }

  private fun createStaleHarness(
    tsSpec: TsLanguageSpec,
    content: Content
  ): StaleWorkerHarness {
    val manager = TsAnalyzeManager(tsSpec, TsTheme(tsSpec.tsQuery))
    val ref = ContentReference(content)
    manager.reference = ref
    val worker = TsAnalyzeWorker(manager, tsSpec, TsTheme(tsSpec.tsQuery), Styles(), ref, manager.spanFactory)
    // Synchronously initialize document text + tree at the initial version without starting the background thread,
    // so subsequent edits deterministically remain pending (document.version < content.documentVersion).
    worker.initSynchronouslyForTest(content.toString(), content.documentVersion)
    return StaleWorkerHarness(manager, worker, ref)
  }

  private class StaleWorkerHarness(
    val manager: TsAnalyzeManager,
    val worker: TsAnalyzeWorker,
    val reference: ContentReference
  ) : AutoCloseable {

    fun recordInsert(start: CharPosition, end: CharPosition, insertedText: String) {
      val edit = TSInputEdit.create(
        start.index shl 1,
        start.index shl 1,
        end.index shl 1,
        TSPoint.create(start.line, start.column shl 1),
        TSPoint.create(start.line, start.column shl 1),
        TSPoint.create(end.line, end.column shl 1)
      )!!
      worker.recordPendingModForTest(
        start = start.index,
        end = end.index,
        edit = edit,
        changedText = insertedText,
        contentVersion = reference.documentVersion
      )
    }

    fun recordDelete(start: CharPosition, end: CharPosition) {
      val edit = TSInputEdit.create(
        start.index shl 1,
        end.index shl 1,
        start.index shl 1,
        TSPoint.create(start.line, start.column shl 1),
        TSPoint.create(end.line, end.column shl 1),
        TSPoint.create(start.line, start.column shl 1)
      )!!
      worker.recordPendingModForTest(
        start = start.index,
        end = end.index,
        edit = edit,
        changedText = null,
        contentVersion = reference.documentVersion
      )
    }

    override fun close() {
      worker.stop()
      manager.destroy()
    }
  }

  /**
   * Simulates the pre-optimization stale-version path:
   * allocates a new TSParser, copies document.tree without tree.edit(), copies the full file
   * via content.toString(), re-parses, and runs an unbounded TSQueryCursor over rootNode.
   */
  private fun runLegacyStaleIndentComputation(
    provider: TreeSitterIndentProvider,
    language: TSLanguage,
    indentsQuery: TSQuery,
    baseTree: TSTree,
    content: Content,
    positions: LongArray
  ): IntArray {
    return TSParser.create().use { parser ->
      parser.language = language
      val tree = baseTree.copy().use { copiedTree ->
        parser.parseString(copiedTree, content.toString())
      }
      tree.use { parsed ->
        provider.computeUnboundedIndentsForTest(indentsQuery, parsed.rootNode, content, positions)
      }
    }
  }

  private fun computeBaselineUnboundedIndents(
    provider: TreeSitterIndentProvider,
    language: TSLanguage,
    indentsQuery: TSQuery,
    content: Content,
    positions: LongArray
  ): IntArray {
    return TSParser.create().use { parser ->
      parser.language = language
      parser.parseString(content.toString()).use { tree ->
        provider.computeUnboundedIndentsForTest(indentsQuery, tree.rootNode, content, positions)
      }
    }
  }

  private fun generateLargeJavaFile(targetLines: Int): String {
    val sb = StringBuilder(targetLines * 48)
    sb.append("package com.example.benchmark;\n\n")
    sb.append("public class LargeBenchmarkFile {\n")
    var lineCount = 3
    var methodIndex = 0
    while (lineCount < targetLines - 2) {
      sb.append("    public int computeValue").append(methodIndex).append("(int a, int b) {\n")
      sb.append("        int acc = a + b;\n")
      sb.append("        if (acc > 0) {\n")
      sb.append("            for (int i = 0; i < 10; i++) {\n")
      sb.append("                acc += i * 2;\n")
      sb.append("            }\n")
      sb.append("        } else {\n")
      sb.append("            acc = -acc;\n")
      sb.append("        }\n")
      sb.append("        return acc;\n")
      sb.append("    }\n\n")
      lineCount += 12
      methodIndex++
    }
    sb.append("}\n")
    return sb.toString()
  }

  private fun percentileMs(samplesNs: LongArray, percentile: Int): Double {
    val sorted = samplesNs.sortedArray()
    val index = (((percentile / 100.0) * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)
    return sorted[index] / 1_000_000.0
  }
}
