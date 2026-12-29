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

import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class InsetUtilsTest {

  @Test
  @Config(sdk = [30, 34])
  fun `getSystemBarInsets combines system bars and display cutout ignoring visibility`() {
    val systemBarInsets = Insets.of(10, 48, 12, 84)
    val displayCutoutInsets = Insets.of(32, 60, 0, 16)

    val windowInsets = WindowInsetsCompat.Builder()
      .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
      .setInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars(), systemBarInsets)
      .setInsetsIgnoringVisibility(WindowInsetsCompat.Type.displayCutout(), displayCutoutInsets)
      .build()

    val result = getSystemBarInsets(windowInsets)

    assertThat(result).isEqualTo(Insets.of(32, 60, 12, 84))
  }

  @Test
  @Config(sdk = [30, 34])
  fun `getSystemBarInsets returns Insets NONE when no insets are set`() {
    val windowInsets = WindowInsetsCompat.Builder().build()

    val result = getSystemBarInsets(windowInsets)

    assertThat(result).isEqualTo(Insets.NONE)
  }

  @Test
  @Config(sdk = [26, 29])
  fun `getSystemBarInsets returns status bar inset on pre-R API levels`() {
    val statusBarInsets = Insets.of(0, 36, 0, 0)

    val windowInsets = WindowInsetsCompat.Builder()
      .setInsets(WindowInsetsCompat.Type.systemBars(), statusBarInsets)
      .build()

    val result = getSystemBarInsets(windowInsets)

    assertThat(result).isEqualTo(statusBarInsets)
  }
}
