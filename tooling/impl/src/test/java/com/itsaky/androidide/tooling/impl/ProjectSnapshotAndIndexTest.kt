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

package com.itsaky.androidide.tooling.impl

import com.android.builder.model.v2.ide.AndroidArtifact
import com.android.builder.model.v2.ide.AndroidGradlePluginProjectFlags
import com.android.builder.model.v2.ide.ApiVersion
import com.android.builder.model.v2.ide.BasicVariant
import com.android.builder.model.v2.ide.JavaCompileOptions
import com.android.builder.model.v2.ide.SourceSetContainer
import com.android.builder.model.v2.ide.Variant
import com.android.builder.model.v2.ide.ViewBindingOptions
import com.android.builder.model.v2.models.AndroidDsl
import com.android.builder.model.v2.models.AndroidProject
import com.android.builder.model.v2.models.BasicAndroidProject
import com.android.builder.model.v2.models.VariantDependencies
import com.android.builder.model.v2.models.Versions
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.builder.model.DefaultProjectSyncIssues
import com.itsaky.androidide.tooling.api.IAndroidProject
import com.itsaky.androidide.tooling.api.IGradleProject
import com.itsaky.androidide.tooling.api.IJavaProject
import com.itsaky.androidide.tooling.api.IProject
import com.itsaky.androidide.tooling.api.IToolingApiClient
import com.itsaky.androidide.tooling.api.IToolingApiServer
import com.itsaky.androidide.tooling.api.ProjectType
import com.itsaky.androidide.tooling.api.models.AndroidProjectMetadata
import com.itsaky.androidide.tooling.api.models.AndroidProjectSnapshot
import com.itsaky.androidide.tooling.api.models.BasicProjectMetadata
import com.itsaky.androidide.tooling.api.models.GradleProjectSnapshot
import com.itsaky.androidide.tooling.api.models.JavaModuleCompilerSettings
import com.itsaky.androidide.tooling.api.models.JavaModuleProjectDependency
import com.itsaky.androidide.tooling.api.models.JavaProjectMetadata
import com.itsaky.androidide.tooling.api.models.JavaProjectSnapshot
import com.itsaky.androidide.tooling.api.models.ProjectMetadata
import com.itsaky.androidide.tooling.api.models.params.ProjectSnapshotsParams
import com.itsaky.androidide.tooling.api.models.params.StringParameter
import com.itsaky.androidide.tooling.api.models.result.ProjectSnapshotsResult
import com.itsaky.androidide.tooling.api.models.result.SelectProjectResult
import com.itsaky.androidide.tooling.api.util.ToolingApiLauncher
import com.itsaky.androidide.tooling.impl.internal.AndroidProjectImpl
import com.itsaky.androidide.tooling.impl.internal.GradleProjectImpl
import com.itsaky.androidide.tooling.impl.internal.JavaProjectImpl
import com.itsaky.androidide.tooling.impl.internal.ProjectImpl
import org.gradle.tooling.model.DomainObjectSet
import org.gradle.tooling.model.GradleProject
import org.gradle.tooling.model.GradleTask
import org.gradle.tooling.model.gradle.GradleScript
import org.gradle.tooling.model.idea.IdeaContentRoot
import org.gradle.tooling.model.idea.IdeaDependency
import org.gradle.tooling.model.idea.IdeaDependencyScope
import org.gradle.tooling.model.idea.IdeaModule
import org.gradle.tooling.model.idea.IdeaModuleDependency
import org.gradle.tooling.model.idea.IdeaSourceDirectory
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.Serializable
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil

@RunWith(JUnit4::class)
class ProjectSnapshotAndIndexTest {

  @Test
  fun `ProjectImpl getProject and selectProject resolve in O(1) without calling getMetadata`() {
    val metadataCalls = AtomicInteger(0)
    val root = countingGradleProject(":", "root", metadataCalls)
    val modules = mutableListOf<IGradleProject>(root)
    for (i in 1..24) {
      modules.add(countingGradleProject(":module-$i", "module-$i", metadataCalls))
    }

    val project = ProjectImpl(
      rootProject = root,
      rootProjectPath = ":",
      projects = modules
    )

    // Look up every module via getProject() and selectProject()
    for (i in 1..24) {
      val path = ":module-$i"
      assertThat(project.getProject(path)).isSameInstanceAs(modules[i])
      assertThat(project.selectProject(StringParameter(path)).get().isSuccessful).isTrue()
    }
    assertThat(project.getProject("")).isSameInstanceAs(root)
    assertThat(project.getProject(":does-not-exist")).isNull()
    assertThat(project.selectProject(StringParameter(":does-not-exist")).get().isSuccessful).isFalse()

    // Regression guard: getProject() must NEVER call getMetadata() on GradleProjectImpl instances
    assertThat(metadataCalls.get()).isEqualTo(0)
  }

