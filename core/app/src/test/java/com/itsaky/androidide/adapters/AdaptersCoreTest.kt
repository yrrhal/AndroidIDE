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

package com.itsaky.androidide.adapters

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.models.SheetOption
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AdaptersCoreTest {

  private class DummyViewHolder(view: View) : RecyclerView.ViewHolder(view)

  private class TestFilterableAdapter(items: List<String>) :
    FilterableRecyclerViewAdapter<DummyViewHolder, String>(items) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DummyViewHolder {
      return DummyViewHolder(View(parent.context))
    }

    override fun onBindViewHolder(holder: DummyViewHolder, position: Int) = Unit

    override fun getQueryCandidate(item: String): String = item

    fun matches(item: String, query: String): Boolean = onFilter(item, query)
  }

  @Test
  fun `FilterableRecyclerViewAdapter exposes items and case-insensitive filter predicate`() {
    val adapter = TestFilterableAdapter(listOf("MainActivity.kt", "build.gradle.kts", "README.md"))

    assertThat(adapter.itemCount).isEqualTo(3)
    assertThat(adapter.getItem(0)).isEqualTo("MainActivity.kt")
    assertThat(adapter.getItem(2)).isEqualTo("README.md")

    assertThat(adapter.matches("MainActivity.kt", "activity")).isTrue()
    assertThat(adapter.matches("MainActivity.kt", "MAIN")).isTrue()
    assertThat(adapter.matches("build.gradle.kts", "xml")).isFalse()
  }

  @Test
  fun `OptionsSheetAdapter reports configured options count`() {
    val options =
      listOf(SheetOption("edit", null, "Edit", null), SheetOption("delete", null, "Delete", null))

    val adapter = OptionsSheetAdapter(options) {}
    assertThat(adapter.itemCount).isEqualTo(2)
  }
}
