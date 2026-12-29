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

import com.android.builder.model.v2.ide.LibraryType
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.builder.model.DefaultAndroidGradlePluginProjectFlags
import com.itsaky.androidide.builder.model.DefaultAndroidLibraryData
import com.itsaky.androidide.builder.model.DefaultJavaCompileOptions
import com.itsaky.androidide.builder.model.DefaultLibrary
import com.itsaky.androidide.builder.model.DefaultProjectSyncIssues
import com.itsaky.androidide.builder.model.DefaultSourceProvider
import com.itsaky.androidide.builder.model.DefaultSourceSetContainer
import com.itsaky.androidide.builder.model.DefaultSyncIssue
import com.itsaky.androidide.builder.model.DefaultViewBindingOptions
import com.itsaky.androidide.eventbus.events.project.ProjectInitializedEvent
import com.itsaky.androidide.projects.IWorkspace
import com.itsaky.androidide.projects.android.AndroidModule
import com.itsaky.androidide.projects.java.JavaModule
import com.itsaky.androidide.tooling.api.IAndroidProject
import com.itsaky.androidide.tooling.api.IGradleProject
import com.itsaky.androidide.tooling.api.IJavaProject
import com.itsaky.androidide.tooling.api.IProject
import com.itsaky.androidide.tooling.api.ProjectType
import com.itsaky.androidide.tooling.api.models.AndroidArtifactMetadata
import com.itsaky.androidide.tooling.api.models.AndroidProjectMetadata
import com.itsaky.androidide.tooling.api.models.AndroidProjectSnapshot
import com.itsaky.androidide.tooling.api.models.BasicAndroidVariantMetadata
import com.itsaky.androidide.tooling.api.models.BasicProjectMetadata
import com.itsaky.androidide.tooling.api.models.BuildVariantInfo
import com.itsaky.androidide.tooling.api.models.GradleProjectSnapshot
import com.itsaky.androidide.tooling.api.models.GradleTask
import com.itsaky.androidide.tooling.api.models.JavaContentRoot
import com.itsaky.androidide.tooling.api.models.JavaModuleCompilerSettings
import com.itsaky.androidide.tooling.api.models.JavaModuleExternalDependency
import com.itsaky.androidide.tooling.api.models.JavaModuleProjectDependency
import com.itsaky.androidide.tooling.api.models.JavaProjectMetadata
import com.itsaky.androidide.tooling.api.models.JavaProjectSnapshot
import com.itsaky.androidide.tooling.api.models.JavaSourceDirectory
import com.itsaky.androidide.tooling.api.models.ProjectMetadata
import com.itsaky.androidide.tooling.api.models.ProjectSnapshot
import com.itsaky.androidide.tooling.api.models.params.ProjectSnapshotsParams
import com.itsaky.androidide.tooling.api.models.params.StringParameter
import com.itsaky.androidide.tooling.api.models.result.ProjectSnapshotsResult
import com.itsaky.androidide.tooling.api.models.result.SelectProjectResult
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlinx.coroutines.runBlocking
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class WorkspaceSnapshotPersistenceTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private lateinit var cacheDir: File
  private lateinit var store: WorkspaceSnapshotStore
  private lateinit var originalStore: WorkspaceSnapshotStore
  private val projectManager = ProjectManagerImpl.getInstance()

  @Before
  fun setUp() {
    cacheDir = tempFolder.newFolder("androidide-cache")
    store = WorkspaceSnapshotStore { cacheDir }
    originalStore = projectManager.snapshotStore
    projectManager.snapshotStore = store
  }

  @After
  fun tearDown() {
    projectManager.destroy()
    projectManager.snapshotStore = originalStore
  }

  @Test
  fun `round-trip serialization preserves Gradle, Android, and Java snapshots, variants, and sync issues`() {
    val projectDir = tempFolder.newFolder("sample-project").canonicalFile
    val rootSnapshot = createGradleSnapshot(projectDir, ":", "SampleRoot")
    val appSnapshot = createAndroidSnapshot(projectDir, ":app", "app")
    val javaSnapshot = createJavaSnapshot(projectDir, ":core", "core")
    val syncIssues =
      DefaultProjectSyncIssues(
        listOf(
          DefaultSyncIssue(
            data = "com.example:missing:1.0",
            message = "Failed to resolve dependency",
            multiLineMessage = listOf("Line 1", "Line 2"),
            severity = 1,
            type = 2,
          )
        )
      )
    val variantSelections =
      mapOf(":app" to BuildVariantInfo(":app", listOf("debug", "release"), "release"))

    val bundle =
      WorkspaceSnapshotBundle(
        projectDir = projectDir.canonicalPath,
        rootProjectSnapshot = rootSnapshot,
        subProjectSnapshots = listOf(rootSnapshot, appSnapshot, javaSnapshot),
        syncIssues = syncIssues,
        variantSelections = variantSelections,
      )

    assertThat(store.save(projectDir, bundle)).isTrue()

    val cacheFile = store.cacheFileFor(projectDir)!!
    assertThat(cacheFile.exists()).isTrue()
    assertThat(cacheFile.parentFile!!.canonicalFile).isEqualTo(cacheDir.canonicalFile)
    // Cache must not pollute the user project directory
    assertThat(projectDir.listFiles().orEmpty().map { it.name }).doesNotContain(".androidide")
    // No leftover temp files
    assertThat(cacheDir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }).isEmpty()

    val loaded = store.load(projectDir)
    assertThat(loaded).isNotNull()
    assertThat(loaded!!.schemaVersion).isEqualTo(WorkspaceSnapshotBundle.CURRENT_SCHEMA_VERSION)
    assertThat(loaded.projectDir).isEqualTo(projectDir.canonicalPath)
    assertThat(loaded.variantSelections).isEqualTo(variantSelections)
    assertThat(loaded.syncIssues.syncIssues).hasSize(1)
    assertThat(loaded.syncIssues.syncIssues.first().message)
      .isEqualTo("Failed to resolve dependency")

    val workspace =
      WorkspaceModelBuilder.buildFromSnapshots(
        projectDir = projectDir,
        rootSnapshot = loaded.rootProjectSnapshot,
        subProjectSnapshots = loaded.subProjectSnapshots,
        syncIssues = loaded.syncIssues,
      )
    assertThat(workspace).isNotNull()
    assertThat(workspace!!.getRootProject().name).isEqualTo("SampleRoot")

    val app = workspace.findProject(":app") as AndroidModule
    assertThat(app.namespace).isEqualTo("com.example.app")
    assertThat(app.variants.map { it.name }).containsExactly("debug", "release")
    assertThat(app.configuredVariant?.name).isEqualTo("debug")
    assertThat(app.bootClassPaths).containsExactly(File(projectDir, "sdk/android.jar"))
    assertThat(app.libraryMap).containsKey("lib-key")

    val javaMod = workspace.findProject(":core") as JavaModule
    assertThat(javaMod.name).isEqualTo("core")
    assertThat(javaMod.compilerSettings.javaSourceVersion).isEqualTo("11")
    assertThat(javaMod.contentRoots).hasSize(1)
    assertThat(javaMod.dependencies).hasSize(2)
  }

  @Test
  fun `schema version mismatch invalidates and deletes cache file`() {
    val projectDir = tempFolder.newFolder("schema-mismatch-project").canonicalFile
    val rootSnapshot = createGradleSnapshot(projectDir, ":", "Root")
    val bundle =
      WorkspaceSnapshotBundle(
        schemaVersion = WorkspaceSnapshotBundle.CURRENT_SCHEMA_VERSION,
        projectDir = projectDir.canonicalPath,
        rootProjectSnapshot = rootSnapshot,
        subProjectSnapshots = listOf(rootSnapshot),
        syncIssues = DefaultProjectSyncIssues(emptyList()),
      )

    assertThat(store.save(projectDir, bundle)).isTrue()
    val cacheFile = store.cacheFileFor(projectDir)!!
    assertThat(cacheFile.exists()).isTrue()

    val modifiedJson = cacheFile.readText().replace("\"schemaVersion\":1", "\"schemaVersion\":999")
    cacheFile.writeText(modifiedJson)

    assertThat(store.load(projectDir)).isNull()
    assertThat(cacheFile.exists()).isFalse()
  }

  @Test
  fun `corrupt JSON cache file is safely rejected and deleted`() {
    val projectDir = tempFolder.newFolder("corrupt-cache-project").canonicalFile
    val cacheFile = store.cacheFileFor(projectDir)!!
    cacheFile.parentFile!!.mkdirs()
    cacheFile.writeText("{not valid json...")

    assertThat(store.load(projectDir)).isNull()
    assertThat(cacheFile.exists()).isFalse()
  }

  @Test
  fun `projectDir mismatch invalidates and deletes cache file`() {
    val projectDir = tempFolder.newFolder("dir-mismatch-a").canonicalFile
    val otherDir = tempFolder.newFolder("dir-mismatch-b").canonicalFile
    val rootSnapshot = createGradleSnapshot(otherDir, ":", "Other")
    val bundle =
      WorkspaceSnapshotBundle(
        projectDir = otherDir.canonicalPath,
        rootProjectSnapshot = rootSnapshot,
        subProjectSnapshots = listOf(rootSnapshot),
        syncIssues = DefaultProjectSyncIssues(emptyList()),
      )

    assertThat(store.save(projectDir, bundle)).isTrue()
    val cacheFile = store.cacheFileFor(projectDir)!!
    assertThat(cacheFile.exists()).isTrue()

    assertThat(store.load(projectDir)).isNull()
    assertThat(cacheFile.exists()).isFalse()
  }

  @Test
  fun `reopening offline with deleted and corrupt cached JARs restores workspace and indexes surviving JARs and sources`() =
    runBlocking {
      val projectDir = tempFolder.newFolder("stale-jar-project").canonicalFile
      val validJar =
        createValidJar(File(projectDir, "libs/valid.jar"), "com/example/lib/ValidHelper.class")
      val deletedJar =
        createValidJar(File(projectDir, "libs/deleted.jar"), "com/example/lib/DeletedHelper.class")
      val corruptJar =
        File(projectDir, "libs/corrupt.jar").apply {
          parentFile!!.mkdirs()
          writeText("this is not a valid zip archive")
        }

      val javaSourceDir = File(projectDir, "core/src/main/java").apply { mkdirs() }
      val javaSourceFile =
        File(javaSourceDir, "com/example/core/Main.java").apply {
          parentFile!!.mkdirs()
          writeText("package com.example.core; public class Main {}")
        }

      val rootSnapshot = createGradleSnapshot(projectDir, ":", "Root")
      val javaSnapshot =
        createJavaSnapshot(
          rootDir = projectDir,
          path = ":core",
          name = "core",
          sourceDir = javaSourceDir,
          externalJars = listOf(validJar, deletedJar, corruptJar),
        )

      val fakeProject =
        FakeSnapshotProject(
          allProjects = listOf(rootSnapshot.metadata, javaSnapshot.metadata),
          snapshotsByPath = mapOf("" to rootSnapshot, ":" to rootSnapshot, ":core" to javaSnapshot),
          syncIssues = DefaultProjectSyncIssues(emptyList()),
        )

      projectManager.openProject(projectDir)
      projectManager.awaitPreload()
      projectManager.setupProject(fakeProject)
      assertThat(projectManager.isWorkspaceFromCache).isFalse()

      // Simulate editor close (clears in-memory workspace) and deletion of a cached JAR on disk
      projectManager.destroy()
      assertThat(projectManager.getWorkspace()).isNull()
      assertThat(deletedJar.delete()).isTrue()
      assertThat(deletedJar.exists()).isFalse()

      // Reopen offline -> preload restores workspace without throwing on deleted or corrupt JARs
      projectManager.openProject(projectDir)
      projectManager.awaitPreload()

      val restored = projectManager.getWorkspace()
      assertThat(restored).isNotNull()
      assertThat(projectManager.isWorkspaceFromCache).isTrue()

      val restoredCore = restored!!.findProject(":core") as JavaModule
      assertThat(restoredCore.compileClasspathClasses.findNode("com.example.lib.ValidHelper"))
        .isNotNull()
      assertThat(restoredCore.compileJavaSourceClasses.findSource(javaSourceFile.toPath()))
        .isNotNull()
    }

  @Test
  fun `openProject posts ProjectInitializedEvent for cached workspace and live setupProject takes precedence`() =
    runBlocking {
      val projectDir = tempFolder.newFolder("lifecycle-project").canonicalFile
      val rootSnapshot = createGradleSnapshot(projectDir, ":", "CachedRoot")
      val appSnapshot = createAndroidSnapshot(projectDir, ":app", "app")

      val initialProject =
        FakeSnapshotProject(
          allProjects = listOf(rootSnapshot.metadata, appSnapshot.metadata),
          snapshotsByPath = mapOf("" to rootSnapshot, ":" to rootSnapshot, ":app" to appSnapshot),
          syncIssues = DefaultProjectSyncIssues(emptyList()),
        )

      projectManager.openProject(projectDir)
      projectManager.awaitPreload()
      projectManager.setupProject(initialProject)
      projectManager.destroy()
      assertThat(projectManager.getWorkspace()).isNull()

      val eventLatch = CountDownLatch(1)
      val receivedWorkspace = AtomicReference<IWorkspace?>()
      val subscriber =
        object {
          @Suppress("unused")
          @Subscribe(threadMode = ThreadMode.BACKGROUND)
          fun onProjectInitialized(event: ProjectInitializedEvent) {
            receivedWorkspace.set(event.get(IWorkspace::class.java))
            eventLatch.countDown()
          }
        }

      EventBus.getDefault().register(subscriber)
      try {
        projectManager.openProject(projectDir)
        projectManager.awaitPreload()

        assertThat(eventLatch.await(5, TimeUnit.SECONDS)).isTrue()
        assertThat(receivedWorkspace.get()).isNotNull()
        assertThat(receivedWorkspace.get()!!.getRootProject().name).isEqualTo("CachedRoot")
        assertThat(projectManager.isWorkspaceFromCache).isTrue()
      } finally {
        EventBus.getDefault().unregister(subscriber)
      }

      // Live sync replaces cached workspace and updates disk cache
      val freshRootSnapshot = createGradleSnapshot(projectDir, ":", "FreshRoot")
      val liveProject =
        FakeSnapshotProject(
          allProjects = listOf(freshRootSnapshot.metadata, appSnapshot.metadata),
          snapshotsByPath =
            mapOf("" to freshRootSnapshot, ":" to freshRootSnapshot, ":app" to appSnapshot),
          syncIssues = DefaultProjectSyncIssues(emptyList()),
        )

      projectManager.setupProject(liveProject)
      assertThat(projectManager.isWorkspaceFromCache).isFalse()
      assertThat(projectManager.getWorkspace()!!.getRootProject().name).isEqualTo("FreshRoot")

      // A stale slower cache load with an older generation must NOT overwrite live workspace
      val appliedStale = projectManager.preloadCachedWorkspace(projectDir, generation = -1L)
      assertThat(appliedStale).isFalse()
      assertThat(projectManager.isWorkspaceFromCache).isFalse()
      assertThat(projectManager.getWorkspace()!!.getRootProject().name).isEqualTo("FreshRoot")

      // Disk cache was updated with FreshRoot
      val reloadedBundle = store.load(projectDir)
      assertThat(reloadedBundle).isNotNull()
      assertThat(reloadedBundle!!.rootProjectSnapshot.metadata.name).isEqualTo("FreshRoot")
    }

  // --- Helpers ---

  private fun createValidJar(file: File, entryPath: String): File {
    file.parentFile!!.mkdirs()
    JarOutputStream(FileOutputStream(file)).use { jar ->
      jar.putNextEntry(JarEntry(entryPath))
      jar.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()))
      jar.closeEntry()
    }
    return file
  }

  private class FakeSnapshotProject(
    private val allProjects: List<BasicProjectMetadata>,
    private val snapshotsByPath: Map<String, ProjectSnapshot>,
    private val syncIssues: DefaultProjectSyncIssues,
  ) : IProject {
    override fun getProjects(): CompletableFuture<List<BasicProjectMetadata>> =
      CompletableFuture.completedFuture(allProjects)

    override fun getProjectSyncIssues(): CompletableFuture<DefaultProjectSyncIssues> =
      CompletableFuture.completedFuture(syncIssues)

    override fun getProjectSnapshots(
      param: ProjectSnapshotsParams
    ): CompletableFuture<ProjectSnapshotsResult> =
      CompletableFuture.completedFuture(
        ProjectSnapshotsResult(param.projectPaths.map { snapshotsByPath[it] })
      )

    override fun selectProject(param: StringParameter): CompletableFuture<SelectProjectResult> =
      throw AssertionError("Unexpected call")

    override fun getType(): CompletableFuture<ProjectType> = throw AssertionError("Unexpected call")

    override fun asGradleProject(): IGradleProject = throw AssertionError("Unexpected call")

    override fun asAndroidProject(): IAndroidProject = throw AssertionError("Unexpected call")

    override fun asJavaProject(): IJavaProject = throw AssertionError("Unexpected call")
  }

  private fun createGradleSnapshot(
    rootDir: File,
    path: String,
    name: String,
  ): GradleProjectSnapshot {
    val dir = if (path == ":") rootDir else File(rootDir, name)
    val metadata =
      ProjectMetadata(
        name = name,
        path = path,
        projectDir = dir,
        buildDir = File(dir, "build"),
        description = "Gradle $name",
        buildScript = File(dir, "build.gradle.kts"),
        type = ProjectType.Gradle,
      )
    return GradleProjectSnapshot(
      metadata = metadata,
      tasks =
        listOf(
          GradleTask("assemble", "Assemble", "build", "$path:assemble", "assemble", true, path)
        ),
    )
  }

  private fun createAndroidSnapshot(
    rootDir: File,
    path: String,
    name: String,
  ): AndroidProjectSnapshot {
    val dir = File(rootDir, name)
    val metadata =
      AndroidProjectMetadata(
        name = name,
        path = path,
        projectDir = dir,
        buildDir = File(dir, "build"),
        description = "Android $name",
        buildScript = File(dir, "build.gradle.kts"),
        type = ProjectType.Android,
        androidType = com.android.builder.model.v2.ide.ProjectType.APPLICATION,
        flags = DefaultAndroidGradlePluginProjectFlags(emptyMap()),
        javaCompileOptions =
          DefaultJavaCompileOptions().apply {
            encoding = "UTF-8"
            sourceCompatibility = "11"
            targetCompatibility = "11"
            isCoreLibraryDesugaringEnabled = false
          },
        viewBindingOptions = DefaultViewBindingOptions().apply { isEnabled = true },
        resourcePrefix = "${name}_",
        namespace = "com.example.$name",
        androidTestNamespace = "com.example.$name.test",
        testFixtureNamespace = "com.example.$name.fixtures",
        classesJar = File(dir, "build/classes.jar"),
      )

    fun artifact(variantName: String) =
      AndroidArtifactMetadata(
        name = variantName,
        applicationId = "com.example.$name",
        resGenTaskName = "generate${variantName.replaceFirstChar { it.uppercase() }}Resources",
        assembleTaskOutputListingFile = null,
        generatedResourceFolders = emptyList(),
        generatedSourceFolders = emptyList(),
        maxSdkVersion = null,
        minSdkVersion = 24,
        signingConfigName = variantName,
        sourceGenTaskName = "generate${variantName.replaceFirstChar { it.uppercase() }}Sources",
        assembleTaskName = "assemble${variantName.replaceFirstChar { it.uppercase() }}",
        classJars = emptyList(),
        compileTaskName = "compile${variantName.replaceFirstChar { it.uppercase() }}JavaWithJavac",
        targetSdkVersionOverride = -1,
      )

    val sourceSet =
      DefaultSourceSetContainer().apply {
        sourceProvider =
          DefaultSourceProvider().apply {
            this.name = "main"
            this.javaDirectories = listOf(File(dir, "src/main/java"))
            this.kotlinDirectories = listOf(File(dir, "src/main/kotlin"))
            this.resDirectories = listOf(File(dir, "src/main/res"))
          }
      }

    val lib =
      DefaultLibrary().apply {
        key = "lib-key"
        type = LibraryType.ANDROID_LIBRARY
        androidLibraryData =
          DefaultAndroidLibraryData(
            aidlFolder = File(rootDir, "libs/aidl"),
            assetsFolder = File(rootDir, "libs/assets"),
            compileJarFiles = listOf(File(rootDir, "libs/dep.jar")),
            externalAnnotations = File(rootDir, "libs/annotations.zip"),
            jniFolder = File(rootDir, "libs/jni"),
            manifest = File(rootDir, "libs/AndroidManifest.xml"),
            proguardRules = File(rootDir, "libs/proguard.txt"),
            publicResources = File(rootDir, "libs/public.txt"),
            renderscriptFolder = File(rootDir, "libs/rs"),
            resFolder = File(rootDir, "libs/res"),
            resStaticLibrary = File(rootDir, "libs/res.apk"),
            runtimeJarFiles = listOf(File(rootDir, "libs/dep.jar")),
            symbolFile = File(rootDir, "libs/R.txt"),
          )
      }

    return AndroidProjectSnapshot(
      metadata = metadata,
      tasks =
        listOf(
          GradleTask(
            "assembleDebug",
            "Assemble Debug",
            "build",
            "$path:assembleDebug",
            "assembleDebug",
            true,
            path,
          )
        ),
      configuredVariant = "debug",
      variants =
        listOf(
          BasicAndroidVariantMetadata("debug", artifact("debug")),
          BasicAndroidVariantMetadata("release", artifact("release")),
        ),
      libraryMap = mapOf("lib-key" to lib),
      mainSourceSet = sourceSet,
      bootClasspaths = listOf(File(rootDir, "sdk/android.jar")),
      lintCheckJars = listOf(File(rootDir, "lint/checks.jar")),
    )
  }

  private fun createJavaSnapshot(
    rootDir: File,
    path: String,
    name: String,
    sourceDir: File = File(rootDir, "$name/src/main/java"),
    externalJars: List<File> = listOf(File(rootDir, "libs/ext.jar")),
  ): JavaProjectSnapshot {
    val dir = File(rootDir, name)
    val metadata =
      JavaProjectMetadata(
        name = name,
        path = path,
        projectDir = dir,
        buildDir = File(dir, "build"),
        description = "Java $name",
        buildScript = File(dir, "build.gradle.kts"),
        type = ProjectType.Java,
        compilerSettings = JavaModuleCompilerSettings("11", "11"),
        classesJar = File(dir, "build/libs/$name.jar"),
      )
    val contentRoot =
      JavaContentRoot().apply {
        (sourceDirectories as MutableList).add(JavaSourceDirectory(sourceDir, false))
      }
    val deps =
      mutableListOf<com.itsaky.androidide.tooling.api.models.JavaModuleDependency>(
        JavaModuleProjectDependency("shared", ":shared", "COMPILE", true)
      )
    externalJars.forEach { jar ->
      deps.add(
        JavaModuleExternalDependency(
          jar = jar,
          sources = null,
          javadoc = null,
          gradleArtifact = null,
          scope = "COMPILE",
          exported = true,
        )
      )
    }
    return JavaProjectSnapshot(
      metadata = metadata,
      tasks = listOf(GradleTask("jar", "Jar", "build", "$path:jar", "jar", true, path)),
      contentRoots = listOf(contentRoot),
      dependencies = deps,
    )
  }
}
