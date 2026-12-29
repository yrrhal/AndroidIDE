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

package com.itsaky.androidide.lsp.models

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.progress.ICancelChecker
import java.nio.file.Paths
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LspModelsTest {

  @Test
  fun `CompletionParams validates required prefix and contents`() {
    val params =
      CompletionParams(Position(1, 5), Paths.get("/tmp/Test.java"), ICancelChecker.CANCELLED)

    assertThrows(IllegalArgumentException::class.java) { params.requirePrefix() }
    assertThrows(IllegalArgumentException::class.java) { params.requireContents() }

    params.prefix = "Sys"
    params.content = "class Test { Sys }"
    assertThat(params.requirePrefix()).isEqualTo("Sys")
    assertThat(params.requireContents().toString()).isEqualTo("class Test { Sys }")
  }

  @Test
  fun `CompletionResult sorts by match level then sort text and trims to MAX_ITEMS`() {
    val low =
      CompletionItem().apply {
        ideLabel = "alpha"
        ideSortText = "01"
        matchLevel = MatchLevel.PARTIAL_MATCH
      }
    val exact =
      CompletionItem().apply {
        ideLabel = "zebra"
        ideSortText = "99"
        matchLevel = MatchLevel.CASE_SENSITIVE_EQUAL
      }
    val prefix =
      CompletionItem().apply {
        ideLabel = "beta"
        ideSortText = "02"
        matchLevel = MatchLevel.CASE_SENSITIVE_PREFIX
      }

    val result = CompletionResult(listOf(low, prefix, exact))
    assertThat(result.items.map { it.ideLabel }).containsExactly("zebra", "beta", "alpha").inOrder()
    assertThat(result.isIncomplete).isFalse()

    val filtered = CompletionResult.mapAndFilter(result, "z")
    assertThat(filtered.items.map { it.ideLabel }).containsExactly("zebra")

    val many =
      (1..60).map { i ->
        CompletionItem().apply {
          ideLabel = "item$i"
          ideSortText = "item$i"
          matchLevel = MatchLevel.CASE_SENSITIVE_PREFIX
        }
      }
    val trimmed = CompletionResult(many)
    assertThat(trimmed.items).hasSize(CompletionResult.MAX_ITEMS)
    assertThat(trimmed.isIncomplete).isTrue()
  }

  @Test
  fun `DiagnosticItem and DiagnosticResult preserve range, severity, and message`() {
    val range = Range(Position(2, 4), Position(2, 12))
    val item =
      DiagnosticItem(
        message = "Cannot resolve symbol",
        code = "unresolved",
        range = range,
        source = "javac",
        severity = DiagnosticSeverity.ERROR,
      )
    val result = DiagnosticResult(Paths.get("/tmp/Main.java"), listOf(item))

    assertThat(result.file).isEqualTo(Paths.get("/tmp/Main.java"))
    assertThat(result.diagnostics).containsExactly(item)
    assertThat(item.severity).isEqualTo(DiagnosticSeverity.ERROR)
    assertThat(item.range).isEqualTo(range)
  }
}
