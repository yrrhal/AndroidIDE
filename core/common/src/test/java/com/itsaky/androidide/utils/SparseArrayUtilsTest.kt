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

import android.util.SparseIntArray
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SparseArrayUtilsTest {

  @Test
  fun `getOrNull returns value when key exists including zero and null when absent`() {
    val array = SparseIntArray()
    assertThat(array.getOrNull(0)).isNull()
    assertThat(array.getOrNull(42)).isNull()

    array.put(1, 0)
    array.put(10, 99)

    assertThat(array.getOrNull(1)).isEqualTo(0)
    assertThat(array.getOrNull(10)).isEqualTo(99)
    assertThat(array.getOrNull(2)).isNull()

    array.delete(10)
    assertThat(array.getOrNull(10)).isNull()
  }
}
