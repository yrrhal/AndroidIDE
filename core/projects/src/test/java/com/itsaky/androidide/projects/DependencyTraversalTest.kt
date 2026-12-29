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

import com.android.builder.model.v2.ide.LibraryType
import com.android.builder.model.v2.ide.ProjectType
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.builder.model.DefaultAndroidGradlePluginProjectFlags
import com.itsaky.androidide.builder.model.DefaultAndroidLibraryData
import com.itsaky.androidide.builder.model.DefaultJavaCompileOptions
import com.itsaky.androidide.builder.model.DefaultLibrary
import com.itsaky.androidide.builder.model.DefaultProjectInfo
import com.itsaky.androidide.builder.model.DefaultProjectSyncIssues
import com.itsaky.androidide.builder.model.DefaultSourceSetContainer
import com.itsaky.androidide.builder.model.DefaultViewBindingOptions
import com.itsaky.androidide.projects.android.AndroidModule
import com.itsaky.androidide.projects.internal.ProjectManagerImpl
import com.itsaky.androidide.projects.internal.WorkspaceImpl
import com.itsaky.androidide.projects.java.JavaModule
import com.itsaky.androidide.tooling.api.models.JavaModuleDependency
import com.itsaky.androidide.tooling.api.models.JavaModuleExternalDependency
import com.itsaky.androidide.tooling.api.models.JavaModuleProjectDependency
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(JUnit4::class)
class DependencyTraversalTest {

  private class CountingMap<K, V>(
    private val delegate: Map<K, V>,
    val getCount: AtomicInteger = AtomicInteger(0)
  ) : Map<K, V> by delegate {
    override fun get(key: K): V? {
      getCount.incrementAndGet()
      return delegate[key]
    }
  }

  private class CountingList<T>(
    private val delegate: List<T>,
    val iteratorCount: AtomicInteger = AtomicInteger(0)
  ) : List<T> by delegate {
    override fun iterator(): Iterator<T> {
      iteratorCount.incrementAndGet()
      return delegate.iterator()
    }
  }

  private class CountingAndroidModule(
    path: String,
    resDir: File?,
    javaSrcDir: File,
    classesJar: File,
    libraries: Set<String>,
    libraryMap: Map<String, DefaultLibrary>,
    val moduleClasspathCounter: AtomicInteger,
    val compileModuleProjectsCounter: AtomicInteger
  ) : AndroidModule(
    name = path.removePrefix(":"),
    description = "",
    path = path,
    projectDir = File("/tmp/test-project/${path.removePrefix(":")}"),
    buildDir = File("/tmp/test-project/${path.removePrefix(":")}/build"),
    buildScript = File("/tmp/test-project/${path.removePrefix(":")}/build.gradle"),
    tasks = emptyList(),
    resourcePrefix = null,
    namespace = "com.example.${path.removePrefix(":").replace("-", "_")}",
    androidTestNamespace = null,
    testFixtureNamespace = null,
    projectType = ProjectType.LIBRARY,
    mainSourceSet = DefaultSourceSetContainer().apply {
      sourceProvider.javaDirectories = listOf(javaSrcDir)
      sourceProvider.resDirectories = resDir?.let { listOf(it) }
    },
    flags = DefaultAndroidGradlePluginProjectFlags(emptyMap()),
    compilerSettings = DefaultJavaCompileOptions(),
    viewBindingOptions = DefaultViewBindingOptions(),
    bootClassPaths = emptyList(),
    libraries = libraries,
    libraryMap = libraryMap,
    lintCheckJars = emptyList(),
    variants = emptyList(),
    configuredVariant = null,
    classesJar = classesJar
  ) {
    override fun getModuleClasspaths(): Set<File> {
      moduleClasspathCounter.incrementAndGet()
      return super.getModuleClasspaths()
    }

    override fun getCompileModuleProjects(): List<ModuleProject> {
      compileModuleProjectsCounter.incrementAndGet()
      return super.getCompileModuleProjects()
    }
  }

  @After
  fun tearDown() {
    IProjectManager.getInstance().destroy()
  }

