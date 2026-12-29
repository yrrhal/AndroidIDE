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
import com.itsaky.androidide.eventbus.events.editor.DocumentSaveEvent
import com.itsaky.androidide.eventbus.events.file.FileCreationEvent
import com.itsaky.androidide.eventbus.events.file.FileDeletionEvent
import com.itsaky.androidide.eventbus.events.file.FileRenameEvent
import com.itsaky.androidide.projects.GradleProject
import com.itsaky.androidide.projects.android.AndroidModule
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ProjectManagerImplResourceSaveTest {

  private lateinit var tempRoot: File
  private lateinit var resDir: File
  private lateinit var recordingModule: RecordingAndroidModule
  private lateinit var projectManager: ProjectManagerImpl

  private class RecordingAndroidModule(
    projectDir: File,
    resDir: File
  ) : AndroidModule(
    name = "app",
    description = "",
    path = ":app",
    projectDir = projectDir,
    buildDir = File(projectDir, "build"),
    buildScript = File(projectDir, "build.gradle"),
    tasks = emptyList(),
    resourcePrefix = null,
    namespace = "com.example.app",
    androidTestNamespace = null,
    testFixtureNamespace = null,
    projectType = ProjectType.APPLICATION,
    mainSourceSet = DefaultSourceSetContainer().apply {
      sourceProvider.resDirectories = listOf(resDir)
    },
    flags = DefaultAndroidGradlePluginProjectFlags(emptyMap()),
    compilerSettings = DefaultJavaCompileOptions(),
    viewBindingOptions = DefaultViewBindingOptions(),
    bootClassPaths = emptyList(),
    libraries = emptySet(),
    libraryMap = emptyMap(),
    lintCheckJars = emptyList(),
    variants = emptyList(),
    configuredVariant = null,
    classesJar = null
  ) {
    val updatedResourceFiles = mutableListOf<File>()
    var fullTableUpdateCount = 0
    var fileRefRefreshCount = 0

    override fun updateResourceTable() {
      fullTableUpdateCount++
    }

    override fun updateResourceFile(file: File) {
      updatedResourceFiles.add(file)
    }

    override fun updateResourceFileReferences() {
      fileRefRefreshCount++
    }
  }

  @Before
  fun setUp() {
    tempRoot = Files.createTempDirectory("project-manager-save-test").toFile()
    val appDir = File(tempRoot, "app").apply { mkdirs() }
    resDir = File(appDir, "src/main/res").apply { mkdirs() }
    recordingModule = RecordingAndroidModule(appDir, resDir)

    val rootProject = GradleProject(
      name = "root",
      description = "",
      path = ":",
      projectDir = tempRoot,
      buildDir = File(tempRoot, "build"),
      buildScript = File(tempRoot, "build.gradle"),
      tasks = emptyList()
    )
    val workspace = WorkspaceImpl(
      projectDir = tempRoot,
      rootProject = rootProject,
      subProjects = listOf(recordingModule),
      projectSyncIssues = DefaultProjectSyncIssues(emptyList())
    )
    projectManager = ProjectManagerImpl().apply {
      setWorkspaceForTesting(workspace)
    }
  }

  @After
  fun tearDown() {
    tempRoot.deleteRecursively()
  }

  @Test
  fun `onFileSaved skips layout drawable menu and xml directories`() {
    val layoutFile = File(resDir, "layout/activity_main.xml").apply {
      parentFile!!.mkdirs()
      writeText("<LinearLayout/>")
    }
    val drawableFile = File(resDir, "drawable/ic_logo.xml").apply {
      parentFile!!.mkdirs()
      writeText("<vector/>")
    }
    val menuFile = File(resDir, "menu/main_menu.xml").apply {
      parentFile!!.mkdirs()
      writeText("<menu/>")
    }
    val xmlFile = File(resDir, "xml/prefs.xml").apply {
      parentFile!!.mkdirs()
      writeText("<PreferenceScreen/>")
    }
    val nestedValuesFile = File(resDir, "values/nested/strings.xml").apply {
      parentFile!!.mkdirs()
      writeText("<resources/>")
    }

    projectManager.onFileSaved(DocumentSaveEvent(layoutFile.toPath()))
    projectManager.onFileSaved(DocumentSaveEvent(drawableFile.toPath()))
    projectManager.onFileSaved(DocumentSaveEvent(menuFile.toPath()))
    projectManager.onFileSaved(DocumentSaveEvent(xmlFile.toPath()))
    projectManager.onFileSaved(DocumentSaveEvent(nestedValuesFile.toPath()))

    assertThat(recordingModule.updatedResourceFiles).isEmpty()
    assertThat(recordingModule.fullTableUpdateCount).isEqualTo(0)
    assertThat(recordingModule.fileRefRefreshCount).isEqualTo(0)
  }

  @Test
  fun `onFileSaved invokes incremental update for values and values-es xml files`() {
    val stringsFile = File(resDir, "values/strings.xml").apply {
      parentFile!!.mkdirs()
      writeText("<resources><string name=\"app_name\">Demo</string></resources>")
    }
    val esStringsFile = File(resDir, "values-es/strings.xml").apply {
      parentFile!!.mkdirs()
      writeText("<resources><string name=\"app_name\">Demo ES</string></resources>")
    }

    projectManager.onFileSaved(DocumentSaveEvent(stringsFile.toPath()))
    projectManager.onFileSaved(DocumentSaveEvent(esStringsFile.toPath()))

    assertThat(recordingModule.fullTableUpdateCount).isEqualTo(0)
    assertThat(recordingModule.fileRefRefreshCount).isEqualTo(0)
    assertThat(recordingModule.updatedResourceFiles).containsExactly(stringsFile, esStringsFile).inOrder()
  }

  @Test
  fun `file lifecycle events refresh file references for non-values and incrementally update values`() {
    val newLayout = File(resDir, "layout/new_screen.xml").apply {
      parentFile!!.mkdirs()
      writeText("<FrameLayout/>")
    }
    val renamedLayout = File(resDir, "layout/renamed_screen.xml")
    val valuesFile = File(resDir, "values/colors.xml").apply {
      parentFile!!.mkdirs()
      writeText("<resources><color name=\"primary\">#ff0000</color></resources>")
    }

    projectManager.onFileCreated(FileCreationEvent(newLayout))
    assertThat(recordingModule.fileRefRefreshCount).isEqualTo(1)
    assertThat(recordingModule.updatedResourceFiles).isEmpty()

    projectManager.onFileRenamed(FileRenameEvent(newLayout, renamedLayout))
    assertThat(recordingModule.fileRefRefreshCount).isEqualTo(2)

    projectManager.onFileDeleted(FileDeletionEvent(renamedLayout))
    assertThat(recordingModule.fileRefRefreshCount).isEqualTo(3)

    projectManager.onFileCreated(FileCreationEvent(valuesFile))
    projectManager.onFileDeleted(FileDeletionEvent(valuesFile))
    assertThat(recordingModule.updatedResourceFiles).containsExactly(valuesFile, valuesFile)
    assertThat(recordingModule.fileRefRefreshCount).isEqualTo(3)
  }
}
