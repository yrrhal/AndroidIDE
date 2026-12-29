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
 * Shared [AccessibilityDelegateCompat] for static group header rows (such as file headers in
 * Diagnostics and Search Results).
 *
 * Marks the view as an accessibility heading and exposes the localized group item count via
 * `stateDescription`.
 */
class GroupHeaderAccessibilityDelegate
@JvmOverloads
constructor(
  itemCount: Int = 0
) : AccessibilityDelegateCompat() {

  var itemCount: Int = itemCount.coerceAtLeast(0)
    private set

  /**
   * Attaches this delegate to [view], marks it as an accessibility heading, and sets its
   * initial item-count state description.
   */
  fun attachTo(view: View) {
    ViewCompat.setAccessibilityDelegate(view, this)
    ViewCompat.setAccessibilityHeading(view, true)
    ViewCompat.setStateDescription(view, buildStateDescription(view.context))
  }

  /**
   * Updates the group's item count and refreshes `stateDescription` on [view].
   */
  fun updateItemCount(view: View, count: Int) {
    this.itemCount = count.coerceAtLeast(0)
    ViewCompat.setAccessibilityHeading(view, true)
    ViewCompat.setStateDescription(view, buildStateDescription(view.context))
  }

  override fun onInitializeAccessibilityNodeInfo(
    host: View,
    info: AccessibilityNodeInfoCompat
  ) {
    super.onInitializeAccessibilityNodeInfo(host, info)
    info.isHeading = true
    info.stateDescription = buildStateDescription(host.context)
  }

  fun buildStateDescription(context: Context): CharSequence {
    return context.resources.getQuantityString(
      R.plurals.a11y_group_item_count,
      itemCount,
      itemCount
    )
  }
}
