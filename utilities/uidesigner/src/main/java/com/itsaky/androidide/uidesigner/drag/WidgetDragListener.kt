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

package com.itsaky.androidide.uidesigner.drag

import android.view.DragEvent
import android.view.View
import com.itsaky.androidide.inflater.IView
import com.itsaky.androidide.inflater.models.UiWidget
import com.itsaky.androidide.inflater.viewGroup
import com.itsaky.androidide.uidesigner.fragments.DesignerWorkspaceFragment.Companion.DRAGGING_WIDGET_MIME
import com.itsaky.androidide.uidesigner.models.UiView
import com.itsaky.androidide.uidesigner.models.UiViewGroup
import com.itsaky.androidide.uidesigner.utils.WidgetPlacementController
import kotlin.math.absoluteValue

/**
 * Listens for drag events in the given view group.
 *
 * @author Akash Yadav
 */
internal class WidgetDragListener(
  val view: UiViewGroup,
  private val placeholder: IView,
  private val touchSlop: Int,
  private val placementController: WidgetPlacementController = WidgetPlacementController()
) : View.OnDragListener {

  private var lastX = 0f
  private var lastY = 0f

  override fun onDrag(v: View, event: DragEvent): Boolean {
    when (event.action) {
      DragEvent.ACTION_DRAG_STARTED -> {
        if (!event.clipDescription.hasMimeType(DRAGGING_WIDGET_MIME)) {
          return false
        }

        return when (val data = event.localState) {
          is IView -> placementController.canMoveView(data, view)
          is UiWidget -> placementController.canInsertWidget(data, view)
          else -> throw IllegalArgumentException("A local state of UiWidget or IView is expected")
        }
      }
      DragEvent.ACTION_DRAG_ENTERED,
      DragEvent.ACTION_DRAG_LOCATION -> {

        if (event.action == DragEvent.ACTION_DRAG_ENTERED) {
          view.onHighlightStateUpdated(true)
        }

        val distX = event.x - lastX
        val distY = event.y - lastY
        if (distX.absoluteValue < touchSlop && distY.absoluteValue < touchSlop) {
          return true
        }

        placeholder.removeFromParent()
        val state = event.localState
        if (state is UiView) {
          state.includeInIndexComputation = false
        }

        val index = view.computeViewIndex(event.x, event.y)
        view.addChild(index, placeholder)

        lastX = event.x
        lastY = event.y

        return true
      }
      DragEvent.ACTION_DRAG_EXITED -> {
        view.onHighlightStateUpdated(false)
        return true
      }
      DragEvent.ACTION_DROP -> {
        val placeholderIndex = view.indexOfChild(this.placeholder)
        val data = event.localState
        val currentIndex = if (data is IView && data.parent == view) view.indexOfChild(data) else -1
        this.placeholder.removeFromParent()

        val dropIndex =
          when {
            placeholderIndex < 0 -> view.childCount
            currentIndex in 0 until placeholderIndex -> placeholderIndex - 1
            else -> placeholderIndex
          }

        when (data) {
          is IView -> {
            placementController.moveView(data, view, dropIndex)
            if (data is UiView) {
              data.includeInIndexComputation = true
            }
          }
          is UiWidget -> {
            val child = placementController.insertWidget(data, view, dropIndex)
            if (child is UiView) {
              child.includeInIndexComputation = true
            }
          }
          else -> throw IllegalArgumentException("A local state of UiWidget or IView is expected")
        }

        this.view.onHighlightStateUpdated(false)
        return true
      }
      DragEvent.ACTION_DRAG_ENDED -> {
        this.placeholder.removeFromParent()
        val state = event.localState
        if (state is UiView) {
          state.includeInIndexComputation = true
        }
        return true
      }
      else -> return false
    }
  }
}
