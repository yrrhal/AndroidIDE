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
import com.itsaky.androidide.builder.model.DefaultJavaCompileOptions
import com.itsaky.androidide.builder.model.DefaultLibrary
import com.itsaky.androidide.builder.model.DefaultProjectSyncIssues
import com.itsaky.androidide.builder.model.DefaultViewBindingOptions
import com.itsaky.androidide.projects.CachingProject
import com.itsaky.androidide.projects.GradleProject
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
import com.itsaky.androidide.tooling.api.models.GradleProjectSnapshot
import com.itsaky.androidide.tooling.api.models.GradleTask
import com.itsaky.androidide.tooling.api.models.JavaContentRoot
import com.itsaky.androidide.tooling.api.models.JavaModuleCompilerSettings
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
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil

@RunWith(JUnit4::class)
class WorkspaceModelBuilderTest {

  @Test
  fun `build constructs identical WorkspaceImpl for Gradle, Android, and Java modules using stateless snapshots`() {
    val rootDir = File("/workspace")
    val rootSnapshot = createGradleSnapshot(":", "RootApp")
    val appSnapshot = createAndroidSnapshot(":app", "app")
    val javaSnapshot = createJavaSnapshot(":java-lib", "java-lib")

    val snapshotsByPath = mapOf(
      "" to rootSnapshot,
      ":" to rootSnapshot,
      ":app" to appSnapshot,
      ":java-lib" to javaSnapshot
    )
    val syncIssues = DefaultProjectSyncIssues(emptyList())
    val fakeProject = SnapshotOnlyProject(
      allProjects = listOf(rootSnapshot.metadata, appSnapshot.metadata, javaSnapshot.metadata),
      snapshotsByPath = snapshotsByPath,
      syncIssues = syncIssues
    )

    val workspace = WorkspaceModelBuilder.build(rootDir, CachingProject(fakeProject))
    assertThat(workspace).isNotNull()
    assertThat(workspace!!.getProjectDir()).isEqualTo(rootDir)
    assertThat(workspace.getProjectSyncIssues()).isEqualTo(syncIssues)

    val root = workspace.getRootProject()
    assertThat(root.name).isEqualTo("RootApp")
    assertThat(root.path).isEqualTo(":")
    assertThat(root.type).isEqualTo(ProjectType.Gradle)
    assertThat(root.tasks).hasSize(1)

    val app = workspace.findProject(":app") as AndroidModule
    assertThat(app.name).isEqualTo("app")
    assertThat(app.namespace).isEqualTo("com.example.app")
    assertThat(app.resourcePrefix).isEqualTo("app_")
    assertThat(app.androidTestNamespace).isEqualTo("com.example.app.test")
    assertThat(app.testFixtureNamespace).isEqualTo("com.example.app.fixtures")
    assertThat(app.projectType).isEqualTo(com.android.builder.model.v2.ide.ProjectType.APPLICATION)
    assertThat(app.viewBindingOptions.isEnabled).isTrue()
    assertThat(app.compilerSettings.sourceCompatibility).isEqualTo("11")
    assertThat(app.bootClassPaths).containsExactly(File("/sdk/android.jar"))
    assertThat(app.lintCheckJars).containsExactly(File("/lint/checks.jar"))
    assertThat(app.variants).hasSize(1)
    assertThat(app.configuredVariant?.name).isEqualTo("debug")
    assertThat(app.libraries).containsExactly("lib-key")
    assertThat(app.libraryMap).containsKey("lib-key")
    assertThat(app.classesJar).isEqualTo(File("/workspace/app/build/classes.jar"))

    val javaMod = workspace.findProject(":java-lib") as JavaModule
    assertThat(javaMod.name).isEqualTo("java-lib")
    assertThat(javaMod.compilerSettings.javaSourceVersion).isEqualTo("11")
    assertThat(javaMod.compilerSettings.javaBytecodeVersion).isEqualTo("11")
    assertThat(javaMod.contentRoots).hasSize(1)
    assertThat(javaMod.dependencies).hasSize(1)
    assertThat(javaMod.classesJar).isEqualTo(File("/workspace/java-lib/build/libs/java-lib.jar"))
  }

