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

package com.itsaky.androidide.lsp.java.compiler

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.lsp.api.IServerSettings
import com.itsaky.androidide.lsp.java.edits.ClassImportEditHandler
import com.itsaky.androidide.lsp.java.models.JavaCompletionItem
import com.itsaky.androidide.lsp.java.providers.CompletionProvider
import com.itsaky.androidide.lsp.java.providers.completion.ClassNamesCompletionProvider
import com.itsaky.androidide.lsp.models.ClassCompletionData
import com.itsaky.androidide.lsp.models.CompletionItem
import com.itsaky.androidide.lsp.models.CompletionItemKind
import com.itsaky.androidide.lsp.models.CompletionResult
import com.itsaky.androidide.lsp.models.MatchLevel
import com.itsaky.androidide.utils.Environment
import com.itsaky.androidide.utils.SourceClassTrie
import openjdk.source.tree.CompilationUnitTree
import openjdk.source.tree.ExpressionTree
import openjdk.source.tree.ImportTree
import openjdk.source.tree.Tree
import openjdk.source.util.TreePath
import jdkx.tools.JavaFileObject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.TreeSet
import java.util.concurrent.atomic.AtomicInteger

class TypeIndexTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  @Before
  fun initEnvironment() {
    if (Environment.ANDROID_JAR == null) {
      Environment.ANDROID_JAR = File(tempFolder.root, "android.jar")
    }
  }

  private fun baselineFindQualifiedNames(
    classPathClasses: Set<String>,
    bootClasspathClasses: Set<String>,
    sourceTrie: SourceClassTrie?,
    simpleName: String,
    onlyOne: Boolean,
  ): List<String> {
    val all = TreeSet<String>()
    sourceTrie?.allSources()?.forEach { all.add(it.qualifiedName) }
    all.addAll(classPathClasses)
    all.addAll(bootClasspathClasses)
    val names = ArrayList<String>()
    for (raw in all) {
      val name = if (raw.contains("/")) raw.replace('/', '.') else raw
      if (name.endsWith(".$simpleName")) {
        names.add(name)
        if (onlyOne) {
          break
        }
      }
    }
    return names
  }

  private fun baselineTopCompletionItems(
    allTypes: Set<String>,
    partial: String,
    imports: Set<String>,
    file: Path,
    excluded: Set<String> = emptySet(),
  ): List<CompletionItem> {
    val sorted = TreeSet<String>()
    for (raw in allTypes) {
      sorted.add(if (raw.contains('/')) raw.replace('/', '.') else raw)
    }
    val list = ArrayList<CompletionItem>()
    val uniques = HashSet<String>(excluded)
    for (className in sorted) {
      val simpleName = className.substringAfterLast('.')
      val matchLevel = CompletionItem.matchLevel(simpleName, partial)
      if (matchLevel == MatchLevel.NO_MATCH) {
        continue
      }
      if (!uniques.add(className)) {
        continue
      }
      list.add(makeClassItem(imports, file, className, matchLevel))
    }
    return CompletionResult(list).items
  }

  private fun makeClassItem(
    imports: Set<String>,
    file: Path,
    className: String,
    matchLevel: MatchLevel,
  ): CompletionItem {
    val simple = className.substringAfterLast('.')
    val pkg = if (className.contains('.')) className.substringBeforeLast('.') else className
    return JavaCompletionItem().apply {
      ideLabel = simple
      completionKind = CompletionItemKind.CLASS
      detail = pkg
      ideSortText = simple
      this.matchLevel = matchLevel
      data = ClassCompletionData(className)
      additionalEditHandler = ClassImportEditHandler(imports, file)
    }
  }

  @Test
  fun `findQualifiedNames matches TreeSet baseline including slash normalization and multiple packages`() {
    val classPath = setOf(
      "com.example.util.List",
      "com.example.alpha.List",
      "org/custom/List",
      "DefaultPkgType",
      "com.example.Stream"
    )
    val boot = setOf(
      "java/util/List",
      "java/awt/List",
      "java/util/stream/Stream",
      "java.lang.String"
    )
    val index = TypeIndex(classPath, boot, null)

    for (query in listOf("List", "Stream", "String", "DefaultPkgType", "NonExistent")) {
      assertThat(index.findQualifiedNames(query, false))
        .containsExactlyElementsIn(
          baselineFindQualifiedNames(classPath, boot, null, query, false)
        )
        .inOrder()

      assertThat(index.findQualifiedNames(query, true))
        .containsExactlyElementsIn(
          baselineFindQualifiedNames(classPath, boot, null, query, true)
        )
        .inOrder()
    }
  }

  @Test
  fun `sourceClassTrie create delete and rename update TypeIndex without rebuilding base index`() {
    val srcDir = tempFolder.newFolder("src").toPath()
    val pkgDir = srcDir.resolve("com/example/app")
    Files.createDirectories(pkgDir)

    val initialFile = pkgDir.resolve("Alpha.java")
    initialFile.toFile().writeText("package com.example.app;\npublic class Alpha {}\n")

    val sourceTrie = SourceClassTrie()
    sourceTrie.append(initialFile, srcDir)

    val baseClassPath = setOf("com.lib.Alpha", "com.lib.Beta")
    val index = TypeIndex(baseClassPath, emptySet(), sourceTrie)

    assertThat(index.baseIndexBuildCount).isEqualTo(1)
    assertThat(index.sourceIndexRefreshCount).isEqualTo(1)
    assertThat(index.findQualifiedNames("Alpha", false))
      .containsExactly("com.example.app.Alpha", "com.lib.Alpha")
      .inOrder()

    // Create a new source file
    val createdFile = pkgDir.resolve("Gamma.java")
    createdFile.toFile().writeText("package com.example.app;\npublic class Gamma {}\n")
    val versionBeforeCreate = sourceTrie.version
    sourceTrie.append(createdFile, srcDir)
    assertThat(sourceTrie.version).isGreaterThan(versionBeforeCreate)

    // Non-blocking check does not trigger source re-index when stale
    val refreshesBeforeNonBlocking = index.sourceIndexRefreshCount
    assertThat(index.hasQualifiedNameNonBlocking("Gamma")).isTrue()
    assertThat(index.sourceIndexRefreshCount).isEqualTo(refreshesBeforeNonBlocking)

    // Full lookup refreshes only source overlay, not base index
    assertThat(index.findQualifiedNames("Gamma", false))
      .containsExactly("com.example.app.Gamma")
    assertThat(index.sourceIndexRefreshCount).isEqualTo(refreshesBeforeNonBlocking + 1)
    assertThat(index.baseIndexBuildCount).isEqualTo(1)

    // Rename Gamma.java -> Delta.java using ProjectManagerImpl pattern (parent.removeChild + append)
    val renamedFile = pkgDir.resolve("Delta.java")
    Files.move(createdFile, renamedFile)
    renamedFile.toFile().writeText("package com.example.app;\npublic class Delta {}\n")
    val versionBeforeRename = sourceTrie.version
    sourceTrie.findSource(createdFile)!!.let { it.parent!!.removeChild(it) }
    assertThat(sourceTrie.version).isGreaterThan(versionBeforeRename)
    sourceTrie.append(renamedFile, srcDir)

    assertThat(index.findQualifiedNames("Gamma", false)).isEmpty()
    assertThat(index.findQualifiedNames("Delta", false))
      .containsExactly("com.example.app.Delta")
    assertThat(index.baseIndexBuildCount).isEqualTo(1)

    // Delete Alpha.java via parent.removeChild
    val versionBeforeDelete = sourceTrie.version
    sourceTrie.findSource(initialFile)!!.let { it.parent!!.removeChild(it) }
    assertThat(sourceTrie.version).isGreaterThan(versionBeforeDelete)

    assertThat(index.findQualifiedNames("Alpha", false))
      .containsExactly("com.lib.Alpha")
    assertThat(index.baseIndexBuildCount).isEqualTo(1)
  }

  @Test
  fun `repeated findQualifiedNames calls do not trigger reindexing when SourceClassTrie is unchanged`() {
    val srcDir = tempFolder.newFolder("src_stable").toPath()
    val pkgDir = srcDir.resolve("com/example")
    Files.createDirectories(pkgDir)
    val file = pkgDir.resolve("StableClass.java")
    file.toFile().writeText("package com.example;\npublic class StableClass {}\n")

    val sourceTrie = SourceClassTrie()
    sourceTrie.append(file, srcDir)

    val index = TypeIndex(
      setOf("com.dep.Service", "com.dep.Repository"),
      setOf("java.lang.String", "java.util.List"),
      sourceTrie
    )

    val initialBaseBuilds = index.baseIndexBuildCount
    val initialSourceRefreshes = index.sourceIndexRefreshCount

    repeat(100) {
      assertThat(index.findQualifiedNames("StableClass", false))
        .containsExactly("com.example.StableClass")
      assertThat(index.findQualifiedNames("List", true))
        .containsExactly("java.util.List")
      assertThat(index.findQualifiedNames("MissingType", false)).isEmpty()
    }

    assertThat(index.baseIndexBuildCount).isEqualTo(initialBaseBuilds)
    assertThat(index.sourceIndexRefreshCount).isEqualTo(initialSourceRefreshes)
  }

  @Test
  fun `copy shares immutable base index without rebuilding`() {
    val compiler = JavaCompilerService.NO_MODULE_COMPILER
    val copy = compiler.copy()

    assertThat(copy.typeIndex).isSameInstanceAs(compiler.typeIndex)
    assertThat(copy.typeIndex.baseIndexBuildCount).isEqualTo(1)
  }

  @Test
  fun `findTopCompletionTypes matches unbounded baseline for exact prefix case-insensitive and partial queries`() {
    val baseTypes = LinkedHashSet<String>()
    // Mix of uppercase, lowercase, duplicates across packages, and fuzzy-matchable names
    val names = listOf(
      "View", "view", "VIEW", "ViewGroup", "viewHolder", "ViewStub", "ViewPager",
      "RecyclerView", "ListView", "TextView", "ImageView", "WebView",
      "Activity", "Application", "ArrayList", "ArrayAdapter", "AsyncTask",
      "alpha", "Alpha", "ALPHA", "alphaBeta", "AlphaBeta", "abacus", "Abacus",
      "MyViewHelper", "CustomViewAdapter", "PreviewWindow"
    )
    val packages = listOf("android.view", "androidx.widget", "com.example.ui", "org.sample")
    for (pkg in packages) {
      for (name in names) {
        baseTypes.add("$pkg.$name")
      }
    }
    // Add 200 extra A-prefixed classes to exceed MAX_COMPLETION_ITEMS (50)
    for (i in 0 until 200) {
      baseTypes.add("com.gen.pkg${i % 5}.AClass${String.format("%03d", i)}")
      baseTypes.add("com.gen.pkg${i % 5}.aLower${String.format("%03d", i)}")
    }

    val srcDir = tempFolder.newFolder("src_comp").toPath()
    val pkgDir = srcDir.resolve("com/project")
    Files.createDirectories(pkgDir)
    val srcFile = pkgDir.resolve("View.java")
    srcFile.toFile().writeText("package com.project;\npublic class View {}\n")
    val sourceTrie = SourceClassTrie()
    sourceTrie.append(srcFile, srcDir)

    val allCombined = LinkedHashSet<String>(baseTypes)
    allCombined.add("com.project.View")

    val index = TypeIndex(baseTypes, emptySet(), sourceTrie)
    val dummyFile = Paths.get("/tmp/Test.java")
    val imports = emptySet<String>()

    val queries = listOf(
      "",       // empty prefix
      "View",   // exact + case-insensitive equal + prefix
      "view",   // lowercase exact + uppercase case-insensitive equal + prefix
      "A",      // broad single-letter uppercase prefix (>200 matches)
      "a",      // broad single-letter lowercase prefix (triggers CASE_INSENSITIVE_PREFIX heap)
      "Vew",    // fuzzy PARTIAL_MATCH
      "VwGrp",  // fuzzy PARTIAL_MATCH
      "Al",     // mixed case prefix
      "NoMatchZzzz"
    )

    for (query in queries) {
      val expected = baselineTopCompletionItems(allCombined, query, imports, dummyFile)
      val candidates = index.findTopCompletionTypes(query, CompletionProvider.MAX_COMPLETION_ITEMS, emptySet(), null)

      assertThat(candidates.size).isAtMost(CompletionProvider.MAX_COMPLETION_ITEMS)

      val actual = CompletionResult(
        candidates.map { makeClassItem(imports, dummyFile, it.qualifiedName, it.matchLevel) }
      ).items

      assertThat(actual.map { Triple(it.ideLabel, it.detail, it.matchLevel) })
        .containsExactlyElementsIn(expected.map { Triple(it.ideLabel, it.detail, it.matchLevel) })
        .inOrder()
    }
  }

  @Test
  fun `ClassNamesCompletionProvider instantiates at most 50 JavaCompletionItem objects for public types`() {
    val syntheticClasses = LinkedHashSet<String>(500)
    for (i in 0 until 500) {
      syntheticClasses.add("com.example.pkg${i % 10}.AItem${String.format("%04d", i)}")
    }
    val typeIndex = TypeIndex(syntheticClasses, emptySet(), null)

    val compiler = mock<JavaCompilerService>()
    whenever(compiler.packagePrivateTopLevelTypes("com.test")).thenReturn(TreeSet())
    whenever(
      compiler.findTopCompletionTypes(
        org.mockito.kotlin.any(),
        org.mockito.kotlin.any(),
        org.mockito.kotlin.anyOrNull(),
        org.mockito.kotlin.anyOrNull()
      )
    ).thenAnswer { invocation ->
      typeIndex.findTopCompletionTypes(
        invocation.getArgument(0),
        invocation.getArgument(1),
        invocation.getArgument(2),
        invocation.getArgument(3)
      )
    }

    val sourceFile = mock<JavaFileObject>()
    val testPath = tempFolder.newFile("Sample.java").toPath()
    whenever(sourceFile.toUri()).thenReturn(testPath.toUri())

    val pkgExpr = mock<ExpressionTree>()
    whenever(pkgExpr.toString()).thenReturn("com.test")

    val root = mock<CompilationUnitTree>()
    whenever(root.packageName).thenReturn(pkgExpr)
    whenever(root.sourceFile).thenReturn(sourceFile)
    whenever(root.imports).thenReturn(emptyList<ImportTree>())
    whenever(root.typeDecls).thenReturn(emptyList<Tree>())

    val settings = mock<IServerSettings>()
    val task = mock<CompileTask>()
    val treePath = mock<TreePath>()

    val classItemAllocations = AtomicInteger(0)
    val provider = object : ClassNamesCompletionProvider(
      completingFile = testPath,
      cursor = 0L,
      compiler = compiler,
      settings = settings,
      root = root
    ) {
      override fun classItem(
        imports: Set<String>,
        file: Path?,
        className: String,
        matchLevel: MatchLevel,
      ): CompletionItem {
        classItemAllocations.incrementAndGet()
        return super.classItem(imports, file, className, matchLevel)
      }

      fun runDoComplete(partial: String): CompletionResult {
        return doComplete(task, treePath, partial, false)
      }
    }

    val result = provider.runDoComplete("A")
    assertThat(classItemAllocations.get()).isEqualTo(CompletionProvider.MAX_COMPLETION_ITEMS)
    assertThat(result.items).hasSize(CompletionProvider.MAX_COMPLETION_ITEMS)

    val expected = baselineTopCompletionItems(syntheticClasses, "A", emptySet(), testPath)
    assertThat(result.items.map { Triple(it.ideLabel, it.detail, it.matchLevel) })
      .containsExactlyElementsIn(expected.map { Triple(it.ideLabel, it.detail, it.matchLevel) })
      .inOrder()
  }

  @Test
  fun `benchmark 20000 synthetic classpath classes shows 10x import speedup and 5x completion speedup`() {
    val totalClasses = 20_000
    val classPath = LinkedHashSet<String>(totalClasses)
    val letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    for (i in 0 until totalClasses) {
      val letter = letters[i % letters.length]
      val pkg = "com.synthetic.pkg${i % 50}"
      classPath.add("$pkg.${letter}SyntheticType${String.format("%05d", i)}")
    }
    val unresolvedSymbols = (0 until 20).map { i ->
      val idx = i * 973
      val letter = letters[idx % letters.length]
      "${letter}SyntheticType${String.format("%05d", idx)}"
    }

    val index = TypeIndex(classPath, emptySet(), null)
    val dummyFile = Paths.get("/tmp/Bench.java")
    val emptyImports = emptySet<String>()

    // Warm up JVM
    repeat(3) {
      for (sym in unresolvedSymbols) {
        index.findQualifiedNames(sym, false)
      }
      index.findTopCompletionTypes("A", CompletionProvider.MAX_COMPLETION_ITEMS, emptySet(), null)
    }

    // 1. AutoFixImportsAction lookup loop benchmark (20 unresolved symbols across 20,000 classes)
    val baselineImportStart = System.nanoTime()
    var baselineImportMatches = 0
    for (sym in unresolvedSymbols) {
      baselineImportMatches += baselineFindQualifiedNames(classPath, emptySet(), null, sym, false).size
    }
    val baselineImportNs = System.nanoTime() - baselineImportStart

    val indexedImportStart = System.nanoTime()
    var indexedImportMatches = 0
    val importRuns = 50
    repeat(importRuns) {
      for (sym in unresolvedSymbols) {
        indexedImportMatches += index.findQualifiedNames(sym, false).size
      }
    }
    val indexedImportNs = (System.nanoTime() - indexedImportStart) / importRuns

    assertThat(indexedImportMatches / importRuns).isEqualTo(baselineImportMatches)
    val importSpeedup = baselineImportNs.toDouble() / indexedImportNs.coerceAtLeast(1L).toDouble()

    // 2. ClassNamesCompletionProvider single-letter prefix ("A") benchmark
    val baselineCompStart = System.nanoTime()
    val baselineItems = baselineTopCompletionItems(classPath, "A", emptyImports, dummyFile)
    val baselineCompNs = System.nanoTime() - baselineCompStart

    val indexedCompStart = System.nanoTime()
    val compRuns = 50
    var lastIndexedItems: List<CompletionItem> = emptyList()
    repeat(compRuns) {
      val candidates = index.findTopCompletionTypes("A", CompletionProvider.MAX_COMPLETION_ITEMS, emptySet(), null)
      lastIndexedItems = CompletionResult(
        candidates.map { makeClassItem(emptyImports, dummyFile, it.qualifiedName, it.matchLevel) }
      ).items
    }
    val indexedCompNs = (System.nanoTime() - indexedCompStart) / compRuns

    assertThat(lastIndexedItems.map { Triple(it.ideLabel, it.detail, it.matchLevel) })
      .containsExactlyElementsIn(baselineItems.map { Triple(it.ideLabel, it.detail, it.matchLevel) })
      .inOrder()
    val compSpeedup = baselineCompNs.toDouble() / indexedCompNs.coerceAtLeast(1L).toDouble()

    println(
      "TypeIndex Benchmark (20,000 classes, 20 unresolved symbols): " +
        "AutoFixImports baseline=${baselineImportNs / 1_000_000.0}ms, indexed=${indexedImportNs / 1_000_000.0}ms " +
        "(speedup=${String.format("%.1f", importSpeedup)}x); " +
        "Completion('A') baseline=${baselineCompNs / 1_000_000.0}ms, indexed=${indexedCompNs / 1_000_000.0}ms " +
        "(speedup=${String.format("%.1f", compSpeedup)}x)"
    )

    assertThat(importSpeedup).isAtLeast(10.0)
    assertThat(compSpeedup).isAtLeast(5.0)
  }
}
