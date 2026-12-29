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

package com.itsaky.androidide.lsp

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.lsp.models.DiagnosticItem
import com.itsaky.androidide.lsp.models.DiagnosticSeverity
import com.itsaky.androidide.models.FileExtension
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.resources.R
import org.junit.Test
import java.io.File

class DiagnosticsCoordinatorTest {

  private fun diagnostic(line: Int, message: String, source: String = "javac"): DiagnosticItem {
    return DiagnosticItem(
      message = message,
      code = "code.$line",
      range = Range.pointRange(line, 0),
      source = source,
      severity = DiagnosticSeverity.ERROR
    )
  }

  @Test
  fun `LSP updates do not erase build diagnostics for Kotlin, XML, or Gradle files`() {
    val coordinator = DiagnosticsCoordinator()
    val javaFile = File("/project/app/src/main/java/Main.java")
    val kotlinFile = File("/project/app/src/main/java/App.kt")
    val xmlFile = File("/project/app/src/main/res/layout/activity_main.xml")
    val gradleFile = File("/project/app/build.gradle.kts")

    coordinator.addBuildDiagnostic(kotlinFile, diagnostic(10, "Line 11: Unresolved reference", "kotlinc"))
    coordinator.addBuildDiagnostic(xmlFile, diagnostic(4, "Line 5: resource not found", "aapt2"))
    coordinator.addBuildDiagnostic(gradleFile, diagnostic(12, "Line 13: Gradle script error", "gradle"))

    // Simulate live Java LSP publishing diagnostics, then clearing them
    coordinator.updateLspDiagnostics(javaFile, listOf(diagnostic(2, "Missing semicolon", "java-lsp")))
    assertThat(coordinator.getMergedDiagnostics().keys)
      .containsExactly(javaFile, kotlinFile, xmlFile, gradleFile)

    coordinator.updateLspDiagnostics(javaFile, emptyList())
    assertThat(coordinator.isEmpty()).isFalse()
    assertThat(coordinator.getMergedDiagnostics().keys)
      .containsExactly(kotlinFile, xmlFile, gradleFile)
  }

  @Test
  fun `clearing build diagnostics preserves live Java LSP diagnostics`() {
    val coordinator = DiagnosticsCoordinator()
    val javaFile = File("/project/app/src/main/java/Main.java")
    val kotlinFile = File("/project/app/src/main/java/App.kt")

    val lspDiag = diagnostic(1, "Cannot resolve symbol", "java-lsp")
    coordinator.updateLspDiagnostics(javaFile, listOf(lspDiag))
    coordinator.addBuildDiagnostic(kotlinFile, diagnostic(5, "Line 6: Unresolved reference", "kotlinc"))

    assertThat(coordinator.clearBuildDiagnostics()).isTrue()
    assertThat(coordinator.isEmpty()).isFalse()

    val merged = coordinator.getMergedDiagnostics()
    assertThat(merged.keys).containsExactly(javaFile)
    assertThat(merged[javaFile]).containsExactly(lspDiag)
  }

  @Test
  fun `caps build diagnostics per file at MAX_DIAGNOSTIC_ITEMS_PER_FILE and deduplicates`() {
    val cap = IDELanguageClientImpl.MAX_DIAGNOSTIC_ITEMS_PER_FILE
    val coordinator = DiagnosticsCoordinator(cap)
    val kotlinFile = File("/project/app/src/main/java/App.kt")

    // Duplicate item should be rejected
    val dup = diagnostic(1, "Line 2: Duplicate error", "kotlinc")
    assertThat(coordinator.addBuildDiagnostic(kotlinFile, dup)).isTrue()
    assertThat(coordinator.addBuildDiagnostic(kotlinFile, dup)).isFalse()

    // Add more than cap items
    for (i in 2..(cap + 10)) {
      coordinator.addBuildDiagnostic(kotlinFile, diagnostic(i, "Line ${i + 1}: Error $i", "kotlinc"))
    }

    val items = coordinator.getMergedDiagnostics()[kotlinFile]!!
    assertThat(items).hasSize(cap)
  }

  @Test
  fun `selects file-type icon per file extension`() {
    assertThat(FileExtension.Factory.forExtension("java").icon).isEqualTo(R.drawable.ic_language_java)
    assertThat(FileExtension.Factory.forExtension("kt").icon).isEqualTo(R.drawable.ic_language_kotlin)
    assertThat(FileExtension.Factory.forExtension("kts").icon).isEqualTo(R.drawable.ic_language_kts)
    assertThat(FileExtension.Factory.forExtension("xml").icon).isEqualTo(R.drawable.ic_language_xml)
    assertThat(FileExtension.Factory.forExtension("gradle").icon).isEqualTo(R.drawable.ic_gradle)
  }
}
