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

package com.itsaky.androidide.uidesigner.fragments

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.blankj.utilcode.util.SizeUtils
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.inflater.internal.LayoutFile
import com.itsaky.androidide.uidesigner.databinding.LayoutViewInfoBinding
import com.itsaky.androidide.uidesigner.models.RootWorkspaceView
import com.itsaky.androidide.uidesigner.models.UiView
import com.itsaky.androidide.uidesigner.models.UiViewGroup
import com.itsaky.androidide.uidesigner.requiresActivity
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ViewInfoFragmentTest {

  @Test
  fun `ViewInfoFragment disables move up on first child, move down on last child, and hides add child on leaf views`() {
    requiresActivity {
      val themedContext =
        ContextThemeWrapper(this, com.google.android.material.R.style.Theme_Material3_DayNight)
      val binding = LayoutViewInfoBinding.inflate(LayoutInflater.from(themedContext))
      val fragment = ViewInfoFragment()

      val file = LayoutFile(File(""), "")
      val rootWorkspace =
        RootWorkspaceView(file, LinearLayout::class.qualifiedName!!, LinearLayout(themedContext))
      val container =
        UiViewGroup(file, LinearLayout::class.qualifiedName!!, LinearLayout(themedContext))
      val first = UiView(file, TextView::class.qualifiedName!!, TextView(themedContext))
      val last = UiView(file, TextView::class.qualifiedName!!, TextView(themedContext))

      rootWorkspace.addChild(0, container)
      container.addChild(0, first)
      container.addChild(1, last)

      val minTouchPx = SizeUtils.dp2px(48f)
      for (btn in
        listOf(
          binding.btnMoveUp,
          binding.btnMoveDown,
          binding.btnMoveToContainer,
          binding.btnAddChild,
          binding.btnAdd,
          binding.btnDelete,
        )) {
        assertThat(btn.contentDescription?.toString()).isNotEmpty()
        assertThat(btn.minimumWidth).isAtLeast(minTouchPx)
        assertThat(btn.minimumHeight).isAtLeast(minTouchPx)
      }

      // First child (leaf): Move up disabled, Move down enabled, Add child hidden
      fragment.updateActionStates(binding, first)
      assertThat(binding.btnMoveUp.isEnabled).isFalse()
      assertThat(binding.btnMoveDown.isEnabled).isTrue()
      assertThat(binding.btnAddChild.visibility).isEqualTo(View.GONE)

      // Last child (leaf): Move up enabled, Move down disabled, Add child hidden
      fragment.updateActionStates(binding, last)
      assertThat(binding.btnMoveUp.isEnabled).isTrue()
      assertThat(binding.btnMoveDown.isEnabled).isFalse()
      assertThat(binding.btnAddChild.visibility).isEqualTo(View.GONE)

      // Container view: Add child visible and enabled
      fragment.updateActionStates(binding, container)
      assertThat(binding.btnAddChild.visibility).isEqualTo(View.VISIBLE)
      assertThat(binding.btnAddChild.isEnabled).isTrue()
    }
  }
}