  @Test
  fun `ProjectImpl setFrom refreshes path index and drops stale modules`() {
    val metadataCalls = AtomicInteger(0)
    val rootV1 = countingGradleProject(":", "root-v1", metadataCalls)
    val oldMod = countingGradleProject(":old-mod", "old-mod", metadataCalls)
    val target = ProjectImpl(rootV1, ":", listOf(rootV1, oldMod))

    assertThat(target.getProject(":old-mod")).isSameInstanceAs(oldMod)
    assertThat(target.selectProject(StringParameter(":old-mod")).get().isSuccessful).isTrue()

    val rootV2 = countingGradleProject(":", "root-v2", metadataCalls)
    val newMod = countingGradleProject(":new-mod", "new-mod", metadataCalls)
    val updated = ProjectImpl(rootV2, ":", listOf(rootV2, newMod))

    target.setFrom(updated)

    assertThat(target.getProject("")).isSameInstanceAs(rootV2)
    assertThat(target.getProject(":old-mod")).isNull()
    assertThat(target.getProject(":new-mod")).isSameInstanceAs(newMod)
    assertThat(target.selectProject(StringParameter(":old-mod")).get().isSuccessful).isFalse()
    assertThat(target.selectProject(StringParameter(":new-mod")).get().isSuccessful).isTrue()
    assertThat(metadataCalls.get()).isEqualTo(0)
  }

  @Test
  fun `ProjectImpl survives Java serialization with transient caches lazily initialized`() {
    val root = GradleProjectImpl(fakeGradleProject(":", "root"))
    val sub = GradleProjectImpl(fakeGradleProject(":sub", "sub"))
    val original = ProjectImpl(root, ":", listOf(root, sub))

    // Populate transient index before serializing
    assertThat(original.getProject(":sub")).isSameInstanceAs(sub)

    val baos = ByteArrayOutputStream()
    ObjectOutputStream(baos).use { it.writeObject(original) }

    val deserialized = ObjectInputStream(ByteArrayInputStream(baos.toByteArray())).use {
      it.readObject() as ProjectImpl
    }

    assertThat(deserialized.getProject("")).isNotNull()
    assertThat(deserialized.getProject(":sub")).isNotNull()
    assertThat(deserialized.selectProject(StringParameter(":sub")).get().isSuccessful).isTrue()

    val result = deserialized.getProjectSnapshots(ProjectSnapshotsParams(listOf("", ":sub", ":missing"))).get()
    assertThat(result.snapshots).hasSize(3)
    assertThat(result.snapshots[0]).isInstanceOf(GradleProjectSnapshot::class.java)
    assertThat(result.snapshots[1]).isInstanceOf(GradleProjectSnapshot::class.java)
    assertThat(result.snapshots[2]).isNull()
  }

  @Test
  fun `JavaProjectImpl caches metadata and calls getClassesJar at most once per module`() {
    val classesJarCalls = AtomicInteger(0)
    val javaMod = countingJavaProject(":java-lib", "java-lib", classesJarCalls)
    val root = GradleProjectImpl(fakeGradleProject(":", "root"))
    val project = ProjectImpl(root, ":", listOf(root, javaMod))

    // Call getProjects(), getMetadata() repeatedly, getClasspaths(), and getProjectSnapshots()
    project.getProjects().get()
    val m1 = javaMod.getMetadata().get()
    val m2 = javaMod.getMetadata().get()
    javaMod.getClasspaths().get()
    val snap = project.getProjectSnapshots(ProjectSnapshotsParams(listOf(":java-lib"))).get().snapshots[0]

    assertThat(m1).isSameInstanceAs(m2)
    assertThat(snap).isInstanceOf(JavaProjectSnapshot::class.java)
    assertThat(classesJarCalls.get()).isEqualTo(1)
  }

  @Test
  fun `AndroidProjectImpl caches metadata and avoids repeated option copies`() {
    val flagsAccessCount = AtomicInteger(0)
    val androidMod = fakeAndroidProjectImpl(":app", "app", flagsAccessCount)

    val m1 = androidMod.getMetadata().get()
    val m2 = androidMod.getMetadata().get()
    val m3 = androidMod.getMetadata().get()

    assertThat(m1).isInstanceOf(AndroidProjectMetadata::class.java)
    assertThat(m1).isSameInstanceAs(m2)
    assertThat(m2).isSameInstanceAs(m3)
    assertThat(flagsAccessCount.get()).isEqualTo(1)
  }

