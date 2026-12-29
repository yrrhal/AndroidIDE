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

import android.content.Context
import android.view.View
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.itsaky.androidide.resources.R

/**
 * Shared [AccessibilityDelegateCompat] for hierarchical tree nodes that are not interactively
 * collapsible (such as UI Designer's `LayoutHierarchyView` rows).
 *
 * Exposes nesting depth and child count in localized text via `stateDescription`.
 */
class HierarchyNodeAccessibilityDelegate
@JvmOverloads
constructor(
  depth: Int,
  childCount: Int = 0
) : AccessibilityDelegateCompat() {

  var depth: Int = depth.coerceAtLeast(1)
    private set

  var childCount: Int = childCount.coerceAtLeast(0)
    private set

  /**
   * Attaches this delegate to [view] and initializes its `stateDescription`.
   */
  fun attachTo(view: View) {
    ViewCompat.setAccessibilityDelegate(view, this)
    ViewCompat.setStateDescription(view, buildStateDescription(view.context))
  }

  /**
   * Updates the hierarchy node's [depth] and [childCount] and refreshes `stateDescription`.
   */
  fun update(view: View, depth: Int, childCount: Int) {
    this.depth = depth.coerceAtLeast(1)
    this.childCount = childCount.coerceAtLeast(0)
    ViewCompat.setStateDescription(view, buildStateDescription(view.context))
  }

  override fun onInitializeAccessibilityNodeInfo(
    host: View,
    info: AccessibilityNodeInfoCompat
  ) {
    super.onInitializeAccessibilityNodeInfo(host, info)
    info.stateDescription = buildStateDescription(host.context)
  }

  fun buildStateDescription(context: Context): CharSequence {
    val levelText = context.getString(R.string.a11y_tree_level, depth)
    val childCountText =
      context.resources.getQuantityString(
        R.plurals.a11y_hierarchy_child_count,
        childCount,
        childCount
      )
    return context.getString(R.string.a11y_state_with_detail, levelText, childCountText)
  }
}
