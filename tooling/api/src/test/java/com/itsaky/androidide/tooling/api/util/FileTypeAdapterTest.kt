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

package com.itsaky.androidide.tooling.api.util

import com.google.common.truth.Truth.assertThat
import com.google.gson.GsonBuilder
import org.junit.Test
import java.io.File

class FileTypeAdapterTest {

  private data class FileHolder(val file: File?)

  private val gson = GsonBuilder()
    .registerTypeAdapter(File::class.java, FileTypeAdapter())
    .serializeNulls()
    .create()

  @Test
  fun `serializes and deserializes File path`() {
    val original = File("/tmp/androidide/sample/build.gradle.kts")
    val json = gson.toJson(original, File::class.java)
    assertThat(json).isEqualTo("\"${original.path}\"")

    val restored = gson.fromJson(json, File::class.java)
    assertThat(restored).isEqualTo(original)
  }

  @Test
  fun `handles null File values cleanly`() {
    val holder = FileHolder(null)
    val json = gson.toJson(holder)
    assertThat(json).isEqualTo("{\"file\":null}")

    val restored = gson.fromJson(json, FileHolder::class.java)
    assertThat(restored.file).isNull()
  }

  @Test
  fun `round trips nested object containing File`() {
    val holder = FileHolder(File("relative/path/file.txt"))
    val json = gson.toJson(holder)
    val restored = gson.fromJson(json, FileHolder::class.java)
    assertThat(restored.file).isEqualTo(File("relative/path/file.txt"))
  }
}