  @Test
  fun `getProjectSnapshots round-trips Gradle, Android, Java, and null snapshots over LSP4J JSON-RPC pipe`() {
    val root = GradleProjectImpl(fakeGradleProject(":", "root"))
    val app = fakeAndroidProjectImpl(":app", "app")
    val javaLib = countingJavaProject(":java-lib", "java-lib", AtomicInteger(0))
    val projectImpl = ProjectImpl(root, ":", listOf(root, app, javaLib))

    withJsonRpcPipe(projectImpl) { remoteProject ->
      val result = remoteProject.getProjectSnapshots(
        ProjectSnapshotsParams(listOf("", ":app", ":java-lib", ":missing"))
      ).get(10, TimeUnit.SECONDS)

      assertThat(result.snapshots).hasSize(4)

      val rootSnap = result.snapshots[0]
      assertThat(rootSnap).isInstanceOf(GradleProjectSnapshot::class.java)
      assertThat(rootSnap!!.type).isEqualTo(ProjectType.Gradle)
      assertThat(rootSnap.metadata.name).isEqualTo("root")
      assertThat(rootSnap.metadata.projectPath).isEqualTo(":")
      assertThat(rootSnap.tasks).hasSize(1)

      val appSnap = result.snapshots[1] as AndroidProjectSnapshot
      assertThat(appSnap.type).isEqualTo(ProjectType.Android)
      assertThat(appSnap.androidMetadata.namespace).isEqualTo("com.example.app")
      assertThat(appSnap.configuredVariant).isEqualTo("debug")
      assertThat(appSnap.variants).hasSize(1)
      assertThat(appSnap.variants[0].name).isEqualTo("debug")
      assertThat(appSnap.bootClasspaths).containsExactly(File("/sdk/android.jar"))
      assertThat(appSnap.lintCheckJars).containsExactly(File("/lint/checks.jar"))

      val javaSnap = result.snapshots[2] as JavaProjectSnapshot
      assertThat(javaSnap.type).isEqualTo(ProjectType.Java)
      assertThat(javaSnap.javaMetadata.compilerSettings.javaSourceVersion).isEqualTo("11")
      assertThat(javaSnap.contentRoots).hasSize(1)
      assertThat(javaSnap.dependencies).hasSize(1)
      assertThat((javaSnap.dependencies[0] as JavaModuleProjectDependency).projectPath).isEqualTo(":core")

      assertThat(result.snapshots[3]).isNull()
    }
  }

