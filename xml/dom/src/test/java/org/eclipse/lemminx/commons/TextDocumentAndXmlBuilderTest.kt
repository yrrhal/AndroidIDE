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

package org.eclipse.lemminx.commons

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.models.Position
import org.eclipse.lemminx.dom.builder.BaseXmlFormattingOptions
import org.eclipse.lemminx.dom.builder.IndentedXmlBuilder
import org.junit.Assert.assertThrows
import org.junit.Test

class TextDocumentAndXmlBuilderTest {

  @Test
  fun `TextDocument maps offsets and positions across lines`() {
    val content = "line0\nline1\r\nline2"
    val doc = TextDocument(content, "file:///sample.xml")

    assertThat(doc.lineText(0)).isEqualTo("line0")
    assertThat(doc.lineText(1)).isEqualTo("line1")
    assertThat(doc.lineText(2)).isEqualTo("line2")
    assertThat(doc.lineDelimiter(0)).isEqualTo("\n")
    assertThat(doc.lineDelimiter(1)).isEqualTo("\r\n")

    val pos = doc.positionAt(content.indexOf("line2"))
    assertThat(pos).isEqualTo(Position(2, 0))
    assertThat(doc.offsetAt(Position(1, 3))).isEqualTo(content.indexOf("e1"))
  }

  @Test
  fun `TextDocument throws BadLocationException for out of range offset`() {
    val doc = TextDocument("abc", "file:///tiny.xml")
    assertThrows(BadLocationException::class.java) { doc.positionAt(-1) }
    assertThrows(BadLocationException::class.java) { doc.positionAt(100) }
  }

  @Test
  fun `IndentedXmlBuilder formats nested elements with attributes`() {
    val builder = IndentedXmlBuilder(true, "", "\n", BaseXmlFormattingOptions())
    builder.startElement(null, "resources", false)
    builder.closeStartElement()
    builder.startElement(null, "string", false)
    builder.addSingleAttribute("name", "app_name", true)
    builder.closeStartElement()
    builder.addContent("AndroidIDE")
    builder.endElement(null, "string", true)
    builder.endElement(null, "resources", true)

    val output = builder.toString()
    assertThat(output).contains("<resources>")
    assertThat(output).contains("name=\"app_name\"")
    assertThat(output).contains("AndroidIDE")
    assertThat(output).contains("</string>")
    assertThat(output).contains("</resources>")
  }
}
