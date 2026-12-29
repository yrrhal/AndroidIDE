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

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.builder.model.IJavaCompilerSettings
import com.itsaky.androidide.eventbus.events.editor.ChangeType
import com.itsaky.androidide.eventbus.events.editor.DocumentChangeEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentCloseEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentOpenEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentSelectedEvent
import com.itsaky.androidide.lsp.api.ILanguageClient
import com.itsaky.androidide.lsp.kotlin.compiler.KotlinCompilerService
import com.itsaky.androidide.lsp.kotlin.models.KotlinServerSettings
import com.itsaky.androidide.lsp.kotlin.providers.KotlinCompletionProvider
import com.itsaky.androidide.lsp.kotlin.providers.KotlinDefinitionProvider
import com.itsaky.androidide.lsp.kotlin.utils.AnalyzeTimer
import com.itsaky.androidide.lsp.kotlin.utils.PositionUtils
import com.itsaky.androidide.lsp.models.CodeFormatResult
import com.itsaky.androidide.lsp.models.CompletionParams
import com.itsaky.androidide.lsp.models.DefinitionParams
import com.itsaky.androidide.lsp.models.DiagnosticResult
import com.itsaky.androidide.lsp.models.DiagnosticSeverity
import com.itsaky.androidide.lsp.models.ExpandSelectionParams
import com.itsaky.androidide.lsp.models.FormatCodeParams
import com.itsaky.androidide.lsp.models.ReferenceParams
import com.itsaky.androidide.lsp.models.SignatureHelpParams
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.progress.ICancelChecker
import com.itsaky.androidide.projects.FileManager
import com.itsaky.androidide.projects.ModuleProject
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

class KotlinLanguageServerTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private lateinit var server: KotlinLanguageServer
  private val openedFiles = mutableListOf<Path>()

  @Before
  fun setUp() {
    server = KotlinLanguageServer()
    server.applySettings(KotlinServerSettings())
  }

  @After
  fun tearDown() {
    openedFiles.forEach { path ->
      FileManager.onDocumentClose(DocumentCloseEvent(path, Range.NONE))
    }
    openedFiles.clear()
    server.shutdown()
  }

  private fun createAndOpenKotlinFile(relativePath: String, content: String): Path {
    val file = File(tempFolder.root, relativePath)
    file.parentFile?.mkdirs()
    file.writeText(content)
    val path = file.toPath().toAbsolutePath().normalize()
    FileManager.onDocumentOpen(DocumentOpenEvent(path, content, 1))
    openedFiles.add(path)
    return path
  }

  private fun createTestModule(sourceDirs: Set<File>): ModuleProject {
    return object :
      ModuleProject(
        name = "app",
        description = "",
        path = ":app",
        projectDir = tempFolder.root,
        buildDir = File(tempFolder.root, "build"),
        buildScript = File(tempFolder.root, "build.gradle.kts"),
        tasks = emptyList(),
      ) {
      override val compilerSettings: IJavaCompilerSettings
        get() = throw UnsupportedOperationException()

      override fun getSourceDirectories(): Set<File> = sourceDirs

      override fun getCompileSourceDirectories(): Set<File> = sourceDirs

      override fun getClassPaths(): Set<File> = emptySet()

      override fun getModuleClasspaths(): Set<File> = emptySet()

      override fun getCompileClasspaths(): Set<File> = emptySet()

      override fun getCompileModuleProjects(): List<ModuleProject> = emptyList()
    }
  }

  @Test
  fun `server has expected serverId and shuts down cleanly`() {
    assertThat(server.serverId).isEqualTo(KotlinLanguageServer.SERVER_ID)
    assertThat(server.serverId).isEqualTo("ide.lsp.kotlin")

    // Trigger lazy init of NO_MODULE_COMPILER
    val file = createAndOpenKotlinFile("Sample.kt", "fun ok() = 42\n")
    KotlinCompilerService.NO_MODULE_COMPILER.parseFile(file)
    assertThat(KotlinCompilerService.NO_MODULE_COMPILER.isDestroyed).isFalse()

    server.shutdown()
    assertThat(KotlinCompilerService.NO_MODULE_COMPILER.isDestroyed).isTrue()
  }

  @Test
  fun `member completion suggests String members after dot`() {
    val code =
      """
      package com.example

      fun demo(name: String) {
        val n = name.len
      }
    """
        .trimIndent()

    val file = createAndOpenKotlinFile("src/main/kotlin/com/example/Demo.kt", code)
    val cursorOffset = code.indexOf("name.len") + "name.len".length
    val pos = PositionUtils.offsetToPosition(code, cursorOffset)

    val params =
      CompletionParams(pos, file, ICancelChecker.Default()).apply {
        this.content = code
        this.prefix = "len"
      }

    val result = server.complete(params)
    val labels = result.items.map { it.ideLabel }
    assertThat(labels).contains("length")
  }

  @Test
  fun `member completion suggests custom class methods and properties`() {
    val code =
      """
      package com.example

      class Greeter {
        val greetingPrefix: String = "Hello"
        fun greetUser(user: String): String = "${'$'}greetingPrefix, ${'$'}user"
      }

      fun run(g: Greeter) {
        g.gr
      }
    """
        .trimIndent()

    val file = createAndOpenKotlinFile("src/main/kotlin/com/example/Greeter.kt", code)
    val cursorOffset = code.indexOf("g.gr") + "g.gr".length
    val pos = PositionUtils.offsetToPosition(code, cursorOffset)

    val params =
      CompletionParams(pos, file, ICancelChecker.Default()).apply {
        this.content = code
        this.prefix = "gr"
      }

    val result = server.complete(params)
    val labels = result.items.map { it.ideLabel }
    assertThat(labels).containsAtLeast("greetUser", "greetingPrefix")
  }

  @Test
  fun `identifier completion suggests local symbols, keywords, and classpath auto-imports`() {
    val code =
      """
      package com.example.app

      fun render() {
        val localCounter = 1
        localC
      }
    """
        .trimIndent()

    val file = createAndOpenKotlinFile("src/main/kotlin/com/example/app/Render.kt", code)
    val offset = code.indexOf("localC") + "localC".length
    val pos = PositionUtils.offsetToPosition(code, offset)

    val result =
      server.complete(
        CompletionParams(pos, file, ICancelChecker.Default()).apply {
          this.content = code
          this.prefix = "localC"
        }
      )
    assertThat(result.items.map { it.ideLabel }).contains("localCounter")

    // Verify classpath class completion with auto-import edit
    val testModule =
      createTestModule(setOf(File(tempFolder.root, "src/main/kotlin"))).apply {
        compileClasspathClasses.append("androidx.compose.material3.Button")
        compileClasspathClasses.append("androidx.compose.material3.Text")
      }

    val moduleCompiler = KotlinCompilerService(testModule)
    try {
      val composeCode =
        """
        package com.example.app

        fun screen() {
          But
        }
      """
          .trimIndent()
      val composeFile =
        createAndOpenKotlinFile("src/main/kotlin/com/example/app/Screen.kt", composeCode)
      val composeOffset = composeCode.indexOf("But") + "But".length
      val composePos = PositionUtils.offsetToPosition(composeCode, composeOffset)

      val provider = KotlinCompletionProvider()
      val composeResult =
        provider.complete(
          moduleCompiler,
          KotlinServerSettings(),
          CompletionParams(composePos, composeFile, ICancelChecker.Default()).apply {
            this.content = composeCode
            this.prefix = "But"
          },
        )

      val buttonItem = composeResult.items.firstOrNull { it.ideLabel == "Button" }
      assertThat(buttonItem).isNotNull()
      assertThat(buttonItem!!.detail).isEqualTo("androidx.compose.material3")
      assertThat(buttonItem.additionalTextEdits).isNotEmpty()
      assertThat(buttonItem.additionalTextEdits!!.first().newText)
        .contains("import androidx.compose.material3.Button")
    } finally {
      moduleCompiler.destroy()
    }
  }

  @Test
  fun `completion supports gradle kts build scripts`() {
    val ktsCode =
      """
      plugins {
        id("com.android.application")
      }
      dep
    """
        .trimIndent()

    val file = createAndOpenKotlinFile("build.gradle.kts", ktsCode)
    val offset = ktsCode.length
    val pos = PositionUtils.offsetToPosition(ktsCode, offset)

    val result =
      server.complete(
        CompletionParams(pos, file, ICancelChecker.Default()).apply {
          this.content = ktsCode
          this.prefix = "dep"
        }
      )

    assertThat(result.items.map { it.ideLabel }).contains("dependencies")
  }

  @Test
  fun `analyze reports syntax and semantic errors and passes valid code`() = runBlocking {
    val validCode =
      """
      package com.example

      fun add(a: Int, b: Int): Int {
        return a + b
      }
    """
        .trimIndent()
    val validFile = createAndOpenKotlinFile("src/main/kotlin/com/example/Valid.kt", validCode)
    val validResult = server.analyze(validFile)
    assertThat(validResult).isNotEqualTo(DiagnosticResult.NO_UPDATE)
    assertThat(validResult.diagnostics.filter { it.severity == DiagnosticSeverity.ERROR }).isEmpty()

    val syntaxErrorCode =
      """
      package com.example

      fun broken( {
        val x =
      }
    """
        .trimIndent()
    val syntaxFile =
      createAndOpenKotlinFile("src/main/kotlin/com/example/Broken.kt", syntaxErrorCode)
    val syntaxResult = server.analyze(syntaxFile)
    assertThat(syntaxResult.diagnostics).isNotEmpty()
    assertThat(syntaxResult.diagnostics.any { it.code == "SYNTAX_ERROR" }).isTrue()

    val typeErrorCode =
      """
      package com.example

      fun mismatch(): Int {
        val value: Int = "notAnInt"
        return unknownIdentifier
      }
    """
        .trimIndent()
    val typeErrorFile =
      createAndOpenKotlinFile("src/main/kotlin/com/example/TypeError.kt", typeErrorCode)
    val typeErrorResult = server.analyze(typeErrorFile)
    val errorCodes =
      typeErrorResult.diagnostics.filter { it.severity == DiagnosticSeverity.ERROR }.map { it.code }
    assertThat(errorCodes).isNotEmpty()
    assertThat(
        errorCodes.any { it.contains("TYPE_MISMATCH") || it.contains("UNRESOLVED_REFERENCE") }
      )
      .isTrue()
  }

  @Test
  fun `findDefinition resolves same-file and cross-file Kotlin declarations`() = runBlocking {
    val code =
      """
      package com.example

      fun computeSum(x: Int, y: Int): Int = x + y

      fun caller(): Int {
        return computeSum(1, 2)
      }
    """
        .trimIndent()

    val file = createAndOpenKotlinFile("src/main/kotlin/com/example/Calc.kt", code)
    val callOffset = code.indexOf("computeSum(1, 2)") + 2
    val callPos = PositionUtils.offsetToPosition(code, callOffset)

    val result = server.findDefinition(DefinitionParams(file, callPos, ICancelChecker.Default()))
    assertThat(result.locations).isNotEmpty()
    val target = result.locations.first()
    assertThat(target.file.normalize()).isEqualTo(file.normalize())
    assertThat(target.range.start.line).isEqualTo(2)

    // Cross-file definition lookup using a module compiler
    val helperCode =
      """
      package com.example

      class MathHelper {
        fun doubleValue(n: Int): Int = n * 2
      }
    """
        .trimIndent()
    val userCode =
      """
      package com.example

      fun useHelper(): Int {
        val h = MathHelper()
        return h.doubleValue(5)
      }
    """
        .trimIndent()

    val helperFile =
      createAndOpenKotlinFile("src/main/kotlin/com/example/MathHelper.kt", helperCode)
    val userFile = createAndOpenKotlinFile("src/main/kotlin/com/example/User.kt", userCode)

    val srcRoot = File(tempFolder.root, "src/main/kotlin")
    val testModule =
      createTestModule(setOf(srcRoot)).apply {
        compileKotlinSourceClasses.append(helperFile, srcRoot.toPath())
        compileKotlinSourceClasses.append(userFile, srcRoot.toPath())
      }

    val moduleCompiler = KotlinCompilerService(testModule)
    try {
      val refOffset = userCode.indexOf("doubleValue(5)") + 3
      val refPos = PositionUtils.offsetToPosition(userCode, refOffset)
      val crossResult =
        KotlinDefinitionProvider(moduleCompiler, ICancelChecker.Default())
          .findDefinition(DefinitionParams(userFile, refPos, ICancelChecker.Default()))

      assertThat(crossResult.locations).isNotEmpty()
      assertThat(crossResult.locations.first().file.normalize()).isEqualTo(helperFile.normalize())
      assertThat(crossResult.locations.first().range.start.line).isEqualTo(3)
    } finally {
      moduleCompiler.destroy()
    }
  }

  @Test
  fun `findReferences returns usages with and without declaration`() = runBlocking {
    val code =
      """
      package com.example

      fun targetFn(x: Int): Int = x + 1

      fun first() = targetFn(1)
      fun second() = targetFn(2)
    """
        .trimIndent()

    val file = createAndOpenKotlinFile("src/main/kotlin/com/example/Refs.kt", code)
    val refOffset = code.indexOf("targetFn(1)") + 2
    val pos = PositionUtils.offsetToPosition(code, refOffset)

    val withDecl =
      server.findReferences(
        ReferenceParams(
          file,
          pos,
          includeDeclaration = true,
          cancelChecker = ICancelChecker.Default(),
        )
      )
    assertThat(withDecl.locations.size).isEqualTo(3)

    val withoutDecl =
      server.findReferences(
        ReferenceParams(
          file,
          pos,
          includeDeclaration = false,
          cancelChecker = ICancelChecker.Default(),
        )
      )
    assertThat(withoutDecl.locations.size).isEqualTo(2)
  }

  @Test
  fun `signatureHelp returns parameters and active parameter index`() = runBlocking {
    val code =
      """
      package com.example

      fun formatUser(name: String, age: Int, active: Boolean): String = name

      fun testCall() {
        formatUser("Alice", 30, )
      }
    """
        .trimIndent()

    val file = createAndOpenKotlinFile("src/main/kotlin/com/example/Sig.kt", code)
    val cursorOffset = code.indexOf("30, ") + "30, ".length
    val pos = PositionUtils.offsetToPosition(code, cursorOffset)

    val help = server.signatureHelp(SignatureHelpParams(file, pos, ICancelChecker.Default()))
    assertThat(help.signatures).isNotEmpty()
    assertThat(help.activeParameter).isEqualTo(2)
    assertThat(help.signatures.first().label).contains("formatUser")
    assertThat(help.signatures.first().parameters).hasSize(3)
  }

  @Test
  fun `expandSelection grows selection along Kotlin PSI tree`() = runBlocking {
    val code =
      """
      package com.example

      fun demo() {
        val total = 10 + 20
      }
    """
        .trimIndent()

    val file = createAndOpenKotlinFile("src/main/kotlin/com/example/Select.kt", code)
    val offset = code.indexOf("10")
    val startPos = PositionUtils.offsetToPosition(code, offset)
    val initialRange = Range(startPos, startPos)

    val expanded1 = server.expandSelection(ExpandSelectionParams(file, initialRange))
    assertThat(expanded1).isNotEqualTo(initialRange)
    val expanded2 = server.expandSelection(ExpandSelectionParams(file, expanded1))
    assertThat(expanded2.start.index).isAtMost(expanded1.start.index)
    assertThat(expanded2.end.index).isAtLeast(expanded1.end.index)
    assertThat(expanded2).isNotEqualTo(expanded1)
  }

  @Test
  fun `formatCode formats Kotlin and Kotlin DSL code with ktfmt and handles syntax errors gracefully`() {
    val unformatted = "fun   hello( a:Int,b:Int ):Int{return a+b}\n"
    val result = server.formatCode(FormatCodeParams(unformatted))
    assertThat(result.isIndexed).isTrue()
    assertThat(result.indexedTextEdits).hasSize(1)
    val formatted = result.indexedTextEdits.first().newText.toString()
    assertThat(formatted).contains("fun hello(a: Int, b: Int): Int")

    val unformattedKts = "dependencies{implementation(\"androidx.core:core-ktx:1.13.1\")}\n"
    val ktsResult = server.formatCode(FormatCodeParams(unformattedKts))
    assertThat(ktsResult.isIndexed).isTrue()
    assertThat(ktsResult.indexedTextEdits.first().newText.toString()).contains("dependencies {")

    val malformed = "fun broken( { [ } }"
    val malformedResult = server.formatCode(FormatCodeParams(malformed))
    assertThat(malformedResult).isEqualTo(CodeFormatResult.NONE)
  }

  @Test
  fun `cancelled requests abort cleanly and return empty results`() = runBlocking {
    val code = "fun sample() = 1\n"
    val file = createAndOpenKotlinFile("src/main/kotlin/com/example/Cancel.kt", code)
    val pos = PositionUtils.offsetToPosition(code, 4)

    val cancelled = ICancelChecker.Default().apply { cancel() }
    val completion =
      server.complete(CompletionParams(pos, file, cancelled).apply { content = code })
    assertThat(completion.items).isEmpty()

    val defs = server.findDefinition(DefinitionParams(file, pos, cancelled))
    assertThat(defs.locations).isEmpty()

    val refs = server.findReferences(ReferenceParams(file, pos, true, cancelled))
    assertThat(refs.locations).isEmpty()

    val sig = server.signatureHelp(SignatureHelpParams(file, pos, cancelled))
    assertThat(sig.signatures).isEmpty()
  }

  @Test
  fun `AnalyzeTimer debounces rapid edits without spawning KotlinAnalyzeTimer threads`() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val invocations = AtomicInteger(0)
      val firedLatch = CountDownLatch(1)
      val timer =
        AnalyzeTimer(scope = scope, delayMs = 80L) {
          invocations.incrementAndGet()
          firedLatch.countDown()
        }

      repeat(10) { i ->
        if (i == 0) {
          timer.start()
        } else {
          timer.restart()
        }
        assertThat(timer.isStarted).isTrue()
        Thread.sleep(10L)
      }

      val timerThreads =
        Thread.getAllStackTraces().keys.filter { it.name.contains("KotlinAnalyzeTimer") }
      assertThat(timerThreads).isEmpty()

      assertThat(firedLatch.await(2, TimeUnit.SECONDS)).isTrue()
      assertThat(invocations.get()).isEqualTo(1)
      assertThat(timer.isStarted).isFalse()

      // Verify cancel prevents scheduled execution
      timer.start()
      assertThat(timer.isStarted).isTrue()
      timer.cancel()
      assertThat(timer.isStarted).isFalse()
      Thread.sleep(150L)
      assertThat(invocations.get()).isEqualTo(1)
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun `KotlinLanguageServer cancels in-flight analysis on new edits and shutdown`() = runBlocking {
    val file =
      createAndOpenKotlinFile("src/main/kotlin/com/example/CancelAnalysis.kt", "fun a() = 1\n")
    val mockClient = mock<ILanguageClient>()

    var startedLatch = CountDownLatch(1)
    var gate = CompletableDeferred<DiagnosticResult>()
    val testServer =
      KotlinLanguageServer(
        mainDispatcher = Dispatchers.Default,
        analyzeRunner = { path ->
          startedLatch.countDown()
          gate.await()
          DiagnosticResult(path, emptyList())
        },
      )

    try {
      testServer.connectClient(mockClient)
      testServer.onFileSelected(DocumentSelectedEvent(file))

      // 1. In-flight analysis is cancelled when a new edit arrives
      testServer.analyzeSelected()
      assertThat(startedLatch.await(2, TimeUnit.SECONDS)).isTrue()
      val editJob = testServer.currentAnalysisJob
      assertThat(editJob).isNotNull()
      assertThat(editJob!!.isActive).isTrue()

      testServer.onContentChange(
        DocumentChangeEvent(
          changedFile = file,
          changedText = "fun a() = 2\n",
          newText = "fun a() = 2\n",
          version = 2,
          changeType = ChangeType.NEW_TEXT,
          changeDelta = 1,
          changeRange = Range.NONE,
        )
      )

      withTimeout(2_000L) { editJob.join() }
      assertThat(editJob.isCancelled).isTrue()
      verify(mockClient, never()).publishDiagnostics(any())

      // 2. In-flight analysis and server scope are cancelled on shutdown()
      startedLatch = CountDownLatch(1)
      gate = CompletableDeferred()
      testServer.analyzeSelected()
      assertThat(startedLatch.await(2, TimeUnit.SECONDS)).isTrue()
      val shutdownJob = testServer.currentAnalysisJob
      assertThat(shutdownJob).isNotNull()
      assertThat(shutdownJob!!.isActive).isTrue()

      testServer.shutdown()

      withTimeout(2_000L) { shutdownJob.join() }
      assertThat(shutdownJob.isCancelled).isTrue()
      assertThat(testServer.isServerScopeActive).isFalse()
      verify(mockClient, never()).publishDiagnostics(any())
    } finally {
      testServer.shutdown()
    }
  }

  @Test
  fun `KotlinCompilerService caches KtFile trees and analysis snapshots until change or destroy`() {
    val helperCode =
      """
      package com.example

      class CacheHelper {
        fun compute(n: Int): Int = n * 2
      }
    """
        .trimIndent()
    val otherCode =
      """
      package com.example

      object OtherHelper {
        const val VALUE = 7
      }
    """
        .trimIndent()
    val userCode =
      """
      package com.example

      fun runHelper(): Int {
        val h = CacheHelper()
        return h.compute(OtherHelper.VALUE)
      }
    """
        .trimIndent()

    val helperFile =
      createAndOpenKotlinFile("src/main/kotlin/com/example/CacheHelper.kt", helperCode)
    val otherFile = createAndOpenKotlinFile("src/main/kotlin/com/example/OtherHelper.kt", otherCode)
    val userFile = createAndOpenKotlinFile("src/main/kotlin/com/example/CacheUser.kt", userCode)

    val srcRoot = File(tempFolder.root, "src/main/kotlin")
    val testModule = createTestModule(setOf(srcRoot))
    val moduleCompiler = KotlinCompilerService(testModule)

    try {
      // 1. Consecutive analyses on unchanged snapshot reuse KotlinAnalysisResult and sibling
      // KtFiles
      val first = moduleCompiler.analyzeFile(userFile, userCode)
      val second = moduleCompiler.analyzeFile(userFile, userCode)
      assertThat(second).isSameInstanceAs(first)
      assertThat(first.allKtFiles[helperFile]).isNotNull()
      assertThat(first.allKtFiles[otherFile]).isNotNull()
      assertThat(moduleCompiler.cachedKtFileCount).isEqualTo(2)

      // 2. Transient completion content reuses sibling KtFiles and does not pollute ktFileCache
      val patchedUserCode = userCode.replace("h.compute", "h.AndroidIdeCompletionRulezzz")
      val transientResult = moduleCompiler.analyzeFile(userFile, patchedUserCode)
      assertThat(transientResult).isNotSameInstanceAs(first)
      assertThat(transientResult.allKtFiles[helperFile])
        .isSameInstanceAs(first.allKtFiles[helperFile])
      assertThat(transientResult.allKtFiles[otherFile])
        .isSameInstanceAs(first.allKtFiles[otherFile])

      val helperAnalysis = moduleCompiler.analyzeFile(helperFile, helperCode)
      assertThat(helperAnalysis.allKtFiles[userFile]?.text)
        .doesNotContain("AndroidIdeCompletionRulezzz")

      // 3. Document change invalidates analysis snapshot and changed sibling, preserving unchanged
      // siblings
      val updatedHelperCode = helperCode.replace("n * 2", "n * 3")
      val changeEvent =
        DocumentChangeEvent(
          changedFile = helperFile,
          changedText = updatedHelperCode,
          newText = updatedHelperCode,
          version = 2,
          changeType = ChangeType.NEW_TEXT,
          changeDelta = 1,
          changeRange = Range.NONE,
        )
      FileManager.onDocumentContentChange(changeEvent)
      moduleCompiler.onDocumentChange(changeEvent)

      val afterEdit = moduleCompiler.analyzeFile(userFile, userCode)
      assertThat(afterEdit).isNotSameInstanceAs(first)
      assertThat(afterEdit.allKtFiles[helperFile]).isNotSameInstanceAs(first.allKtFiles[helperFile])
      assertThat(afterEdit.allKtFiles[otherFile]).isSameInstanceAs(first.allKtFiles[otherFile])

      // 4. Removed sibling files are pruned from ktFileCache during collectModuleKotlinSources
      assertThat(moduleCompiler.cachedKtFileCount).isEqualTo(3)
      FileManager.onDocumentClose(DocumentCloseEvent(otherFile, Range.NONE))
      openedFiles.remove(otherFile)
      Files.delete(otherFile)
      // Bump revision via userFile so otherFile is pruned specifically by
      // collectModuleKotlinSources()
      moduleCompiler.onDocumentChange(
        DocumentChangeEvent(
          changedFile = userFile,
          changedText = userCode,
          newText = userCode,
          version = 2,
          changeType = ChangeType.NEW_TEXT,
          changeDelta = 0,
          changeRange = Range.NONE,
        )
      )

      val afterDelete = moduleCompiler.analyzeFile(userFile, userCode)
      assertThat(afterDelete.allKtFiles).doesNotContainKey(otherFile)
      assertThat(moduleCompiler.cachedKtFileCount).isEqualTo(1)

      // 5. destroy() clears all cached KtFiles and analysis snapshots
      moduleCompiler.destroy()
      assertThat(moduleCompiler.cachedKtFileCount).isEqualTo(0)

      val afterDestroy = moduleCompiler.analyzeFile(userFile, userCode)
      assertThat(afterDestroy).isNotSameInstanceAs(afterDelete)
      assertThat(afterDestroy.allKtFiles[helperFile])
        .isNotSameInstanceAs(afterDelete.allKtFiles[helperFile])
    } finally {
      moduleCompiler.destroy()
    }
  }
}