  @Test
  fun `benchmark 25-module synthetic workspace compares legacy per-property RPCs vs stateless batched snapshots`() {
    val moduleCount = 25
    val batchSize = 8

    // --- Baseline (legacy linear scan + uncached metadata + sequential per-property RPCs) ---
    val legacyMetadataCalls = AtomicInteger(0)
    val legacyClassesJarCalls = AtomicInteger(0)
    val legacyRpcCalls = AtomicInteger(0)
    val legacyProject = buildSyntheticWorkspace(
      moduleCount = moduleCount,
      metadataCalls = legacyMetadataCalls,
      classesJarCalls = legacyClassesJarCalls,
      useLegacyLinearScanAndUncachedMetadata = true
    )

    var legacyElapsedMs = 0L
    withJsonRpcPipe(CountingIProject(legacyProject, legacyRpcCalls)) { remoteProject ->
      val startNanos = System.nanoTime()
      val allProjects = remoteProject.getProjects().get()
      assertThat(remoteProject.selectProject(StringParameter("")).get().isSuccessful).isTrue()
      assertThat(remoteProject.getType().get()).isEqualTo(ProjectType.Gradle)
      remoteProject.asGradleProject().getMetadata().get()
      remoteProject.asGradleProject().getTasks().get()

      for (meta in allProjects) {
        assertThat(remoteProject.selectProject(StringParameter(meta.projectPath)).get().isSuccessful).isTrue()
        when (remoteProject.getType().get()) {
          ProjectType.Android -> {
            val android = remoteProject.asAndroidProject()
            android.getMetadata().get()
            android.getLibraryMap().get()
            android.getVariants().get()
            android.getConfiguredVariant().get()
            android.getTasks().get()
            android.getMainSourceSet().get()
            android.getBootClasspaths().get()
            android.getLintCheckJars().get()
          }
          ProjectType.Java -> {
            val java = remoteProject.asJavaProject()
            java.getMetadata().get()
            java.getTasks().get()
            java.getContentRoots().get()
            java.getDependencies().get()
          }
          else -> {
            val gradle = remoteProject.asGradleProject()
            gradle.getMetadata().get()
            gradle.getTasks().get()
          }
        }
      }
      remoteProject.getProjectSyncIssues().get()
      legacyElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
    }

    // --- Post-fix (O(1) index + cached metadata + stateless batched getProjectSnapshots) ---
    val optimizedMetadataCalls = AtomicInteger(0)
    val optimizedClassesJarCalls = AtomicInteger(0)
    val optimizedRpcCalls = AtomicInteger(0)
    val optimizedProject = buildSyntheticWorkspace(
      moduleCount = moduleCount,
      metadataCalls = optimizedMetadataCalls,
      classesJarCalls = optimizedClassesJarCalls,
      useLegacyLinearScanAndUncachedMetadata = false
    )

    var optimizedElapsedMs = 0L
    withJsonRpcPipe(CountingIProject(optimizedProject, optimizedRpcCalls)) { remoteProject ->
      val startNanos = System.nanoTime()
      val allProjects = remoteProject.getProjects().get()
      val allPaths = listOf("") + allProjects.map { it.projectPath }
      var fetchedSnapshots = 0
      for (chunk in allPaths.chunked(batchSize)) {
        val result = remoteProject.getProjectSnapshots(ProjectSnapshotsParams(chunk)).get()
        assertThat(result.snapshots).hasSize(chunk.size)
        fetchedSnapshots += result.snapshots.count { it != null }
      }
      remoteProject.getProjectSyncIssues().get()
      optimizedElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
      assertThat(fetchedSnapshots).isEqualTo(moduleCount + 1)
    }

    val expectedSnapshotBatches = ceil((moduleCount + 1).toDouble() / batchSize).toInt()
    val expectedOptimizedRpcs = 1 /* getProjects */ + expectedSnapshotBatches + 1 /* getProjectSyncIssues */

    println(
      """
      |=== 25-Module Synthetic Workspace Transfer Benchmark ===
      |Legacy (selectProject + linear scan + uncached metadata):
      |  RPC calls        : ${legacyRpcCalls.get()}
      |  getMetadata calls: ${legacyMetadataCalls.get()}
      |  getClassesJar    : ${legacyClassesJarCalls.get()}
      |  Wall-clock (ms)  : $legacyElapsedMs
      |Optimized (O(1) index + cached metadata + batched getProjectSnapshots[batch=$batchSize]):
      |  RPC calls        : ${optimizedRpcCalls.get()}
      |  getMetadata calls: ${optimizedMetadataCalls.get()}
      |  getClassesJar    : ${optimizedClassesJarCalls.get()}
      |  Wall-clock (ms)  : $optimizedElapsedMs
      |========================================================
      """.trimMargin()
    )

    // Verify O(M^2) -> O(M) metadata computation and massive RPC reduction
    assertThat(legacyMetadataCalls.get()).isGreaterThan(moduleCount * moduleCount / 2)
    assertThat(optimizedMetadataCalls.get()).isEqualTo(moduleCount)
    assertThat(optimizedClassesJarCalls.get()).isEqualTo(10) // 10 Java modules, called once each
    assertThat(optimizedRpcCalls.get()).isEqualTo(expectedOptimizedRpcs)
    assertThat(legacyRpcCalls.get()).isGreaterThan(optimizedRpcCalls.get() * 20)
  }

  // --- Helpers ---

  private fun buildSyntheticWorkspace(
    moduleCount: Int,
    metadataCalls: AtomicInteger,
    classesJarCalls: AtomicInteger,
    useLegacyLinearScanAndUncachedMetadata: Boolean
  ): IProject {
    val root = if (useLegacyLinearScanAndUncachedMetadata) {
      uncachedGradleProject(":", "root", metadataCalls)
    } else {
      countingGradleProject(":", "root", metadataCalls)
    }

    val modules = mutableListOf<IGradleProject>(root)
    // 10 Android modules, 10 Java modules, 4 Gradle modules (+ root = 25 modules)
    for (i in 1..10) {
      modules.add(
        if (useLegacyLinearScanAndUncachedMetadata) {
          uncachedAndroidProject(":android-$i", "android-$i", metadataCalls)
        } else {
          countingAndroidProject(":android-$i", "android-$i", metadataCalls)
        }
      )
    }
    for (i in 1..10) {
      modules.add(
        if (useLegacyLinearScanAndUncachedMetadata) {
          uncachedJavaProject(":java-$i", "java-$i", metadataCalls, classesJarCalls)
        } else {
          countingJavaProject(":java-$i", "java-$i", classesJarCalls, metadataCalls)
        }
      )
    }
    for (i in 1 until (moduleCount - 20)) {
      modules.add(
        if (useLegacyLinearScanAndUncachedMetadata) {
          uncachedGradleProject(":gradle-$i", "gradle-$i", metadataCalls)
        } else {
          countingGradleProject(":gradle-$i", "gradle-$i", metadataCalls)
        }
      )
    }

    return if (useLegacyLinearScanAndUncachedMetadata) {
      LegacyLinearScanProject(root, modules)
    } else {
      ProjectImpl(root, ":", modules, DefaultProjectSyncIssues(emptyList()))
    }
  }

