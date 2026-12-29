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

import android.content.ClipDescription
import android.content.Context
import android.view.DragEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.inflater.IView
import com.itsaky.androidide.inflater.IViewGroup
import com.itsaky.androidide.inflater.internal.LayoutFile
import com.itsaky.androidide.inflater.models.UiWidget
import com.itsaky.androidide.uidesigner.R
import com.itsaky.androidide.uidesigner.drag.WidgetDragListener
import com.itsaky.androidide.uidesigner.fragments.DesignerWorkspaceFragment.Companion.DRAGGING_WIDGET_MIME
import com.itsaky.androidide.uidesigner.models.PlaceholderView
import com.itsaky.androidide.uidesigner.models.RootWorkspaceView
import com.itsaky.androidide.uidesigner.models.UiView
import com.itsaky.androidide.uidesigner.models.UiViewGroup
import com.itsaky.androidide.uidesigner.requiresActivity
import com.itsaky.androidide.uidesigner.undo.UndoManager
import com.itsaky.androidide.uidesigner.undo.ViewAddedAction
import com.itsaky.androidide.uidesigner.undo.ViewMovedAction
import com.itsaky.androidide.uidesigner.undo.ViewRemovedAction
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class WidgetPlacementControllerTest {

  private val controller = WidgetPlacementController()

  private open class TestUiViewGroup(
    context: Context,
    name: String = LinearLayout::class.qualifiedName!!,
    view: ViewGroup = LinearLayout(context),
    private val modifiable: Boolean = true,
    private val acceptPredicate: (String, IView?) -> Boolean = { _, _ -> true }
  ) : UiViewGroup(LayoutFile(File(""), ""), name, view) {

    override fun canModifyChildViews(): Boolean = modifiable

    override fun canAcceptChild(name: String, child: IView?): Boolean {
      return canModifyChildViews() && acceptPredicate(name, child)
    }
  }

  private class TestUiWidget(
    name: String = Button::class.qualifiedName!!
  ) : UiWidget(name, R.string.app_name, R.drawable.ic_add) {
    override fun createView(context: Context, parent: ViewGroup, layoutFile: LayoutFile): IView {
      return UiView(layoutFile, name, Button(context))
    }
  }

  private fun Context.createRootWorkspace(): RootWorkspaceView {
    return RootWorkspaceView(
      LayoutFile(File(""), ""),
      LinearLayout::class.qualifiedName!!,
      LinearLayout(this)
    )
  }

  private fun Context.createLeaf(name: String = TextView::class.qualifiedName!!): UiView {
    return UiView(LayoutFile(File(""), ""), name, TextView(this))
  }

  @Test
  fun `insertWidget into empty RootWorkspaceView succeeds and rejects second root child`() {
    requiresActivity {
      val root = createRootWorkspace()
      val widget = TestUiWidget()

      assertThat(controller.canInsertWidget(widget, root)).isTrue()
      val first = controller.insertWidget(widget, root)
      assertThat(first).isNotNull()
      assertThat(root.childCount).isEqualTo(1)
      assertThat(root[0]).isEqualTo(first)

      // RootWorkspaceView enforces single root child
      assertThat(controller.canInsertWidget(widget, root)).isFalse()
      val second = controller.insertWidget(widget, root)
      assertThat(second).isNull()
      assertThat(root.childCount).isEqualTo(1)
    }
  }

  @Test
  fun `insertWidget rejects non-modifiable container`() {
    requiresActivity {
      val locked = TestUiViewGroup(this, modifiable = false)
      val widget = TestUiWidget()

      assertThat(controller.canAddChildWidget(locked)).isFalse()
      assertThat(controller.canInsertWidget(widget, locked)).isFalse()
      assertThat(controller.insertWidget(widget, locked)).isNull()
      assertThat(locked.childCount).isEqualTo(0)
    }
  }

  @Test
  fun `moveUp and moveDown enforce sibling boundaries and reorder children`() {
    requiresActivity {
      val root = createRootWorkspace()
      val container = TestUiViewGroup(this)
      val first = createLeaf()
      val second = createLeaf()
      val third = createLeaf()

      root.addChild(0, container)
      container.addChild(0, first)
      container.addChild(1, second)
      container.addChild(2, third)

      // Root child cannot move up or down inside RootWorkspaceView
      assertThat(controller.canMoveUp(container)).isFalse()
      assertThat(controller.canMoveDown(container)).isFalse()

      // First child: Move up disabled, Move down enabled
      assertThat(controller.canMoveUp(first)).isFalse()
      assertThat(controller.canMoveDown(first)).isTrue()

      // Middle child: both enabled
      assertThat(controller.canMoveUp(second)).isTrue()
      assertThat(controller.canMoveDown(second)).isTrue()

      // Last child: Move up enabled, Move down disabled
      assertThat(controller.canMoveUp(third)).isTrue()
      assertThat(controller.canMoveDown(third)).isFalse()

      // Move second up -> [second, first, third]
      assertThat(controller.moveUp(second)).isTrue()
      assertThat(container[0]).isEqualTo(second)
      assertThat(container[1]).isEqualTo(first)
      assertThat(container[2]).isEqualTo(third)
      assertThat(controller.canMoveUp(second)).isFalse()

      // Move second down -> [first, second, third]
      assertThat(controller.moveDown(second)).isTrue()
      assertThat(container[0]).isEqualTo(first)
      assertThat(container[1]).isEqualTo(second)
      assertThat(container[2]).isEqualTo(third)
    }
  }

  @Test
  fun `moveView rejects self, descendants, and containers where canAcceptChild is false`() {
    requiresActivity {
      val root = createRootWorkspace()
      val outer = TestUiViewGroup(this)
      val nested = TestUiViewGroup(this, FrameLayout::class.qualifiedName!!, FrameLayout(this))
      val deepNested = TestUiViewGroup(this)
      val siblingContainer = TestUiViewGroup(this)
      val rejectingContainer = TestUiViewGroup(this, acceptPredicate = { _, _ -> false })

      root.addChild(0, outer)
      outer.addChild(0, nested)
      nested.addChild(0, deepNested)
      outer.addChild(1, siblingContainer)
      outer.addChild(2, rejectingContainer)

      // Cannot move nested into itself
      assertThat(controller.canMoveView(nested, nested)).isFalse()
      assertThat(controller.moveView(nested, nested)).isFalse()

      // Cannot move nested into its own descendant
      assertThat(controller.canMoveView(nested, deepNested)).isFalse()
      assertThat(controller.moveView(nested, deepNested)).isFalse()

      // Cannot move nested into rejecting container or occupied RootWorkspaceView
      assertThat(controller.canMoveView(nested, rejectingContainer)).isFalse()
      assertThat(controller.canMoveView(nested, root)).isFalse()

      // Eligible containers for nested should ONLY include siblingContainer
      val eligible = controller.findEligibleContainersForMove(root, nested)
      assertThat(eligible).containsExactly(siblingContainer)

      // Reparenting nested into siblingContainer succeeds
      assertThat(controller.moveView(nested, siblingContainer)).isTrue()
      assertThat(nested.parent).isEqualTo(siblingContainer)
      assertThat(siblingContainer[0]).isEqualTo(nested)
      assertThat(deepNested.parent).isEqualTo(nested)
    }
  }

  @Test
  fun `non-drag move coalesces into a single ViewMovedAction in UndoManager`() {
    requiresActivity {
      val undoManager = UndoManager()
      val listener =
        object : IViewGroup.SingleOnHierarchyChangeListener() {
          override fun onViewAdded(group: IViewGroup, view: IView, index: Int) {
            val last = undoManager.peekUndo()
            val action =
              if (last is ViewRemovedAction && last.child == view) {
                undoManager.popUndo()
                ViewMovedAction(view, last.parent, group, last.index, index)
              } else {
                ViewAddedAction(view, group, index)
              }
            undoManager.push(action)
          }

          override fun onViewRemoved(group: IViewGroup, view: IView, index: Int) {
            undoManager.push(ViewRemovedAction(view, group, index))
          }
        }

      val source = TestUiViewGroup(this)
      val target = TestUiViewGroup(this)
      val childA = createLeaf()
      val childB = createLeaf()

      source.addChild(0, childA)
      source.addChild(1, childB)

      source.addOnHierarchyChangeListener(listener)
      target.addOnHierarchyChangeListener(listener)

      // Move childA from source[0] to target[0]
      assertThat(controller.moveView(childA, target)).isTrue()
      assertThat(source.childCount).isEqualTo(1)
      assertThat(target.childCount).isEqualTo(1)
      assertThat(target[0]).isEqualTo(childA)
      assertThat(undoManager.peekUndo()).isInstanceOf(ViewMovedAction::class.java)

      // Single undo restores childA back to source[0]
      undoManager.undo()
      assertThat(source.childCount).isEqualTo(2)
      assertThat(source[0]).isEqualTo(childA)
      assertThat(source[1]).isEqualTo(childB)
      assertThat(target.childCount).isEqualTo(0)
      assertThat(undoManager.canUndo()).isFalse()

      // Single redo moves childA back to target[0]
      undoManager.redo()
      assertThat(source.childCount).isEqualTo(1)
      assertThat(target.childCount).isEqualTo(1)
      assertThat(target[0]).isEqualTo(childA)
    }
  }

  @Test
  fun `WidgetDragListener delegates drag start validation and drop placement to shared controller`() {
    requiresActivity {
      val container = TestUiViewGroup(this)
      val childGroup = TestUiViewGroup(this)
      val descendantGroup = TestUiViewGroup(this)
      container.addChild(0, childGroup)
      childGroup.addChild(0, descendantGroup)

      val placeholder = PlaceholderView(View(this))
      val dragListenerOnDescendant = WidgetDragListener(descendantGroup, placeholder, 8, controller)
      val dragListenerOnContainer = WidgetDragListener(container, placeholder, 8, controller)

      val clipDesc = ClipDescription("widget", arrayOf(DRAGGING_WIDGET_MIME))

      // Dragging childGroup over its own descendant must be rejected on ACTION_DRAG_STARTED
      val invalidStartEvent = mock<DragEvent>()
      whenever(invalidStartEvent.action).thenReturn(DragEvent.ACTION_DRAG_STARTED)
      whenever(invalidStartEvent.clipDescription).thenReturn(clipDesc)
      whenever(invalidStartEvent.localState).thenReturn(childGroup)
      assertThat(dragListenerOnDescendant.onDrag(descendantGroup.view, invalidStartEvent)).isFalse()

      // Dragging a new UiWidget into container succeeds on ACTION_DRAG_STARTED and ACTION_DROP
      val widget = TestUiWidget()
      val validStartEvent = mock<DragEvent>()
      whenever(validStartEvent.action).thenReturn(DragEvent.ACTION_DRAG_STARTED)
      whenever(validStartEvent.clipDescription).thenReturn(clipDesc)
      whenever(validStartEvent.localState).thenReturn(widget)
      assertThat(dragListenerOnContainer.onDrag(container.view, validStartEvent)).isTrue()

      container.addChild(1, placeholder)
      val dropEvent = mock<DragEvent>()
      whenever(dropEvent.action).thenReturn(DragEvent.ACTION_DROP)
      whenever(dropEvent.localState).thenReturn(widget)
      assertThat(dragListenerOnContainer.onDrag(container.view, dropEvent)).isTrue()
      assertThat(container.childCount).isEqualTo(2)
      assertThat(container[1].name).isEqualTo(Button::class.qualifiedName)
    }
  }
}