  private fun installWorkspace(subProjects: List<GradleProject>) {
    val rootDir = File("/tmp/test-project")
    val rootProject = GradleProject(
      name = "root",
      description = "",
      path = ":",
      projectDir = rootDir,
      buildDir = File(rootDir, "build"),
      buildScript = File(rootDir, "build.gradle"),
      tasks = emptyList()
    )
    val workspace = WorkspaceImpl(
      projectDir = rootDir,
      rootProject = rootProject,
      subProjects = subProjects,
      projectSyncIssues = DefaultProjectSyncIssues(emptyList())
    )
    val manager = IProjectManager.getInstance() as ProjectManagerImpl
    val field = ProjectManagerImpl::class.java.getDeclaredField("_workspace")
    field.isAccessible = true
    field.set(manager, workspace)
  }

  private fun projectLibrary(
    key: String,
    projectPath: String,
    deps: Set<String> = emptySet()
  ): DefaultLibrary {
    return DefaultLibrary().apply {
      this.key = key
      this.type = LibraryType.PROJECT
      this.projectInfo = DefaultProjectInfo(
        attributes = emptyMap(),
        buildType = "debug",
        capabilities = emptyList(),
        isTestFixtures = false,
        productFlavors = emptyMap(),
        buildId = ":",
        projectPath = projectPath
      )
      this.dependencies.addAll(deps)
    }
  }

  private fun javaLibrary(
    key: String,
    jar: File,
    deps: Set<String> = emptySet()
  ): DefaultLibrary {
    return DefaultLibrary().apply {
      this.key = key
      this.type = LibraryType.JAVA_LIBRARY
      this.artifact = jar
      this.dependencies.addAll(deps)
    }
  }

  private fun androidLibrary(
    key: String,
    jar: File,
    deps: Set<String> = emptySet()
  ): DefaultLibrary {
    val dummy = File("/tmp/dummy")
    return DefaultLibrary().apply {
      this.key = key
      this.type = LibraryType.ANDROID_LIBRARY
      this.androidLibraryData = DefaultAndroidLibraryData(
        aidlFolder = dummy,
        assetsFolder = dummy,
        compileJarFiles = listOf(jar),
        externalAnnotations = dummy,
        jniFolder = dummy,
        manifest = dummy,
        proguardRules = dummy,
        publicResources = dummy,
        renderscriptFolder = dummy,
        resFolder = dummy,
        resStaticLibrary = dummy,
        runtimeJarFiles = emptyList(),
        symbolFile = dummy
      )
      this.dependencies.addAll(deps)
    }
  }

  private fun createJavaModule(
    path: String,
    classesJar: File,
    deps: List<JavaModuleDependency>
  ): JavaModule {
    return JavaModule(
      name = path.removePrefix(":"),
      description = "",
      path = path,
      projectDir = File("/tmp/test-project/${path.removePrefix(":")}"),
      buildDir = File("/tmp/test-project/${path.removePrefix(":")}/build"),
      buildScript = File("/tmp/test-project/${path.removePrefix(":")}/build.gradle"),
      tasks = emptyList(),
      compilerSettings = DefaultJavaCompileOptions(),
      contentRoots = emptyList(),
      dependencies = deps,
      classesJar = classesJar
    )
  }