  private fun withJsonRpcPipe(localProject: IProject, block: (IProject) -> Unit) {
    val clientToServerOut = PipedOutputStream()
    val clientToServerIn = PipedInputStream(clientToServerOut, 65536)
    val serverToClientOut = PipedOutputStream()
    val serverToClientIn = PipedInputStream(serverToClientOut, 65536)

    val dummyServer = proxyOf(IToolingApiServer::class.java) { _, _, _ ->
      CompletableFuture.completedFuture(null)
    }
    val dummyClient = proxyOf(IToolingApiClient::class.java) { _, _, _ ->
      CompletableFuture.completedFuture(null)
    }

    val serverLauncher = ToolingApiLauncher.newServerLauncher(
      dummyServer,
      localProject,
      clientToServerIn,
      serverToClientOut
    )
    val clientLauncher = ToolingApiLauncher.newClientLauncher(
      dummyClient,
      serverToClientIn,
      clientToServerOut
    )

    val serverFuture = serverLauncher.startListening()
    val clientFuture = clientLauncher.startListening()
    try {
      block(clientLauncher.remoteProxy as IProject)
    } finally {
      serverFuture.cancel(true)
      clientFuture.cancel(true)
      runCatching { clientToServerOut.close() }
      runCatching { serverToClientOut.close() }
      runCatching { clientToServerIn.close() }
      runCatching { serverToClientIn.close() }
    }
  }

  private class CountingIProject(
    private val delegate: IProject,
    private val rpcCounter: AtomicInteger
  ) : IProject {
    override fun getProjects() = delegate.getProjects().also { rpcCounter.incrementAndGet() }
    override fun getProjectSyncIssues() = delegate.getProjectSyncIssues().also { rpcCounter.incrementAndGet() }
    override fun getProjectSnapshots(param: ProjectSnapshotsParams) =
      delegate.getProjectSnapshots(param).also { rpcCounter.incrementAndGet() }
    override fun selectProject(param: StringParameter) =
      delegate.selectProject(param).also { rpcCounter.incrementAndGet() }
    override fun getType() = delegate.getType().also { rpcCounter.incrementAndGet() }
    override fun asGradleProject(): IGradleProject = object : IGradleProject {
      override fun getMetadata() = delegate.asGradleProject().getMetadata().also { rpcCounter.incrementAndGet() }
      override fun getTasks() = delegate.asGradleProject().getTasks().also { rpcCounter.incrementAndGet() }
    }
    override fun asAndroidProject(): IAndroidProject = object : IAndroidProject {
      override fun getConfiguredVariant() = delegate.asAndroidProject().getConfiguredVariant().also { rpcCounter.incrementAndGet() }
      override fun getVariants() = delegate.asAndroidProject().getVariants().also { rpcCounter.incrementAndGet() }
      override fun getVariant(param: StringParameter) = delegate.asAndroidProject().getVariant(param).also { rpcCounter.incrementAndGet() }
      override fun getBootClasspaths() = delegate.asAndroidProject().getBootClasspaths().also { rpcCounter.incrementAndGet() }
      override fun getLibraryMap() = delegate.asAndroidProject().getLibraryMap().also { rpcCounter.incrementAndGet() }
      override fun getMainSourceSet() = delegate.asAndroidProject().getMainSourceSet().also { rpcCounter.incrementAndGet() }
      override fun getLintCheckJars() = delegate.asAndroidProject().getLintCheckJars().also { rpcCounter.incrementAndGet() }
      override fun getClasspaths() = delegate.asAndroidProject().getClasspaths().also { rpcCounter.incrementAndGet() }
      override fun getMetadata() = delegate.asAndroidProject().getMetadata().also { rpcCounter.incrementAndGet() }
      override fun getTasks() = delegate.asAndroidProject().getTasks().also { rpcCounter.incrementAndGet() }
    }
    override fun asJavaProject(): IJavaProject = object : IJavaProject {
      override fun getContentRoots() = delegate.asJavaProject().getContentRoots().also { rpcCounter.incrementAndGet() }
      override fun getDependencies() = delegate.asJavaProject().getDependencies().also { rpcCounter.incrementAndGet() }
      override fun getClasspaths() = delegate.asJavaProject().getClasspaths().also { rpcCounter.incrementAndGet() }
      override fun getMetadata() = delegate.asJavaProject().getMetadata().also { rpcCounter.incrementAndGet() }
      override fun getTasks() = delegate.asJavaProject().getTasks().also { rpcCounter.incrementAndGet() }
    }
  }

