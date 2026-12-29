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

package com.itsaky.androidide.tasks.callables

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CallablesTest {

  @get:Rule val tempDir = TemporaryFolder()

  @Test
  fun `ListDirectoryCallable lists only top-level zip and tar xz archives`() {
    val dir = tempDir.newFolder("archives")
    val zip = File(dir, "sdk.zip").apply { writeText("zip") }
    val tarXz = File(dir, "ndk.tar.xz").apply { writeText("tar") }
    File(dir, "notes.txt").apply { writeText("ignore") }
    val nested = File(dir, "nested").apply { mkdirs() }
    File(nested, "inner.zip").apply { writeText("nested") }

    val result = ListDirectoryCallable(dir).call()
    val listedPaths = result.split("\n").filter { it.isNotBlank() }

    assertThat(listedPaths).containsExactly(zip.absolutePath, tarXz.absolutePath)
  }

  @Test
  fun `UnzipCallable extracts zip archive entries into destination directory`() {
    val zipFile = tempDir.newFile("sample.zip")
    ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
      zos.putNextEntry(ZipEntry("hello.txt"))
      zos.write("AndroidIDE".toByteArray())
      zos.closeEntry()
    }

    val destDir = tempDir.newFolder("extracted")
    val extracted = UnzipCallable(zipFile, destDir).call()

    assertThat(extracted).isNotEmpty()
    val helloFile = File(destDir, "hello.txt")
    assertThat(helloFile.exists()).isTrue()
    assertThat(helloFile.readText()).isEqualTo("AndroidIDE")
  }
}