  @Test
  fun testAndroidModuleDiamondLibrariesAndModulesBoundedVisits() {
    val moduleClasspathCounter = AtomicInteger(0)
    val compileModuleProjectsCounter = AtomicInteger(0)
    val libLookupCounter = AtomicInteger(0)

    // External library diamond: extA -> extB, extC -> extLeaf
    val extLeafJar = File("/tmp/jars/extLeaf.jar")
    val extBJar = File("/tmp/jars/extB.jar")
    val extCJar = File("/tmp/jars/extC.jar")
    val extAJar = File("/tmp/jars/extA.jar")

    val sharedLibMap = mapOf(
      "extA" to javaLibrary("extA", extAJar, setOf("extB", "extC")),
      "extB" to androidLibrary("extB", extBJar, setOf("extLeaf")),
      "extC" to javaLibrary("extC", extCJar, setOf("extLeaf")),
      "extLeaf" to javaLibrary("extLeaf", extLeafJar)
    )

    // Module diamond: :app -> :left, :right -> :leaf
    val leafJar = File("/tmp/jars/leaf.jar")
    val leftJar = File("/tmp/jars/left.jar")
    val rightJar = File("/tmp/jars/right.jar")
    val appJar = File("/tmp/jars/app.jar")

    val leafRes = File("/tmp/res/leaf")
    val leftRes = File("/tmp/res/left")
    val rightRes = File("/tmp/res/right")
    val appRes = File("/tmp/res/app")

    val leafLibMap = CountingMap(sharedLibMap, libLookupCounter)
    val leaf = CountingAndroidModule(
      path = ":leaf",
      resDir = leafRes,
      javaSrcDir = File("/tmp/src/leaf"),
      classesJar = leafJar,
      libraries = leafLibMap.keys,
      libraryMap = leafLibMap,
      moduleClasspathCounter = moduleClasspathCounter,
      compileModuleProjectsCounter = compileModuleProjectsCounter
    )

    val leftBacking = linkedMapOf<String, DefaultLibrary>().apply {
      put("proj:leaf", projectLibrary("proj:leaf", ":leaf", setOf("extA")))
      putAll(sharedLibMap)
    }
    val leftLibMap = CountingMap(leftBacking, libLookupCounter)
    val left = CountingAndroidModule(
      path = ":left",
      resDir = leftRes,
      javaSrcDir = File("/tmp/src/left"),
      classesJar = leftJar,
      libraries = leftLibMap.keys,
      libraryMap = leftLibMap,
      moduleClasspathCounter = moduleClasspathCounter,
      compileModuleProjectsCounter = compileModuleProjectsCounter
    )

    val rightBacking = linkedMapOf<String, DefaultLibrary>().apply {
      put("proj:leaf", projectLibrary("proj:leaf", ":leaf", setOf("extA")))
      putAll(sharedLibMap)
    }
    val rightLibMap = CountingMap(rightBacking, libLookupCounter)
    val right = CountingAndroidModule(
      path = ":right",
      resDir = rightRes,
      javaSrcDir = File("/tmp/src/right"),
      classesJar = rightJar,
      libraries = rightLibMap.keys,
      libraryMap = rightLibMap,
      moduleClasspathCounter = moduleClasspathCounter,
      compileModuleProjectsCounter = compileModuleProjectsCounter
    )

    val appBacking = linkedMapOf<String, DefaultLibrary>().apply {
      put("proj:left", projectLibrary("proj:left", ":left", setOf("proj:leaf")))
      put("proj:right", projectLibrary("proj:right", ":right", setOf("proj:leaf")))
      put("proj:leaf", projectLibrary("proj:leaf", ":leaf", setOf("extA")))
      putAll(sharedLibMap)
    }
    val appLibMap = CountingMap(appBacking, libLookupCounter)
    val app = CountingAndroidModule(
      path = ":app",
      resDir = appRes,
      javaSrcDir = File("/tmp/src/app"),
      classesJar = appJar,
      libraries = appLibMap.keys,
      libraryMap = appLibMap,
      moduleClasspathCounter = moduleClasspathCounter,
      compileModuleProjectsCounter = compileModuleProjectsCounter
    )

    installWorkspace(listOf(app, left, right, leaf))

    // 1. getCompileClasspaths
    val classpaths = app.getCompileClasspaths()
    assertThat(classpaths).containsExactly(
      appJar, leftJar, rightJar, leafJar, extAJar, extBJar, extCJar, extLeafJar
    )
    // Each of the 4 modules must be visited exactly once
    assertThat(moduleClasspathCounter.get()).isEqualTo(4)
    // Each of the 7 unique library keys (proj:left, proj:right, proj:leaf, extA, extB, extC, extLeaf)
    // must be looked up at most once across the entire call
    assertThat(libLookupCounter.get()).isAtMost(7)

    // 2. getCompileModuleProjects
    compileModuleProjectsCounter.set(0)
    val compileModules = app.getCompileModuleProjects()
    assertThat(compileModules.map { it.path }).containsExactly(":left", ":right", ":leaf")

    // 3. getResourceDirectories must not re-invoke recursive getResourceDirectories / getCompileModuleProjects
    compileModuleProjectsCounter.set(0)
    val resDirs = app.getResourceDirectories()
    assertThat(resDirs).containsExactly(appRes, leftRes, rightRes, leafRes)
    assertThat(compileModuleProjectsCounter.get()).isEqualTo(1)
  }