  private class LegacyLinearScanProject(
    private val rootProject: IGradleProject,
    private val projects: List<IGradleProject>
  ) : IProject {
    private var selected: IGradleProject? = null

    override fun getProjects(): CompletableFuture<List<BasicProjectMetadata>> = CompletableFuture.supplyAsync {
      projects.map { it.getMetadata().get() }
    }
    override fun getProjectSyncIssues() = CompletableFuture.completedFuture(DefaultProjectSyncIssues(emptyList()))
    override fun getProjectSnapshots(param: ProjectSnapshotsParams): CompletableFuture<ProjectSnapshotsResult> {
      throw UnsupportedOperationException("Legacy server does not support snapshots")
    }
    override fun selectProject(param: StringParameter): CompletableFuture<SelectProjectResult> {
      return CompletableFuture.supplyAsync {
        selected = if (param.value.isBlank()) rootProject else projects.find {
          it.getMetadata().get().projectPath == param.value
        }
        SelectProjectResult(selected != null)
      }
    }
    override fun getType() = CompletableFuture.supplyAsync {
      when (selected) {
        is IAndroidProject -> ProjectType.Android
        is IJavaProject -> ProjectType.Java
        is IGradleProject -> ProjectType.Gradle
        else -> ProjectType.Unknown
      }
    }
    override fun asGradleProject(): IGradleProject = object : IGradleProject {
      override fun getMetadata() = selected!!.getMetadata()
      override fun getTasks() = selected!!.getTasks()
    }
    override fun asAndroidProject(): IAndroidProject = object : IAndroidProject {
      override fun getConfiguredVariant() = (selected as IAndroidProject).getConfiguredVariant()
      override fun getVariants() = (selected as IAndroidProject).getVariants()
      override fun getVariant(param: StringParameter) = (selected as IAndroidProject).getVariant(param)
      override fun getBootClasspaths() = (selected as IAndroidProject).getBootClasspaths()
      override fun getLibraryMap() = (selected as IAndroidProject).getLibraryMap()
      override fun getMainSourceSet() = (selected as IAndroidProject).getMainSourceSet()
      override fun getLintCheckJars() = (selected as IAndroidProject).getLintCheckJars()
      override fun getClasspaths() = (selected as IAndroidProject).getClasspaths()
      override fun getMetadata() = selected!!.getMetadata()
      override fun getTasks() = selected!!.getTasks()
    }
    override fun asJavaProject(): IJavaProject = object : IJavaProject {
      override fun getContentRoots() = (selected as IJavaProject).getContentRoots()
      override fun getDependencies() = (selected as IJavaProject).getDependencies()
      override fun getClasspaths() = (selected as IJavaProject).getClasspaths()
      override fun getMetadata() = selected!!.getMetadata()
      override fun getTasks() = selected!!.getTasks()
    }
  }

  private fun countingGradleProject(
    path: String,
    name: String,
    metadataCalls: AtomicInteger
  ): GradleProjectImpl {
    return object : GradleProjectImpl(fakeGradleProject(path, name)) {
      override fun createMetadata(): ProjectMetadata {
        metadataCalls.incrementAndGet()
        return super.createMetadata()
      }
    }
  }

  private fun uncachedGradleProject(
    path: String,
    name: String,
    metadataCalls: AtomicInteger
  ): IGradleProject {
    val impl = GradleProjectImpl(fakeGradleProject(path, name))
    return object : IGradleProject by impl {
      override fun getMetadata(): CompletableFuture<ProjectMetadata> {
        return CompletableFuture.supplyAsync {
          metadataCalls.incrementAndGet()
          impl.getMetadata().get()
        }
      }
    }
  }

  private fun countingJavaProject(
    path: String,
    name: String,
    classesJarCalls: AtomicInteger,
    metadataCalls: AtomicInteger = AtomicInteger(0)
  ): JavaProjectImpl {
    return object : JavaProjectImpl(
      fakeIdeaModule(path, name),
      JavaModuleCompilerSettings("11", "11"),
      mapOf("core" to ":core")
    ) {
      override fun createMetadata(): ProjectMetadata {
        metadataCalls.incrementAndGet()
        return super.createMetadata()
      }

      override fun getClassesJar(metadata: ProjectMetadata): File {
        classesJarCalls.incrementAndGet()
        return super.getClassesJar(metadata)
      }
    }
  }

  private fun uncachedJavaProject(
    path: String,
    name: String,
    metadataCalls: AtomicInteger,
    classesJarCalls: AtomicInteger
  ): IJavaProject {
    val impl = JavaProjectImpl(
      fakeIdeaModule(path, name),
      JavaModuleCompilerSettings("11", "11"),
      mapOf("core" to ":core")
    )
    return object : IJavaProject by impl {
      override fun getMetadata(): CompletableFuture<ProjectMetadata> {
        return CompletableFuture.supplyAsync {
          metadataCalls.incrementAndGet()
          classesJarCalls.incrementAndGet()
          impl.getMetadata().get()
        }
      }
    }
  }

  private fun countingAndroidProject(
    path: String,
    name: String,
    metadataCalls: AtomicInteger
  ): AndroidProjectImpl {
    return fakeAndroidProjectImpl(path, name, metadataCalls)
  }

