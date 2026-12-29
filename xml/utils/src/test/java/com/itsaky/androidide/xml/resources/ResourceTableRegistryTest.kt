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

import android.graphics.Color
import com.android.aaptcompiler.AaptResourceType.ATTR
import com.android.aaptcompiler.AaptResourceType.COLOR
import com.android.aaptcompiler.AaptResourceType.DRAWABLE
import com.android.aaptcompiler.AaptResourceType.LAYOUT
import com.android.aaptcompiler.AaptResourceType.STRING
import com.android.aaptcompiler.AaptResourceType.STYLEABLE
import com.android.aaptcompiler.BasicString
import com.android.aaptcompiler.BinaryPrimitive
import com.android.aaptcompiler.ResourceName
import com.android.aaptcompiler.android.ResValue.DataType
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.xml.findAndroidJar
import com.itsaky.androidide.xml.internal.resources.DefaultResourceTableRegistry
import com.itsaky.androidide.xml.resources.ResourceTableRegistry.Companion.PCK_ANDROID
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.BufferedInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** @author Akash Yadav */
@RunWith(RobolectricTestRunner::class)
class ResourceTableRegistryTest {

  @Test
  fun `test instance of registry`() {
    val instance = ResourceTableRegistry.getInstance()
    assertThat(instance).isInstanceOf(DefaultResourceTableRegistry::class.java)
  }