  @Test
  fun `regression test fails if WorkspaceModelBuilder uses selectProject or exceeds bounded snapshot batches`() {
    val moduleCount = 25
    val batchSize = WorkspaceModelBuilder.DEFAULT_SNAPSHOT_BATCH_SIZE
    val rootSnapshot = createGradleSnapshot(":", "root")
    val snapshotsByPath = LinkedHashMap<String, ProjectSnapshot>()
    snapshotsByPath[""] = rootSnapshot
    snapshotsByPath[":"] = rootSnapshot

    val allProjects = mutableListOf<BasicProjectMetadata>(rootSnapshot.metadata)
    for (i in 1 until moduleCount) {
      val path = ":mod-$i"
      val snap = when (i % 3) {
        0 -> createAndroidSnapshot(path, "mod-$i")
        1 -> createJavaSnapshot(path, "mod-$i")
        else -> createGradleSnapshot(path, "mod-$i")
      }
      snapshotsByPath[path] = snap
      allProjects.add(snap.metadata)
    }

    val snapshotRpcCalls = AtomicInteger(0)
    val observedBatchSizes = mutableListOf<Int>()
    val fakeProject = SnapshotOnlyProject(
      allProjects = allProjects,
      snapshotsByPath = snapshotsByPath,
      syncIssues = DefaultProjectSyncIssues(emptyList()),
      onSnapshotCall = { paths ->
        snapshotRpcCalls.incrementAndGet()
        observedBatchSizes.add(paths.size)
      }
    )

    val workspace = WorkspaceModelBuilder.build(File("/workspace"), CachingProject(fakeProject), batchSize)
    assertThat(workspace).isNotNull()
    assertThat(workspace!!.getSubProjects()).hasSize(moduleCount)

    val expectedBatches = ceil((moduleCount + 1).toDouble() / batchSize).toInt()
    assertThat(snapshotRpcCalls.get()).isEqualTo(expectedBatches)
    assertThat(observedBatchSizes.maxOrNull()).isAtMost(batchSize)
  }

  @Test
  fun `build returns null when root is missing, root is Java, or a module snapshot is missing`() {
    val rootGradle = createGradleSnapshot(":", "root")
    val rootJava = createJavaSnapshot(":", "root-java")

    // Missing root
    val missingRoot = SnapshotOnlyProject(
      allProjects = listOf(rootGradle.metadata),
      snapshotsByPath = mapOf(":" to rootGradle),
      syncIssues = DefaultProjectSyncIssues(emptyList())
    )
    assertThat(WorkspaceModelBuilder.build(File("/workspace"), missingRoot)).isNull()

    // Invalid root type (Java)
    val invalidRoot = SnapshotOnlyProject(
      allProjects = listOf(rootJava.metadata),
      snapshotsByPath = mapOf("" to rootJava, ":" to rootJava),
      syncIssues = DefaultProjectSyncIssues(emptyList())
    )
    assertThat(WorkspaceModelBuilder.build(File("/workspace"), invalidRoot)).isNull()

    // Missing subproject snapshot
    val missingSub = SnapshotOnlyProject(
      allProjects = listOf(rootGradle.metadata, createGradleSnapshot(":missing", "missing").metadata),
      snapshotsByPath = mapOf("" to rootGradle, ":" to rootGradle),
      syncIssues = DefaultProjectSyncIssues(emptyList())
    )
    assertThat(WorkspaceModelBuilder.build(File("/workspace"), missingSub)).isNull()
  }

  // --- Helpers ---

  private class SnapshotOnlyProject(
    private val allProjects: List<BasicProjectMetadata>,
    private val snapshotsByPath: Map<String, ProjectSnapshot>,
    private val syncIssues: DefaultProjectSyncIssues,
    private val onSnapshotCall: (List<String>) -> Unit = {}
  ) : IProject {
    override fun getProjects(): CompletableFuture<List<BasicProjectMetadata>> =
      CompletableFuture.completedFuture(allProjects)

    override fun getProjectSyncIssues(): CompletableFuture<DefaultProjectSyncIssues> =
      CompletableFuture.completedFuture(syncIssues)

    override fun getProjectSnapshots(
      param: ProjectSnapshotsParams
    ): CompletableFuture<ProjectSnapshotsResult> {
      onSnapshotCall(param.projectPaths)
      return CompletableFuture.completedFuture(
        ProjectSnapshotsResult(param.projectPaths.map { snapshotsByPath[it] })
      )
    }

    override fun selectProject(param: StringParameter): CompletableFuture<SelectProjectResult> {
      throw AssertionError("WorkspaceModelBuilder must not call selectProject()")
    }

    override fun getType(): CompletableFuture<ProjectType> {
      throw AssertionError("WorkspaceModelBuilder must not call getType()")
    }

    override fun asGradleProject(): IGradleProject {
      throw AssertionError("WorkspaceModelBuilder must not call asGradleProject()")
    }

    override fun asAndroidProject(): IAndroidProject {
      throw AssertionError("WorkspaceModelBuilder must not call asAndroidProject()")
    }

    override fun asJavaProject(): IJavaProject {
      throw AssertionError("WorkspaceModelBuilder must not call asJavaProject()")
    }
  }

