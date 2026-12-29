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
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.actions.ActionData
import com.itsaky.androidide.app.BaseApplication
import com.itsaky.androidide.builder.model.IJavaCompilerSettings
import com.itsaky.androidide.lsp.java.JavaCompilerProvider
import com.itsaky.androidide.lsp.java.actions.generators.GenerateConstructorAction
import com.itsaky.androidide.lsp.java.actions.generators.GenerateSettersAndGettersAction
import com.itsaky.androidide.lsp.java.actions.generators.GenerateToStringMethodAction
import com.itsaky.androidide.lsp.java.compiler.CompileTask
import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.projects.IProjectManager
import com.itsaky.androidide.projects.IWorkspace
import com.itsaky.androidide.projects.java.JavaModule
import com.itsaky.androidide.resources.R
import com.itsaky.androidide.tooling.api.models.JavaContentRoot
import com.itsaky.androidide.tooling.api.models.JavaSourceDirectory
import com.itsaky.androidide.utils.Environment
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.widget.CodeEditor
import openjdk.source.tree.ClassTree
import openjdk.source.tree.VariableTree
import openjdk.source.util.TreePath
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Path

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.DEFAULT_VALUE_STRING, application = BaseApplication::class)
class FieldBasedActionTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private var previousProjectManager: IProjectManager? = null
  private lateinit var srcDir: File
  private lateinit var module: JavaModule
  private lateinit var workspace: IWorkspace

  @Before
  fun setup() {
    Environment.init(ApplicationProvider.getApplicationContext())
    val root = tempFolder.newFolder("project")
    srcDir = File(root, "src/main/java").apply { mkdirs() }
    val contentRoot = JavaContentRoot().apply {
      (sourceDirectories as MutableList<JavaSourceDirectory>).add(JavaSourceDirectory(srcDir, false))
    }
    val compilerSettings = mock<IJavaCompilerSettings> {
      on { javaSourceVersion } doReturn "11"
      on { javaBytecodeVersion } doReturn "11"
    }
    module = JavaModule(
      name = "test",
      description = "",
      path = ":test",
      projectDir = root,
      buildDir = File(root, "build"),
      buildScript = File(root, "build.gradle"),
      tasks = emptyList(),
      compilerSettings = compilerSettings,
      contentRoots = listOf(contentRoot),
      dependencies = emptyList(),
      classesJar = null
    )
    workspace = mock {
      on { findModuleForFile(any<File>(), any()) } doReturn module
      on { findModuleForFile(any<Path>(), any()) } doReturn module
    }
    val projectManager = mock<IProjectManager> {
      on { getWorkspace() } doReturn workspace
    }
    previousProjectManager = setProjectManager(projectManager)
    JavaCompilerProvider.getInstance().destroy()
  }

  @After
  fun tearDown() {
    JavaCompilerProvider.getInstance().destroy()
    setProjectManager(previousProjectManager)
  }

  @Test
  fun `field filtering and TreePath resolution pass only selected non-static fields`() {
    val source = """
      package com.example;

      public class Sample {
        private static int ignoredStatic;
        private String name;
        private int count;
        private boolean active;
      }
    """.trimIndent()
    val file = writeJavaFile("com/example/Sample.java", source)
    val content = Content(source)
    val data = createActionData(file, content, Range(Position(2, 14), Position(2, 20)))

    val capturedNames = mutableListOf<String>()
    val capturedParentKinds = mutableListOf<String>()
    val action = object : FieldBasedAction() {
      override val titleTextRes: Int = R.string.action_generate_constructor
      override val errorMessageRes: Int = R.string.msg_cannot_generate_constructor
      override val id: String = "test.field.action"
      override var label: String = "Test"

      override fun generateForFields(
        data: ActionData,
        task: CompileTask,
        type: ClassTree,
        paths: List<TreePath>
      ) {
        assertThat(type.simpleName.toString()).isEqualTo("Sample")
        for (path in paths) {
          val leaf = path.leaf as VariableTree
          capturedNames.add(leaf.name.toString())
          capturedParentKinds.add((path.parentPath.leaf as ClassTree).simpleName.toString())
        }
      }
    }

    action.generateForSelectedFields(
      data,
      setOf("name: String", "active: boolean", "ignoredStatic: int")
    )

    assertThat(capturedNames).containsExactly("name", "active").inOrder()
    assertThat(capturedParentKinds).containsExactly("Sample", "Sample")
  }

  @Test
  fun `generateForSelectedFields returns early when no workspace module exists`() {
    val source = """
      package com.example;

      public class NoModule {
        private String value;
      }
    """.trimIndent()
    val file = writeJavaFile("com/example/NoModule.java", source)
    val content = Content(source)
    val data = createActionData(file, content, Range(Position(2, 14), Position(2, 22)))

    whenever(workspace.findModuleForFile(any<File>(), any())).thenReturn(null)

    var invoked = false
    val action = object : FieldBasedAction() {
      override val titleTextRes: Int = R.string.action_generate_constructor
      override val errorMessageRes: Int = R.string.msg_cannot_generate_constructor
      override val id: String = "test.no.module"
      override var label: String = "Test"

      override fun generateForFields(
        data: ActionData,
        task: CompileTask,
        type: ClassTree,
        paths: List<TreePath>
      ) {
        invoked = true
      }
    }

    action.generateForSelectedFields(data, setOf("value: String"))

    assertThat(invoked).isFalse()
  }

  @Test
  fun `GenerateConstructorAction generates constructor for selected fields`() {
    val source = """
      package com.example;

      public class Person {
        private int age;
        private boolean active;
      }
    """.trimIndent()
    val file = writeJavaFile("com/example/Person.java", source)
    val content = Content(source)
    val editor = mockEditor(content)
    val data = createActionData(file, content, Range(Position(2, 14), Position(2, 20)), editor)

    val action = GenerateConstructorAction()
    action.generateForSelectedFields(data, setOf("age: int", "active: boolean"))
    Shadows.shadowOf(Looper.getMainLooper()).idle()

    val updated = content.toString()
    assertThat(updated).contains("public Person(int age, boolean active)")
    assertThat(updated).contains("this.age = age;")
    assertThat(updated).contains("this.active = active;")
    verify(editor).formatCodeAsync()
  }

  @Test
  fun `GenerateConstructorAction exits early when matching constructor already exists`() {
    val source = """
      package com.example;

      public class PersonWithCtor {
        private String name;

        public PersonWithCtor(String name) {
          this.name = name;
        }
      }
    """.trimIndent()
    val file = writeJavaFile("com/example/PersonWithCtor.java", source)
    val content = Content(source)
    val editor = mockEditor(content)
    val context = mockContext()
    val data = createActionData(
      file,
      content,
      Range(Position(2, 14), Position(2, 28)),
      editor,
      context
    )

    val action = GenerateConstructorAction()
    action.generateForSelectedFields(data, setOf("name: String"))
    Shadows.shadowOf(Looper.getMainLooper()).idle()

    assertThat(content.toString()).isEqualTo(source)
    verify(context).getString(R.string.msg_constructor_available)
    verify(editor, never()).formatCodeAsync()
  }

  @Test
  fun `GenerateConstructorAction exits early when selected fields match nothing`() {
    val source = """
      package com.example;

      public class EmptySelection {
        private String name;
      }
    """.trimIndent()
    val file = writeJavaFile("com/example/EmptySelection.java", source)
    val content = Content(source)
    val editor = mockEditor(content)
    val context = mockContext()
    val data = createActionData(
      file,
      content,
      Range(Position(2, 14), Position(2, 28)),
      editor,
      context
    )

    val action = GenerateConstructorAction()
    action.generateForSelectedFields(data, emptySet())
    Shadows.shadowOf(Looper.getMainLooper()).idle()

    assertThat(content.toString()).isEqualTo(source)
    verify(context).getString(R.string.msg_constructor_available)
    verify(editor, never()).formatCodeAsync()
  }

  @Test
  fun `GenerateSettersAndGettersAction generates getter and setter for mutable field and only getter for final field`() {
    val source = """
      package com.example;

      public class Bean {
        private int count;
        private final int id = 1;
      }
    """.trimIndent()
    val file = writeJavaFile("com/example/Bean.java", source)
    val content = Content(source)
    val editor = mockEditor(content)
    val data = createActionData(file, content, Range(Position(2, 14), Position(2, 18)), editor)

    val action = GenerateSettersAndGettersAction()
    action.generateForSelectedFields(data, setOf("count: int", "id: int"))
    Shadows.shadowOf(Looper.getMainLooper()).idle()

    val updated = content.toString()
    assertThat(updated).contains("public int getCount()")
    assertThat(updated).contains("return this.count;")
    assertThat(updated).contains("public void setCount(int count)")
    assertThat(updated).contains("this.count = count;")
    assertThat(updated).contains("public int getId()")
    assertThat(updated).doesNotContain("setId(")
    verify(editor).formatCodeAsync()
  }

  @Test
  fun `GenerateToStringMethodAction generates toString for selected fields`() {
    val source = """
      package com.example;

      public class Item {
        private String name;
        private int price;
      }
    """.trimIndent()
    val file = writeJavaFile("com/example/Item.java", source)
    val content = Content(source)
    val editor = mockEditor(content)
    val data = createActionData(file, content, Range(Position(2, 14), Position(2, 18)), editor)

    val action = GenerateToStringMethodAction()
    action.generateForSelectedFields(data, setOf("name: String", "price: int"))
    Shadows.shadowOf(Looper.getMainLooper()).idle()

    val updated = content.toString()
    assertThat(updated).contains("@Override")
    assertThat(updated).contains("public String toString()")
    assertThat(updated).contains("Item[name=")
    assertThat(updated).contains(", price=")
    verify(editor).formatCodeAsync()
  }

  @Test
  fun `GenerateToStringMethodAction exits early when toString is already overridden`() {
    val source = """
      package com.example;

      public class ItemWithToString {
        private String name;

        @Override
        public String toString() {
          return name;
        }
      }
    """.trimIndent()
    val file = writeJavaFile("com/example/ItemWithToString.java", source)
    val content = Content(source)
    val editor = mockEditor(content)
    val context = mockContext()
    val data = createActionData(
      file,
      content,
      Range(Position(2, 14), Position(2, 30)),
      editor,
      context
    )

    val action = GenerateToStringMethodAction()
    action.generateForSelectedFields(data, setOf("name: String"))
    Shadows.shadowOf(Looper.getMainLooper()).idle()

    assertThat(content.toString()).isEqualTo(source)
    verify(context).getString(R.string.msg_toString_overridden)
    verify(editor, never()).formatCodeAsync()
  }

  @Test
  fun `runForSelectedFields handles async errors with subclass errorMessageRes for all three generators`() {
    val cases = listOf(
      GenerateConstructorAction() to R.string.msg_cannot_generate_constructor,
      GenerateSettersAndGettersAction() to R.string.msg_cannot_generate_setters_getters,
      GenerateToStringMethodAction() to R.string.msg_cannot_generate_toString
    )

    whenever(workspace.findModuleForFile(any<File>(), any())).thenThrow(RuntimeException("boom"))

    for ((action, expectedErrorRes) in cases) {
      val source = """
        package com.example;

        public class ErrorCase {
          private String name;
        }
      """.trimIndent()
      val file = writeJavaFile("com/example/ErrorCase.java", source)
      val content = Content(source)
      val editor = mockEditor(content)
      val context = mockContext()
      val data = createActionData(
        file,
        content,
        Range(Position(2, 14), Position(2, 23)),
        editor,
        context
      )

      val future = action.runForSelectedFields(data, setOf("name: String"))
      runCatching { future.join() }
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      verify(context).getString(expectedErrorRes)
    }
  }

  @Test
  fun `onGetFields invokes showFieldSelector and dispatches async error handling`() {
    val source = """
      package com.example;

      public class SelectorCase {
        private String name;
      }
    """.trimIndent()
    val file = writeJavaFile("com/example/SelectorCase.java", source)
    val content = Content(source)
    val editor = mockEditor(content)
    val context = mockContext()
    val data = createActionData(
      file,
      content,
      Range(Position(2, 14), Position(2, 26)),
      editor,
      context
    )

    whenever(workspace.findModuleForFile(any<File>(), any())).thenThrow(RuntimeException("boom"))

    var selectorCalled = false
    val action = object : FieldBasedAction() {
      override val titleTextRes: Int = R.string.action_generate_toString
      override val errorMessageRes: Int = R.string.msg_cannot_generate_toString
      override val id: String = "test.selector.error"
      override var label: String = "Test"

      override fun showFieldSelector(
        fields: List<String>,
        data: ActionData,
        listener: OnFieldsSelectedListener?
      ) {
        selectorCalled = true
        listener?.onFieldsSelected(mutableSetOf("name: String"))
      }

      override fun generateForFields(
        data: ActionData,
        task: CompileTask,
        type: ClassTree,
        paths: List<TreePath>
      ) = Unit
    }

    action.onGetFields(listOf("name: String"), data)

    val deadline = System.currentTimeMillis() + 5_000L
    while (System.currentTimeMillis() < deadline) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      try {
        verify(context).getString(R.string.msg_cannot_generate_toString)
        break
      } catch (_: AssertionError) {
        Thread.sleep(20)
      }
    }

    assertThat(selectorCalled).isTrue()
    verify(context).getString(R.string.msg_cannot_generate_toString)
  }

  private fun writeJavaFile(relativePath: String, content: String): File {
    val file = File(srcDir, relativePath)
    file.parentFile?.mkdirs()
    file.writeText(content)
    return file
  }

  private fun mockEditor(content: Content): CodeEditor {
    return mock {
      on { text } doReturn content
    }
  }

  private fun mockContext(): Context {
    return mock {
      on { getString(any()) } doAnswer { "str-${it.getArgument<Int>(0)}" }
    }
  }

  private fun createActionData(
    file: File,
    content: Content,
    range: Range,
    editor: CodeEditor = mockEditor(content),
    context: Context = mockContext()
  ): ActionData {
    return ActionData().apply {
      put(Context::class.java, context)
      put(File::class.java, file)
      put(Path::class.java, file.toPath())
      put(Range::class.java, range)
      put(CodeEditor::class.java, editor)
    }
  }

  private fun setProjectManager(manager: IProjectManager?): IProjectManager? {
    val field = IProjectManager.Companion::class.java.getDeclaredField("projectManager")
    field.isAccessible = true
    val previous = field.get(IProjectManager.Companion) as? IProjectManager
    field.set(IProjectManager.Companion, manager)
    return previous
  }
}
