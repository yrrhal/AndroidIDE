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

package com.itsaky.androidide.tooling.impl.internal

import com.android.builder.model.v2.ide.ArtifactDependencies
import com.android.builder.model.v2.ide.GraphItem
import com.android.builder.model.v2.ide.Library
import com.android.builder.model.v2.ide.LibraryType
import com.android.builder.model.v2.models.AndroidDsl
import com.android.builder.model.v2.models.AndroidProject
import com.android.builder.model.v2.models.BasicAndroidProject
import com.android.builder.model.v2.models.VariantDependencies
import com.android.builder.model.v2.models.Versions
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.builder.model.DefaultLibrary
import org.gradle.tooling.model.GradleProject
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger

@RunWith(JUnit4::class)
class AndroidProjectImplLibraryMapTest {

  private class CountingGraphItem(
    override val key: String,
    private val deps: MutableList<GraphItem>,
    private val visitCounter: AtomicInteger
  ) : GraphItem {
    override val requestedCoordinates: String? = null
    override val dependencies: List<GraphItem>
      get() {
        visitCounter.incrementAndGet()
        return deps
      }
  }

  private class CountingLibrary(
    private val delegate: DefaultLibrary,
    private val copyCounter: AtomicInteger
  ) : Library by delegate {
    override val type: LibraryType
      get() {
        copyCounter.incrementAndGet()
        return delegate.type
      }
  }

  @Suppress("UNCHECKED_CAST")
  private fun <T> dummyProxy(clazz: Class<T>): T {
    return Proxy.newProxyInstance(clazz.classLoader, arrayOf(clazz)) { _, method, _ ->
      throw UnsupportedOperationException("Unexpected call to ${clazz.simpleName}.${method.name}")
    } as T
  }

  private fun createAndroidProject(
    compileDependencies: List<GraphItem>,
    libraries: Map<String, Library>
  ): AndroidProjectImpl {
    val mainArtifact = Proxy.newProxyInstance(
      ArtifactDependencies::class.java.classLoader,
      arrayOf(ArtifactDependencies::class.java)
    ) { _, method, _ ->
      when (method.name) {
        "getCompileDependencies" -> compileDependencies
        else -> throw UnsupportedOperationException("Unexpected call: ${method.name}")
      }
    } as ArtifactDependencies

    val variantDependencies = Proxy.newProxyInstance(
      VariantDependencies::class.java.classLoader,
      arrayOf(VariantDependencies::class.java)
    ) { _, method, _ ->
      when (method.name) {
        "getMainArtifact" -> mainArtifact
        "getLibraries" -> libraries
        else -> throw UnsupportedOperationException("Unexpected call: ${method.name}")
      }
    } as VariantDependencies

    return AndroidProjectImpl(
      gradleProject = dummyProxy(GradleProject::class.java),
      configuredVariant = "debug",
      basicAndroidProject = dummyProxy(BasicAndroidProject::class.java),
      androidProject = dummyProxy(AndroidProject::class.java),
      variantDependencies = variantDependencies,
      versions = dummyProxy(Versions::class.java),
      androidDsl = dummyProxy(AndroidDsl::class.java),
    )
  }

  private fun newJavaLibrary(key: String, copyCounter: AtomicInteger): CountingLibrary {
    val lib = DefaultLibrary().apply {
      this.key = key
      this.type = LibraryType.JAVA_LIBRARY
      this.artifact = File("/tmp/libs/$key.jar")
    }
    return CountingLibrary(lib, copyCounter)
  }

  @Test
  fun testGetLibraryMapDiamondGraphDepth20CopiesEachLibraryOnce() {
    val depth = 20
    val copyCounter = AtomicInteger(0)
    val nodeVisits = AtomicInteger(0)
    val libraries = linkedMapOf<String, Library>()

    fun createNode(key: String, deps: MutableList<GraphItem>): CountingGraphItem {
      libraries[key] = newJavaLibrary(key, copyCounter)
      return CountingGraphItem(key, deps, nodeVisits)
    }

    val leaf = createNode("leaf", mutableListOf())
    var nextLayer: List<GraphItem> = listOf(leaf)

    for (level in depth downTo 1) {
      val left = createNode("L${level}_A", nextLayer.toMutableList())
      val right = createNode("L${level}_B", nextLayer.toMutableList())
      nextLayer = listOf(left, right)
    }

    val root = createNode("root", nextLayer.toMutableList())
    val expectedUniqueCount = 1 + (depth * 2) + 1 // root + 2*depth + leaf = 42

    val project = createAndroidProject(
      compileDependencies = listOf(root),
      libraries = libraries
    )

    val startNanos = System.nanoTime()
    val result = project.getLibraryMap().get()
    val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0

    println(
      "[BENCHMARK] AndroidProjectImpl.getLibraryMap (depth=$depth): " +
        "elapsedMs=${"%.3f".format(elapsedMs)}, uniqueLibraries=${result.size}, " +
        "copyCount=${copyCounter.get()}, nodeVisits=${nodeVisits.get()}"
    )

    assertThat(result).hasSize(expectedUniqueCount)
    assertThat(result["root"]!!.dependencies).containsExactly("L1_A", "L1_B")
    assertThat(result["L1_A"]!!.dependencies).containsExactly("L2_A", "L2_B")
    assertThat(result["L${depth}_A"]!!.dependencies).containsExactly("leaf")
    assertThat(result["leaf"]!!.dependencies).isEmpty()

    assertThat(copyCounter.get()).isEqualTo(expectedUniqueCount)
    assertThat(nodeVisits.get()).isEqualTo(expectedUniqueCount)
  }

  @Test
  fun testGetLibraryMapCyclicGraphTerminatesAndCopiesOnce() {
    val copyCounter = AtomicInteger(0)
    val nodeVisits = AtomicInteger(0)
    val libraries = linkedMapOf<String, Library>()

    val depsA = mutableListOf<GraphItem>()
    val depsB = mutableListOf<GraphItem>()
    val depsC = mutableListOf<GraphItem>()

    val nodeA = CountingGraphItem("libA", depsA, nodeVisits)
    val nodeB = CountingGraphItem("libB", depsB, nodeVisits)
    val nodeC = CountingGraphItem("libC", depsC, nodeVisits)

    depsA.add(nodeB)
    depsB.add(nodeC)
    depsC.add(nodeA)

    libraries["libA"] = newJavaLibrary("libA", copyCounter)
    libraries["libB"] = newJavaLibrary("libB", copyCounter)
    libraries["libC"] = newJavaLibrary("libC", copyCounter)

    val project = createAndroidProject(
      compileDependencies = listOf(nodeA),
      libraries = libraries
    )

    val result = project.getLibraryMap().get()

    assertThat(result.keys).containsExactly("libA", "libB", "libC")
    assertThat(result["libA"]!!.dependencies).containsExactly("libB")
    assertThat(result["libB"]!!.dependencies).containsExactly("libC")
    assertThat(result["libC"]!!.dependencies).containsExactly("libA")
    assertThat(copyCounter.get()).isEqualTo(3)
    assertThat(nodeVisits.get()).isEqualTo(3)
  }
}