  private fun uncachedAndroidProject(
    path: String,
    name: String,
    metadataCalls: AtomicInteger
  ): IAndroidProject {
    val impl = fakeAndroidProjectImpl(path, name)
    return object : IAndroidProject by impl {
      override fun getMetadata(): CompletableFuture<ProjectMetadata> {
        return CompletableFuture.supplyAsync {
          metadataCalls.incrementAndGet()
          impl.getMetadata().get()
        }
      }
    }
  }

  private fun fakeAndroidProjectImpl(
    path: String,
    name: String,
    flagsAccessCount: AtomicInteger = AtomicInteger(0)
  ): AndroidProjectImpl {
    return AndroidProjectImpl(
      gradleProject = fakeGradleProject(path, name),
      configuredVariant = "debug",
      basicAndroidProject = fakeBasicAndroidProject(),
      androidProject = fakeAndroidProject(name, flagsAccessCount),
      variantDependencies = fakeVariantDependencies(),
      versions = fakeVersions(),
      androidDsl = fakeAndroidDsl()
    )
  }

  private fun fakeGradleProject(path: String, name: String): GradleProject {
    val projectDir = File("/workspace/$name")
    val buildDir = File(projectDir, "build")
    val script = serializableProxyOf(GradleScript::class.java, mapOf(
      "getSourceFile" to File(projectDir, "build.gradle.kts")
    ))
    lateinit var gp: GradleProject
    val task = serializableProxyOf(GradleTask::class.java, mapOf(
      "getName" to "assemble",
      "getDescription" to "Assembles outputs",
      "getGroup" to "build",
      "getPath" to "$path:assemble",
      "getDisplayName" to "task '$path:assemble'",
      "isPublic" to true,
      "getProject" to { gp }
    ))
    gp = serializableProxyOf(GradleProject::class.java, mapOf(
      "getName" to name,
      "getPath" to path,
      "getProjectDirectory" to projectDir,
      "getBuildDirectory" to buildDir,
      "getDescription" to "Description of $name",
      "getBuildScript" to script,
      "getTasks" to fakeDomainObjectSet(listOf(task))
    ))
    return gp
  }

  private fun fakeIdeaModule(path: String, name: String): IdeaModule {
    val gp = fakeGradleProject(path, name)
    val srcDir = serializableProxyOf(IdeaSourceDirectory::class.java, mapOf(
      "getDirectory" to File("/workspace/$name/src/main/java"),
      "isGenerated" to false
    ))
    val contentRoot = serializableProxyOf(IdeaContentRoot::class.java, mapOf(
      "getSourceDirectories" to fakeDomainObjectSet(listOf(srcDir)),
      "getTestDirectories" to fakeDomainObjectSet(emptyList<IdeaSourceDirectory>())
    ))
    val scope = serializableProxyOf(IdeaDependencyScope::class.java, mapOf(
      "getScope" to "COMPILE"
    ))
    val dep = serializableProxyOf(IdeaModuleDependency::class.java, mapOf(
      "getTargetModuleName" to "core",
      "getScope" to scope,
      "getExported" to true
    ))
    return serializableProxyOf(IdeaModule::class.java, mapOf(
      "getGradleProject" to gp,
      "getContentRoots" to fakeDomainObjectSet(listOf(contentRoot)),
      "getDependencies" to fakeDomainObjectSet(listOf<IdeaDependency>(dep))
    ))
  }

  private fun fakeBasicAndroidProject(): BasicAndroidProject {
    return proxyOf(BasicAndroidProject::class.java) { _, method, _ ->
      when (method.name) {
        "getProjectType" -> com.android.builder.model.v2.ide.ProjectType.APPLICATION
        "getBootClasspath" -> listOf(File("/sdk/android.jar"))
        "getMainSourceSet" -> null
        "getVariants" -> emptyList<BasicVariant>()
        else -> null
      }
    }
  }

