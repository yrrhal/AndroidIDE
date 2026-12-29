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

package com.itsaky.androidide.projects.android

import com.android.aaptcompiler.AaptResourceType.DRAWABLE
import com.android.aaptcompiler.AaptResourceType.STRING
import com.android.aaptcompiler.ResourceName
import com.android.builder.model.v2.ide.LibraryType
import com.android.builder.model.v2.ide.ProjectType
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.builder.model.DefaultAndroidGradlePluginProjectFlags
import com.itsaky.androidide.builder.model.DefaultAndroidLibraryData
import com.itsaky.androidide.builder.model.DefaultJavaCompileOptions
import com.itsaky.androidide.builder.model.DefaultLibrary
import com.itsaky.androidide.builder.model.DefaultSourceSetContainer
import com.itsaky.androidide.builder.model.DefaultViewBindingOptions
import com.itsaky.androidide.projects.internal.ProjectManagerImpl
import com.itsaky.androidide.tooling.api.util.findPackageName
import com.itsaky.androidide.xml.res.IResourceTable
import com.itsaky.androidide.xml.resources.ResourceTableRegistry
import com.itsaky.androidide.xml.versions.ApiVersions
import com.itsaky.androidide.xml.widgets.WidgetTable
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class AndroidModuleResourceLoadingTest {

  @After
  fun tearDown() {
    ResourceTableRegistry.getInstance().clear()
    ResourceTableRegistry.getInstance().isLoggingEnabled = true
  }

  private fun createAarLibrary(
    root: File,
    index: Int,
    createResFolder: Boolean = true,
  ): DefaultLibrary {
    val libDir = File(root, "aar-$index").apply { mkdirs() }
    val manifest =
      File(libDir, "AndroidManifest.xml").apply {
        writeText(
          """
        <?xml version="1.0" encoding="utf-8"?>
        <manifest xmlns:android="http://schemas.android.com/apk/res/android"
            package="com.example.test.lib$index" />
        """
            .trimIndent()
        )
      }

    val resDir = File(libDir, "res")
    if (createResFolder) {
      val valuesDir = File(resDir, "values").apply { mkdirs() }
      File(valuesDir, "strings.xml")
        .writeText(
          """
        <?xml version="1.0" encoding="utf-8"?>
        <resources>
          <string name="lib${index}_name">Library $index</string>
        </resources>
        """
            .trimIndent()
        )
      val drawableDir = File(resDir, "drawable").apply { mkdirs() }
      File(drawableDir, "ic_lib$index.xml").writeText("<shape />")
    }

    val dummy = File(libDir, "dummy")
    return DefaultLibrary().apply {
      key = "com.example.test:lib$index:1.0.0"
      type = LibraryType.ANDROID_LIBRARY
      androidLibraryData =
        DefaultAndroidLibraryData(
          aidlFolder = dummy,
          assetsFolder = dummy,
          compileJarFiles = emptyList(),
          externalAnnotations = dummy,
          jniFolder = dummy,
          manifest = manifest,
          proguardRules = dummy,
          publicResources = dummy,
          renderscriptFolder = dummy,
          resFolder = resDir,
          resStaticLibrary = dummy,
          runtimeJarFiles = emptyList(),
          symbolFile = dummy,
        )
    }
  }

  private fun newTestModule(
    root: File,
    libraryMap: Map<String, DefaultLibrary> = emptyMap(),
    path: String = ":app",
  ): AndroidModule {
    val moduleDir = File(root, path.removePrefix(":")).apply { mkdirs() }
    return AndroidModule(
      name = path.removePrefix(":"),
      description = "Test module",
      path = path,
      projectDir = moduleDir,
      buildDir = File(moduleDir, "build"),
      buildScript = File(moduleDir, "build.gradle"),
      tasks = emptyList(),
      resourcePrefix = null,
      namespace = "com.example.test.app",
      androidTestNamespace = null,
      testFixtureNamespace = null,
      projectType = ProjectType.APPLICATION,
      mainSourceSet = DefaultSourceSetContainer(),
      flags = DefaultAndroidGradlePluginProjectFlags(emptyMap()),
      compilerSettings = DefaultJavaCompileOptions(),
      viewBindingOptions = DefaultViewBindingOptions(),
      bootClassPaths = emptyList(),
      libraries = libraryMap.keys,
      libraryMap = libraryMap,
      lintCheckJars = emptyList(),
      variants = emptyList(),
      configuredVariant = null,
      classesJar = null,
    )
  }

  @Test
  fun `readResources runs all five loaders concurrently on Dispatchers IO and awaits completion`() {
    val tmpRoot = Files.createTempDirectory("android-module-concurrent").toFile()
    try {
      val callerThread = Thread.currentThread()
      val startedLatch = CountDownLatch(5)
      val allStartedConcurrently = AtomicBoolean(false)
      val completedCount = AtomicInteger(0)
      val loaderThreads = Collections.synchronizedList(mutableListOf<Thread>())

      fun trackLoader() {
        loaderThreads.add(Thread.currentThread())
        startedLatch.countDown()
        if (startedLatch.await(5, TimeUnit.SECONDS)) {
          allStartedConcurrently.set(true)
        }
        Thread.sleep(30)
        completedCount.incrementAndGet()
      }

      val module =
        object :
          AndroidModule(
            name = "app",
            description = "Test module",
            path = ":app",
            projectDir = tmpRoot,
            buildDir = File(tmpRoot, "build"),
            buildScript = File(tmpRoot, "build.gradle"),
            tasks = emptyList(),
            resourcePrefix = null,
            namespace = "com.example.test.app",
            androidTestNamespace = null,
            testFixtureNamespace = null,
            projectType = ProjectType.APPLICATION,
            mainSourceSet = DefaultSourceSetContainer(),
            flags = DefaultAndroidGradlePluginProjectFlags(emptyMap()),
            compilerSettings = DefaultJavaCompileOptions(),
            viewBindingOptions = DefaultViewBindingOptions(),
            bootClassPaths = emptyList(),
            libraries = emptySet(),
            libraryMap = emptyMap(),
            lintCheckJars = emptyList(),
            variants = emptyList(),
            configuredVariant = null,
            classesJar = null,
          ) {
          override fun getFrameworkResourceTable(): IResourceTable? {
            trackLoader()
            return null
          }

          override fun getResourceTable(): IResourceTable? {
            trackLoader()
            return null
          }

          override suspend fun preloadDependencyResourceTables(
            maxConcurrency: Int
          ): Set<IResourceTable> {
            trackLoader()
            return emptySet()
          }

          override fun getApiVersions(): ApiVersions? {
            trackLoader()
            return null
          }

          override fun getWidgetTable(): WidgetTable? {
            trackLoader()
            return null
          }
        }

      runBlocking { module.readResources() }

      assertThat(allStartedConcurrently.get()).isTrue()
      assertThat(completedCount.get()).isEqualTo(5)
      assertThat(loaderThreads).hasSize(5)
      loaderThreads.forEach { thread ->
        assertThat(thread).isNotEqualTo(callerThread)
        assertThat(thread.name).contains("DefaultDispatcher-worker")
      }
    } finally {
      tmpRoot.deleteRecursively()
    }
  }

  @Test
  fun `preloadDependencyResourceTables bounds concurrency and matches getDependencyResourceTables without mutating logging`() {
    val tmpRoot = Files.createTempDirectory("android-module-aar-bounded").toFile()
    try {
      val libMap = LinkedHashMap<String, DefaultLibrary>()
      for (i in 0 until 12) {
        val lib = createAarLibrary(tmpRoot, i, createResFolder = true)
        libMap[lib.key] = lib
      }
      // Include a non-existent res folder library and a Java library to verify filtering
      val missingResLib = createAarLibrary(tmpRoot, 99, createResFolder = false)
      libMap[missingResLib.key] = missingResLib
      val javaLib =
        DefaultLibrary().apply {
          key = "com.example.test:java-lib:1.0.0"
          type = LibraryType.JAVA_LIBRARY
        }
      libMap[javaLib.key] = javaLib

      val maxConcurrency = 3
      val inFlight = AtomicInteger(0)
      val peakInFlight = AtomicInteger(0)

      val module =
        object :
          AndroidModule(
            name = "app",
            description = "Test module",
            path = ":app",
            projectDir = tmpRoot,
            buildDir = File(tmpRoot, "build"),
            buildScript = File(tmpRoot, "build.gradle"),
            tasks = emptyList(),
            resourcePrefix = null,
            namespace = "com.example.test.app",
            androidTestNamespace = null,
            testFixtureNamespace = null,
            projectType = ProjectType.APPLICATION,
            mainSourceSet = DefaultSourceSetContainer(),
            flags = DefaultAndroidGradlePluginProjectFlags(emptyMap()),
            compilerSettings = DefaultJavaCompileOptions(),
            viewBindingOptions = DefaultViewBindingOptions(),
            bootClassPaths = emptyList(),
            libraries = libMap.keys,
            libraryMap = libMap,
            lintCheckJars = emptyList(),
            variants = emptyList(),
            configuredVariant = null,
            classesJar = null,
          ) {
          override fun loadDependencyResourceTable(
            library: DefaultLibrary,
            registry: ResourceTableRegistry,
          ): IResourceTable? {
            val current = inFlight.incrementAndGet()
            peakInFlight.accumulateAndGet(current, Math::max)
            try {
              Thread.sleep(40)
              return super.loadDependencyResourceTable(library, registry)
            } finally {
              inFlight.decrementAndGet()
            }
          }
        }

      val registry = ResourceTableRegistry.getInstance()
      registry.isLoggingEnabled = true

      val preloaded = runBlocking {
        module.preloadDependencyResourceTables(maxConcurrency = maxConcurrency)
      }

      assertThat(registry.isLoggingEnabled).isTrue()
      assertThat(peakInFlight.get()).isGreaterThan(1)
      assertThat(peakInFlight.get()).isAtMost(maxConcurrency)
      assertThat(preloaded).hasSize(12)

      val syncTables = module.getDependencyResourceTables()
      assertThat(registry.isLoggingEnabled).isTrue()
      assertThat(syncTables).containsExactlyElementsIn(preloaded)

      // Verify every table is completely initialized with strings and file references
      for (i in 0 until 12) {
        val pkg = "com.example.test.lib$i"
        val table = registry.forPackage(pkg)
        assertThat(table).isNotNull()
        assertThat(table!!.findResource(ResourceName(pkg, STRING, "lib${i}_name"))).isNotNull()
        assertThat(table.findResource(ResourceName(pkg, DRAWABLE, "ic_lib$i"))).isNotNull()
      }
    } finally {
      tmpRoot.deleteRecursively()
    }
  }

  @Test
  fun `cancelling parent of ProjectManagerImpl setupModules cancels in-flight readResources coroutines`() {
    val tmpRoot = Files.createTempDirectory("project-manager-cancel").toFile()
    try {
      val startedLatch = CountDownLatch(1)
      val childCancelled = AtomicBoolean(false)

      val module =
        object :
          AndroidModule(
            name = "app",
            description = "Test module",
            path = ":app",
            projectDir = tmpRoot,
            buildDir = File(tmpRoot, "build"),
            buildScript = File(tmpRoot, "build.gradle"),
            tasks = emptyList(),
            resourcePrefix = null,
            namespace = "com.example.test.app",
            androidTestNamespace = null,
            testFixtureNamespace = null,
            projectType = ProjectType.APPLICATION,
            mainSourceSet = DefaultSourceSetContainer(),
            flags = DefaultAndroidGradlePluginProjectFlags(emptyMap()),
            compilerSettings = DefaultJavaCompileOptions(),
            viewBindingOptions = DefaultViewBindingOptions(),
            bootClassPaths = emptyList(),
            libraries = emptySet(),
            libraryMap = emptyMap(),
            lintCheckJars = emptyList(),
            variants = emptyList(),
            configuredVariant = null,
            classesJar = null,
          ) {
          override suspend fun preloadDependencyResourceTables(
            maxConcurrency: Int
          ): Set<IResourceTable> {
            startedLatch.countDown()
            try {
              awaitCancellation()
            } catch (cancelled: CancellationException) {
              childCancelled.set(true)
              throw cancelled
            }
          }
        }

      val manager = ProjectManagerImpl()
      runBlocking {
        val setupJob =
          launch(kotlinx.coroutines.Dispatchers.Default) { manager.setupModules(listOf(module)) }

        assertThat(startedLatch.await(5, TimeUnit.SECONDS)).isTrue()
        setupJob.cancelAndJoin()
      }

      assertThat(childCancelled.get()).isTrue()
    } finally {
      tmpRoot.deleteRecursively()
    }
  }

  @Test
  fun `concurrent DefaultLibrary findPackageName returns consistent package name`() {
    val tmpRoot = Files.createTempDirectory("default-lib-pkg").toFile()
    val executor = Executors.newFixedThreadPool(16)
    try {
      val library = createAarLibrary(tmpRoot, 7)
      val threadCount = 16
      val barrier = CyclicBarrier(threadCount)

      val futures =
        (0 until threadCount).map {
          executor.submit(
            Callable<String> {
              barrier.await()
              library.findPackageName()
            }
          )
        }

      val results = futures.map { it.get() }
      results.forEach { pkg -> assertThat(pkg).isEqualTo("com.example.test.lib7") }
    } finally {
      executor.shutdownNow()
      tmpRoot.deleteRecursively()
    }
  }
}
