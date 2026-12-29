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

package com.itsaky.androidide.editor.language

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.lsp.api.ILanguageClient
import com.itsaky.androidide.lsp.api.ILanguageServer
import com.itsaky.androidide.lsp.api.IServerSettings
import com.itsaky.androidide.lsp.java.models.JavaServerSettings
import com.itsaky.androidide.lsp.java.providers.CodeFormatProvider as JavaCodeFormatProvider
import com.itsaky.androidide.lsp.models.CodeFormatResult
import com.itsaky.androidide.lsp.models.CompletionParams
import com.itsaky.androidide.lsp.models.CompletionResult
import com.itsaky.androidide.lsp.models.DefinitionParams
import com.itsaky.androidide.lsp.models.DefinitionResult
import com.itsaky.androidide.lsp.models.DiagnosticResult
import com.itsaky.androidide.lsp.models.ExpandSelectionParams
import com.itsaky.androidide.lsp.models.FormatCodeParams
import com.itsaky.androidide.lsp.models.IndexedTextEdit
import com.itsaky.androidide.lsp.models.ReferenceParams
import com.itsaky.androidide.lsp.models.ReferenceResult
import com.itsaky.androidide.lsp.models.SignatureHelp
import com.itsaky.androidide.lsp.models.SignatureHelpParams
import com.itsaky.androidide.lsp.models.TextEdit
import com.itsaky.androidide.lsp.xml.providers.format.XMLFormatterDocument
import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.projects.IWorkspace
import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.text.TextRange
import java.nio.file.Path
import org.junit.Test

class LSPFormatterTest {

  @Test
  fun `whole-file formatAsync passes Range NONE to language server`() {
    var capturedParams: FormatCodeParams? = null
    val server = FakeLanguageServer { params ->
      capturedParams = params
      CodeFormatResult.NONE
    }

    val content = Content("class A {\n  int x = 1;\n}")
    val cursor = CharPosition(1, 4).apply { index = content.getCharIndex(1, 4) }
    val formatter = LSPFormatter(server)

    val resultCursor = formatter.formatAsync(content, TextRange(cursor, cursor))

    assertThat(capturedParams).isNotNull()
    assertThat(capturedParams!!.range).isEqualTo(Range.NONE)
    assertThat(resultCursor.start.line).isEqualTo(1)
    assertThat(resultCursor.start.column).isEqualTo(4)
    assertThat(resultCursor.start.index).isEqualTo(content.getCharIndex(1, 4))
  }

  @Test
  fun `indexed edits in ascending order with length changes are applied in reverse order`() {
    val content = Content("int a=1;int b=2;int c=3;")
    val edits = mutableListOf(
      IndexedTextEdit(5, 6, " = "),
      IndexedTextEdit(8, 8, "\n"),
      IndexedTextEdit(13, 14, " = "),
      IndexedTextEdit(16, 16, "\n"),
      IndexedTextEdit(21, 22, " = ")
    )
    val server = FakeLanguageServer {
      CodeFormatResult(isIndexed = true, indexedTextEdits = edits)
    }

    val cursor = CharPosition(0, 0).apply { index = 0 }
    LSPFormatter(server).formatAsync(content, TextRange(cursor, cursor))

    assertThat(content.toString()).isEqualTo("int a = 1;\nint b = 2;\nint c = 3;")
  }

  @Test
  fun `line-column edits in ascending order with length changes are applied in reverse order`() {
    val content = Content("a=1;b=2;\nc=3;")
    val edits = mutableListOf(
      TextEdit(Range(Position(0, 1), Position(0, 2)), " = "),
      TextEdit(Range(Position(0, 5), Position(0, 6)), " = "),
      TextEdit(Range(Position(1, 1), Position(1, 2)), " = ")
    )
    val server = FakeLanguageServer {
      CodeFormatResult(isIndexed = false, edits = edits)
    }

    val cursor = CharPosition(0, 0).apply { index = 0 }
    LSPFormatter(server).formatAsync(content, TextRange(cursor, cursor))

    assertThat(content.toString()).isEqualTo("a = 1;b = 2;\nc = 3;")
  }

  @Test
  fun `cursor is clamped to new lineCount and columnCount with recomputed index`() {
    val content = Content("line0\nline1\nline2 with long text\nline3")
    val server = FakeLanguageServer { params ->
      CodeFormatResult.forWholeContent(params!!.content, "short\nend")
    }

    val startCursor = CharPosition(3, 15).apply { index = 35 }
    val endCursor = CharPosition(3, 15).apply { index = 35 }
    val resultCursor = LSPFormatter(server).formatAsync(content, TextRange(startCursor, endCursor))

    assertThat(content.toString()).isEqualTo("short\nend")
    assertThat(resultCursor.start.line).isEqualTo(1)
    assertThat(resultCursor.start.column).isEqualTo(3)
    assertThat(resultCursor.start.index).isEqualTo(content.getCharIndex(1, 3))
    assertThat(resultCursor.end.line).isEqualTo(resultCursor.start.line)
    assertThat(resultCursor.end.column).isEqualTo(resultCursor.start.column)
    assertThat(resultCursor.end.index).isEqualTo(resultCursor.start.index)
  }

