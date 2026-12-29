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

package com.itsaky.androidide.utils

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class ColorUtilTest {

  @Test
  fun `parseHexColor parses 3, 6, and 8 digit hex strings with or without hash`() {
    assertThat(parseHexColor("#F0A")).isEqualTo(0xFFFF00AAL)
    assertThat(parseHexColor("abc")).isEqualTo(0xFFAABBCCL)
    assertThat(parseHexColor("#112233")).isEqualTo(0xFF112233L)
    assertThat(parseHexColor("112233")).isEqualTo(0xFF112233L)
    assertThat(parseHexColor("#80112233")).isEqualTo(0x80112233L)
    assertThat(parseHexColor("00FFFFFF")).isEqualTo(0x00FFFFFFL)
  }

  @Test
  fun `parseHexColor throws IllegalArgumentException for invalid hex strings`() {
    assertThrows(IllegalArgumentException::class.java) {
      parseHexColor("#GGGGGG")
    }
    assertThrows(IllegalArgumentException::class.java) {
      parseHexColor("#")
    }
  }
}
