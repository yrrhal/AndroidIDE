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

package com.itsaky.androidide.managers

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ToolsManagerTest {

  @get:Rule val tempFolder = TemporaryFolder()

  @Test
  fun `extractLocalMavenRepo extracts archive and skips when version stamp matches`() {
    val repoDir = File(tempFolder.root, "maven-repo")
    val zipV1 =
      createZipBytes(
        mapOf(
          "com/itsaky/androidide/tooling/plugin/1.0.0/plugin-1.0.0.pom" to "<project/>",
          "com/itsaky/androidide/logging/logsender/1.0.0/logsender-1.0.0.pom" to "<project/>",
        )
      )

    val openCount = AtomicInteger(0)
    val supplier =
      ToolsManager.ArchiveInputStreamSupplier {
        openCount.incrementAndGet()
        ByteArrayInputStream(zipV1)
      }

    ToolsManager.extractLocalMavenRepo(supplier, repoDir, "v1.0.0")

    assertThat(openCount.get()).isEqualTo(1)
    assertThat(File(repoDir, ToolsManager.VERSION_STAMP_FILE).readText()).isEqualTo("v1.0.0")
    assertThat(File(repoDir, "com/itsaky/androidide/tooling/plugin/1.0.0/plugin-1.0.0.pom").isFile)
      .isTrue()
    assertThat(
        File(repoDir, "com/itsaky/androidide/logging/logsender/1.0.0/logsender-1.0.0.pom").isFile
      )
      .isTrue()

    // Calling again with the same version should skip extraction completely
    ToolsManager.extractLocalMavenRepo(supplier, repoDir, "v1.0.0")
    assertThat(openCount.get()).isEqualTo(1)
  }

  @Test
  fun `extractLocalMavenRepo atomically replaces stale artifacts on version upgrade`() {
    val repoDir = File(tempFolder.root, "maven-repo")
    val zipV1 =
      createZipBytes(
        mapOf("com/itsaky/androidide/tooling/plugin/1.0.0/plugin-1.0.0.pom" to "v1-pom")
      )
    val zipV2 =
      createZipBytes(
        mapOf("com/itsaky/androidide/tooling/plugin/2.0.0/plugin-2.0.0.pom" to "v2-pom")
      )

    ToolsManager.extractLocalMavenRepo({ ByteArrayInputStream(zipV1) }, repoDir, "v1.0.0")
    assertThat(File(repoDir, "com/itsaky/androidide/tooling/plugin/1.0.0/plugin-1.0.0.pom").isFile)
      .isTrue()

    ToolsManager.extractLocalMavenRepo({ ByteArrayInputStream(zipV2) }, repoDir, "v2.0.0")

    assertThat(File(repoDir, ToolsManager.VERSION_STAMP_FILE).readText()).isEqualTo("v2.0.0")
    assertThat(
        File(repoDir, "com/itsaky/androidide/tooling/plugin/1.0.0/plugin-1.0.0.pom").exists()
      )
      .isFalse()
    assertThat(
        File(repoDir, "com/itsaky/androidide/tooling/plugin/2.0.0/plugin-2.0.0.pom").readText()
      )
      .isEqualTo("v2-pom")
    assertThat(File(tempFolder.root, "maven-repo.tmp").exists()).isFalse()
    assertThat(File(tempFolder.root, "maven-repo.old").exists()).isFalse()
  }

  @Test
  fun `extractLocalMavenRepo rejects zip slip entries without corrupting existing repo`() {
    val repoDir = File(tempFolder.root, "maven-repo")
    val validZip = createZipBytes(mapOf("valid.pom" to "valid"))
    val maliciousZip = createZipBytes(mapOf("../escape.txt" to "bad"))

    ToolsManager.extractLocalMavenRepo({ ByteArrayInputStream(validZip) }, repoDir, "v1.0.0")

    assertThrows(IOException::class.java) {
      ToolsManager.extractLocalMavenRepo({ ByteArrayInputStream(maliciousZip) }, repoDir, "v2.0.0")
    }

    assertThat(File(tempFolder.root, "escape.txt").exists()).isFalse()
    assertThat(File(repoDir, "valid.pom").readText()).isEqualTo("valid")
    assertThat(File(repoDir, ToolsManager.VERSION_STAMP_FILE).readText()).isEqualTo("v1.0.0")
    assertThat(File(tempFolder.root, "maven-repo.tmp").exists()).isFalse()
  }

  @Test
  fun `writeInitScript writes on fresh install and refreshes when version stamp is missing or outdated`() {
    val initDir = tempFolder.newFolder("init")
    val initScript = File(initDir, "init.gradle")
    val initScriptBak = File(initDir, "init.gradle.bak")
    val versionFile = File(initDir, ToolsManager.INIT_SCRIPT_VERSION_FILE)

    // Pre-existing init.gradle without a version stamp (upgrade from older app)
    initScript.writeText("old-script-without-version")
    ToolsManager.writeInitScript(initScript, "v1-script", "v1.0.0")

    assertThat(initScript.readText()).isEqualTo("v1-script")
    assertThat(initScriptBak.readText()).isEqualTo("v1-script")
    assertThat(versionFile.readText()).isEqualTo("v1.0.0")

    // Same version does not overwrite init.gradle
    initScript.writeText("user-customized")
    ToolsManager.writeInitScript(initScript, "v1-script", "v1.0.0")
    assertThat(initScript.readText()).isEqualTo("user-customized")
    assertThat(initScriptBak.readText()).isEqualTo("v1-script")

    // New app version refreshes init.gradle and updates the stamp
    ToolsManager.writeInitScript(initScript, "v2-script", "v2.0.0")
    assertThat(initScript.readText()).isEqualTo("v2-script")
    assertThat(initScriptBak.readText()).isEqualTo("v2-script")
    assertThat(versionFile.readText()).isEqualTo("v2.0.0")
  }

  private fun createZipBytes(entries: Map<String, String>): ByteArray {
    val baos = ByteArrayOutputStream()
    ZipOutputStream(baos).use { zos ->
      for ((name, content) in entries) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray())
        zos.closeEntry()
      }
    }
    return baos.toByteArray()
  }
}