  private fun fakeAndroidProject(name: String, flagsAccessCount: AtomicInteger): AndroidProject {
    val minSdk = proxyOf(ApiVersion::class.java) { _, method, _ ->
      when (method.name) {
        "getApiLevel" -> 24
        "getCodename" -> null
        else -> null
      }
    }
    val mainArtifact = proxyOf(AndroidArtifact::class.java) { _, method, _ ->
      when (method.name) {
        "getApplicationId" -> "com.example.$name"
        "getResGenTaskName" -> "generateDebugResources"
        "getAssembleTaskOutputListingFile" -> File("/workspace/$name/build/outputs/apk/debug/output-metadata.json")
        "getGeneratedResourceFolders" -> emptyList<File>()
        "getGeneratedSourceFolders" -> emptyList<File>()
        "getMaxSdkVersion" -> null
        "getMinSdkVersion" -> minSdk
        "getSigningConfigName" -> "debug"
        "getSourceGenTaskName" -> "generateDebugSources"
        "getAssembleTaskName" -> "assembleDebug"
        "getClassesFolders" -> setOf(File("/workspace/$name/build/classes.jar"))
        "getCompileTaskName" -> "compileDebugJavaWithJavac"
        "getTargetSdkVersionOverride" -> null
        else -> null
      }
    }
    val debugVariant = proxyOf(Variant::class.java) { _, method, _ ->
      when (method.name) {
        "getName" -> "debug"
        "getMainArtifact" -> mainArtifact
        else -> null
      }
    }
    val flags = proxyOf(AndroidGradlePluginProjectFlags::class.java) { _, method, _ ->
      when (method.name) {
        "getBooleanFlagMap" -> emptyMap<AndroidGradlePluginProjectFlags.BooleanFlag, Boolean>()
        else -> null
      }
    }
    val compileOptions = proxyOf(JavaCompileOptions::class.java) { _, method, _ ->
      when (method.name) {
        "getEncoding" -> "UTF-8"
        "getSourceCompatibility" -> "11"
        "getTargetCompatibility" -> "11"
        "isCoreLibraryDesugaringEnabled" -> false
        else -> null
      }
    }
    val viewBinding = proxyOf(ViewBindingOptions::class.java) { _, method, _ ->
      when (method.name) {
        "isEnabled" -> true
        else -> null
      }
    }
    return proxyOf(AndroidProject::class.java) { _, method, _ ->
      when (method.name) {
        "getVariants" -> listOf(debugVariant)
        "getFlags" -> {
          flagsAccessCount.incrementAndGet()
          flags
        }
        "getJavaCompileOptions" -> compileOptions
        "getViewBindingOptions" -> viewBinding
        "getResourcePrefix" -> null
        "getNamespace" -> "com.example.$name"
        "getAndroidTestNamespace" -> "com.example.$name.test"
        "getTestFixturesNamespace" -> null
        "getLintChecksJars" -> listOf(File("/lint/checks.jar"))
        else -> null
      }
    }
  }

  private fun fakeVariantDependencies(): VariantDependencies {
    val mainArtifact = proxyOf(com.android.builder.model.v2.ide.ArtifactDependencies::class.java) { _, method, _ ->
      when (method.name) {
        "getCompileDependencies" -> emptyList<com.android.builder.model.v2.ide.GraphItem>()
        else -> null
      }
    }
    return proxyOf(VariantDependencies::class.java) { _, method, _ ->
      when (method.name) {
        "getMainArtifact" -> mainArtifact
        "getLibraries" -> emptyMap<String, com.android.builder.model.v2.ide.Library>()
        else -> null
      }
    }
  }

  private fun fakeVersions(): Versions {
    return proxyOf(Versions::class.java) { _, method, _ ->
      when (method.name) {
        "getAgp" -> "8.2.0"
        else -> null
      }
    }
  }

  private fun fakeAndroidDsl(): AndroidDsl {
    return proxyOf(AndroidDsl::class.java) { _, _, _ -> null }
  }

  @Suppress("UNCHECKED_CAST")
  private fun <T> fakeDomainObjectSet(items: List<T>): DomainObjectSet<T> {
    return SerializableDomainObjectSet(ArrayList(items))
  }

  private class SerializableDomainObjectSet<T>(
    private val items: ArrayList<T>
  ) : java.util.LinkedHashSet<T>(items), DomainObjectSet<T>, Serializable {
    override fun getAt(index: Int): T = items[index]
    override fun getAll(): MutableList<T> = items
  }

  @Suppress("UNCHECKED_CAST")
  private fun <T> proxyOf(iface: Class<T>, handler: InvocationHandler): T {
    return Proxy.newProxyInstance(iface.classLoader, arrayOf(iface), handler) as T
  }

  @Suppress("UNCHECKED_CAST")
  private fun <T> serializableProxyOf(iface: Class<T>, values: Map<String, Any?>): T {
    val handler = SerializableMapHandler(HashMap(values))
    return Proxy.newProxyInstance(iface.classLoader, arrayOf(iface, Serializable::class.java), handler) as T
  }

  private class SerializableMapHandler(
    private val values: HashMap<String, Any?>
  ) : InvocationHandler, Serializable {
    override fun invoke(proxy: Any, method: java.lang.reflect.Method, args: Array<out Any>?): Any? {
      if (method.name == "toString") return "Proxy(${values["getPath"] ?: values["getName"]})"
      if (method.name == "hashCode") return System.identityHashCode(proxy)
      if (method.name == "equals") return proxy === args?.firstOrNull()
      val v = values[method.name]
      return if (v is Function0<*>) v.invoke() else v
    }
  }
}
