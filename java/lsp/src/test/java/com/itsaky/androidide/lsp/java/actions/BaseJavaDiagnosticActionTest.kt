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

package com.itsaky.androidide.lsp.java.actions

import android.content.Context
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.actions.ActionData
import com.itsaky.androidide.lsp.api.ILanguageClient
import com.itsaky.androidide.lsp.api.ILanguageServerRegistry
import com.itsaky.androidide.lsp.java.JavaCompilerProvider
import com.itsaky.androidide.lsp.java.JavaLanguageServer
import com.itsaky.androidide.lsp.java.actions.diagnostics.AddImportAction
import com.itsaky.androidide.lsp.java.actions.diagnostics.AddThrowsAction
import com.itsaky.androidide.lsp.java.actions.diagnostics.CreateMissingMethodAction
import com.itsaky.androidide.lsp.java.actions.diagnostics.FieldToBlockAction
import com.itsaky.androidide.lsp.java.actions.diagnostics.ImplementAbstractMethodsAction
import com.itsaky.androidide.lsp.java.actions.diagnostics.RemoveClassAction
import com.itsaky.androidide.lsp.java.actions.diagnostics.RemoveMethodAction
import com.itsaky.androidide.lsp.java.actions.diagnostics.RemoveUnusedThrowsAction
import com.itsaky.androidide.lsp.java.actions.diagnostics.SuppressUncheckedWarningAction
import com.itsaky.androidide.lsp.java.actions.diagnostics.VariableToStatementAction
import com.itsaky.androidide.lsp.java.actions.generators.GenerateMissingConstructorAction
import com.itsaky.androidide.lsp.java.compiler.CompileTask
import com.itsaky.androidide.lsp.java.compiler.JavaCompilerService
import com.itsaky.androidide.lsp.java.compiler.SynchronizedTask
import com.itsaky.androidide.lsp.java.models.DiagnosticCode
import com.itsaky.androidide.lsp.java.rewrite.Rewrite
import com.itsaky.androidide.lsp.models.CodeActionItem
import com.itsaky.androidide.lsp.models.DiagnosticItem
import com.itsaky.androidide.lsp.models.DiagnosticSeverity
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.projects.IProjectManager
import com.itsaky.androidide.projects.IWorkspace
import com.itsaky.androidide.projects.ModuleProject
import com.itsaky.androidide.utils.Environment
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import jdkx.tools.Diagnostic
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Path

class BaseJavaDiagnosticActionTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private lateinit var context: Context
  private lateinit var server: JavaLanguageServer
  private lateinit var client: ILanguageClient
  private lateinit var projectManager: IProjectManager
  private lateinit var workspace: IWorkspace
  private lateinit var module: ModuleProject
  private lateinit var compiler: JavaCompilerService

  private lateinit var javaFile: File
  private lateinit var textFile: File

  private class TestDiagnosticAction(
    private val rewriteProvider: (CompileTask, Path, DiagnosticItem) -> Rewrite? = { _, _, _ -> null }
  ) : BaseJavaDiagnosticAction() {
    override val id: String = "test.diagnostic.action"
    override val diagnosticCode: String = "compiler.err.test"
    override val titleTextRes: Int = 42
    override val failureMessage: String = "Test diagnostic failure"

    var invoked = false
      private set

    override fun createRewrite(
      task: CompileTask,
      file: Path,
      diagnostic: DiagnosticItem
    ): Rewrite? {
      invoked = true
      return rewriteProvider(task, file, diagnostic)
    }

    fun callFindCompiler(data: ActionData): JavaCompilerService? = data.findCompiler()
    fun callRequireCompiler(data: ActionData): JavaCompilerService = data.requireCompiler()
  }

  @Before
  fun setUp() {
    if (Environment.ANDROID_JAR == null) {
      Environment.ANDROID_JAR = File("/tmp/android.jar")
    }
    javaFile = tempFolder.newFile("TestClass.java")
    textFile = tempFolder.newFile("TestClass.txt")
    context = mockk(relaxed = true) {
      every { getString(any()) } returns "Action Label"
      every { getString(42) } returns "Test Action"
    }
    client = mockk(relaxed = true)
    server = mockk(relaxed = true) {
      every { serverId } returns JavaLanguageServer.SERVER_ID
      every { this@mockk.client } returns this@BaseJavaDiagnosticActionTest.client
    }
    projectManager = mockk(relaxed = true)
    workspace = mockk(relaxed = true)
    module = mockk(relaxed = true)
    compiler = mockk(relaxed = true)

    mockkObject(IProjectManager.Companion)
    every { IProjectManager.getInstance() } returns projectManager

    mockkStatic(JavaCompilerProvider::class)
    every { JavaCompilerProvider.get(module) } returns compiler

    ILanguageServerRegistry.getDefault().register(server)
  }

  @After
  fun tearDown() {
    ILanguageServerRegistry.getDefault().unregister(JavaLanguageServer.SERVER_ID)
    unmockkAll()
  }

  private fun createData(
    file: File = javaFile,
    diagnostic: DiagnosticItem? = null
  ): ActionData {
    return ActionData().apply {
      put(Context::class.java, context)
      put(JavaLanguageServer::class.java, server)
      put(File::class.java, file)
      put(Path::class.java, file.toPath())
      if (diagnostic != null) {
        put(DiagnosticItem::class.java, diagnostic)
      }
    }
  }

  private fun diagnostic(code: String, extra: Any? = null): DiagnosticItem {
    return DiagnosticItem(
      message = "",
      code = code,
      range = Range.NONE,
      source = "javac",
      severity = DiagnosticSeverity.ERROR
    ).apply {
      if (extra != null) {
        this.extra = extra
      }
    }
  }

  @Test
  fun `prepare hides action when diagnostic is missing`() {
    val action = TestDiagnosticAction()
    action.prepare(createData(diagnostic = null))

    assertThat(action.visible).isFalse()
    assertThat(action.enabled).isFalse()
  }

  @Test
  fun `prepare hides action for non-Java file`() {
    val action = TestDiagnosticAction()
    action.prepare(createData(file = textFile, diagnostic = diagnostic("compiler.err.test")))

    assertThat(action.visible).isFalse()
    assertThat(action.enabled).isFalse()
  }

  @Test
  fun `prepare hides action when diagnostic code does not match`() {
    val action = TestDiagnosticAction()
    action.prepare(createData(diagnostic = diagnostic("compiler.err.other")))

    assertThat(action.visible).isFalse()
    assertThat(action.enabled).isFalse()
  }

  @Test
  fun `prepare shows action and sets label when diagnostic code matches`() {
    val action = TestDiagnosticAction()
    action.prepare(createData(diagnostic = diagnostic("compiler.err.test")))

    assertThat(action.visible).isTrue()
    assertThat(action.enabled).isTrue()
    assertThat(action.label).isEqualTo("Test Action")
  }

  @Test
  fun `execAction returns non-Rewrite Any when workspace is null`() {
    every { projectManager.getWorkspace() } returns null

    val action = TestDiagnosticAction()
    val data = createData(diagnostic = diagnostic("compiler.err.test"))
    val result = runBlocking { action.execAction(data) }

    assertThat(result).isNotInstanceOf(Rewrite::class.java)
    assertThat(action.invoked).isFalse()
  }

  @Test
  fun `execAction returns non-Rewrite Any when module is not found`() {
    every { projectManager.getWorkspace() } returns workspace
    every { workspace.findModuleForFile(javaFile, false) } returns null

    val action = TestDiagnosticAction()
    val data = createData(diagnostic = diagnostic("compiler.err.test"))
    val result = runBlocking { action.execAction(data) }

    assertThat(result).isNotInstanceOf(Rewrite::class.java)
    assertThat(action.invoked).isFalse()
  }

  @Test
  fun `execAction returns non-Rewrite Any and postExec skips client when createRewrite returns null`() {
    every { projectManager.getWorkspace() } returns workspace
    every { workspace.findModuleForFile(javaFile, false) } returns module
    val compileTask = mockk<CompileTask>(relaxed = true)
    val syncTask = SynchronizedTask().apply { setTask(compileTask) }
    every { compiler.compile(javaFile.toPath()) } returns syncTask

    val action = TestDiagnosticAction { _, _, _ -> null }
    val data = createData(diagnostic = diagnostic("compiler.err.test"))
    val result = runBlocking { action.execAction(data) }

    assertThat(action.invoked).isTrue()
    assertThat(result).isNotInstanceOf(Rewrite::class.java)

    action.postExec(data, result)
    verify(exactly = 0) { client.performCodeAction(any<CodeActionItem>()) }
  }

  @Test
  fun `execAction compiles and postExec performs rewrite code action`() {
    every { projectManager.getWorkspace() } returns workspace
    every { workspace.findModuleForFile(javaFile, false) } returns module
    val compileTask = mockk<CompileTask>(relaxed = true)
    val syncTask = SynchronizedTask().apply { setTask(compileTask) }
    every { compiler.compile(javaFile.toPath()) } returns syncTask

    val codeAction = mockk<CodeActionItem>(relaxed = true)
    val rewrite = mockk<Rewrite> {
      every { asCodeActions(compiler, "Test Action") } returns codeAction
    }

    val action = TestDiagnosticAction { task, path, diag ->
      assertThat(task).isSameInstanceAs(compileTask)
      assertThat(path).isEqualTo(javaFile.toPath())
      assertThat(diag.code).isEqualTo("compiler.err.test")
      rewrite
    }
    val data = createData(diagnostic = diagnostic("compiler.err.test"))
    action.prepare(data)

    val result = runBlocking { action.execAction(data) }
    assertThat(result).isSameInstanceAs(rewrite)

    action.postExec(data, result)
    verify(exactly = 1) { client.performCodeAction(codeAction) }
  }

  @Test
  fun `findCompiler returns null and requireCompiler throws when module is missing`() {
    every { projectManager.getWorkspace() } returns workspace
    every { workspace.findModuleForFile(javaFile, false) } returns null

    val action = TestDiagnosticAction()
    val data = createData()

    assertThat(action.callFindCompiler(data)).isNull()
    val exception = assertThrows(IllegalArgumentException::class.java) {
      action.callRequireCompiler(data)
    }
    assertThat(exception.message)
      .isEqualTo("Cannot get compiler instance. Unable to find module for file: ${javaFile.name}")
  }

  @Test
  fun `findCompiler and requireCompiler return compiler when module exists`() {
    every { projectManager.getWorkspace() } returns workspace
    every { workspace.findModuleForFile(javaFile, false) } returns module

    val action = TestDiagnosticAction()
    val data = createData()

    assertThat(action.callFindCompiler(data)).isSameInstanceAs(compiler)
    assertThat(action.callRequireCompiler(data)).isSameInstanceAs(compiler)
  }

  @Test
  fun `AddImportAction hides when diagnostic code mismatches or compiler is missing`() {
    val action = AddImportAction()

    action.prepare(createData(diagnostic = diagnostic("compiler.err.other")))
    assertThat(action.visible).isFalse()
    assertThat(action.enabled).isFalse()

    every { projectManager.getWorkspace() } returns null
    val rawDiag = mockk<Diagnostic<*>>(relaxed = true)
    action.prepare(
      createData(diagnostic = diagnostic(DiagnosticCode.NOT_IMPORTED.id, extra = rawDiag))
    )
    assertThat(action.visible).isFalse()
    assertThat(action.enabled).isFalse()
  }

  @Test
  fun `ImplementAbstractMethodsAction hides when diagnostic is missing or extra is invalid`() {
    val action = ImplementAbstractMethodsAction()

    action.prepare(createData(diagnostic = null))
    assertThat(action.visible).isFalse()
    assertThat(action.enabled).isFalse()

    action.prepare(
      createData(
        diagnostic = diagnostic(DiagnosticCode.DOES_NOT_OVERRIDE_ABSTRACT.id, extra = "not-a-diag")
      )
    )
    assertThat(action.visible).isFalse()
    assertThat(action.enabled).isFalse()
  }

  @Test
  fun `JavaCodeActionsMenu registers all eleven diagnostic actions with expected types and IDs`() {
    val actionsById = JavaCodeActionsMenu.actions.associateBy { it.id }

    val expectedMigrated = mapOf(
      "ide.editor.lsp.java.diagnostics.addThrows" to AddThrowsAction::class.java,
      "ide.editor.lsp.java.diagnostics.createMissingMethod" to CreateMissingMethodAction::class.java,
      "ide.editor.lsp.java.diagnostics.fieldToBlock" to FieldToBlockAction::class.java,
      "ide.editor.lsp.java.diagnostics.removeClass" to RemoveClassAction::class.java,
      "ide.editor.lsp.java.diagnostics.removeMethod" to RemoveMethodAction::class.java,
      "ide.editor.lsp.java.diagnostics.removeUnusedThrows" to RemoveUnusedThrowsAction::class.java,
      "ide.editor.lsp.java.diagnostics.suppressUncheckedWarning" to SuppressUncheckedWarningAction::class.java,
      "ide.editor.lsp.java.diagnostics.variableToStatement" to VariableToStatementAction::class.java,
      "ide.editor.lsp.java.generator.missingConstructor" to GenerateMissingConstructorAction::class.java
    )

    for ((id, clazz) in expectedMigrated) {
      val action = actionsById[id]
      assertThat(action).isNotNull()
      assertThat(action).isInstanceOf(clazz)
      assertThat(action).isInstanceOf(BaseJavaDiagnosticAction::class.java)
    }

    assertThat(actionsById["ide.editor.lsp.java.diagnostics.addImport"])
      .isInstanceOf(AddImportAction::class.java)
    assertThat(actionsById["ide.editor.lsp.java.diagnostics.implementAbstractMethods"])
      .isInstanceOf(ImplementAbstractMethodsAction::class.java)
  }
}
