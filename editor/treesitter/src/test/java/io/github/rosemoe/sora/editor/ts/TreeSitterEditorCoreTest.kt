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

package io.github.rosemoe.sora.editor.ts

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.treesitter.TSQuery
import com.itsaky.androidide.treesitter.TSQueryMatch
import com.itsaky.androidide.treesitter.TSQueryPredicateStep
import io.github.rosemoe.sora.editor.ts.predicate.PredicateResult
import io.github.rosemoe.sora.editor.ts.predicate.TsClientPredicateStep
import io.github.rosemoe.sora.editor.ts.predicate.TsSyntheticCapture
import io.github.rosemoe.sora.editor.ts.predicate.TsSyntheticCaptureContainer
import io.github.rosemoe.sora.editor.ts.predicate.builtin.SetCapturePredicate
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertThrows
import org.junit.Test

class TreeSitterEditorCoreTest {

  @Test
  fun `TsTheme resolves longest matching scope, fallback, and cache invalidation`() {
    val query = mockk<TSQuery>()
    every { query.getCaptureNameForId(0) } returns "variable.builtin.this"
    every { query.getCaptureNameForId(1) } returns "variable.parameter"
    every { query.getCaptureNameForId(2) } returns "comment.line"

    val theme =
      tsTheme(query) {
        100L applyTo "variable"
        200L applyTo "variable.builtin"
        300L applyTo arrayOf("keyword", "operator")
        50L applyTo ""
      }

    assertThat(theme.resolveStyleForPattern(0)).isEqualTo(200L)
    assertThat(theme.resolveStyleForPattern(1)).isEqualTo(100L)
    assertThat(theme.resolveStyleForPattern(2)).isEqualTo(50L)

    theme.eraseStyleRule("variable.builtin")
    assertThat(theme.resolveStyleForPattern(0)).isEqualTo(100L)
  }

  @Test
  fun `LocalsCaptureSpec classifies standard tree-sitter locals captures`() {
    val spec = LocalsCaptureSpec.DEFAULT
    assertThat(spec.isDefinitionValueCapture("local.definition-value")).isTrue()
    assertThat(spec.isDefinitionCapture("local.definition")).isTrue()
    assertThat(spec.isReferenceCapture("local.reference")).isTrue()
    assertThat(spec.isScopeCapture("local.scope")).isTrue()
    assertThat(spec.isMembersScopeCapture("local.scope.members")).isTrue()
    assertThat(spec.isScopeCapture("local.unknown")).isFalse()
  }

  @Test
  fun `TsSyntheticCaptureContainer validates entries and respects immutability`() {
    val container = TsSyntheticCaptureContainer()
    assertThrows(IllegalArgumentException::class.java) {
      container.addSyntheticCapture(TsSyntheticCapture("injection.language", null, null))
    }

    val capture = TsSyntheticCapture("injection.language", captureText = "xml")
    container.addSyntheticCapture(capture)
    assertThat(container.size).isEqualTo(1)
    assertThat(container[0]).isEqualTo(capture)
    container.clear()
    assertThat(container.size).isEqualTo(0)

    TsSyntheticCaptureContainer.EMPTY_IMMUTABLE_CONTAINER.addSyntheticCapture(capture)
    assertThat(TsSyntheticCaptureContainer.EMPTY_IMMUTABLE_CONTAINER.size).isEqualTo(0)
  }

  @Test
  fun `SetCapturePredicate adds synthetic capture for set! literal predicate`() {
    val query = mockk<TSQuery>()
    val match = mockk<TSQueryMatch>()
    val container = TsSyntheticCaptureContainer()

    val steps =
      listOf(
        TsClientPredicateStep(TSQueryPredicateStep.Type.String, "set!"),
        TsClientPredicateStep(TSQueryPredicateStep.Type.Capture, "injection.language"),
        TsClientPredicateStep(TSQueryPredicateStep.Type.String, "java"),
        TsClientPredicateStep(TSQueryPredicateStep.Type.Done, ""),
      )

    val result = SetCapturePredicate.doPredicate(query, "class A {}", match, steps, container)
    assertThat(result).isEqualTo(PredicateResult.UNHANDLED)
    assertThat(container.size).isEqualTo(1)
    assertThat(container[0].captureName).isEqualTo("injection.language")
    assertThat(container[0].captureText).isEqualTo("java")
  }
}
