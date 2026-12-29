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

package com.itsaky.androidide.projects.internal

import com.android.builder.model.v2.ide.ProjectType
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.builder.model.DefaultAndroidGradlePluginProjectFlags
import com.itsaky.androidide.builder.model.DefaultJavaCompileOptions
import com.itsaky.androidide.builder.model.DefaultProjectSyncIssues
import com.itsaky.androidide.builder.model.DefaultSourceSetContainer
import com.itsaky.androidide.builder.model.DefaultViewBindingOptions
import com.itsaky.androidide.projects.GradleProject
import com.itsaky.androidide.projects.android.AndroidModule
import com.itsaky.androidide.projects.util.BootClasspathProvider
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import org.junit.After
import org.junit.Before
import org.junit.Test

class ProjectManagerImplDestroyTest {

  private lateinit var tempRoot: File
  private lateinit var bootJar: File
  private lateinit var projectManager: ProjectManagerImpl

  @Before
  fun setUp() {
    tempRoot = Files.createTempDirectory("project-manager-destroy-test").toFile()
    bootJar = File(tempRoot, "android-stub.jar")
    JarOutputStream(FileOutputStream(bootJar)).use { jos ->
      jos.putNextEntry(JarEntry("android/app/Activity.class"))
      jos.write(byteArrayOf(0))
      jos.closeEntry()
    }

    val appDir = File(tempRoot, "app").apply { mkdirs() }
    val androidModule =
      AndroidModule(
        name = "app",
        description = "",
        path = ":app",
        projectDir = appDir,
        buildDir = File(appDir, "build"),
        buildScript = File(appDir, "build.gradle"),
        tasks = emptyList(),
        resourcePrefix = null,
        namespace = "com.example.app",
        androidTestNamespace = null,
        testFixtureNamespace = null,
        projectType = ProjectType.APPLICATION,
        mainSourceSet = DefaultSourceSetContainer(),
        flags = DefaultAndroidGradlePluginProjectFlags(emptyMap()),
        compilerSettings = DefaultJavaCompileOptions(),
        viewBindingOptions = DefaultViewBindingOptions(),
        bootClassPaths = listOf(bootJar),
        libraries = emptySet(),
        libraryMap = emptyMap(),
        lintCheckJars = emptyList(),
        variants = emptyList(),
        configuredVariant = null,
        classesJar = null,
      )

    val rootProject =
      GradleProject(
        name = "root",
        description = "",
        path = ":",
        projectDir = tempRoot,
        buildDir = File(tempRoot, "build"),
        buildScript = File(tempRoot, "build.gradle"),
        tasks = emptyList(),
      )
    val workspace =
      WorkspaceImpl(
        projectDir = tempRoot,
        rootProject = rootProject,
        subProjects = listOf(androidModule),
        projectSyncIssues = DefaultProjectSyncIssues(emptyList()),
      )
    projectManager = ProjectManagerImpl().apply { setWorkspaceForTesting(workspace) }
  }

  @After
  fun tearDown() {
    BootClasspathProvider.drop(bootJar.path)
    tempRoot.deleteRecursively()
  }

  @Test
  fun `destroy drops workspace boot classpaths and allows clean re-indexing`() {
    val paths = listOf(bootJar.path)
    assertThat(BootClasspathProvider.update(paths)).isTrue()
    assertThat(BootClasspathProvider.contains(bootJar.path)).isTrue()
    assertThat(BootClasspathProvider.getTopLevelClasses(paths)).contains("android.app.Activity")

    projectManager.destroy()

    assertThat(projectManager.getWorkspace()).isNull()
    assertThat(BootClasspathProvider.contains(bootJar.path)).isFalse()
    assertThat(BootClasspathProvider.getTopLevelClasses(paths)).isEmpty()

    // Subsequent indexing after destroy repopulates the boot classpath cleanly.
    assertThat(BootClasspathProvider.update(paths)).isTrue()
    assertThat(BootClasspathProvider.contains(bootJar.path)).isTrue()
    assertThat(BootClasspathProvider.getTopLevelClasses(paths)).contains("android.app.Activity")
  }
}