  @Test
  fun testJavaModuleDiamondCompileClasspathsBoundedVisits() {
    val iterCounter = AtomicInteger(0)

    val leafJar = File("/tmp/jars/jleaf.jar")
    val leftJar = File("/tmp/jars/jleft.jar")
    val rightJar = File("/tmp/jars/jright.jar")
    val rootJar = File("/tmp/jars/jroot.jar")
    val extJar = File("/tmp/jars/jext.jar")

    val jLeaf = createJavaModule(
      path = ":jleaf",
      classesJar = leafJar,
      deps = CountingList(
        listOf(
          JavaModuleExternalDependency(extJar, null, null, null, JavaModule.SCOPE_COMPILE, false)
        ),
        iterCounter
      )
    )
    val jLeft = createJavaModule(
      path = ":jleft",
      classesJar = leftJar,
      deps = CountingList(
        listOf(JavaModuleProjectDependency("jleaf", ":jleaf", JavaModule.SCOPE_COMPILE, false)),
        iterCounter
      )
    )
    val jRight = createJavaModule(
      path = ":jright",
      classesJar = rightJar,
      deps = CountingList(
        listOf(JavaModuleProjectDependency("jleaf", ":jleaf", JavaModule.SCOPE_COMPILE, false)),
        iterCounter
      )
    )
    val jRoot = createJavaModule(
      path = ":jroot",
      classesJar = rootJar,
      deps = CountingList(
        listOf(
          JavaModuleProjectDependency("jleft", ":jleft", JavaModule.SCOPE_COMPILE, false),
          JavaModuleProjectDependency("jright", ":jright", JavaModule.SCOPE_COMPILE, false)
        ),
        iterCounter
      )
    )

    installWorkspace(listOf(jRoot, jLeft, jRight, jLeaf))

    val classpaths = jRoot.getCompileClasspaths()
    assertThat(classpaths).containsExactly(rootJar, leftJar, rightJar, leafJar, extJar)
    // Each of the 4 JavaModules should be visited once (at most 2 iterations per module: project deps + external deps)
    assertThat(iterCounter.get()).isAtMost(8)

    val compileModules = jRoot.getCompileModuleProjects()
    assertThat(compileModules.map { it.path }).containsExactly(":jleft", ":jright", ":jleaf")
  }

  @Test
  fun testCyclicModuleAndLibraryDependenciesTerminate() {
    val moduleClasspathCounter = AtomicInteger(0)
    val compileModuleProjectsCounter = AtomicInteger(0)

    val jarA = File("/tmp/jars/cycA.jar")
    val jarB = File("/tmp/jars/cycB.jar")
    val lib1Jar = File("/tmp/jars/cycLib1.jar")
    val lib2Jar = File("/tmp/jars/cycLib2.jar")
    val resA = File("/tmp/res/cycA")
    val resB = File("/tmp/res/cycB")

    val libMapA = mapOf(
      "proj:B" to projectLibrary("proj:B", ":B", setOf("lib1")),
      "lib1" to javaLibrary("lib1", lib1Jar, setOf("lib2")),
      "lib2" to javaLibrary("lib2", lib2Jar, setOf("lib1"))
    )
    val libMapB = mapOf(
      "proj:A" to projectLibrary("proj:A", ":A", setOf("lib2")),
      "lib1" to javaLibrary("lib1", lib1Jar, setOf("lib2")),
      "lib2" to javaLibrary("lib2", lib2Jar, setOf("lib1"))
    )

    val modA = CountingAndroidModule(
      path = ":A",
      resDir = resA,
      javaSrcDir = File("/tmp/src/cycA"),
      classesJar = jarA,
      libraries = libMapA.keys,
      libraryMap = libMapA,
      moduleClasspathCounter = moduleClasspathCounter,
      compileModuleProjectsCounter = compileModuleProjectsCounter
    )
    val modB = CountingAndroidModule(
      path = ":B",
      resDir = resB,
      javaSrcDir = File("/tmp/src/cycB"),
      classesJar = jarB,
      libraries = libMapB.keys,
      libraryMap = libMapB,
      moduleClasspathCounter = moduleClasspathCounter,
      compileModuleProjectsCounter = compileModuleProjectsCounter
    )

    val jJar1 = File("/tmp/jars/jcyc1.jar")
    val jJar2 = File("/tmp/jars/jcyc2.jar")
    val jMod1 = createJavaModule(
      path = ":j1",
      classesJar = jJar1,
      deps = listOf(JavaModuleProjectDependency("j2", ":j2", JavaModule.SCOPE_COMPILE, false))
    )
    val jMod2 = createJavaModule(
      path = ":j2",
      classesJar = jJar2,
      deps = listOf(JavaModuleProjectDependency("j1", ":j1", JavaModule.SCOPE_COMPILE, false))
    )

    installWorkspace(listOf(modA, modB, jMod1, jMod2))

    assertThat(modA.getCompileClasspaths()).containsExactly(jarA, jarB, lib1Jar, lib2Jar)
    assertThat(modA.getCompileModuleProjects().map { it.path }).containsExactly(":B")
    assertThat(modA.getResourceDirectories()).containsExactly(resA, resB)
    assertThat(jMod1.getCompileClasspaths()).containsExactly(jJar1, jJar2)
    assertThat(jMod1.getCompileModuleProjects().map { it.path }).containsExactly(":j2")
  }

