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

package com.itsaky.androidide.xml.resources

import com.android.aaptcompiler.AaptResourceType.DRAWABLE
import com.android.aaptcompiler.AaptResourceType.LAYOUT
import com.android.aaptcompiler.AaptResourceType.STRING
import com.android.aaptcompiler.ResourceName
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.xml.findAndroidJar
import com.itsaky.androidide.xml.internal.resources.DefaultResourceTableRegistry
import com.itsaky.androidide.xml.res.IResourceTable
import com.itsaky.androidide.xml.resources.ResourceTableRegistry.Companion.PCK_ANDROID
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DefaultResourceTableRegistryConcurrencyTest {

  private fun createSampleResDir(root: File, pkgSuffix: String): File {
    val resDir = File(root, "res-$pkgSuffix").apply { mkdirs() }
    val valuesDir = File(resDir, "values").apply { mkdirs() }
    File(valuesDir, "strings.xml")
      .writeText(
        """
      <?xml version="1.0" encoding="utf-8"?>
      <resources>
        <string name="hello_$pkgSuffix">Hello $pkgSuffix</string>
      </resources>
      """
          .trimIndent()
      )
    val drawableDir = File(resDir, "drawable").apply { mkdirs() }
    for (i in 0 until 10) {
      File(drawableDir, "ic_${pkgSuffix}_$i.xml").writeText("<shape />")
    }
    val layoutDir = File(resDir, "layout").apply { mkdirs() }
    for (i in 0 until 10) {
      File(layoutDir, "layout_${pkgSuffix}_$i.xml").writeText("<View />")
    }
    return resDir
  }

  @Test
  fun `concurrent forPackage deduplicates creation and publishes fully initialized table`() {
    val tmpRoot = Files.createTempDirectory("res-registry-concurrency").toFile()
    val executor = Executors.newFixedThreadPool(16)
    try {
      val registry = DefaultResourceTableRegistry()
      val resDir = createSampleResDir(tmpRoot, "concurrent")
      val pkg = "com.example.concurrent.test"
      val threadCount = 16
      val barrier = CyclicBarrier(threadCount)

      val futures =
        (0 until threadCount).map {
          executor.submit(
            Callable<IResourceTable?> {
              barrier.await()
              val table = registry.forPackage(pkg, isLoggingEnabled = false, resDir)
              assertThat(table).isNotNull()
              assertThat(table!!.packages).hasSize(1)
              assertThat(table.packages.first().name).isEqualTo(pkg)
              assertThat(table.findResource(ResourceName(pkg, STRING, "hello_concurrent")))
                .isNotNull()
              assertThat(table.findResource(ResourceName(pkg, DRAWABLE, "ic_concurrent_9")))
                .isNotNull()
              assertThat(table.findResource(ResourceName(pkg, LAYOUT, "layout_concurrent_9")))
                .isNotNull()
              table
            }
          )
        }

      val results = futures.map { it.get() }
      val first = results.first()
      assertThat(first).isNotNull()
      results.forEach { table -> assertThat(table).isSameInstanceAs(first) }
    } finally {
      executor.shutdownNow()
      tmpRoot.deleteRecursively()
    }
  }

  @Test
  fun `concurrent forPlatformDir deduplicates platform and manifest attr tables`() {
    val androidJar = findAndroidJar()
    val platform = androidJar.parentFile!!
    val registry = DefaultResourceTableRegistry()
    val threadCount = 8
    val executor = Executors.newFixedThreadPool(threadCount)
    val barrier = CyclicBarrier(threadCount)

    try {
      val futures =
        (0 until threadCount).map {
          executor.submit(
            Callable<Pair<IResourceTable?, IResourceTable?>> {
              barrier.await()
              val framework = registry.forPlatformDir(platform)
              val manifestAttrs = registry.getManifestAttrTable(platform)
              assertThat(framework).isNotNull()
              assertThat(framework!!.packages.first().name).isEqualTo(PCK_ANDROID)
              assertThat(manifestAttrs).isNotNull()
              assertThat(manifestAttrs!!.packages.first().name).isEqualTo(PCK_ANDROID)
              framework to manifestAttrs
            }
          )
        }

      val results = futures.map { it.get() }
      val firstFramework = results.first().first
      val firstManifestAttrs = results.first().second
      results.forEach { (framework, manifestAttrs) ->
        assertThat(framework).isSameInstanceAs(firstFramework)
        assertThat(manifestAttrs).isSameInstanceAs(firstManifestAttrs)
      }
    } finally {
      executor.shutdownNow()
    }
  }

  @Test
  fun `per-call isLoggingEnabled overload does not mutate shared isLoggingEnabled flag`() {
    val tmpRoot = Files.createTempDirectory("res-registry-logging").toFile()
    try {
      val registry = DefaultResourceTableRegistry()
      val resDir1 = createSampleResDir(tmpRoot, "log1")
      val resDir2 = createSampleResDir(tmpRoot, "log2")

      registry.isLoggingEnabled = true
      val table1 = registry.forPackage("com.example.log1", isLoggingEnabled = false, resDir1)
      assertThat(table1).isNotNull()
      assertThat(registry.isLoggingEnabled).isTrue()

      registry.isLoggingEnabled = false
      val table2 = registry.forPackage("com.example.log2", isLoggingEnabled = true, resDir2)
      assertThat(table2).isNotNull()
      assertThat(registry.isLoggingEnabled).isFalse()
    } finally {
      tmpRoot.deleteRecursively()
    }
  }
}