  @Test
  fun `cursor index is recomputed when earlier lines change length`() {
    val content = Content("a\nhello")
    val server = FakeLanguageServer { params ->
      CodeFormatResult.forWholeContent(params!!.content, "much longer first line\nhello")
    }

    val cursor = CharPosition(1, 3).apply { index = content.getCharIndex(1, 3) }
    val resultCursor = LSPFormatter(server).formatAsync(content, TextRange(cursor, cursor))

    assertThat(resultCursor.start.line).isEqualTo(1)
    assertThat(resultCursor.start.column).isEqualTo(3)
    assertThat(resultCursor.start.index).isEqualTo(content.getCharIndex(1, 3))
  }

  @Test
  fun `empty document clamps cursor to line 0 column 0 index 0`() {
    val content = Content("")
    val server = FakeLanguageServer { CodeFormatResult.NONE }

    val outOfBoundsCursor = CharPosition(5, 10).apply { index = 99 }
    val resultCursor =
      LSPFormatter(server).formatAsync(content, TextRange(outOfBoundsCursor, outOfBoundsCursor))

    assertThat(resultCursor.start.line).isEqualTo(0)
    assertThat(resultCursor.start.column).isEqualTo(0)
    assertThat(resultCursor.start.index).isEqualTo(0)
  }

  @Test
  fun `document emptied by formatting clamps cursor to line 0 column 0 index 0`() {
    val content = Content("   \n   ")
    val server = FakeLanguageServer { params ->
      CodeFormatResult.forWholeContent(params!!.content, "")
    }

    val cursor = CharPosition(1, 2).apply { index = 6 }
    val resultCursor = LSPFormatter(server).formatAsync(content, TextRange(cursor, cursor))

    assertThat(content.toString()).isEmpty()
    assertThat(resultCursor.start.line).isEqualTo(0)
    assertThat(resultCursor.start.column).isEqualTo(0)
    assertThat(resultCursor.start.index).isEqualTo(0)
  }

  @Test
  fun `xml formatter treats null and Range NONE as full document formatting`() {
    val rangeNoneCopy =
      Range(
        Position(Position.NONE.line, Position.NONE.column),
        Position(Position.NONE.line, Position.NONE.column)
      )
    val concreteRange = Range(Position(0, 0), Position(0, 10))

    assertThat(XMLFormatterDocument.isRangeFormatting(null)).isFalse()
    assertThat(XMLFormatterDocument.isRangeFormatting(Range.NONE)).isFalse()
    assertThat(XMLFormatterDocument.isRangeFormatting(rangeNoneCopy)).isFalse()
    assertThat(XMLFormatterDocument.isRangeFormatting(concreteRange)).isTrue()
  }

  @Test
  fun `java whole-file formatting via LSPFormatter formats cleanly without corruption`() {
    val javaProvider = JavaCodeFormatProvider(JavaServerSettings.getInstance())
    val server = FakeLanguageServer { params -> javaProvider.format(params) }
    val content = Content("public class Foo{int a=1;int b=2;void bar(){System.out.println(a+b);}}")
    val cursor = CharPosition(0, 70).apply { index = 70 }

    val resultCursor = LSPFormatter(server).formatAsync(content, TextRange(cursor, cursor))

    assertThat(content.toString()).contains("public class Foo {\n")
    assertThat(content.toString()).contains("int a = 1;")
    assertThat(content.toString()).contains("int b = 2;")
    assertThat(resultCursor.start.line).isEqualTo(0)
    assertThat(resultCursor.start.column).isEqualTo(content.getColumnCount(0))
    assertThat(resultCursor.start.index).isEqualTo(content.getCharIndex(0, resultCursor.start.column))
  }

  @Test
  fun `java syntax error does not throw out of formatAsync`() {
    val javaProvider = JavaCodeFormatProvider(JavaServerSettings.getInstance())
    val server = FakeLanguageServer { params -> javaProvider.format(params) }
    val invalidJava = "public class Broken { void foo( {"
    val content = Content(invalidJava)
    val cursor = CharPosition(0, 5).apply { index = 5 }

    val resultCursor = LSPFormatter(server).formatAsync(content, TextRange(cursor, cursor))

    assertThat(content.toString()).isEqualTo(invalidJava)
    assertThat(resultCursor.start.line).isEqualTo(0)
    assertThat(resultCursor.start.column).isEqualTo(5)
    assertThat(resultCursor.start.index).isEqualTo(5)
  }

  private class FakeLanguageServer(
    private val onFormat: (FormatCodeParams?) -> CodeFormatResult
  ) : ILanguageServer {
    override val serverId: String = "test.lsp"
    override val client: ILanguageClient? = null
    override fun shutdown() {}
    override fun connectClient(client: ILanguageClient?) {}
    override fun applySettings(settings: IServerSettings?) {}
    override fun setupWorkspace(workspace: IWorkspace) {}
    override fun complete(params: CompletionParams?): CompletionResult = CompletionResult.EMPTY
    override suspend fun findReferences(params: ReferenceParams): ReferenceResult =
      ReferenceResult(emptyList())
    override suspend fun findDefinition(params: DefinitionParams): DefinitionResult =
      DefinitionResult(emptyList())
    override suspend fun expandSelection(params: ExpandSelectionParams): Range = params.selection
    override suspend fun signatureHelp(params: SignatureHelpParams): SignatureHelp =
      SignatureHelp(emptyList(), -1, -1)
    override suspend fun analyze(file: Path): DiagnosticResult = DiagnosticResult.NO_UPDATE
    override fun formatCode(params: FormatCodeParams?): CodeFormatResult = onFormat(params)
  }
}
