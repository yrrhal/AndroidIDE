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

package com.itsaky.androidide.builder.model

import com.android.build.gradle.options.parseBoolean
import com.android.builder.model.v2.ide.LibraryType
import com.android.builder.model.v2.ide.SyncIssue
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import org.junit.Assert.assertThrows
import org.junit.Test

class BuilderModelDefaultsTest {

  @Test
  fun `DefaultLibrary and DefaultSyncIssue support mutation and serialization`() {
    val lib =
      DefaultLibrary().apply {
        key = "com.example:lib:1.0"
        type = LibraryType.JAVA_LIBRARY
        artifact = File("/tmp/lib-1.0.jar")
        dependencies.add("org.jetbrains.kotlin:kotlin-stdlib:1.9.24")
        packageName = "com.example.lib"
        lookupPackage = false
      }

    val restoredLib = serializeRoundTrip(lib)
    assertThat(restoredLib.key).isEqualTo("com.example:lib:1.0")
    assertThat(restoredLib.type).isEqualTo(LibraryType.JAVA_LIBRARY)
    assertThat(restoredLib.artifact).isEqualTo(File("/tmp/lib-1.0.jar"))
    assertThat(restoredLib.dependencies)
      .containsExactly("org.jetbrains.kotlin:kotlin-stdlib:1.9.24")
    assertThat(restoredLib.packageName).isEqualTo("com.example.lib")
    assertThat(restoredLib.lookupPackage).isFalse()

    val issue =
      DefaultSyncIssue(
        data = "missing-sdk",
        message = "SDK not found",
        multiLineMessage = listOf("Line 1", "Line 2"),
        severity = SyncIssue.SEVERITY_ERROR,
        type = SyncIssue.TYPE_UNRESOLVED_DEPENDENCY,
      )
    val restoredIssue = serializeRoundTrip(issue)
    assertThat(restoredIssue).isEqualTo(issue)
  }

  @Test
  fun `DefaultJavaCompileOptions and DefaultViewBindingOptions retain configured flags`() {
    val javaOpts =
      DefaultJavaCompileOptions().apply {
        encoding = "UTF-8"
        sourceCompatibility = "17"
        targetCompatibility = "17"
        isCoreLibraryDesugaringEnabled = true
      }
    assertThat(javaOpts.encoding).isEqualTo("UTF-8")
    assertThat(javaOpts.sourceCompatibility).isEqualTo("17")
    assertThat(javaOpts.targetCompatibility).isEqualTo("17")
    assertThat(javaOpts.isCoreLibraryDesugaringEnabled).isTrue()

    val vbOpts = DefaultViewBindingOptions().apply { isEnabled = true }
    assertThat(vbOpts.isEnabled).isTrue()
  }

  @Test
  fun `OptionParsers parseBoolean handles booleans, strings, numbers, and rejects invalid input`() {
    assertThat(parseBoolean("flag", true)).isTrue()
    assertThat(parseBoolean("flag", false)).isFalse()
    assertThat(parseBoolean("flag", "TRUE")).isTrue()
    assertThat(parseBoolean("flag", "false")).isFalse()
    assertThat(parseBoolean("flag", 1)).isTrue()
    assertThat(parseBoolean("flag", 0)).isFalse()

    assertThrows(IllegalArgumentException::class.java) { parseBoolean("flag", "yes") }
    assertThrows(IllegalArgumentException::class.java) { parseBoolean("flag", 2) }
    assertThrows(IllegalArgumentException::class.java) { parseBoolean("flag", Any()) }
  }

  @Suppress("UNCHECKED_CAST")
  private fun <T> serializeRoundTrip(value: T): T {
    val out = ByteArrayOutputStream()
    ObjectOutputStream(out).use { it.writeObject(value) }
    return ObjectInputStream(ByteArrayInputStream(out.toByteArray())).use { it.readObject() as T }
  }
}
