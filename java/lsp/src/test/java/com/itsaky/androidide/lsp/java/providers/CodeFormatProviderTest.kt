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

package com.itsaky.androidide.lsp.java.providers

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.lsp.java.models.JavaServerSettings
import com.itsaky.androidide.lsp.models.CodeFormatResult
import com.itsaky.androidide.lsp.models.FormatCodeParams
import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import org.junit.Test

class CodeFormatProviderTest {

  private val provider = CodeFormatProvider(JavaServerSettings.getInstance())

  @Test
  fun `whole-file formatting with Range NONE formats full source`() {
    val unformatted = "public class Foo{int a=1;int b=2;void bar(){System.out.println(a+b);}}"
    val result = provider.format(FormatCodeParams(unformatted, Range.NONE))

    assertThat(result.isIndexed).isTrue()
    assertThat(result.indexedTextEdits).hasSize(1)

    val edit = result.indexedTextEdits.single()
    assertThat(edit.start).isEqualTo(0)
    assertThat(edit.end).isEqualTo(unformatted.length)
    assertThat(edit.newText.toString()).contains("public class Foo {\n")
    assertThat(edit.newText.toString()).contains("int a = 1;")
    assertThat(edit.newText.toString()).contains("int b = 2;")
  }

  @Test
  fun `whole-file formatting recognizes value-equal copy of Range NONE`() {
    val unformatted = "public class Foo{int x=1;}"
    val rangeNoneCopy = Range(Position(Position.NONE.line, Position.NONE.column), Position(Position.NONE.line, Position.NONE.column))
    assertThat(rangeNoneCopy).isNotSameInstanceAs(Range.NONE)
    assertThat(rangeNoneCopy).isEqualTo(Range.NONE)

    val result = provider.format(FormatCodeParams(unformatted, rangeNoneCopy))

    assertThat(result.isIndexed).isTrue()
    assertThat(result.indexedTextEdits).hasSize(1)
    assertThat(result.indexedTextEdits.single().start).isEqualTo(0)
    assertThat(result.indexedTextEdits.single().end).isEqualTo(unformatted.length)
    assertThat(result.indexedTextEdits.single().newText.toString()).contains("int x = 1;")
  }

  @Test
  fun `ranged formatting returns indexed edits for requested range`() {
    val unformatted = "public class Foo {\n  int a=1;\n  int b=2;\n}\n"
    val startIdx = unformatted.indexOf("int a=1;")
    val endIdx = startIdx + "int a=1;".length
    val range = Range(Position(1, 2, startIdx), Position(1, 10, endIdx))

    val result = provider.format(FormatCodeParams(unformatted, range))

    assertThat(result.isIndexed).isTrue()
    assertThat(result.indexedTextEdits).isNotEmpty()
  }

  @Test
  fun `syntax error with Range NONE returns unchanged content without throwing`() {
    val broken = "public class Broken { void foo( {"
    val result = provider.format(FormatCodeParams(broken, Range.NONE))

    assertThat(result.isIndexed).isTrue()
    assertThat(result.indexedTextEdits).hasSize(1)
    assertThat(result.indexedTextEdits.single().newText.toString()).isEqualTo(broken)
  }

  @Test
  fun `syntax error with specific range returns CodeFormatResult NONE without throwing`() {
    val broken = "public class Broken { void foo( {"
    val range = Range(Position(0, 0, 0), Position(0, broken.length, broken.length))
    val result = provider.format(FormatCodeParams(broken, range))

    assertThat(result).isEqualTo(CodeFormatResult.NONE)
  }
}
