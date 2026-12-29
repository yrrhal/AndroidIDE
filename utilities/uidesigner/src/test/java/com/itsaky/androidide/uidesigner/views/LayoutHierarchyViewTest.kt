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

package com.itsaky.androidide.uidesigner.views

import android.view.ContextThemeWrapper
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.blankj.utilcode.util.SizeUtils
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.inflater.IView
import com.itsaky.androidide.inflater.internal.LayoutFile
import com.itsaky.androidide.uidesigner.models.RootWorkspaceView
import com.itsaky.androidide.uidesigner.models.UiView
import com.itsaky.androidide.uidesigner.models.UiViewGroup
import com.itsaky.androidide.uidesigner.requiresActivity
import com.itsaky.androidide.uidesigner.utils.WidgetPlacementController
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LayoutHierarchyViewTest {

  @Test
  fun `hierarchy rows preserve tap-to-inspect and expose accessible 48dp action menu`() {
    requiresActivity {
      val themedContext =
        ContextThemeWrapper(this, com.google.android.material.R.style.Theme_Material3_DayNight)
      val file = LayoutFile(File(""), "")
      val rootWorkspace =
        RootWorkspaceView(file, LinearLayout::class.qualifiedName!!, LinearLayout(themedContext))
      val rootLayout =
        UiViewGroup(file, LinearLayout::class.qualifiedName!!, LinearLayout(themedContext))
      val firstChild = UiView(file, TextView::class.qualifiedName!!, TextView(themedContext))
      val secondChild = UiView(file, TextView::class.qualifiedName!!, TextView(themedContext))

      rootWorkspace.addChild(0, rootLayout)
      rootLayout.addChild(0, firstChild)
      rootLayout.addChild(1, secondChild)

      val controller = WidgetPlacementController()
      val inspected = mutableListOf<IView>()
      val movedUp = mutableListOf<IView>()
      val movedDown = mutableListOf<IView>()
      val addChildTargets = mutableListOf<IView>()

      val hierarchyView = LayoutHierarchyView(themedContext)
      val listener =
        object : LayoutHierarchyView.HierarchyActionListener {
          override fun canMoveUp(view: IView) = controller.canMoveUp(view)

          override fun canMoveDown(view: IView) = controller.canMoveDown(view)

          override fun canMoveToContainer(view: IView) =
            controller.canMoveToContainer(rootWorkspace, view)

          override fun canAddChildWidget(view: IView) = controller.canAddChildWidget(view)

          override fun onMoveUp(view: IView) {
            movedUp.add(view)
          }

          override fun onMoveDown(view: IView) {
            movedDown.add(view)
          }

          override fun onMoveToContainer(view: IView) {}

          override fun onAddChildWidget(view: IView) {
            addChildTargets.add(view)
          }
        }

      hierarchyView.setupWithView(
        view = rootLayout,
        onClick = { inspected.add(it) },
        actionListener = listener,
      )

      assertThat(hierarchyView.childCount).isEqualTo(3)
      val minTouchPx = SizeUtils.dp2px(48f)

      val rootRow = hierarchyView.getChildAt(0) as LayoutHierarchyView.HierarchyRow
      val firstRow = hierarchyView.getChildAt(1) as LayoutHierarchyView.HierarchyRow
      val secondRow = hierarchyView.getChildAt(2) as LayoutHierarchyView.HierarchyRow

      // Tap-to-inspect still works on each row label
      firstRow.labelView.performClick()
      assertThat(inspected).containsExactly(firstChild)

      // Every action button is focusable, visible, >= 48dp, and has an explicit contentDescription
      for (row in listOf(rootRow, firstRow, secondRow)) {
        assertThat(row.actionsButton.visibility).isEqualTo(View.VISIBLE)
        assertThat(row.actionsButton.isFocusable).isTrue()
        assertThat(row.actionsButton.isClickable).isTrue()
        assertThat(row.actionsButton.minimumWidth).isAtLeast(minTouchPx)
        assertThat(row.actionsButton.minimumHeight).isAtLeast(minTouchPx)
        assertThat(row.actionsButton.contentDescription?.toString()).isNotEmpty()
      }

      // Root container menu exposes Add child widget
      val rootPopup = hierarchyView.showRowActionsMenu(rootLayout, rootRow.actionsButton)!!
      assertThat(rootPopup.menu.findItem(LayoutHierarchyView.MENU_ADD_CHILD)).isNotNull()
      assertThat(rootPopup.menu.findItem(LayoutHierarchyView.MENU_MOVE_UP).isEnabled).isFalse()
      assertThat(rootPopup.menu.findItem(LayoutHierarchyView.MENU_MOVE_DOWN).isEnabled).isFalse()

      // First child menu disables Move up, enables Move down, hides Add child
      val firstPopup = hierarchyView.showRowActionsMenu(firstChild, firstRow.actionsButton)!!
      assertThat(firstPopup.menu.findItem(LayoutHierarchyView.MENU_MOVE_UP).isEnabled).isFalse()
      assertThat(firstPopup.menu.findItem(LayoutHierarchyView.MENU_MOVE_DOWN).isEnabled).isTrue()
      assertThat(firstPopup.menu.findItem(LayoutHierarchyView.MENU_ADD_CHILD)).isNull()

      // Last child menu enables Move up, disables Move down, hides Add child
      val secondPopup = hierarchyView.showRowActionsMenu(secondChild, secondRow.actionsButton)!!
      assertThat(secondPopup.menu.findItem(LayoutHierarchyView.MENU_MOVE_UP).isEnabled).isTrue()
      assertThat(secondPopup.menu.findItem(LayoutHierarchyView.MENU_MOVE_DOWN).isEnabled).isFalse()
      assertThat(secondPopup.menu.findItem(LayoutHierarchyView.MENU_ADD_CHILD)).isNull()
    }
  }
}
