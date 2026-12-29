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

package com.itsaky.androidide.uidesigner

import android.app.Application
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.inflater.models.UiWidget
import com.itsaky.androidide.uidesigner.adapters.WidgetsCategoryAdapter
import com.itsaky.androidide.uidesigner.models.UiWidgetCategory
import com.itsaky.androidide.uidesigner.viewmodel.WorkspaceViewModel
import com.itsaky.androidide.uidesigner.views.LayoutHierarchyView
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class UiDesignerAccessibilityTest {

  private lateinit var themedContext: ContextThemeWrapper

  @Before
  fun setUp() {
    val app = RuntimeEnvironment.getApplication()
    themedContext =
      ContextThemeWrapper(
        app,
        com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar,
      )
  }

  private fun obtainNodeInfo(view: View): AccessibilityNodeInfoCompat {
    val info = AccessibilityNodeInfoCompat.obtain()
    val delegate = ViewCompat.getAccessibilityDelegate(view)
    assertThat(delegate).isNotNull()
    delegate!!.onInitializeAccessibilityNodeInfo(view, info)
    return info
  }

  @Test
  fun `WidgetsCategoryAdapter exposes expand and collapse state, actions, and suppresses chevron`() {
    val widget = mock<UiWidget>()
    val category =
      UiWidgetCategory(
        label = com.itsaky.androidide.resources.R.string.app_name,
        widgets = listOf(widget),
        isExpanded = false,
      )
    val adapter = WidgetsCategoryAdapter(listOf(category), WorkspaceViewModel())
    val parent = FrameLayout(themedContext)

    val holder = adapter.onCreateViewHolder(parent, 0)
    adapter.onBindViewHolder(holder, 0)

    assertThat(holder.binding.chevron.importantForAccessibility)
      .isEqualTo(View.IMPORTANT_FOR_ACCESSIBILITY_NO)

    val collapsedInfo = obtainNodeInfo(holder.binding.root)
    assertThat(collapsedInfo.stateDescription.toString()).isEqualTo("Collapsed")
    assertThat(collapsedInfo.actionList).contains(AccessibilityActionCompat.ACTION_EXPAND)
    assertThat(collapsedInfo.actionList).doesNotContain(AccessibilityActionCompat.ACTION_COLLAPSE)

    val delegate = ViewCompat.getAccessibilityDelegate(holder.binding.root)!!
    assertThat(
        delegate.performAccessibilityAction(
          holder.binding.root,
          AccessibilityNodeInfoCompat.ACTION_EXPAND,
          null,
        )
      )
      .isTrue()
    assertThat(category.isExpanded).isTrue()

    val expandedInfo = obtainNodeInfo(holder.binding.root)
    assertThat(expandedInfo.stateDescription.toString()).isEqualTo("Expanded")
    assertThat(expandedInfo.actionList).contains(AccessibilityActionCompat.ACTION_COLLAPSE)
    assertThat(expandedInfo.actionList).doesNotContain(AccessibilityActionCompat.ACTION_EXPAND)
  }

  @Test
  fun `LayoutHierarchyView exposes depth and direct child count on each HierarchyText row`() {
    val root = themedContext.createLayout()
    val nestedGroup = themedContext.createLayout(root)
    val nestedLeaf = themedContext.createView(nestedGroup)
    nestedGroup.addChild(nestedLeaf)
    val directLeaf = themedContext.createView(root)
    root.addChild(nestedGroup)
    root.addChild(directLeaf)

    val hierarchyView = LayoutHierarchyView(themedContext)
    hierarchyView.setupWithView(root)

    assertThat(hierarchyView.childCount).isEqualTo(4)

    val rootInfo = obtainNodeInfo(hierarchyView.getChildAt(0))
    assertThat(rootInfo.stateDescription.toString()).isEqualTo("Level 1, 2 children")

    val nestedGroupInfo = obtainNodeInfo(hierarchyView.getChildAt(1))
    assertThat(nestedGroupInfo.stateDescription.toString()).isEqualTo("Level 2, 1 child")

    val nestedLeafInfo = obtainNodeInfo(hierarchyView.getChildAt(2))
    assertThat(nestedLeafInfo.stateDescription.toString()).isEqualTo("Level 3, 0 children")

    val directLeafInfo = obtainNodeInfo(hierarchyView.getChildAt(3))
    assertThat(directLeafInfo.stateDescription.toString()).isEqualTo("Level 2, 0 children")
  }
}
