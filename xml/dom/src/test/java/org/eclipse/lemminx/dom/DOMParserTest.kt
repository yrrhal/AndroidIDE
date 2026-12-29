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

package org.eclipse.lemminx.dom

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DOMParserTest {

  private val parser = DOMParser.getInstance()

  @Test
  fun `parse valid layout XML extracts root, attributes, children, and text`() {
    val xml =
      """
      <?xml version="1.0" encoding="utf-8"?>
      <!-- Root container -->
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
          android:orientation="vertical"
          android:layout_width="match_parent">
          <TextView android:id="@+id/title" android:text="Hello"/>
          <note><![CDATA[raw <text> & data]]></note>
      </LinearLayout>
      """
        .trimIndent()

    val doc = parser.parse(xml, "file:///layout.xml", null)

    val root = doc.documentElement
    assertThat(root).isNotNull()
    assertThat(root.tagName).isEqualTo("LinearLayout")
    assertThat(root.isClosed).isTrue()
    assertThat(root.getAttribute("xmlns:android"))
      .isEqualTo("http://schemas.android.com/apk/res/android")
    assertThat(root.getAttribute("android:orientation")).isEqualTo("vertical")
    assertThat(root.getAttribute("android:layout_width")).isEqualTo("match_parent")

    val textView =
      root.children.first { it is DOMElement && it.tagName == "TextView" } as DOMElement
    assertThat(textView.isSelfClosed).isTrue()
    assertThat(textView.getAttribute("android:id")).isEqualTo("@+id/title")
    assertThat(textView.getAttribute("android:text")).isEqualTo("Hello")

    val note = root.children.first { it is DOMElement && it.tagName == "note" } as DOMElement
    val cdata = note.firstChild
    assertThat(cdata).isInstanceOf(DOMCDATASection::class.java)
    assertThat((cdata as DOMCDATASection).data).isEqualTo("raw <text> & data")
  }

  @Test
  fun `tolerant parser handles unclosed tags and preserves offsets`() {
    val xml = "<root><child attr=\"val\"><leaf/></root>"
    val doc = parser.parse(xml, "file:///broken.xml", null)

    val root = doc.documentElement
    assertThat(root).isNotNull()
    assertThat(root.tagName).isEqualTo("root")
    assertThat(root.isClosed).isTrue()

    val child = root.firstChild as DOMElement
    assertThat(child.tagName).isEqualTo("child")
    assertThat(child.isClosed).isFalse()
    assertThat(child.getAttribute("attr")).isEqualTo("val")

    val leaf = child.firstChild as DOMElement
    assertThat(leaf.tagName).isEqualTo("leaf")
    assertThat(leaf.isSelfClosed).isTrue()
    assertThat(doc.findNodeAt(xml.indexOf("leaf"))).isSameInstanceAs(leaf)
  }

  @Test
  fun `findNodeAt and findAttrAt locate nodes accurately by offset`() {
    val xml = "<manifest package=\"com.example.app\"><application/></manifest>"
    val doc = parser.parse(xml, "file:///AndroidManifest.xml", null)

    val attrOffset = xml.indexOf("com.example.app")
    val attr = doc.findAttrAt(attrOffset)
    assertThat(attr).isNotNull()
    assertThat(attr.name).isEqualTo("package")
    assertThat(attr.value).isEqualTo("com.example.app")

    val appOffset = xml.indexOf("application")
    val appNode = doc.findNodeAt(appOffset)
    assertThat(appNode).isInstanceOf(DOMElement::class.java)
    assertThat((appNode as DOMElement).tagName).isEqualTo("application")
  }
}
