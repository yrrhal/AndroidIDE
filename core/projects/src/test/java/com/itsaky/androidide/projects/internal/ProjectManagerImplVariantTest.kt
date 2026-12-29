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
import com.itsaky.androidide.builder.model.DefaultSourceProvider
import com.itsaky.androidide.builder.model.DefaultSourceSetContainer
import com.itsaky.androidide.builder.model.DefaultViewBindingOptions
import com.itsaky.androidide.eventbus.events.editor.DocumentSaveEvent
import com.itsaky.androidide.projects.GradleProject
import com.itsaky.androidide.projects.android.AndroidModule
import com.itsaky.androidide.projects.builder.BuildService
import com.itsaky.androidide.tooling.api.messages.result.TaskExecutionResult
import com.itsaky.androidide.tooling.api.models.AndroidArtifactMetadata
import com.itsaky.androidide.tooling.api.models.BasicAndroidVariantMetadata
import com.itsaky.androidide.tooling.api.models.BuildVariantInfo
import com.itsaky.androidide.xml.resources.ResourceTableRegistry
import com.android.aaptcompiler.AaptResourceType
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.io.File
import java.util.concurrent.CompletableFuture

@RunWith(JUnit4::class)
class ProjectManagerImplVariantTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private val projectManager = ProjectManagerImpl.getInstance()

  @After
  fun tearDown() {
    projectManager.destroy()
  }

  private fun createModule(
    rootDir: File,
    name: String,
    path: String,
    projectType: ProjectType,
    variantName: String = "freeDebug",
    resGenTaskName: String? = "generateFreeDebugResources",
    sourceGenTaskName: String = "generateFreeDebugSources",
    viewBindingEnabled: Boolean = false,
    resDirs: List<File> = emptyList(),
    javaDirs: List<File> = emptyList(),
    kotlinDirs: List<File> = emptyList(),
    generatedResDirs: List<File> = emptyList(),
    generatedSourceDirs: List<File> = emptyList()
  ): AndroidModule {
    val moduleDir = File(rootDir, name).apply { mkdirs() }
    val sourceSet = DefaultSourceSetContainer().apply {
      sourceProvider = DefaultSourceProvider().apply {
        this.name = "main"
        this.resDirectories = resDirs
        this.javaDirectories = javaDirs
        this.kotlinDirectories = kotlinDirs
      }
    }

    val artifact = AndroidArtifactMetadata(
      name = variantName,
      applicationId = "com.example.$name",
      resGenTaskName = resGenTaskName,
      assembleTaskOutputListingFile = null,
      generatedResourceFolders = generatedResDirs,
      generatedSourceFolders = generatedSourceDirs,
      maxSdkVersion = null,
      minSdkVersion = 24,
      signingConfigName = null,
      sourceGenTaskName = sourceGenTaskName,
      assembleTaskName = "assembleFreeDebug",
      classJars = emptyList(),
      compileTaskName = "compileFreeDebugJavaWithJavac",
      targetSdkVersionOverride = -1
    )
    val variant = BasicAndroidVariantMetadata(variantName, artifact)

    return AndroidModule(
      name = name,
      description = "",
      path = path,
      projectDir = moduleDir,
      buildDir = File(moduleDir, "build"),
      buildScript = File(moduleDir, "build.gradle.kts"),
      tasks = emptyList(),
      resourcePrefix = null,
      namespace = "com.example.$name",
      androidTestNamespace = null,
      testFixtureNamespace = null,
      projectType = projectType,
      mainSourceSet = sourceSet,
      flags = DefaultAndroidGradlePluginProjectFlags(emptyMap()),
      compilerSettings = DefaultJavaCompileOptions(),
      viewBindingOptions = DefaultViewBindingOptions().apply { isEnabled = viewBindingEnabled },
      bootClassPaths = emptyList(),
      libraries = emptySet(),
      libraryMap = emptyMap(),
      lintCheckJars = emptyList(),
      variants = listOf(variant),
      configuredVariant = variant,
      classesJar = null
    )
  }

  private fun setWorkspace(rootDir: File, vararg modules: AndroidModule) {
    val rootProject = GradleProject(
      name = "root",
      description = "",
      path = ":",
      projectDir = rootDir,
      buildDir = File(rootDir, "build"),
      buildScript = File(rootDir, "build.gradle.kts"),
      tasks = emptyList()
    )
    val workspace = WorkspaceImpl(
      projectDir = rootDir,
      rootProject = rootProject,
      subProjects = modules.toList(),
      projectSyncIssues = DefaultProjectSyncIssues(emptyList())
    )
    val selections = modules.associate { module ->
      val variantNames = module.variants.map { it.name }
      val selected = module.configuredVariant?.name ?: variantNames.first()
      module.path to BuildVariantInfo(module.path, variantNames, selected)
    }
    workspace.setVariantSelections(selections)

    val field = ProjectManagerImpl::class.java.getDeclaredField("_workspace")
    field.isAccessible = true
    field.set(projectManager, workspace)
  }

  @Test
  fun `generateSources runs processResources only for app modules and omits it for library modules`() {
    val rootDir = tempFolder.newFolder("workspace")
    val appModule = createModule(
      rootDir = rootDir,
      name = "app",
      path = ":app",
      projectType = ProjectType.APPLICATION,
      variantName = "freeDebug",
      viewBindingEnabled = true
    )
    val libModule = createModule(
      rootDir = rootDir,
      name = "mylibrary",
      path = ":mylibrary",
      projectType = ProjectType.LIBRARY,
      variantName = "freeDebug",
      viewBindingEnabled = false
    )
    setWorkspace(rootDir, appModule, libModule)

    val executedTasks = mutableListOf<String>()
    val buildService = mockk<BuildService> {
      every { isToolingServerStarted() } returns true
      every { isBuildInProgress } returns false
      every { executeTasks(*anyVararg()) } answers {
        val args = firstArg<Array<String>>()
        executedTasks.addAll(args)
        CompletableFuture.completedFuture(TaskExecutionResult(true, null))
      }
    }

    projectManager.generateSources(buildService)

    verify(exactly = 1) { buildService.executeTasks(*anyVararg()) }
    assertThat(executedTasks).containsExactly(
      ":app:generateFreeDebugResources",
      ":app:generateFreeDebugSources",
      ":app:dataBindingGenBaseClassesFreeDebug",
      ":app:processFreeDebugResources",
      ":mylibrary:generateFreeDebugResources",
      ":mylibrary:generateFreeDebugSources"
    )
    assertThat(executedTasks).doesNotContain(":mylibrary:processFreeDebugResources")
  }

  @Test
  fun `generateSources skips executeTasks when workspace has no runnable tasks`() {
    val rootDir = tempFolder.newFolder("empty-workspace")
    val libModule = createModule(
      rootDir = rootDir,
      name = "mylibrary",
      path = ":mylibrary",
      projectType = ProjectType.LIBRARY,
      variantName = "debug",
      resGenTaskName = null,
      sourceGenTaskName = "",
      viewBindingEnabled = false
    )
    setWorkspace(rootDir, libModule)

    val buildService = mockk<BuildService>(relaxed = true) {
      every { isToolingServerStarted() } returns true
      every { isBuildInProgress } returns false
    }

    projectManager.generateSources(buildService)

    verify(exactly = 0) { buildService.executeTasks(*anyVararg()) }
  }

  @Test
  fun `AndroidModule includes aggregated variant source, resource, and generated resource directories`() {
    val rootDir = tempFolder.newFolder("variant-dirs")
    val mainRes = File(rootDir, "app/src/main/res")
    val flavorRes = File(rootDir, "app/src/free/res")
    val buildTypeRes = File(rootDir, "app/src/debug/res")
    val generatedRes = File(rootDir, "app/build/generated/res/resValues/freeDebug")

    val mainJava = File(rootDir, "app/src/main/java")
    val flavorKotlin = File(rootDir, "app/src/free/kotlin")
    val generatedSrc = File(rootDir, "app/build/generated/source/buildConfig/freeDebug")

    val appModule = createModule(
      rootDir = rootDir,
      name = "app",
      path = ":app",
      projectType = ProjectType.APPLICATION,
      resDirs = listOf(mainRes, flavorRes, buildTypeRes),
      javaDirs = listOf(mainJava),
      kotlinDirs = listOf(flavorKotlin),
      generatedResDirs = listOf(generatedRes),
      generatedSourceDirs = listOf(generatedSrc)
    )
    setWorkspace(rootDir, appModule)

    assertThat(appModule.getResourceDirectories()).containsExactly(
      mainRes,
      flavorRes,
      buildTypeRes,
      generatedRes
    ).inOrder()

    assertThat(appModule.getSourceDirectories()).containsExactly(
      mainJava,
      flavorKotlin,
      generatedSrc
    ).inOrder()
  }

  @Test
  fun `onFileSaved triggers updateResourceFile for values XML files in flavor or build-type res directories`() {
    val rootDir = tempFolder.newFolder("res-save")
    val mainRes = File(rootDir, "app/src/main/res").apply { mkdirs() }
    val flavorRes = File(rootDir, "app/src/free/res").apply { mkdirs() }
    val buildTypeRes = File(rootDir, "app/src/debug/res").apply { mkdirs() }

    val flavorStrings = File(flavorRes, "values/strings.xml").apply {
      parentFile!!.mkdirs()
      writeText("<resources><string name=\"flavor_name\">Free</string></resources>")
    }
    val buildTypeStrings = File(buildTypeRes, "values/strings.xml").apply {
      parentFile!!.mkdirs()
      writeText("<resources><string name=\"debug_name\">Debug</string></resources>")
    }
    val nonResXml = File(rootDir, "app/src/main/AndroidManifest.xml").apply {
      parentFile!!.mkdirs()
      writeText("<manifest/>")
    }

    val appModule = spyk(
      createModule(
        rootDir = rootDir,
        name = "app",
        path = ":app",
        projectType = ProjectType.APPLICATION,
        resDirs = listOf(mainRes, flavorRes, buildTypeRes)
      )
    )
    every { appModule.updateResourceFile(any()) } returns Unit
    every { appModule.updateResourceTable() } returns Unit
    setWorkspace(rootDir, appModule)

    projectManager.onFileSaved(DocumentSaveEvent(flavorStrings.toPath()))
    projectManager.onFileSaved(DocumentSaveEvent(buildTypeStrings.toPath()))
    projectManager.onFileSaved(DocumentSaveEvent(nonResXml.toPath()))

    verify(exactly = 1) { appModule.updateResourceFile(flavorStrings) }
    verify(exactly = 1) { appModule.updateResourceFile(buildTypeStrings) }
    verify(exactly = 2) { appModule.updateResourceFile(any()) }
    verify(exactly = 0) { appModule.updateResourceTable() }
  }

  @Test
  fun `AndroidModule getResourceTable includes resources from main, flavor, build-type, and generated res dirs`() {
    val rootDir = tempFolder.newFolder("res-table")
    val mainRes = File(rootDir, "app/src/main/res")
    val flavorRes = File(rootDir, "app/src/free/res")
    val buildTypeRes = File(rootDir, "app/src/debug/res")
    val generatedRes = File(rootDir, "app/build/generated/res/resValues/freeDebug")

    fun writeStrings(resDir: File, xml: String) {
      File(resDir, "values/strings.xml").apply {
        parentFile!!.mkdirs()
        writeText(xml)
      }
    }

    writeStrings(mainRes, "<resources><string name=\"from_main\">Main</string></resources>")
    writeStrings(flavorRes, "<resources><string name=\"from_flavor\">Flavor</string></resources>")
    writeStrings(buildTypeRes, "<resources><string name=\"from_debug\">Debug</string></resources>")
    writeStrings(generatedRes, "<resources><string name=\"from_generated\">Generated</string></resources>")

    val appModule = createModule(
      rootDir = rootDir,
      name = "app",
      path = ":app",
      projectType = ProjectType.APPLICATION,
      resDirs = listOf(mainRes, flavorRes, buildTypeRes),
      generatedResDirs = listOf(generatedRes)
    )
    setWorkspace(rootDir, appModule)

    ResourceTableRegistry.getInstance().removeTable("com.example.app")
    val table = appModule.getResourceTable()
    assertThat(table).isNotNull()

    val pkg = table!!.findPackage("com.example.app")
    assertThat(pkg).isNotNull()

    val strings = pkg!!.findGroup(AaptResourceType.STRING)
    assertThat(strings).isNotNull()
    assertThat(strings!!.findEntry("from_main")).isNotNull()
    assertThat(strings.findEntry("from_flavor")).isNotNull()
    assertThat(strings.findEntry("from_debug")).isNotNull()
    assertThat(strings.findEntry("from_generated")).isNotNull()
  }
}
