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
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityEvent
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.itsaky.androidide.resources.R

/**
 * Shared [AccessibilityDelegateCompat] for expandable rows such as file-tree folders and
 * collapsible widget categories.
 *
 * Exposes localized expanded, collapsed, and loading states via `stateDescription`, optional
 * nesting depth, and standard `ACTION_EXPAND` / `ACTION_COLLAPSE` accessibility actions.
 */
class ExpandableAccessibilityDelegate
@JvmOverloads
constructor(
  isExpandable: Boolean = true,
  isExpanded: Boolean = false,
  isLoading: Boolean = false,
  level: Int? = null,
  private val onToggle: ((View) -> Boolean)? = null
) : AccessibilityDelegateCompat() {

  var isExpandable: Boolean = isExpandable
    private set

  var isExpanded: Boolean = isExpanded
    private set

  var isLoading: Boolean = isLoading
    private set

  var level: Int? = level
    private set

  /**
   * Attaches this delegate to [view] and initializes its accessibility state description.
   */
  fun attachTo(view: View) {
    ViewCompat.setAccessibilityDelegate(view, this)
    ViewCompat.setStateDescription(view, buildStateDescription(view.context))
  }

  /**
   * Updates the expandable/loading state on [view], refreshes `stateDescription`, and emits
   * [AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED] so assistive technologies announce changes
   * without using deprecated `announceForAccessibility`.
   */
  @JvmOverloads
  fun updateState(
    view: View,
    expanded: Boolean,
    loading: Boolean = false,
    level: Int? = this.level,
    expandable: Boolean = this.isExpandable
  ) {
    this.isExpandable = expandable
    this.isExpanded = expanded
    this.isLoading = loading
    this.level = level

    ViewCompat.setStateDescription(view, buildStateDescription(view.context))
    view.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
  }

  override fun onInitializeAccessibilityNodeInfo(
    host: View,
    info: AccessibilityNodeInfoCompat
  ) {
    super.onInitializeAccessibilityNodeInfo(host, info)

    info.stateDescription = buildStateDescription(host.context)

    if (isExpandable && !isLoading) {
      if (isExpanded) {
        info.removeAction(AccessibilityActionCompat.ACTION_EXPAND)
        info.addAction(AccessibilityActionCompat.ACTION_COLLAPSE)
      } else {
        info.removeAction(AccessibilityActionCompat.ACTION_COLLAPSE)
        info.addAction(AccessibilityActionCompat.ACTION_EXPAND)
      }
    } else {
      info.removeAction(AccessibilityActionCompat.ACTION_EXPAND)
      info.removeAction(AccessibilityActionCompat.ACTION_COLLAPSE)
    }
  }

  override fun performAccessibilityAction(
    host: View,
    action: Int,
    args: Bundle?
  ): Boolean {
    if (isExpandable && !isLoading) {
      val shouldToggle =
        (action == AccessibilityNodeInfoCompat.ACTION_EXPAND && !isExpanded) ||
          (action == AccessibilityNodeInfoCompat.ACTION_COLLAPSE && isExpanded)
      if (shouldToggle) {
        return onToggle?.invoke(host) ?: host.performClick()
      }
    }
    return super.performAccessibilityAction(host, action, args)
  }

  fun buildStateDescription(context: Context): CharSequence? {
    val stateText =
      if (!isExpandable) {
        null
      } else if (isLoading) {
        context.getString(R.string.a11y_state_loading)
      } else if (isExpanded) {
        context.getString(R.string.a11y_state_expanded)
      } else {
        context.getString(R.string.a11y_state_collapsed)
      }

    val levelText =
      level?.takeIf { it > 0 }?.let { context.getString(R.string.a11y_tree_level, it) }

    return when {
      stateText != null && levelText != null ->
        context.getString(R.string.a11y_state_with_detail, stateText, levelText)
      stateText != null -> stateText
      levelText != null -> levelText
      else -> null
    }
  }
}
