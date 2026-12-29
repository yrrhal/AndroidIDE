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

package com.itsaky.androidide.inflater

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.widget.LinearLayout
import com.android.SdkConstants.ANDROID_NS_NAME
import com.android.SdkConstants.ANDROID_URI
import com.android.aaptcompiler.AaptResourceType
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.inflater.internal.AttributeImpl
import com.itsaky.androidide.inflater.internal.LayoutFile
import com.itsaky.androidide.inflater.internal.ViewGroupImpl
import com.itsaky.androidide.inflater.internal.ViewImpl
import com.itsaky.androidide.inflater.internal.utils.IDTable
import com.itsaky.androidide.inflater.internal.utils.defaultGravity
import com.itsaky.androidide.inflater.internal.utils.parseBoolean
import com.itsaky.androidide.inflater.internal.utils.parseColor
import com.itsaky.androidide.inflater.internal.utils.parseColorDrawable
import com.itsaky.androidide.inflater.internal.utils.parseDate
import com.itsaky.androidide.inflater.internal.utils.parseDimension
import com.itsaky.androidide.inflater.internal.utils.parseFloat
import com.itsaky.androidide.inflater.internal.utils.parseHexColor
import com.itsaky.androidide.inflater.internal.utils.parseInteger
import com.itsaky.androidide.inflater.internal.utils.parseLayoutReference
import com.itsaky.androidide.inflater.internal.utils.parseLong
import com.itsaky.androidide.inflater.internal.utils.parseResourceReference
import com.itsaky.androidide.inflater.internal.utils.parseString
import java.io.File
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class XmlInflaterCoreTest {

  private lateinit var context: Context

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    IDTable.newRound()
  }

  @Test
  fun `DefaultComponentFactory wraps ViewGroup and plain View appropriately`() {
    val factory = DefaultComponentFactory()
    val layoutFile = LayoutFile(File("activity_main.xml"), "activity_main")

    val leaf = factory.createView(layoutFile, "android.view.View", View(context))
    val container =
      factory.createView(layoutFile, "android.widget.LinearLayout", LinearLayout(context))

    assertThat(leaf).isInstanceOf(ViewImpl::class.java)
    assertThat(leaf).isNotInstanceOf(ViewGroupImpl::class.java)
    assertThat(container).isInstanceOf(ViewGroupImpl::class.java)

    val attr = factory.createAttr(leaf, INamespace.ANDROID, "text", "Hello")
    assertThat(attr.namespace?.prefix).isEqualTo(ANDROID_NS_NAME)
    assertThat(attr.namespace?.uri).isEqualTo(ANDROID_URI)
    assertThat(attr.name).isEqualTo("text")
    assertThat(attr.value).isEqualTo("Hello")
  }

  @Test
  fun `AttributeImpl supports equality and immutable view rejects mutation`() {
    val attr1 = AttributeImpl(INamespace.ANDROID, "layout_width", "match_parent")
    val attr2 = AttributeImpl(INamespace.ANDROID, "layout_width", "match_parent")
    assertThat(attr1).isEqualTo(attr2)
    assertThat(attr1.hashCode()).isEqualTo(attr2.hashCode())

    val immutable = attr1.immutable()
    assertThat(immutable.name).isEqualTo("layout_width")
    assertThat(immutable.value).isEqualTo("match_parent")
    assertThrows(UnsupportedOperationException::class.java) { immutable.value = "wrap_content" }
  }

  @Test
  fun `IDTable stores, retrieves, and clears ids per layout file`() {
    IDTable.set("main", "btn_ok", 101)
    IDTable.set("main", "txt_title", 102)
    IDTable.set("detail", "btn_ok", 201)

    assertThat(IDTable.get("main", "btn_ok")).isEqualTo(101)
    assertThat(IDTable.get("main", "txt_title")).isEqualTo(102)
    assertThat(IDTable.get("detail", "btn_ok")).isEqualTo(201)
    assertThat(IDTable.get("main", "missing")).isNull()

    IDTable.newRound()
    assertThat(IDTable.get("main", "btn_ok")).isNull()
  }

  @Test
  fun `TopLeftLayoutStrategy appends after existing children`() {
    val layoutFile = LayoutFile(File("activity_main.xml"), "activity_main")
    val group = ViewGroupImpl(layoutFile, "android.widget.LinearLayout", LinearLayout(context))
    group.addChild(ViewImpl(layoutFile, "android.view.View", View(context)))
    group.addChild(ViewImpl(layoutFile, "android.view.View", View(context)))

    assertThat(LayoutStrategy.TOP_LEFT.computeChildIndex(group, 10f, 20f)).isEqualTo(2)
  }

  @Test
  fun `basic parse utilities parse literals, colors, dimensions, dates, and references`() {
    assertThat(parseString("")).isEqualTo("AndroidIDE")
    assertThat(parseString("Hello")).isEqualTo("Hello")

    assertThat(parseInteger("42", -1)).isEqualTo(42)
    assertThat(parseInteger("bad", -1)).isEqualTo(-1)

    assertThat(parseBoolean("true", false)).isTrue()
    assertThat(parseBoolean("false", true)).isFalse()
    assertThat(parseBoolean("", true)).isTrue()

    assertThat(parseHexColor("#FF112233")).isEqualTo(Color.parseColor("#FF112233"))
    assertThat(parseHexColor("not-a-color", Color.BLACK)).isEqualTo(Color.BLACK)
    assertThat(parseColor(context, "#FF00FF00")).isEqualTo(Color.GREEN)
    val drawable = parseColorDrawable(context, "#FFFF0000")
    assertThat(drawable).isInstanceOf(ColorDrawable::class.java)
    assertThat((drawable as ColorDrawable).color).isEqualTo(Color.RED)

    assertThat(parseDimension(context, "wrap_content"))
      .isEqualTo(LayoutParams.WRAP_CONTENT.toFloat())
    assertThat(parseDimension(context, "match_parent"))
      .isEqualTo(LayoutParams.MATCH_PARENT.toFloat())
    assertThat(parseDimension(context, "fill_parent"))
      .isEqualTo(LayoutParams.MATCH_PARENT.toFloat())
    assertThat(parseDimension(context, "16px")).isEqualTo(16f)

    assertThat(parseFloat("3.5", 0f)).isEqualTo(3.5f)
    assertThat(parseFloat("invalid", 1.25f)).isEqualTo(1.25f)
    assertThat(parseLong("9999999999", -1L)).isEqualTo(9999999999L)
    assertThat(parseLong("invalid", -1L)).isEqualTo(-1L)

    assertThat(parseDate("123456789")).isEqualTo(123456789L)
    assertThat(parseDate("01/15/2025", "MM/dd/yyyy", -1L)).isGreaterThan(0L)
    assertThat(parseDate("not-a-date", "MM/dd/yyyy", -1L)).isEqualTo(-1L)

    assertThat(defaultGravity()).isEqualTo(Gravity.START or Gravity.TOP)

    val ref = parseResourceReference("@android:string/ok")
    assertThat(ref).isEqualTo(Triple("android", AaptResourceType.STRING, "ok"))
    assertThat(parseResourceReference("?attr/colorPrimary")).isNull()

    assertThrows(android.view.InflateException::class.java) { parseLayoutReference("not_a_ref") }
  }
}