  @Test
  fun testDepth20DiamondBenchmark() {
    val depth = 20
    val expectedNodes = 1 + (depth * 2) + 1 // 42

    // (a) AndroidModule library diamond of depth 20
    val libLookupCounter = AtomicInteger(0)
    val backingLibMap = linkedMapOf<String, DefaultLibrary>()
    backingLibMap["leaf"] = javaLibrary("leaf", File("/tmp/bench/leaf.jar"))
    var nextLibKeys = setOf("leaf")
    for (level in depth downTo 1) {
      val leftKey = "L${level}_A"
      val rightKey = "L${level}_B"
      backingLibMap[leftKey] = javaLibrary(leftKey, File("/tmp/bench/$leftKey.jar"), nextLibKeys)
      backingLibMap[rightKey] = javaLibrary(rightKey, File("/tmp/bench/$rightKey.jar"), nextLibKeys)
      nextLibKeys = setOf(leftKey, rightKey)
    }
    backingLibMap["root"] = javaLibrary("root", File("/tmp/bench/root.jar"), nextLibKeys)

    val countingLibMap = CountingMap(backingLibMap, libLookupCounter)
    val androidLibModule = CountingAndroidModule(
      path = ":bench-libs",
      resDir = File("/tmp/bench/res/root"),
      javaSrcDir = File("/tmp/bench/src/root"),
      classesJar = File("/tmp/bench/mod.jar"),
      libraries = countingLibMap.keys,
      libraryMap = countingLibMap,
      moduleClasspathCounter = AtomicInteger(0),
      compileModuleProjectsCounter = AtomicInteger(0)
    )

    // (b) AndroidModule module diamond of depth 20
    val androidModClasspathCounter = AtomicInteger(0)
    val androidModProjectsCounter = AtomicInteger(0)
    val androidModules = mutableListOf<CountingAndroidModule>()

    fun buildAndroidNode(path: String, childPaths: List<String>): CountingAndroidModule {
      val map = linkedMapOf<String, DefaultLibrary>()
      for (child in childPaths) {
        map["proj$child"] = projectLibrary("proj$child", child)
      }
      return CountingAndroidModule(
        path = path,
        resDir = File("/tmp/bench/res/${path.removePrefix(":")}"),
        javaSrcDir = File("/tmp/bench/src/${path.removePrefix(":")}"),
        classesJar = File("/tmp/bench/mod_${path.removePrefix(":")}.jar"),
        libraries = map.keys,
        libraryMap = map,
        moduleClasspathCounter = androidModClasspathCounter,
        compileModuleProjectsCounter = androidModProjectsCounter
      ).also { androidModules.add(it) }
    }

    val androidLeaf = buildAndroidNode(":m_leaf", emptyList())
    var nextAndroidPaths = listOf(androidLeaf.path)
    for (level in depth downTo 1) {
      val left = buildAndroidNode(":m_${level}_A", nextAndroidPaths)
      val right = buildAndroidNode(":m_${level}_B", nextAndroidPaths)
      nextAndroidPaths = listOf(left.path, right.path)
    }
    val androidRoot = buildAndroidNode(":m_root", nextAndroidPaths)

    // (c) JavaModule diamond of depth 20
    val javaIterCounter = AtomicInteger(0)
    val javaModules = mutableListOf<JavaModule>()

    fun buildJavaNode(path: String, childPaths: List<String>): JavaModule {
      val deps = childPaths.map { child ->
        JavaModuleProjectDependency(child.removePrefix(":"), child, JavaModule.SCOPE_COMPILE, false)
      }
      return createJavaModule(
        path = path,
        classesJar = File("/tmp/bench/jmod_${path.removePrefix(":")}.jar"),
        deps = CountingList(deps, javaIterCounter)
      ).also { javaModules.add(it) }
    }

    val javaLeaf = buildJavaNode(":jm_leaf", emptyList())
    var nextJavaPaths = listOf(javaLeaf.path)
    for (level in depth downTo 1) {
      val left = buildJavaNode(":jm_${level}_A", nextJavaPaths)
      val right = buildJavaNode(":jm_${level}_B", nextJavaPaths)
      nextJavaPaths = listOf(left.path, right.path)
    }
    val javaRoot = buildJavaNode(":jm_root", nextJavaPaths)

    installWorkspace(listOf(androidLibModule) + androidModules + javaModules)

    // Benchmark (a): AndroidModule.getCompileClasspaths on depth-20 library diamond
    val t1 = System.nanoTime()
    val libClasspaths = androidLibModule.getCompileClasspaths()
    val ms1 = (System.nanoTime() - t1) / 1_000_000.0
    println(
      "[BENCHMARK] AndroidModule.getCompileClasspaths (library diamond depth=$depth): " +
        "elapsedMs=${"%.3f".format(ms1)}, jars=${libClasspaths.size}, libLookups=${libLookupCounter.get()}"
    )
    assertThat(libClasspaths).hasSize(expectedNodes + 1) // 42 libs + module jar
    assertThat(libLookupCounter.get()).isEqualTo(expectedNodes)

    // Benchmark (b1): AndroidModule.getCompileClasspaths on depth-20 module diamond
    val t2 = System.nanoTime()
    val modClasspaths = androidRoot.getCompileClasspaths()
    val ms2 = (System.nanoTime() - t2) / 1_000_000.0
    println(
      "[BENCHMARK] AndroidModule.getCompileClasspaths (module diamond depth=$depth): " +
        "elapsedMs=${"%.3f".format(ms2)}, jars=${modClasspaths.size}, moduleVisits=${androidModClasspathCounter.get()}"
    )
    assertThat(modClasspaths).hasSize(expectedNodes)
    assertThat(androidModClasspathCounter.get()).isEqualTo(expectedNodes)

    // Benchmark (b2): AndroidModule.getCompileModuleProjects on depth-20 module diamond
    androidModProjectsCounter.set(0)
    val t3 = System.nanoTime()
    val compileMods = androidRoot.getCompileModuleProjects()
    val ms3 = (System.nanoTime() - t3) / 1_000_000.0
    println(
      "[BENCHMARK] AndroidModule.getCompileModuleProjects (module diamond depth=$depth): " +
        "elapsedMs=${"%.3f".format(ms3)}, modules=${compileMods.size}"
    )
    assertThat(compileMods).hasSize(expectedNodes - 1)

    // Benchmark (b3): AndroidModule.getResourceDirectories on depth-20 module diamond
    androidModProjectsCounter.set(0)
    val t4 = System.nanoTime()
    val resDirs = androidRoot.getResourceDirectories()
    val ms4 = (System.nanoTime() - t4) / 1_000_000.0
    println(
      "[BENCHMARK] AndroidModule.getResourceDirectories (module diamond depth=$depth): " +
        "elapsedMs=${"%.3f".format(ms4)}, resDirs=${resDirs.size}, getCompileModuleProjectsCalls=${androidModProjectsCounter.get()}"
    )
    assertThat(resDirs).hasSize(expectedNodes)
    assertThat(androidModProjectsCounter.get()).isEqualTo(1)

    // Benchmark (c): JavaModule.getCompileClasspaths on depth-20 module diamond
    val t5 = System.nanoTime()
    val javaClasspaths = javaRoot.getCompileClasspaths()
    val ms5 = (System.nanoTime() - t5) / 1_000_000.0
    println(
      "[BENCHMARK] JavaModule.getCompileClasspaths (module diamond depth=$depth): " +
        "elapsedMs=${"%.3f".format(ms5)}, jars=${javaClasspaths.size}, depIterations=${javaIterCounter.get()}"
    )
    assertThat(javaClasspaths).hasSize(expectedNodes)
    assertThat(javaIterCounter.get()).isAtMost(expectedNodes * 2)
  }
}
