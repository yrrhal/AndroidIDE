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

package com.itsaky.androidide.inflater.internal.utils

import com.android.SdkConstants
import com.android.aaptcompiler.AaptResourceType
import com.android.aaptcompiler.ConfigDescription
import com.android.aaptcompiler.ResourceConfigValue
import com.android.aaptcompiler.ResourceName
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
import com.itsaky.androidide.inflater.utils.endParse
import com.itsaky.androidide.inflater.utils.startParse
import com.itsaky.androidide.projects.android.AndroidModule
import com.itsaky.androidide.xml.res.IResourceEntry
import com.itsaky.androidide.xml.res.IResourceGroup
import com.itsaky.androidide.xml.res.IResourceTable
import com.itsaky.androidide.xml.res.IResourceTablePackage
import com.itsaky.androidide.xml.res.ISearchResult
import com.itsaky.androidide.xml.resources.ResourceTableRegistry
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class UnqualifiedLookupTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private val createdPackages = mutableListOf<String>()

  @After
  fun tearDown() {
    endParse()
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

  private class FakeEntry(override val name: String) : IResourceEntry {
    override val values: Collection<ResourceConfigValue> = emptyList()
    override fun findValue(config: ConfigDescription, product: String): ResourceConfigValue? = null
  }

  private class FakeGroup(private val entries: Map<String, IResourceEntry>) : IResourceGroup {
    override fun findEntry(name: String, entryId: Short?): IResourceEntry? = entries[name]
    override fun findEntries(
      entryId: Short?,
      predicate: (String) -> Boolean
    ): List<IResourceEntry> = entries.filterKeys(predicate).values.toList()
  }

  private class FakePackage(
    override val name: String,
    private val groups: Map<AaptResourceType, IResourceGroup>,
    private val onFindGroup: () -> Unit = {}
  ) : IResourceTablePackage {
    override fun findGroup(type: AaptResourceType, groupId: Byte?): IResourceGroup? {
      onFindGroup()
      return groups[type]
    }
  }

  private class FakeTable(override val packages: Collection<IResourceTablePackage>) : IResourceTable {
    override fun findResource(name: ResourceName): ISearchResult? = null
    override fun findPackage(name: String): IResourceTablePackage? =
      packages.firstOrNull { it.name == name }
  }

  private fun createAndroidModule(
    depCount: Int,
    existsCounter: AtomicInteger,
    appStrings: Map<String, String> = mapOf("local_str" to "Local", "shared_str" to "AppOverride"),
    depStringsProvider: (Int) -> Map<String, String> = { idx -> mapOf("dep_${idx}_str" to "Dep $idx") }
  ): AndroidModule {
    val root = tempFolder.newFolder("lookup_project_${System.nanoTime()}")
    val appPkg = "com.example.lookup.app"
    createdPackages.add(appPkg)

    val appResDir = File(root, "app/src/main/res").apply { mkdirs() }
    val appValues = File(appResDir, "values").apply { mkdirs() }
    File(appValues, "strings.xml").writeText(
      buildString {
        appendLine("<resources>")
        appStrings.forEach { (k, v) -> appendLine("""  <string name="$k">$v</string>""") }
        appendLine("</resources>")
      }
    )

    val libraryMap = linkedMapOf<String, DefaultLibrary>()
    for (i in 0 until depCount) {
      val pkg = "com.example.lookup.dep$i"
      createdPackages.add(pkg)
      val depDir = File(root, "deps/dep$i").apply { mkdirs() }
      val rawResDir = File(depDir, "res").apply { mkdirs() }
      val valuesDir = File(rawResDir, "values").apply { mkdirs() }
      File(valuesDir, "strings.xml").writeText(
        buildString {
          appendLine("<resources>")
          depStringsProvider(i).forEach { (k, v) -> appendLine("""  <string name="$k">$v</string>""") }
          appendLine("</resources>")
        }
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

    return AndroidModule(
      name = "app",
      description = "lookup test",
      path = ":app",
      projectDir = File(root, "app"),
      buildDir = File(root, "app/build"),
      buildScript = File(root, "app/build.gradle"),
      tasks = emptyList(),
      resourcePrefix = null,
      namespace = appPkg,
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
  }

  @Test
  fun `resolving R unqualified references across D libraries performs O(D) filesystem checks`() {
    val depCount = 50
    val refCount = 50
    val existsCounter = AtomicInteger(0)
    val module = createAndroidModule(
      depCount = depCount,
      existsCounter = existsCounter,
      appStrings = (0 until 25).associate { "app_str_$it" to "App $it" }
    )

    startParse(module)

    val refs = buildList {
      for (i in 0 until 25) add("app_str_$i")
      for (i in 0 until 25) add("dep_${i * 2}_str")
    }
    assertThat(refs).hasSize(refCount)

    for (ref in refs) {
      val result = findUnqualifiedResourceEntry(AaptResourceType.STRING, ref)
      assertThat(result).isNotNull()
      assertThat(result!!.entry.name).isEqualTo(ref)
    }

    // Must be O(D) (50) instead of O(R * D) (2500)
    assertThat(existsCounter.get()).isEqualTo(depCount)

    // Subsequent lookup pass performs zero filesystem checks
    for (ref in refs) {
      assertThat(findUnqualifiedResourceEntry(AaptResourceType.STRING, ref)).isNotNull()
    }
    assertThat(existsCounter.get()).isEqualTo(depCount)
  }

  @Test
  fun `findUnqualifiedResourceEntry resolves local, dependency, missing, and skips android package`() {
    val existsCounter = AtomicInteger(0)
    val module = createAndroidModule(
      depCount = 3,
      existsCounter = existsCounter,
      appStrings = mapOf("local_only" to "Local", "shared_key" to "FromApp"),
      depStringsProvider = { idx ->
        mapOf("dep_${idx}_only" to "FromDep$idx", "shared_key" to "FromDep$idx")
      }
    )

    startParse(module)

    // Local resource wins over dependency resource with the same name
    val shared = findUnqualifiedResourceEntry(AaptResourceType.STRING, "shared_key")
    assertThat(shared).isNotNull()
    assertThat(shared!!.pack.name).isEqualTo("com.example.lookup.app")

    // Dependency resource resolves to its dependency package
    val dep = findUnqualifiedResourceEntry(AaptResourceType.STRING, "dep_2_only")
    assertThat(dep).isNotNull()
    assertThat(dep!!.pack.name).isEqualTo("com.example.lookup.dep2")

    // Missing resource returns null
    assertThat(findUnqualifiedResourceEntry(AaptResourceType.STRING, "does_not_exist")).isNull()

    // End-to-end parseString resolution through parseReference -> lookupUnqualifedResource
    assertThat(parseString("@string/local_only")).isEqualTo("Local")
    assertThat(parseString("@string/shared_key")).isEqualTo("FromApp")
    assertThat(parseString("@string/dep_2_only")).isEqualTo("FromDep2")
    assertThat(parseString("@string/does_not_exist")).isEqualTo("@string/does_not_exist")
    assertThat(existsCounter.get()).isEqualTo(3)
  }

  @Test
  fun `findUnqualifiedResourceEntry skips android package and short-circuits on first matching package`() {
    val androidQueries = AtomicInteger(0)
    val firstPkgQueries = AtomicInteger(0)
    val secondPkgQueries = AtomicInteger(0)

    val matchingEntry = FakeEntry("target_str")
    val matchingGroup = FakeGroup(mapOf("target_str" to matchingEntry))

    val androidPkg = FakePackage(
      name = SdkConstants.ANDROID_PKG,
      groups = mapOf(AaptResourceType.STRING to FakeGroup(mapOf("android_only" to FakeEntry("android_only"), "target_str" to FakeEntry("target_str")))),
      onFindGroup = { androidQueries.incrementAndGet() }
    )
    val firstPkg = FakePackage(
      name = "com.example.first",
      groups = mapOf(AaptResourceType.STRING to matchingGroup),
      onFindGroup = { firstPkgQueries.incrementAndGet() }
    )
    val secondPkg = FakePackage(
      name = "com.example.second",
      groups = mapOf(AaptResourceType.STRING to FakeGroup(mapOf("target_str" to FakeEntry("target_str")))),
      onFindGroup = { secondPkgQueries.incrementAndGet() }
    )

    val fakeTable = FakeTable(listOf(androidPkg, firstPkg, secondPkg))

    // android-only entry must be skipped and return null
    val androidOnly = findUnqualifiedResourceEntry(
      AaptResourceType.STRING,
      "android_only",
      listOf(fakeTable)
    )
    assertThat(androidOnly).isNull()
    assertThat(androidQueries.get()).isEqualTo(0)

    firstPkgQueries.set(0)
    secondPkgQueries.set(0)

    // Matching entry in firstPkg must return immediately without scanning secondPkg
    val result = findUnqualifiedResourceEntry(
      AaptResourceType.STRING,
      "target_str",
      listOf(fakeTable)
    )
    assertThat(result).isNotNull()
    assertThat(result!!.table).isSameInstanceAs(fakeTable)
    assertThat(result.pack).isSameInstanceAs(firstPkg)
    assertThat(result.group).isSameInstanceAs(matchingGroup)
    assertThat(result.entry).isSameInstanceAs(matchingEntry)
    assertThat(androidQueries.get()).isEqualTo(0)
    assertThat(firstPkgQueries.get()).isEqualTo(1)
    assertThat(secondPkgQueries.get()).isEqualTo(0)
  }
}
