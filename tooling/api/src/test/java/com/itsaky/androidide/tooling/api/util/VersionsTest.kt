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

package com.itsaky.androidide.tooling.api.util

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class VersionsTest {

  @Test
  fun `compareSemanticVersions handles equal versions`() {
    assertThat(compareSemanticVersions("1.0.0", "1.0.0")).isEqualTo(0)
    assertThat(compareSemanticVersions("8.12.3", "8.12.3")).isEqualTo(0)
    assertThat(compareSemanticVersions("0", "0")).isEqualTo(0)
  }

  @Test
  fun `compareSemanticVersions compares major, minor, and patch numerically`() {
    assertThat(compareSemanticVersions("1.0.0", "2.0.0")).isEqualTo(-1)
    assertThat(compareSemanticVersions("2.0.0", "1.9.9")).isEqualTo(1)
    assertThat(compareSemanticVersions("1.2.0", "1.10.0")).isEqualTo(-1)
    assertThat(compareSemanticVersions("1.10.0", "1.2.0")).isEqualTo(1)
    assertThat(compareSemanticVersions("1.2.3", "1.2.4")).isEqualTo(-1)
    assertThat(compareSemanticVersions("1.2.10", "1.2.9")).isEqualTo(1)
  }

  @Test
  fun `compareSemanticVersions compares differing segment counts`() {
    assertThat(compareSemanticVersions("1.2", "1.2.0")).isEqualTo(-1)
    assertThat(compareSemanticVersions("1.2.0", "1.2")).isEqualTo(1)
    assertThat(compareSemanticVersions("1.3", "1.2.9")).isEqualTo(1)
  }

  @Test
  fun `compareSemanticVersions throws NumberFormatException on non-numeric segments`() {
    assertThrows(NumberFormatException::class.java) {
      compareSemanticVersions("1.2.0-alpha", "1.2.0")
    }
  }
}