  @Test
  fun `test with simple framework resource parsing`() {
    val androidJar = findAndroidJar()
    val platform = androidJar.parentFile!!
    val registry = ResourceTableRegistry.getInstance()
    val resDir = File(androidJar.parentFile, "data/res")
    val resourceTable = registry.forPackage(PCK_ANDROID, resDir)

    assertThat(resourceTable).isNotNull()

    // Should return same instance unless updated
    assertThat(registry.forPackage(PCK_ANDROID, resDir)).isEqualTo(resourceTable)

    // It should also create the manifest attrs table by default
    registry.getManifestAttrTable(platform = platform).apply {
      assertThat(this).isNotNull()
      assertThat(this!!.packages).hasSize(1)
      assertThat(this.packages.first().name).isEqualTo(PCK_ANDROID)
      assertThat(findPackage(PCK_ANDROID)!!.findGroup(ATTR)).isNotNull()
      assertThat(findPackage(PCK_ANDROID)!!.findGroup(STYLEABLE)).isNotNull()
    }

    registry.getActivityActions(platform).apply {
      assertThat(this).isNotEmpty()
      assertThat(this)
        .containsAtLeastElementsIn(
          arrayOf(
            "android.app.action.SET_NEW_PASSWORD",
            "android.app.action.START_ENCRYPTION",
            "android.intent.action.CARRIER_SETUP",
            "android.intent.action.CHOOSER",
            "android.intent.action.MAIN",
            "android.intent.action.MANAGE_APP_PERMISSION",
            "android.intent.action.MANAGE_APP_PERMISSIONS"
          )
        )
      assertThat(this.size).isGreaterThan(250) // actual size is 300+
    }

    registry.getBroadcastActions(platform).apply {
      assertThat(this).isNotEmpty()
      assertThat(this)
        .containsAtLeastElementsIn(
          arrayOf(
            "android.telephony.action.SUBSCRIPTION_PLANS_CHANGED",
            "android.telephony.action.SUBSCRIPTION_SPECIFIC_CARRIER_IDENTITY_CHANGED",
            "android.telephony.euicc.action.NOTIFY_CARRIER_SETUP_INCOMPLETE",
            "android.telephony.euicc.action.OTA_STATUS_CHANGED",
            "android.app.action.USER_ADDED",
            "android.app.action.USER_REMOVED"
          )
        )
    }

    registry.getServiceActions(platform).apply {
      assertThat(this).isNotEmpty()
      assertThat(this)
        .containsAtLeastElementsIn(
          arrayOf(
            "android.telephony.data.DataService",
            "android.view.InputMethod",
            "android.intent.action.TTS_SERVICE",
            "android.media.MediaRoute2ProviderService",
            "android.service.voice.VoiceInteractionService",
            "android.service.vr.VrListenerService"
          )
        )
    }

    registry.getCategories(platform).apply {
      assertThat(this).isNotEmpty()
      assertThat(this)
        .containsAtLeastElementsIn(
          arrayOf(
            "android.intent.category.HOME",
            "android.intent.category.HOME_MAIN",
            "android.intent.category.INFO",
            "android.intent.category.LAUNCHER",
            "android.intent.category.LAUNCHER_APP",
            "android.net.category.EVENT_IKE_ERROR",
            "android.net.category.EVENT_NETWORK_ERROR",
            "android.service.quicksettings.action.QS_TILE_PREFERENCES"
          )
        )
    }

    registry.getFeatures(platform).apply {
      assertThat(this).isNotEmpty()
      assertThat(this)
        .containsAtLeastElementsIn(
          arrayOf(
            "android.software.vulkan.deqp.level",
            "android.software.webview",
            "android.software.window_magnification",
            "android.sofware.nfc.beam",
            "android.hardware.strongbox_keystore",
            "android.hardware.telephony",
            "android.hardware.telephony.calling",
            "android.hardware.telephony.carrierlock",
            "android.hardware.ethernet",
            "android.hardware.faketouch"
          )
        )
    }

    resourceTable.apply {
      assertThat(this).isNotNull()
      assertThat(this!!.packages).hasSize(1)
      this.packages.first().apply { assertThat(this.name).isEqualTo("android") }
    }

    resourceTable!!.findResource(
      ResourceName(
        pck = "android",
        type = STRING,
        entry = "ok"
      )
    ).apply {
      assertThat(this).isNotNull()
      assertThat(this!!.entry).isNotNull()
      assertThat(this.entry.values).isNotEmpty()
      this.entry.values.firstOrNull().apply {
        assertThat(this).isNotNull()
        assertThat(this!!.value).isNotNull()
        this.value.apply {
          assertThat(this).isInstanceOf(BasicString::class.java)
          assertThat(this.toString()).isEqualTo("OK")
        }
      }
    }

    resourceTable
      .findResource(
        ResourceName(
          pck = "android",
          type = STRING,
          entry = "cancel"
        )
      )
      .apply {
        assertThat(this).isNotNull()
        assertThat(this!!.entry).isNotNull()
        assertThat(this.entry.values).isNotEmpty()
        this.entry.values.firstOrNull().apply {
          assertThat(this).isNotNull()
          assertThat(this!!.value).isNotNull()
          this.value.apply {
            assertThat(this).isInstanceOf(BasicString::class.java)
            assertThat(this.toString()).isEqualTo("Cancel")
          }
        }
      }

    resourceTable
      .findResource(
        ResourceName(
          pck = "android",
          type = COLOR,
          entry = "holo_red_dark"
        )
      )
      .apply {
        assertThat(this).isNotNull()
        assertThat(this!!.entry).isNotNull()
        assertThat(this.entry.values).isNotEmpty()
        this.entry.values.firstOrNull().apply {
          assertThat(this).isNotNull()
          assertThat(this!!.value).isNotNull()
          this.value.apply {
            assertThat(this).isNotNull()
            assertThat(this!!).isInstanceOf(com.android.aaptcompiler.BinaryPrimitive::class.java)
            (this as com.android.aaptcompiler.BinaryPrimitive).resValue.apply {
              assertThat(this).isNotNull()
              assertThat(this.dataType).isEqualTo(DataType.INT_COLOR_ARGB8)
              assertThat(this.data)
                .isEqualTo(Color.parseColor(/*from colors_holo.xml*/ "#ffcc0000"))
            }
          }
        }
      }
  }