  private fun createGradleSnapshot(path: String, name: String): GradleProjectSnapshot {
    val dir = File("/workspace/$name")
    val metadata = ProjectMetadata(
      name = name,
      path = path,
      projectDir = dir,
      buildDir = File(dir, "build"),
      description = "Desc $name",
      buildScript = File(dir, "build.gradle.kts"),
      type = ProjectType.Gradle
    )
    return GradleProjectSnapshot(
      metadata = metadata,
      tasks = listOf(GradleTask("assemble", "Assemble", "build", "$path:assemble", "assemble", true, path))
    )
  }

  private fun createAndroidSnapshot(path: String, name: String): AndroidProjectSnapshot {
    val dir = File("/workspace/$name")
    val metadata = AndroidProjectMetadata(
      name = name,
      path = path,
      projectDir = dir,
      buildDir = File(dir, "build"),
      description = "Android $name",
      buildScript = File(dir, "build.gradle.kts"),
      type = ProjectType.Gradle,
      androidType = com.android.builder.model.v2.ide.ProjectType.APPLICATION,
      flags = DefaultAndroidGradlePluginProjectFlags(emptyMap()),
      javaCompileOptions = DefaultJavaCompileOptions().apply {
        encoding = "UTF-8"
        sourceCompatibility = "11"
        targetCompatibility = "11"
        isCoreLibraryDesugaringEnabled = false
      },
      viewBindingOptions = DefaultViewBindingOptions().apply {
        isEnabled = true
      },
      resourcePrefix = "${name}_",
      namespace = "com.example.$name",
      androidTestNamespace = "com.example.$name.test",
      testFixtureNamespace = "com.example.$name.fixtures",
      classesJar = File(dir, "build/classes.jar")
    )
    val artifact = AndroidArtifactMetadata(
      name = "debug",
      applicationId = "com.example.$name",
      resGenTaskName = "generateDebugResources",
      assembleTaskOutputListingFile = null,
      generatedResourceFolders = emptyList(),
      generatedSourceFolders = emptyList(),
      maxSdkVersion = null,
      minSdkVersion = 24,
      signingConfigName = "debug",
      sourceGenTaskName = "generateDebugSources",
      assembleTaskName = "assembleDebug",
      classJars = emptyList(),
      compileTaskName = "compileDebugJavaWithJavac",
      targetSdkVersionOverride = -1
    )
    val lib = DefaultLibrary().apply {
      key = "lib-key"
      type = LibraryType.JAVA_LIBRARY
    }
    return AndroidProjectSnapshot(
      metadata = metadata,
      tasks = listOf(GradleTask("assembleDebug", "Assemble Debug", "build", "$path:assembleDebug", "assembleDebug", true, path)),
      configuredVariant = "debug",
      variants = listOf(BasicAndroidVariantMetadata("debug", artifact)),
      libraryMap = mapOf("lib-key" to lib),
      mainSourceSet = null,
      bootClasspaths = listOf(File("/sdk/android.jar")),
      lintCheckJars = listOf(File("/lint/checks.jar"))
    )
  }

  private fun createJavaSnapshot(path: String, name: String): JavaProjectSnapshot {
    val dir = File("/workspace/$name")
    val metadata = JavaProjectMetadata(
      name = name,
      path = path,
      projectDir = dir,
      buildDir = File(dir, "build"),
      description = "Java $name",
      buildScript = File(dir, "build.gradle.kts"),
      type = ProjectType.Gradle,
      compilerSettings = JavaModuleCompilerSettings("11", "11"),
      classesJar = File(dir, "build/libs/$name.jar")
    )
    val root = JavaContentRoot().apply {
      (sourceDirectories as MutableList).add(JavaSourceDirectory(File(dir, "src/main/java"), false))
    }
    return JavaProjectSnapshot(
      metadata = metadata,
      tasks = listOf(GradleTask("jar", "Jar", "build", "$path:jar", "jar", true, path)),
      contentRoots = listOf(root),
      dependencies = listOf(JavaModuleProjectDependency("core", ":core", "COMPILE", true))
    )
  }
}
