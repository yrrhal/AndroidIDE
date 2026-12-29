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

package com.itsaky.androidide.uidesigner.utils

import com.itsaky.androidide.inflater.IView
import com.itsaky.androidide.inflater.IViewGroup
import com.itsaky.androidide.inflater.models.UiWidget
import com.itsaky.androidide.inflater.viewGroup
import com.itsaky.androidide.uidesigner.models.RootWorkspaceView
import com.itsaky.androidide.uidesigner.models.UiViewGroup
import kotlin.math.max

/**
 * Shared placement controller for both drag-and-drop and non-drag widget insertion and movement.
 *
 * Validates [IViewGroup.canModifyChildViews], [IViewGroup.canAcceptChild], and ancestor-cycle
 * constraints before mutating the view hierarchy, and performs moves through
 * [IView.removeFromParent] followed by [IViewGroup.addChild] so hierarchy listeners coalesce
 * undo/redo actions automatically.
 */
internal class WidgetPlacementController {

  /**
   * Returns `true` if [target] is [view] itself or a descendant of [view].
   */
  fun isAncestorOrSelf(view: IView, target: IViewGroup): Boolean {
    var current: IView? = target
    while (current != null) {
      if (current == view || current.view == view.view) {
        return true
      }
      current = current.parent
    }
    return false
  }

  /**
   * Returns `true` if [candidate] is [root] itself or currently attached beneath [root].
   */
  fun isAttachedTo(root: IViewGroup, candidate: IView): Boolean {
    var current: IView? = candidate
    while (current != null) {
      if (current == root || current.view == root.view) {
        return true
      }
      current = current.parent
    }
    return false
  }

  /**
   * Returns `true` if [widget] can be inserted into [target].
   */
  fun canInsertWidget(widget: UiWidget, target: UiViewGroup): Boolean {
    return target.canModifyChildViews() && target.canAcceptChild(widget.name, null)
  }

  /**
   * Returns `true` if [child] can be moved into [target].
   */
  fun canMoveView(child: IView, target: UiViewGroup): Boolean {
    if (child is RootWorkspaceView) {
      return false
    }
    if (!target.canModifyChildViews()) {
      return false
    }
    if (isAncestorOrSelf(child, target)) {
      return false
    }
    return target.canAcceptChild(child.name, child)
  }

  /**
   * Returns `true` if [view] can be moved one position earlier among its siblings.
   */
  fun canMoveUp(view: IView): Boolean {
    val parent = view.parent as? UiViewGroup ?: return false
    if (parent is RootWorkspaceView || !parent.canModifyChildViews()) {
      return false
    }
    return parent.indexOfChild(view) > 0
  }

  /**
   * Returns `true` if [view] can be moved one position later among its siblings.
   */
  fun canMoveDown(view: IView): Boolean {
    val parent = view.parent as? UiViewGroup ?: return false
    if (parent is RootWorkspaceView || !parent.canModifyChildViews()) {
      return false
    }
    val index = parent.indexOfChild(view)
    return index in 0 until (parent.childCount - 1)
  }

  /**
   * Returns `true` if [view] is a modifiable [UiViewGroup] that can accept child widgets.
   */
  fun canAddChildWidget(view: IView): Boolean {
    return view is UiViewGroup && view.canModifyChildViews()
  }

  /**
   * Returns `true` if there is at least one other eligible container beneath [root] to move
   * [view] into.
   */
  fun canMoveToContainer(root: UiViewGroup, view: IView): Boolean {
    if (view is RootWorkspaceView || view.parent == null) {
      return false
    }
    return findEligibleContainersForMove(root, view).isNotEmpty()
  }

  /**
   * Returns all containers in pre-order (starting at [root]) that can accept [widget].
   */
  fun findEligibleContainersForInsert(root: UiViewGroup, widget: UiWidget): List<UiViewGroup> {
    val result = mutableListOf<UiViewGroup>()
    collectContainers(root) { container ->
      if (canInsertWidget(widget, container)) {
        result.add(container)
      }
    }
    return result
  }

  /**
   * Returns all containers in pre-order (starting at [root]) other than [child]'s current parent
   * that can accept [child] without introducing an ancestor cycle.
   */
  fun findEligibleContainersForMove(root: UiViewGroup, child: IView): List<UiViewGroup> {
    if (child is RootWorkspaceView) {
      return emptyList()
    }
    val result = mutableListOf<UiViewGroup>()
    collectContainers(root) { container ->
      if (container != child.parent && canMoveView(child, container)) {
        result.add(container)
      }
    }
    return result
  }

  /**
   * Inserts a new view for [widget] into [target] at [index] (clamped to valid bounds).
   *
   * @return The newly created and attached [IView], or `null` if [target] cannot accept [widget].
   */
  fun insertWidget(
    widget: UiWidget,
    target: UiViewGroup,
    index: Int = target.childCount
  ): IView? {
    if (!canInsertWidget(widget, target)) {
      return null
    }

    val child = widget.createView(target.viewGroup.context, target.viewGroup, target.file)
    val targetIndex = index.coerceIn(0, target.childCount)
    target.addChild(targetIndex, child)
    return child
  }

  /**
   * Moves [child] into [target] at post-removal [index] (clamped to valid bounds).
   *
   * @return `true` if the hierarchy was mutated, `false` if validation failed or the move was a
   * no-op.
   */
  fun moveView(
    child: IView,
    target: UiViewGroup,
    index: Int = target.childCount
  ): Boolean {
    if (!canMoveView(child, target)) {
      return false
    }

    val sameParent = child.parent == target
    val previousIndex = if (sameParent) target.indexOfChild(child) else -1
    val maxIndexAfterRemoval = if (sameParent) max(0, target.childCount - 1) else target.childCount
    val targetIndex = index.coerceIn(0, maxIndexAfterRemoval)

    if (sameParent && previousIndex == targetIndex) {
      return false
    }

    child.removeFromParent()
    target.addChild(targetIndex, child)
    return true
  }

  /**
   * Moves [view] one position earlier among its siblings.
   */
  fun moveUp(view: IView): Boolean {
    if (!canMoveUp(view)) {
      return false
    }
    val parent = view.parent as UiViewGroup
    val currentIndex = parent.indexOfChild(view)
    return moveView(view, parent, currentIndex - 1)
  }

  /**
   * Moves [view] one position later among its siblings.
   */
  fun moveDown(view: IView): Boolean {
    if (!canMoveDown(view)) {
      return false
    }
    val parent = view.parent as UiViewGroup
    val currentIndex = parent.indexOfChild(view)
    return moveView(view, parent, currentIndex + 1)
  }

  private fun collectContainers(group: IViewGroup, visitor: (UiViewGroup) -> Unit) {
    if (group is UiViewGroup) {
      visitor(group)
    }
    for (i in 0 until group.childCount) {
      val child = group[i]
      if (child is IViewGroup) {
        collectContainers(child, visitor)
      }
    }
  }
}
