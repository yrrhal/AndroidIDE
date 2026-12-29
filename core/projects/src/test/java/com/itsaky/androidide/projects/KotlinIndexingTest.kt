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

package com.itsaky.androidide.projects

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.builder.model.IJavaCompilerSettings
import com.itsaky.androidide.projects.util.StringSearch
import com.itsaky.androidide.utils.DocumentUtils
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.File
import java.io.StringReader

class KotlinIndexingTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun `DocumentUtils identifies kt and kts files`() {
    val ktFile = tempFolder.newFile("MainActivity.kt").toPath()
    val ktsFile = tempFolder.newFile("build.gradle.kts").toPath()
    val javaFile = tempFolder.newFile("Helper.java").toPath()

    assertThat(DocumentUtils.isKotlinFile(ktFile)).isTrue()
    assertThat(DocumentUtils.isKotlinScriptFile(ktFile)).isFalse()

    assertThat(DocumentUtils.isKotlinFile(ktsFile)).isTrue()
    assertThat(DocumentUtils.isKotlinScriptFile(ktsFile)).isTrue()

    assertThat(DocumentUtils.isKotlinFile(javaFile)).isFalse()
    assertThat(DocumentUtils.isKotlinFile(null)).isFalse()
  }

  @Test
  fun `StringSearch packageName parses Kotlin package declarations without semicolons`() {
    val kotlinSource = """
      package com.example.compose.ui

      import androidx.compose.runtime.Composable

      class MainScreen
    """.trimIndent()

    val pkg = StringSearch.packageName(BufferedReader(StringReader(kotlinSource)))
    assertThat(pkg).isEqualTo("com.example.compose.ui")

    val javaSource = """
      package com.example.legacy;

      public class OldClass {}
    """.trimIndent()
    assertThat(StringSearch.packageName(BufferedReader(StringReader(javaSource))))
      .isEqualTo("com.example.legacy")
  }

  @Test
  fun `ModuleProject indexSources tracks both Java and Kotlin files`() {
    val srcDir = tempFolder.newFolder("src", "main", "java")
    val pkgDir = File(srcDir, "com/example/app").apply { mkdirs() }
    val javaFile = File(pkgDir, "Legacy.java").apply {
      writeText("package com.example.app;\npublic class Legacy {}\n")
    }
    val ktFile = File(pkgDir, "MainActivity.kt").apply {
      writeText("package com.example.app\nclass MainActivity\n")
    }

    val module = object : ModuleProject(
      name = "app",
      description = "",
      path = ":app",
      projectDir = tempFolder.root,
      buildDir = File(tempFolder.root, "build"),
      buildScript = File(tempFolder.root, "build.gradle.kts"),
      tasks = emptyList()
    ) {
      override val compilerSettings: IJavaCompilerSettings
        get() = throw UnsupportedOperationException()

      override fun getSourceDirectories(): Set<File> = setOf(srcDir)
      override fun getCompileSourceDirectories(): Set<File> = setOf(srcDir)
      override fun getClassPaths(): Set<File> = emptySet()
      override fun getModuleClasspaths(): Set<File> = emptySet()
      override fun getCompileClasspaths(): Set<File> = emptySet()
      override fun getCompileModuleProjects(): List<ModuleProject> = emptyList()
    }

    module.indexSources()

    assertThat(module.compileJavaSourceClasses.allSources().map { it.file })
      .containsExactly(javaFile.toPath())
    assertThat(module.compileKotlinSourceClasses.allSources().map { it.file })
      .containsExactly(ktFile.toPath())
    assertThat(module.packageNameOrEmpty(ktFile.toPath())).isEqualTo("com.example.app")
    assertThat(module.packageNameOrEmpty(javaFile.toPath())).isEqualTo("com.example.app")
  }
}
