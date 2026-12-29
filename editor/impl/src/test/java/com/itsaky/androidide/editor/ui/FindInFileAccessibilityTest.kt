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

package com.itsaky.androidide.editor.ui

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.editor.R
import com.itsaky.androidide.editor.databinding.LayoutFindInFileBinding
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class FindInFileAccessibilityTest {

  @Test
  fun moreOptionsButtonHasContentDescriptionAndTooltip() {
    val context =
      ContextThemeWrapper(
        RuntimeEnvironment.getApplication(),
        com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
      )
    val binding = LayoutFindInFileBinding.inflate(LayoutInflater.from(context))
    val expected = context.getString(R.string.title_more_options)

    assertThat(expected).isNotEmpty()
    assertThat(binding.moreOptions.contentDescription?.toString()).isEqualTo(expected)
    assertThat(binding.moreOptions.tooltipText?.toString()).isEqualTo(expected)
  }
}