  @Test
  fun `test incremental values update adds updates deletes entries and preserves untouched resources`() {
    val resDir = Files.createTempDirectory("res-table-incremental").toFile()
    try {
      val valuesDir = File(resDir, "values").apply { mkdirs() }
      val layoutDir = File(resDir, "layout").apply { mkdirs() }
      val drawableDir = File(resDir, "drawable").apply { mkdirs() }

      val stringsFile = File(valuesDir, "strings.xml").apply {
        writeText(
          """
          <resources>
            <string name="app_name">InitialApp</string>
            <string name="obsolete_key">ToBeRemoved</string>
          </resources>
          """.trimIndent()
        )
      }
      val colorsFile = File(valuesDir, "colors.xml").apply {
        writeText(
          """
          <resources>
            <color name="brand_primary">#ff112233</color>
          </resources>
          """.trimIndent()
        )
      }
      File(layoutDir, "activity_main.xml").writeText("<LinearLayout/>")
      File(drawableDir, "ic_logo.xml").writeText("<vector/>")

      val registry = DefaultResourceTableRegistry()
      val pkg = "com.example.incremental"

      val initialTable = registry.forPackage(pkg, resDir)
      assertThat(initialTable).isNotNull()
      assertThat(initialTable!!.findResource(ResourceName(pkg, STRING, "app_name"))?.entry?.values?.firstOrNull()?.value?.toString())
        .isEqualTo("InitialApp")
      assertThat(initialTable.findResource(ResourceName(pkg, STRING, "obsolete_key"))).isNotNull()
      assertThat(initialTable.findResource(ResourceName(pkg, COLOR, "brand_primary"))).isNotNull()
      assertThat(initialTable.findResource(ResourceName(pkg, LAYOUT, "activity_main"))).isNotNull()
      assertThat(initialTable.findResource(ResourceName(pkg, DRAWABLE, "ic_logo"))).isNotNull()

      // Modify only strings.xml: update app_name, remove obsolete_key, add greeting
      stringsFile.writeText(
        """
        <resources>
          <string name="app_name">UpdatedApp</string>
          <string name="greeting">Hello Incremental</string>
        </resources>
        """.trimIndent()
      )

      val parsedFiles = mutableListOf<File>()
      val scannedDirs = mutableListOf<File>()
      registry.extractFileObserver = { parsedFiles.add(it) }
      registry.fileReferenceScanObserver = { scannedDirs.add(it) }

      val updatedTable = registry.updateResourceFile(pkg, stringsFile, resDir)
      assertThat(updatedTable).isNotNull()
      assertThat(updatedTable).isNotSameInstanceAs(initialTable)

      // Only the modified values file should be parsed; zero non-values directory scans
      assertThat(parsedFiles.map { it.canonicalFile }).containsExactly(stringsFile.canonicalFile)
      assertThat(scannedDirs).isEmpty()

      // Verify updated, added, removed, untouched values, and non-values file references
      val published = registry.forPackage(pkg, resDir)!!
      assertThat(published).isSameInstanceAs(updatedTable)
      assertThat(published.findResource(ResourceName(pkg, STRING, "app_name"))?.entry?.values?.firstOrNull()?.value?.toString())
        .isEqualTo("UpdatedApp")
      assertThat(published.findResource(ResourceName(pkg, STRING, "greeting"))?.entry?.values?.firstOrNull()?.value?.toString())
        .isEqualTo("Hello Incremental")
      assertThat(published.findResource(ResourceName(pkg, STRING, "obsolete_key"))).isNull()
      assertThat(published.findResource(ResourceName(pkg, COLOR, "brand_primary"))).isNotNull()
      assertThat(published.findResource(ResourceName(pkg, LAYOUT, "activity_main"))).isNotNull()
      assertThat(published.findResource(ResourceName(pkg, DRAWABLE, "ic_logo"))).isNotNull()

      // Verify findEntries matches the updated set
      val stringEntries = published.findPackage(pkg)!!.findGroup(STRING)!!.findEntries { true }.map { it.name }
      assertThat(stringEntries).containsExactly("app_name", "greeting")

      // Verify previously published table was not mutated in place
      assertThat(initialTable.findResource(ResourceName(pkg, STRING, "obsolete_key"))).isNotNull()
      assertThat(initialTable.findResource(ResourceName(pkg, STRING, "greeting"))).isNull()

      // Verify qualified values-es directory incremental update
      val esStringsFile = File(resDir, "values-es/strings.xml").apply {
        parentFile!!.mkdirs()
        writeText(
          """
          <resources>
            <string name="greeting_es">Hola</string>
          </resources>
          """.trimIndent()
        )
      }
      parsedFiles.clear()
      val esUpdated = registry.updateResourceFile(pkg, esStringsFile, resDir)!!
      assertThat(parsedFiles.map { it.canonicalFile }).containsExactly(esStringsFile.canonicalFile)
      assertThat(esUpdated.findResource(ResourceName(pkg, STRING, "greeting_es"))).isNotNull()
      assertThat(esUpdated.findResource(ResourceName(pkg, COLOR, "brand_primary"))).isNotNull()
      assertThat(esUpdated.findResource(ResourceName(pkg, LAYOUT, "activity_main"))).isNotNull()

      // Verify deleting a values file removes its entries on updateResourceFile
      assertThat(colorsFile.delete()).isTrue()
      val afterDelete = registry.updateResourceFile(pkg, colorsFile, resDir)!!
      assertThat(afterDelete.findResource(ResourceName(pkg, COLOR, "brand_primary"))).isNull()
      assertThat(afterDelete.findResource(ResourceName(pkg, STRING, "app_name"))).isNotNull()
    } finally {
      resDir.deleteRecursively()
    }
  }

