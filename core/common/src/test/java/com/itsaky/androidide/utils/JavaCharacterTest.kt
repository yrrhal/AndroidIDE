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
import org.junit.Before
import org.junit.Test

class JavaCharacterTest {

  @Before
  fun setUp() {
    JavaCharacter.initMap()
  }

  @Test
  fun `matches Character isJavaIdentifierStart and isJavaIdentifierPart across BMP`() {
    // Idempotent second initialization
    JavaCharacter.initMap()

    assertThat(JavaCharacter.isJavaIdentifierStart('a'.code)).isTrue()
    assertThat(JavaCharacter.isJavaIdentifierStart('_'.code)).isTrue()
    assertThat(JavaCharacter.isJavaIdentifierStart('$'.code)).isTrue()
    assertThat(JavaCharacter.isJavaIdentifierStart('0'.code)).isFalse()
    assertThat(JavaCharacter.isJavaIdentifierStart(' '.code)).isFalse()

    assertThat(JavaCharacter.isJavaIdentifierPart('0'.code)).isTrue()
    assertThat(JavaCharacter.isJavaIdentifierPart('z'.code)).isTrue()
    assertThat(JavaCharacter.isJavaIdentifierPart('.'.code)).isFalse()
    assertThat(JavaCharacter.isJavaIdentifierPart('-'.code)).isFalse()

    // Exhaustive verification over all 65536 BMP code units
    for (cp in 0..65535) {
      val ch = cp.toChar()
      assertThat(JavaCharacter.isJavaIdentifierStart(cp))
        .isEqualTo(Character.isJavaIdentifierStart(ch))
      assertThat(JavaCharacter.isJavaIdentifierPart(cp))
        .isEqualTo(Character.isJavaIdentifierPart(ch))
    }
  }
}
