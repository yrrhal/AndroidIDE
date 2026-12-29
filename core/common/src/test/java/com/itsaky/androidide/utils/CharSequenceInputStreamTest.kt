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
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

class CharSequenceInputStreamTest {

  @Test
  fun `reads ASCII and UTF-8 multibyte text accurately`() {
    val text = "Hello AndroidIDE — café 日本語"
    val stream = CharSequenceInputStream(text, StandardCharsets.UTF_8, 16)
    val out = ByteArrayOutputStream()
    val buf = ByteArray(7)
    while (true) {
      val read = stream.read(buf)
      if (read == -1) break
      out.write(buf, 0, read)
    }
    assertThat(out.toString(StandardCharsets.UTF_8.name())).isEqualTo(text)
    assertThat(stream.read()).isEqualTo(-1)
    assertThat(stream.available()).isEqualTo(0)
  }

  @Test
  fun `reads byte by byte and supports skip, mark, and reset`() {
    val stream = CharSequenceInputStream("abcdef", "UTF-8")
    assertThat(stream.markSupported()).isTrue()
    assertThat(stream.available()).isGreaterThan(0)

    assertThat(stream.read()).isEqualTo('a'.code)
    assertThat(stream.skip(2)).isEqualTo(2L) // skips 'b', 'c'
    stream.mark(10)
    assertThat(stream.read()).isEqualTo('d'.code)
    assertThat(stream.read()).isEqualTo('e'.code)

    stream.reset()
    assertThat(stream.read()).isEqualTo('d'.code)
    assertThat(stream.read()).isEqualTo('e'.code)
    assertThat(stream.read()).isEqualTo('f'.code)
    assertThat(stream.read()).isEqualTo(-1)
    stream.close()
  }

  @Test
  fun `zero length read returns 0 and invalid bounds throw`() {
    val stream = CharSequenceInputStream("abc", null as Charset?)
    assertThat(stream.read(ByteArray(4), 0, 0)).isEqualTo(0)
    assertThrows(IndexOutOfBoundsException::class.java) {
      stream.read(ByteArray(2), 1, 3)
    }
    assertThrows(IndexOutOfBoundsException::class.java) {
      stream.read(ByteArray(2), 0, -1)
    }
  }
}