  @Test
  fun `test file reference refresh removeTable and clear invalidate cached state`() {
    val resDir = Files.createTempDirectory("res-table-lifecycle").toFile()
    try {
      val valuesDir = File(resDir, "values").apply { mkdirs() }
      val layoutDir = File(resDir, "layout").apply { mkdirs() }
      File(valuesDir, "strings.xml").writeText("<resources><string name=\"k1\">v1</string></resources>")
      File(layoutDir, "screen_one.xml").writeText("<FrameLayout/>")

      val registry = DefaultResourceTableRegistry()
      val pkg = "com.example.lifecycle"

      val initial = registry.forPackage(pkg, resDir)!!
      assertThat(initial.findResource(ResourceName(pkg, LAYOUT, "screen_one"))).isNotNull()
      assertThat(initial.findResource(ResourceName(pkg, LAYOUT, "screen_two"))).isNull()

      // Add a new layout file and refresh file references without re-parsing values XML files
      File(layoutDir, "screen_two.xml").writeText("<FrameLayout/>")
      val parsedFiles = mutableListOf<File>()
      registry.extractFileObserver = { parsedFiles.add(it) }

      val afterRefRefresh = registry.updateFileReferences(pkg, resDir)!!
      assertThat(parsedFiles).isEmpty()
      assertThat(afterRefRefresh.findResource(ResourceName(pkg, LAYOUT, "screen_two"))).isNotNull()
      assertThat(afterRefRefresh.findResource(ResourceName(pkg, STRING, "k1"))).isNotNull()

      // removeTable clears both published table and cached snapshots
      registry.removeTable(pkg)
      assertThat(registry.forPackage(pkg)).isNull()

      val rebuilt = registry.forPackage(pkg, resDir)!!
      assertThat(parsedFiles).hasSize(1)
      assertThat(rebuilt.findResource(ResourceName(pkg, STRING, "k1"))).isNotNull()

      // clear empties tables and caches
      registry.clear()
      assertThat(registry.forPackage(pkg)).isNull()
    } finally {
      resDir.deleteRecursively()
    }
  }

