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

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.android.aaptcompiler.AaptResourceType
import com.android.builder.model.v2.ide.LibraryType
import com.android.builder.model.v2.ide.ProjectType
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.builder.model.DefaultAndroidGradlePluginProjectFlags
import com.itsaky.androidide.builder.model.DefaultAndroidLibraryData
import com.itsaky.androidide.builder.model.DefaultJavaCompileOptions
import com.itsaky.androidide.builder.model.DefaultLibrary
import com.itsaky.androidide.builder.model.DefaultSourceProvider
import com.itsaky.androidide.builder.model.DefaultSourceSetContainer
import com.itsaky.androidide.builder.model.DefaultViewBindingOptions
import com.itsaky.androidide.xml.res.IResourceTable
import com.itsaky.androidide.xml.resources.ResourceTableRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.slf4j.LoggerFactory
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class AndroidModuleDependencyResourceTablesTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private val createdPackages = mutableListOf<String>()

  @After
  fun tearDown() {
    val registry = ResourceTableRegistry.getInstance()
    createdPackages.forEach { registry.removeTable(it) }
    createdPackages.clear()
  }

  private class CountingFile(
    parent: File,
    child: String,
    private val counter: AtomicInteger
  ) : File(parent, child) {
    override fun exists(): Boolean {
      counter.incrementAndGet()
      return super.exists()
    }
  }

  private fun createModule(
    depCount: Int,
    existsCounter: AtomicInteger,
    namespace: String = "com.example.test.app"
  ): Pair<AndroidModule, File> {
    val root = tempFolder.newFolder("module_${System.nanoTime()}")
    val appResDir = File(root, "app/src/main/res").apply { mkdirs() }
    val appValues = File(appResDir, "values").apply { mkdirs() }
    File(appValues, "strings.xml").writeText(
      """
      <resources>
        <string name="app_name">TestApp</string>
      </resources>
      """.trimIndent()
    )
    createdPackages.add(namespace)

    val libraryMap = linkedMapOf<String, DefaultLibrary>()
    for (i in 0 until depCount) {
      val pkg = "com.example.test.dep$i"
      createdPackages.add(pkg)
      val depDir = File(root, "deps/dep$i").apply { mkdirs() }
      val rawResDir = File(depDir, "res").apply { mkdirs() }
      val valuesDir = File(rawResDir, "values").apply { mkdirs() }
      File(valuesDir, "strings.xml").writeText(
        """
        <resources>
          <string name="dep_${i}_name">Dep $i</string>
        </resources>
        """.trimIndent()
      )
      val resDir = CountingFile(depDir, "res", existsCounter)
      val manifest = File(depDir, "AndroidManifest.xml").apply {
        writeText("""<manifest package="$pkg" />""")
      }
      val dummy = File(depDir, "dummy")
      val lib = DefaultLibrary().apply {
        key = "dep:$i"
        type = LibraryType.ANDROID_LIBRARY
        packageName = pkg
        lookupPackage = false
        androidLibraryData = DefaultAndroidLibraryData(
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
          symbolFile = dummy
        )
      }
      libraryMap[lib.key] = lib
    }

    val sourceProvider = DefaultSourceProvider().apply {
      name = "main"
      resDirectories = listOf(appResDir)
    }
    val mainSourceSet = DefaultSourceSetContainer().apply {
      this.sourceProvider = sourceProvider
    }

    val module = AndroidModule(
      name = "app",
      description = "test",
      path = ":app",
      projectDir = File(root, "app"),
      buildDir = File(root, "app/build"),
      buildScript = File(root, "app/build.gradle"),
      tasks = emptyList(),
      resourcePrefix = null,
      namespace = namespace,
      androidTestNamespace = null,
      testFixtureNamespace = null,
      projectType = ProjectType.APPLICATION,
      mainSourceSet = mainSourceSet,
      flags = DefaultAndroidGradlePluginProjectFlags(emptyMap()),
      compilerSettings = DefaultJavaCompileOptions(),
      viewBindingOptions = DefaultViewBindingOptions(),
      bootClassPaths = emptyList(),
      libraries = libraryMap.keys,
      libraryMap = libraryMap,
      lintCheckJars = emptyList(),
      variants = emptyList(),
      configuredVariant = null,
      classesJar = null
    )
    return module to appResDir
  }

  @Test
  fun `getDependencyResourceTables caches result and logs once until invalidated`() {
    val depCount = 10
    val existsCounter = AtomicInteger(0)
    val (module, _) = createModule(depCount = depCount, existsCounter = existsCounter)

    val logger = LoggerFactory.getLogger(AndroidModule::class.java) as Logger
    val appender = ListAppender<ILoggingEvent>().apply { start() }
    logger.addAppender(appender)

    try {
      val first = module.getDependencyResourceTables()
      assertThat(first).hasSize(depCount)
      assertThat(existsCounter.get()).isEqualTo(depCount)

      repeat(20) {
        val next = module.getDependencyResourceTables()
        assertThat(next).isSameInstanceAs(first)
      }

      // No additional disk checks or summary logs on cached hits
      assertThat(existsCounter.get()).isEqualTo(depCount)
      val summaryLogs = appender.list.filter {
        it.formattedMessage.contains("Created $depCount resource tables for $depCount dependencies")
      }
      assertThat(summaryLogs).hasSize(1)

      // Explicit invalidation forces rebuild on next call
      module.invalidateDependencyResourceTables()
      val rebuilt = module.getDependencyResourceTables()
      assertThat(rebuilt).hasSize(depCount)
      assertThat(existsCounter.get()).isEqualTo(depCount * 2)

      val summaryLogsAfterInvalidate = appender.list.filter {
        it.formattedMessage.contains("Created $depCount resource tables for $depCount dependencies")
      }
      assertThat(summaryLogsAfterInvalidate).hasSize(2)
    } finally {
      logger.detachAppender(appender)
    }
  }

  @Test
  fun `getDependencyResourceTables returns immutable set`() {
    val existsCounter = AtomicInteger(0)
    val (module, _) = createModule(depCount = 3, existsCounter = existsCounter)

    val tables = module.getDependencyResourceTables()
    assertThat(tables).hasSize(3)

    @Suppress("UNCHECKED_CAST")
    val mutableView = tables as MutableSet<IResourceTable>
    assertThrows(UnsupportedOperationException::class.java) {
      mutableView.clear()
    }
  }

  @Test
  fun `readResources invalidates and rebuilds cached dependency resource tables`() = runBlocking {
    val depCount = 5
    val existsCounter = AtomicInteger(0)
    val (module, _) = createModule(depCount = depCount, existsCounter = existsCounter)

    val initial = module.getDependencyResourceTables()
    assertThat(initial).hasSize(depCount)
    assertThat(existsCounter.get()).isEqualTo(depCount)

    module.readResources()
    assertThat(existsCounter.get()).isEqualTo(depCount * 2)

    // Subsequent reads reuse the freshly warmed cache
    val afterSync = module.getDependencyResourceTables()
    assertThat(afterSync).hasSize(depCount)
    assertThat(existsCounter.get()).isEqualTo(depCount * 2)
  }

  @Test
  fun `getAllResourceTables preserves precedence order and reuses cached dependency tables`() {
    val depCount = 5
    val existsCounter = AtomicInteger(0)
    val (module, _) = createModule(depCount = depCount, existsCounter = existsCounter)

    val all1 = module.getAllResourceTables().toList()
    assertThat(all1).hasSize(1 + depCount)
    assertThat(all1.first().findPackage("com.example.test.app")).isNotNull()
    assertThat(existsCounter.get()).isEqualTo(depCount)

    val all2 = module.getAllResourceTables().toList()
    assertThat(all2).isEqualTo(all1)
    assertThat(existsCounter.get()).isEqualTo(depCount)
  }

  @Test
  fun `getResourceTable reflects local XML updates after table removal`() {
    val existsCounter = AtomicInteger(0)
    val (module, appResDir) = createModule(depCount = 2, existsCounter = existsCounter)

    val before = module.getResourceTable()
    assertThat(
      before?.findPackage("com.example.test.app")
        ?.findGroup(AaptResourceType.STRING)
        ?.findEntry("new_local_str")
    ).isNull()

    File(appResDir, "values/strings.xml").writeText(
      """
      <resources>
        <string name="app_name">TestApp</string>
        <string name="new_local_str">Updated</string>
      </resources>
      """.trimIndent()
    )
    ResourceTableRegistry.getInstance().removeTable("com.example.test.app")

    val after = module.getResourceTable()
    assertThat(
      after?.findPackage("com.example.test.app")
        ?.findGroup(AaptResourceType.STRING)
        ?.findEntry("new_local_str")
    ).isNotNull()
  }

  @Test
  fun `concurrent getDependencyResourceTables calls share cache safely`() {
    val depCount = 15
    val existsCounter = AtomicInteger(0)
    val (module, _) = createModule(depCount = depCount, existsCounter = existsCounter)

    val pool = Executors.newFixedThreadPool(8)
    try {
      val tasks = List(32) {
        Callable { module.getDependencyResourceTables() }
      }
      val results = pool.invokeAll(tasks).map { it.get() }
      val first = results.first()
      assertThat(first).hasSize(depCount)
      for (res in results) {
        assertThat(res).isSameInstanceAs(first)
      }
      assertThat(existsCounter.get()).isEqualTo(depCount)
    } finally {
      pool.shutdownNow()
    }
  }
}
