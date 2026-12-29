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
import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import org.junit.Test

class LSPUtilsTest {

  @Test
  fun `zero constants and getSingleLineRange have expected coordinates`() {
    assertThat(LSPUtils.Position_ofZero).isEqualTo(Position(0, 0))
    assertThat(LSPUtils.Range_ofZero).isEqualTo(Range(Position(0, 0), Position(0, 0)))

    val range = LSPUtils.getSingleLineRange(5, 10, 4)
    assertThat(range.start).isEqualTo(Position(5, 10))
    assertThat(range.end).isEqualTo(Position(5, 14))
  }

  @Test
  fun `isInRange and isEqual handle boundary positions and nulls`() {
    val range = Range(Position(2, 4), Position(4, 10))

    assertThat(LSPUtils.isInRange(range, Position(2, 4))).isTrue()
    assertThat(LSPUtils.isInRange(range, Position(3, 6))).isTrue()
    assertThat(LSPUtils.isInRange(range, Position(4, 10))).isTrue()
    assertThat(LSPUtils.isInRange(range, 1, 5)).isFalse()
    assertThat(LSPUtils.isInRange(range, 5, 5)).isFalse()
    assertThat(LSPUtils.isInRange(range, 3, 2)).isFalse()
    assertThat(LSPUtils.isInRange(range, 3, 12)).isFalse()

    assertThat(LSPUtils.isEqual(Position(1, 2), Position(1, 2))).isTrue()
    assertThat(LSPUtils.isEqual(Position(1, 2), Position(1, 3))).isFalse()
    assertThat(LSPUtils.isEqual(null as Position?, Position(0, 0))).isFalse()
    assertThat(LSPUtils.isEqual(Position(0, 0), null as Position?)).isFalse()

    assertThat(LSPUtils.isEqual(range, Range(Position(2, 4), Position(4, 10)))).isTrue()
    assertThat(LSPUtils.isEqual(range, Range(Position(2, 4), Position(4, 11)))).isFalse()
    assertThat(LSPUtils.isEqual(null as Range?, range)).isFalse()
    assertThat(LSPUtils.isEqual(range, null as Range?)).isFalse()
  }

  @Test
  fun `RANGE_START_COMPARATOR orders by line, column, and puts nulls last`() {
    val r1 = Range(Position(1, 5), Position(1, 8))
    val r2 = Range(Position(1, 2), Position(1, 9))
    val r3 = Range(Position(0, 10), Position(0, 15))

    val sorted = listOf(r1, null, r2, r3, null).sortedWith(LSPUtils.RANGE_START_COMPARATOR)
    assertThat(sorted).containsExactly(r3, r2, r1, null, null).inOrder()
    assertThat(LSPUtils.RANGE_START_COMPARATOR.compare(null, null)).isEqualTo(0)
  }

  @Test
  fun `binarySearchStartPosition finds matching range or returns -1`() {
    val ranges = listOf(
      LSPUtils.getSingleLineRange(0, 2, 3),
      LSPUtils.getSingleLineRange(1, 0, 5),
      LSPUtils.getSingleLineRange(1, 8, 2),
      LSPUtils.getSingleLineRange(3, 4, 1)
    )

    assertThat(LSPUtils.binarySearchStartPosition(ranges, 0, 2)).isEqualTo(0)
    assertThat(LSPUtils.binarySearchStartPosition(ranges, 1, 0)).isEqualTo(1)
    assertThat(LSPUtils.binarySearchStartPosition(ranges, 1, 8)).isEqualTo(2)
    assertThat(LSPUtils.binarySearchStartPosition(ranges, 3, 4)).isEqualTo(3)
    assertThat(LSPUtils.binarySearchStartPosition(ranges, 2, 0)).isEqualTo(-1)
    assertThat(LSPUtils.binarySearchStartPosition(emptyList(), 0, 0)).isEqualTo(-1)
  }
}
