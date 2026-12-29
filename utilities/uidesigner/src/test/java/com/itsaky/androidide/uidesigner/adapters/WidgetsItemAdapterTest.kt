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

package com.itsaky.androidide.uidesigner.adapters

import android.view.ContextThemeWrapper
import android.widget.Button
import android.widget.FrameLayout
import com.blankj.utilcode.util.SizeUtils
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.inflater.models.UiWidget
import com.itsaky.androidide.uidesigner.R
import com.itsaky.androidide.uidesigner.requiresActivity
import com.itsaky.androidide.uidesigner.viewmodel.WorkspaceViewModel
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WidgetsItemAdapterTest {

  @Test
  fun `clicking palette item invokes onWidgetClick while keeping focusable and 48dp touch target`() {
    requiresActivity {
      val themedContext =
        ContextThemeWrapper(this, com.google.android.material.R.style.Theme_Material3_DayNight)
      val widget = UiWidget(Button::class.java, R.string.app_name, R.drawable.ic_add)
      val viewModel = WorkspaceViewModel()
      var clickedWidget: UiWidget? = null

      val adapter =
        WidgetsItemAdapter(listOf(widget), viewModel) { selected ->
          clickedWidget = selected
        }

      val parent = FrameLayout(themedContext)
      val holder = adapter.onCreateViewHolder(parent, 0)
      adapter.onBindViewHolder(holder, 0)

      val itemView = holder.binding.root
      assertThat(itemView.isClickable).isTrue()
      assertThat(itemView.isFocusable).isTrue()
      assertThat(itemView.minimumHeight).isAtLeast(SizeUtils.dp2px(48f))
      assertThat(itemView.hasOnClickListeners()).isTrue()

      itemView.performClick()
      assertThat(clickedWidget).isEqualTo(widget)
    }
  }
}