  @Test
  fun `test extractTable buffers input streams`() {
    val resDir = Files.createTempDirectory("res-table-buffered").toFile()
    try {
      val valuesDir = File(resDir, "values").apply { mkdirs() }
      File(valuesDir, "strings.xml").writeText(
        "<resources><string name=\"buffered_check\">ok</string></resources>"
      )

      val registry = DefaultResourceTableRegistry()
      val observedStreams = mutableListOf<Class<*>>()
      registry.extractStreamObserver = { stream ->
        observedStreams.add(stream.javaClass)
      }

      val table = registry.forPackage("com.example.buffered", resDir)
      assertThat(table).isNotNull()
      assertThat(observedStreams).isNotEmpty()
      for (streamClass in observedStreams) {
        assertThat(BufferedInputStream::class.java.isAssignableFrom(streamClass)).isTrue()
      }
    } finally {
      resDir.deleteRecursively()
    }
  }

  @Test
  fun `test concurrent forPackage and incremental updates prevent duplicate builds and partial tables`() {
    val resDir = Files.createTempDirectory("res-table-concurrency").toFile()
    try {
      val valuesDir = File(resDir, "values").apply { mkdirs() }
      val layoutDir = File(resDir, "layout").apply { mkdirs() }

      val stringsFile = File(valuesDir, "strings.xml").apply {
        writeText("<resources><string name=\"counter\">0</string></resources>")
      }
      File(valuesDir, "colors.xml").writeText("<resources><color name=\"c0\">#ff000000</color></resources>")
      repeat(20) { idx ->
        File(layoutDir, "layout_$idx.xml").writeText("<FrameLayout/>")
      }

      val registry = DefaultResourceTableRegistry()
      val pkg = "com.example.concurrent"
      val parseCount = AtomicInteger(0)
      registry.extractFileObserver = { parseCount.incrementAndGet() }

      val threadCount = 8
      val executor = Executors.newFixedThreadPool(threadCount)
      try {
        // Phase 1: Cold-start race with 8 concurrent forPackage callers -> single-flight should parse only 2 files total
        val startLatch = CountDownLatch(1)
        val coldTasks = (0 until threadCount).map {
          Callable {
            startLatch.await(5, TimeUnit.SECONDS)
            registry.forPackage(pkg, resDir)
          }
        }
        val coldFutures = coldTasks.map { executor.submit(it) }
        startLatch.countDown()

        val coldTables = coldFutures.map { it.get(15, TimeUnit.SECONDS) }
        assertThat(parseCount.get()).isEqualTo(2)
        val firstTable = coldTables.first()
        assertThat(firstTable).isNotNull()
        for (table in coldTables) {
          assertThat(table).isSameInstanceAs(firstTable)
          assertThat(table!!.findPackage(pkg)).isNotNull()
          assertThat(table.findResource(ResourceName(pkg, LAYOUT, "layout_19"))).isNotNull()
        }

        // Phase 2: Overlapping readers calling forPackage while writer performs incremental updates
        val failure = AtomicReference<Throwable?>(null)
        val stopLatch = CountDownLatch(1)
        val readerCount = 4
        val readerFutures = (0 until readerCount).map {
          executor.submit {
            try {
              while (stopLatch.count > 0) {
                val table = registry.forPackage(pkg, resDir)
                if (table == null) {
                  throw AssertionError("Observed null ResourceTable during incremental update")
                }
                if (table.findPackage(pkg) == null) {
                  throw AssertionError("Observed ResourceTable missing package name")
                }
                if (table.findResource(ResourceName(pkg, LAYOUT, "layout_19")) == null) {
                  throw AssertionError("Observed ResourceTable missing file references")
                }
                if (table.findResource(ResourceName(pkg, COLOR, "c0")) == null) {
                  throw AssertionError("Observed ResourceTable missing untouched values")
                }
              }
            } catch (t: Throwable) {
              failure.compareAndSet(null, t)
            }
          }
        }

        val updates = 15
        for (i in 1..updates) {
          stringsFile.writeText("<resources><string name=\"counter\">$i</string></resources>")
          val updated = registry.updateResourceFile(pkg, stringsFile, resDir)
          assertThat(updated).isNotNull()
          assertThat(updated!!.findResource(ResourceName(pkg, STRING, "counter"))?.entry?.values?.firstOrNull()?.value?.toString())
            .isEqualTo("$i")
        }

        stopLatch.countDown()
        readerFutures.forEach { it.get(15, TimeUnit.SECONDS) }
        assertThat(failure.get()).isNull()
        // Total parses: 2 from cold build + 15 from incremental updates (zero duplicate full rebuilds)
        assertThat(parseCount.get()).isEqualTo(2 + updates)
      } finally {
        executor.shutdownNow()
      }
    } finally {
      resDir.deleteRecursively()
    }
  }

