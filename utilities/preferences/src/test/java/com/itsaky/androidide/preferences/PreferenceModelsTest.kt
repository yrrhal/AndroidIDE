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

package com.itsaky.androidide.preferences

import android.content.Context
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.preferences.PreferenceChoices.Entry
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PreferenceModelsTest {

  @Test
  fun `PreferenceChoices Entry exposes label, checked state, data, and labels projection`() {
    val entries = arrayOf(Entry("Spaces (2)", true, 2), Entry("Spaces (4)", false, 4))

    assertThat(entries[0].label).isEqualTo("Spaces (2)")
    assertThat(entries[0].isChecked).isTrue()
    assertThat(entries[0].data).isEqualTo(2)
    assertThat(entries.labels.toList()).containsExactly("Spaces (2)", "Spaces (4)").inOrder()
    assertThat(Entry.EMPTY.label).isEqualTo("")
    assertThat(Entry.EMPTY.isChecked).isFalse()
  }

  @Test
  fun `SimpleClickablePreference invokes click handler and binds key`() {
    val context: Context = RuntimeEnvironment.getApplication()
    var clicked = false
    val pref =
      SimpleClickablePreference(
        key = "pref_test_click",
        title = android.R.string.ok,
        onClick = {
          clicked = true
          true
        },
      )

    val view = pref.onCreateView(context)
    assertThat(view.key).isEqualTo("pref_test_click")
    assertThat(view.title.toString()).isEqualTo(context.getString(android.R.string.ok))
    assertThat(view.onPreferenceClickListener?.onPreferenceClick(view)).isTrue()
    assertThat(clicked).isTrue()
  }

  @Test
  fun `IDEPreferences throws UnsupportedOperationException for direct preference properties`() {
    assertThrows(UnsupportedOperationException::class.java) { IDEPreferences.key }
    assertThrows(UnsupportedOperationException::class.java) { IDEPreferences.title }
    assertThrows(UnsupportedOperationException::class.java) { IDEPreferences.summary }
    assertThrows(UnsupportedOperationException::class.java) { IDEPreferences.icon }
  }
}
