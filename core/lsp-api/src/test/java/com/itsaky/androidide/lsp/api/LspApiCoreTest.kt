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

package com.itsaky.androidide.lsp.api

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.lsp.internal.model.CachedCompletion
import com.itsaky.androidide.lsp.models.CompletionParams
import com.itsaky.androidide.lsp.models.CompletionResult
import com.itsaky.androidide.lsp.models.DiagnosticItem
import com.itsaky.androidide.lsp.models.DiagnosticSeverity
import com.itsaky.androidide.lsp.snippets.DefaultSnippet
import com.itsaky.androidide.lsp.snippets.SnippetParser
import com.itsaky.androidide.lsp.util.DiagnosticUtil
import com.itsaky.androidide.lsp.util.StringUtils
import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.progress.ICancelChecker
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.nio.file.Files
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LspApiCoreTest {

  @Test
  fun `DefaultLanguageServerRegistry registers, connects client, unregisters, and destroys servers`() {
    val registry = DefaultLanguageServerRegistry()
    val server = mockk<ILanguageServer>(relaxed = true) { every { serverId } returns "java-lsp" }
    val duplicate = mockk<ILanguageServer>(relaxed = true) { every { serverId } returns "java-lsp" }
    val client = mockk<ILanguageClient>(relaxed = true)

    registry.register(server)
    registry.register(duplicate)
    assertThat(registry.getServer("java-lsp")).isSameInstanceAs(server)

    registry.connectClient(client)
    verify(exactly = 1) { server.connectClient(client) }

    registry.unregister("java-lsp")
    assertThat(registry.getServer("java-lsp")).isNull()
    assertThrows(IllegalStateException::class.java) { registry.unregister("java-lsp") }

    registry.register(server)
    registry.destroy()
    verify(exactly = 1) { server.shutdown() }
    assertThat(registry.getServer("java-lsp")).isNull()
  }

  @Test
  fun `CachedCompletion validates file, line, column delta, and prefix compatibility`() {
    val tempFile = Files.createTempFile("CachedCompletionTest", ".java")
    val otherFile = Files.createTempFile("CachedCompletionOther", ".java")
    try {
      val initialParams =
        CompletionParams(Position(5, 10), tempFile, ICancelChecker.CANCELLED).apply {
          prefix = "Sys"
        }
      val cached = CachedCompletion.cache(initialParams, CompletionResult.EMPTY)

      val extended =
        CompletionParams(Position(5, 13), tempFile, ICancelChecker.CANCELLED).apply {
          prefix = "System"
        }
      assertThat(cached.canUseCache(extended)).isTrue()

      val withDot =
        CompletionParams(Position(5, 14), tempFile, ICancelChecker.CANCELLED).apply {
          prefix = "System."
        }
      assertThat(cached.canUseCache(withDot)).isFalse()

      val differentLine =
        CompletionParams(Position(6, 13), tempFile, ICancelChecker.CANCELLED).apply {
          prefix = "System"
        }
      assertThat(cached.canUseCache(differentLine)).isFalse()

      val differentFile =
        CompletionParams(Position(5, 13), otherFile, ICancelChecker.CANCELLED).apply {
          prefix = "System"
        }
      assertThat(cached.canUseCache(differentFile)).isFalse()
    } finally {
      Files.deleteIfExists(tempFile)
      Files.deleteIfExists(otherFile)
    }
  }

  @Test
  fun `DiagnosticUtil, StringUtils, and SnippetParser handle core LSP utility operations`() {
    val d1 =
      DiagnosticItem(
        message = "err1",
        code = "e1",
        range = Range(Position(1, 0), Position(1, 5)),
        source = "javac",
        severity = DiagnosticSeverity.ERROR,
      )
    val d2 =
      DiagnosticItem(
        message = "err2",
        code = "e2",
        range = Range(Position(3, 2), Position(3, 8)),
        source = "javac",
        severity = DiagnosticSeverity.WARNING,
      )
    val diagnostics = listOf(d1, d2)

    assertThat(DiagnosticUtil.binarySearchDiagnosticPosition(diagnostics, 1, 2)).isEqualTo(0)
    assertThat(DiagnosticUtil.binarySearchDiagnosticPosition(diagnostics, 3, 5)).isEqualTo(1)
    assertThat(DiagnosticUtil.binarySearchDiagnosticPosition(diagnostics, 2, 0)).isEqualTo(-1)

    assertThat(StringUtils.matchesPartialName("StringBuilder", "Str")).isTrue()
    assertThat(StringUtils.matchesPartialName("StringBuilder", "str")).isFalse()
    assertThat(StringUtils.matchesPartialName("StringBuilder", "str", true)).isTrue()
    assertThat(StringUtils.matchesFuzzy("MainActivity", "Main")).isTrue()

    assertThat(SnippetParser.assetsPath("java", "class"))
      .isEqualTo("data/editor/java/snippets.class.json")
    val snippet = DefaultSnippet("sout", "Print to stdout", arrayOf("System.out.println(\$0);"))
    assertThat(snippet.prefix).isEqualTo("sout")
    assertThat(snippet.description).isEqualTo("Print to stdout")
  }
}