  @Test
  fun `test benchmark full rebuild versus single-file incremental update`() {
    val resDir = Files.createTempDirectory("res-table-benchmark").toFile()
    try {
      val valuesDir = File(resDir, "values").apply { mkdirs() }
      val layoutDir = File(resDir, "layout").apply { mkdirs() }
      val drawableDir = File(resDir, "drawable").apply { mkdirs() }

      // Create 20 values/*.xml files with realistic content
      val valuesFiles = (0 until 20).map { fileIdx ->
        val entries = buildString {
          appendLine("<resources>")
          repeat(60) { entryIdx ->
            appendLine("  <string name=\"str_${fileIdx}_${entryIdx}\">Value $fileIdx $entryIdx</string>")
          }
          appendLine("</resources>")
        }
        File(valuesDir, "strings_$fileIdx.xml").apply { writeText(entries) }
      }

      // Create 100 non-values resource files
      repeat(50) { idx ->
        File(layoutDir, "activity_$idx.xml").writeText("<LinearLayout/>")
        File(drawableDir, "ic_icon_$idx.xml").writeText("<vector/>")
      }

      val registry = DefaultResourceTableRegistry().apply {
        isLoggingEnabled = false
      }
      val pkg = "com.example.benchmark"
      val targetFile = valuesFiles.first()

      // Warm up JIT
      repeat(3) {
        registry.refreshPackage(pkg, resDir)
        registry.updateResourceFile(pkg, targetFile, resDir)
      }

      val fullParseCount = AtomicInteger(0)
      val fullScanCount = AtomicInteger(0)
      registry.extractFileObserver = { fullParseCount.incrementAndGet() }
      registry.fileReferenceScanObserver = { fullScanCount.incrementAndGet() }

      val iterations = 10
      val fullStart = System.nanoTime()
      repeat(iterations) {
        registry.refreshPackage(pkg, resDir)
      }
      val fullElapsedNs = System.nanoTime() - fullStart

      val incParseCount = AtomicInteger(0)
      val incScanCount = AtomicInteger(0)
      registry.extractFileObserver = { incParseCount.incrementAndGet() }
      registry.fileReferenceScanObserver = { incScanCount.incrementAndGet() }

      val incStart = System.nanoTime()
      repeat(iterations) {
        registry.updateResourceFile(pkg, targetFile, resDir)
      }
      val incElapsedNs = System.nanoTime() - incStart

      val reductionPct = (1.0 - (incElapsedNs.toDouble() / fullElapsedNs.toDouble())) * 100.0
      println(
        "ResourceTable benchmark ($iterations iterations, 20 values XMLs + 100 non-values files): " +
          "full=${fullElapsedNs / 1_000_000.0}ms (${fullParseCount.get()} parses, ${fullScanCount.get()} scans) vs " +
          "incremental=${incElapsedNs / 1_000_000.0}ms (${incParseCount.get()} parses, ${incScanCount.get()} scans) " +
          "-> ${"%.1f".format(reductionPct)}% reduction"
      )

      assertThat(fullParseCount.get()).isEqualTo(20 * iterations)
      assertThat(incParseCount.get()).isEqualTo(iterations)
      assertThat(incScanCount.get()).isEqualTo(0)
      assertThat(reductionPct).isAtLeast(80.0)
    } finally {
      resDir.deleteRecursively()
    }
  }
}
