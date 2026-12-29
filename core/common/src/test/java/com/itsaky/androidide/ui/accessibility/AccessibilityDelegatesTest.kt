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

package com.itsaky.androidide.ui.accessibility

import android.app.Application
import android.os.Build
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class AccessibilityDelegatesTest {

  private lateinit var context: Application

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
  }

  private fun obtainNodeInfo(view: View): AccessibilityNodeInfoCompat {
    val info = AccessibilityNodeInfoCompat.obtain()
    val delegate = ViewCompat.getAccessibilityDelegate(view)
    assertThat(delegate).isNotNull()
    delegate!!.onInitializeAccessibilityNodeInfo(view, info)
    return info
  }

  @Test
  fun `ExpandableAccessibilityDelegate exposes collapsed, loading, and expanded states with actions`() {
    var toggled = 0
    val view = View(context)
    val delegate =
      ExpandableAccessibilityDelegate(
        isExpandable = true,
        isExpanded = false,
        isLoading = false,
        level = 2,
        onToggle = {
          toggled++
          true
        },
      )
    delegate.attachTo(view)

    val collapsedInfo = obtainNodeInfo(view)
    assertThat(collapsedInfo.stateDescription.toString()).isEqualTo("Collapsed, Level 2")
    assertThat(collapsedInfo.actionList).contains(AccessibilityActionCompat.ACTION_EXPAND)
    assertThat(collapsedInfo.actionList).doesNotContain(AccessibilityActionCompat.ACTION_COLLAPSE)
    assertThat(
        delegate.performAccessibilityAction(view, AccessibilityNodeInfoCompat.ACTION_EXPAND, null)
      )
      .isTrue()
    assertThat(toggled).isEqualTo(1)

    delegate.updateState(view, expanded = false, loading = true)
    val loadingInfo = obtainNodeInfo(view)
    assertThat(loadingInfo.stateDescription.toString()).isEqualTo("Loading, Level 2")
    assertThat(loadingInfo.actionList).doesNotContain(AccessibilityActionCompat.ACTION_EXPAND)
    assertThat(loadingInfo.actionList).doesNotContain(AccessibilityActionCompat.ACTION_COLLAPSE)
    assertThat(
        delegate.performAccessibilityAction(view, AccessibilityNodeInfoCompat.ACTION_EXPAND, null)
      )
      .isFalse()

    delegate.updateState(view, expanded = true, loading = false)
    val expandedInfo = obtainNodeInfo(view)
    assertThat(expandedInfo.stateDescription.toString()).isEqualTo("Expanded, Level 2")
    assertThat(expandedInfo.actionList).contains(AccessibilityActionCompat.ACTION_COLLAPSE)
    assertThat(expandedInfo.actionList).doesNotContain(AccessibilityActionCompat.ACTION_EXPAND)
    assertThat(
        delegate.performAccessibilityAction(view, AccessibilityNodeInfoCompat.ACTION_COLLAPSE, null)
      )
      .isTrue()
    assertThat(toggled).isEqualTo(2)
  }

  @Test
  fun `ExpandableAccessibilityDelegate omits expand actions for non-expandable leaf nodes`() {
    val view = View(context)
    val delegate =
      ExpandableAccessibilityDelegate(
        isExpandable = false,
        isExpanded = false,
        isLoading = false,
        level = 3,
      )
    delegate.attachTo(view)

    val info = obtainNodeInfo(view)
    assertThat(info.stateDescription.toString()).isEqualTo("Level 3")
    assertThat(info.actionList).doesNotContain(AccessibilityActionCompat.ACTION_EXPAND)
    assertThat(info.actionList).doesNotContain(AccessibilityActionCompat.ACTION_COLLAPSE)
  }

  @Test
  fun `GroupHeaderAccessibilityDelegate marks view as heading and formats item counts`() {
    val view = View(context)
    val delegate = GroupHeaderAccessibilityDelegate(itemCount = 1)
    delegate.attachTo(view)

    val singleInfo = obtainNodeInfo(view)
    assertThat(singleInfo.isHeading).isTrue()
    assertThat(ViewCompat.isAccessibilityHeading(view)).isTrue()
    assertThat(singleInfo.stateDescription.toString()).isEqualTo("1 item")

    delegate.updateItemCount(view, 4)
    val pluralInfo = obtainNodeInfo(view)
    assertThat(pluralInfo.isHeading).isTrue()
    assertThat(pluralInfo.stateDescription.toString()).isEqualTo("4 items")
  }

  @Test
  fun `HierarchyNodeAccessibilityDelegate exposes depth and child counts`() {
    val view = View(context)
    val delegate = HierarchyNodeAccessibilityDelegate(depth = 1, childCount = 0)
    delegate.attachTo(view)

    val leafInfo = obtainNodeInfo(view)
    assertThat(leafInfo.stateDescription.toString()).isEqualTo("Level 1, 0 children")

    delegate.update(view, depth = 2, childCount = 1)
    val oneChildInfo = obtainNodeInfo(view)
    assertThat(oneChildInfo.stateDescription.toString()).isEqualTo("Level 2, 1 child")

    delegate.update(view, depth = 3, childCount = 5)
    val multiChildInfo = obtainNodeInfo(view)
    assertThat(multiChildInfo.stateDescription.toString()).isEqualTo("Level 3, 5 children")
  }
}
