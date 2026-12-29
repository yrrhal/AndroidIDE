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
import java.nio.CharBuffer

class CharSequenceReaderTest {

  @Test
  fun `reads single characters and reports ready and EOF`() {
    val reader = CharSequenceReader("abc")
    assertThat(reader.ready()).isTrue()
    assertThat(reader.read()).isEqualTo('a'.code)
    assertThat(reader.read()).isEqualTo('b'.code)
    assertThat(reader.read()).isEqualTo('c'.code)
    assertThat(reader.ready()).isFalse()
    assertThat(reader.read()).isEqualTo(-1)
  }

  @Test
  fun `reads into char array across String, StringBuilder, StringBuffer, and CharBuffer`() {
    val sources: List<CharSequence> = listOf(
      "hello world",
      StringBuilder("hello world"),
      StringBuffer("hello world"),
      CharBuffer.wrap("hello world")
    )

    for (source in sources) {
      val reader = CharSequenceReader(source)
      val buf = CharArray(5)
      assertThat(reader.read(buf, 0, 5)).isEqualTo(5)
      assertThat(String(buf)).isEqualTo("hello")
      assertThat(reader.read(buf, 0, 5)).isEqualTo(5)
      assertThat(String(buf)).isEqualTo(" worl")
      assertThat(reader.read(buf, 0, 5)).isEqualTo(1)
      assertThat(buf[0]).isEqualTo('d')
      assertThat(reader.read(buf, 0, 5)).isEqualTo(-1)
    }
  }

  @Test
  fun `supports start and end bounds, mark, reset, skip, and close`() {
    val reader = CharSequenceReader("0123456789", 2, 7)
    assertThat(reader.toString()).isEqualTo("23456")
    assertThat(reader.markSupported()).isTrue()

    assertThat(reader.skip(2)).isEqualTo(2L)
    reader.mark(0)
    assertThat(reader.read()).isEqualTo('4'.code)
    assertThat(reader.read()).isEqualTo('5'.code)

    reader.reset()
    assertThat(reader.read()).isEqualTo('4'.code)

    reader.close()
    assertThat(reader.read()).isEqualTo('2'.code)
    assertThat(reader.skip(100)).isEqualTo(4L)
    assertThat(reader.skip(1)).isEqualTo(0L)
  }

  @Test
  fun `handles null input and validates constructor and read arguments`() {
    val nullReader = CharSequenceReader(null)
    assertThat(nullReader.toString()).isEmpty()
    assertThat(nullReader.read()).isEqualTo(-1)

    assertThrows(IllegalArgumentException::class.java) {
      CharSequenceReader("abc", -1)
    }
    assertThrows(IllegalArgumentException::class.java) {
      CharSequenceReader("abc", 3, 2)
    }

    val reader = CharSequenceReader("abc")
    assertThrows(IllegalArgumentException::class.java) {
      reader.skip(-1)
    }
    assertThrows(IndexOutOfBoundsException::class.java) {
      reader.read(CharArray(2), 1, 2)
    }
  }
}
