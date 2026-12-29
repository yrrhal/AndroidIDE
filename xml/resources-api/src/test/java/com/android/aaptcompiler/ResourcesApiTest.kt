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

package com.android.aaptcompiler

import com.android.aaptcompiler.android.ResTableConfig
import com.android.aaptcompiler.buffer.BigBuffer
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ResourcesApiTest {

  @Test
  fun `ConfigDescription parse handles locale, screen width, orientation, night mode, and sdk`() {
    val config = parse("en-rUS-sw600dp-land-night-v26")

    assertThat(config.smallestScreenWidthDp).isEqualTo(600)
    assertThat(config.orientation).isEqualTo(ResTableConfig.ORIENTATION.LAND)
    assertThat(config.uiMode.toInt() and ResTableConfig.UI_MODE.NIGHT_MASK.toInt())
      .isEqualTo(ResTableConfig.UI_MODE.NIGHT_YES.toInt())
    assertThat(config.sdkVersion).isEqualTo(26)
  }

  @Test
  fun `ResourceUtils parses booleans, integers, colors, and null or empty literals`() {
    assertThat(parseAsBool("true")).isTrue()
    assertThat(parseAsBool("FALSE")).isFalse()
    assertThat(parseAsBool("maybe")).isNull()

    assertThat(tryParseBool("true")).isNotNull()
    assertThat(tryParseInt("42")?.resValue?.data).isEqualTo(42)
    assertThat(tryParseInt("not-a-number")).isNull()

    val color = tryParseColor("#ff112233")
    assertThat(color).isNotNull()
    assertThat(tryParseColor("112233")).isNull()

    assertThat(tryParseNullOrEmpty("@null")).isInstanceOf(Reference::class.java)
    assertThat(tryParseNullOrEmpty("@empty")).isInstanceOf(BinaryPrimitive::class.java)
    assertThat(tryParseNullOrEmpty("value")).isNull()
  }

  @Test
  fun `StringPool interns strings and tracks references`() {
    val pool = StringPool()
    val ref1 = pool.makeRef("hello")
    val ref2 = pool.makeRef("hello")
    val ref3 = pool.makeRef("world")

    assertThat(ref1.value()).isEqualTo("hello")
    assertThat(ref1.index()).isEqualTo(ref2.index())
    assertThat(ref3.index()).isNotEqualTo(ref1.index())
    assertThat(pool.size()).isEqualTo(2)

    ref1.release()
    ref2.release()
    ref3.release()
  }

  @Test
  fun `BigBuffer writes bytes and preserves size`() {
    val buffer = BigBuffer(16)
    val slice = buffer.nextBlock(4)
    slice.writeByte(1, 0)
    slice.writeByte(2, 1)
    slice.writeByte(3, 2)
    slice.writeByte(4, 3)

    assertThat(buffer.size).isEqualTo(4)
    assertThat(slice.readByte(0)).isEqualTo(1.toByte())
    assertThat(slice.readByte(3)).isEqualTo(4.toByte())
    assertThat(buffer.toBytes().toList())
      .containsExactly(1.toByte(), 2.toByte(), 3.toByte(), 4.toByte())
      .inOrder()
  }
}
