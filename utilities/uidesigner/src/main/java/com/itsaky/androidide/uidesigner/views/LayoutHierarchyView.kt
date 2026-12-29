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

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextUtils.TruncateAt.MIDDLE
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.View.OnClickListener
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.updateMarginsRelative
import androidx.core.view.updatePaddingRelative
import com.blankj.utilcode.util.SizeUtils
import com.google.android.material.textview.MaterialTextView
import com.itsaky.androidide.inflater.IView
import com.itsaky.androidide.uidesigner.R
import com.itsaky.androidide.utils.resolveAttr

/**
 * A view that shows component hierarchy in the UI Designer.
 *
 * @author Akash Yadav
 */
class LayoutHierarchyView
@JvmOverloads
constructor(
  context: Context,
  attrs: AttributeSet? = null,
  defStyleAttr: Int = 0,
  defStyleRes: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr, defStyleRes) {

  interface HierarchyActionListener {
    fun canMoveUp(view: IView): Boolean

    fun canMoveDown(view: IView): Boolean

    fun canMoveToContainer(view: IView): Boolean

    fun canAddChildWidget(view: IView): Boolean

    fun onMoveUp(view: IView)

    fun onMoveDown(view: IView)

    fun onMoveToContainer(view: IView)

    fun onAddChildWidget(view: IView)
  }

  private val rowToIView = mutableMapOf<HierarchyRow, IView>()
  private val iViewToRow = mutableMapOf<IView, HierarchyRow>()
  private var onClick: ((IView) -> Unit)? = null
  private var actionListener: HierarchyActionListener? = null
  private var pendingFocusView: IView? = null
  private var pendingFocusActionButton = false

  private val clickListener = OnClickListener { view ->
    val row = view.parent as? HierarchyRow ?: return@OnClickListener
    onClick?.let { click -> rowToIView[row]?.let(click) }
  }

  private val paint = Paint()
  private val pointRadius = SizeUtils.dp2px(3f).toFloat()
  private val dp8 = SizeUtils.dp2px(8f)
  private val dp16 = dp8 * 2

  companion object {
    internal const val MENU_MOVE_UP = 1
    internal const val MENU_MOVE_DOWN = 2
    internal const val MENU_MOVE_TO_CONTAINER = 3
    internal const val MENU_ADD_CHILD = 4
  }

  init {
    orientation = VERTICAL

    paint.color = context.resolveAttr(R.attr.colorOutline)
    paint.strokeWidth = SizeUtils.dp2px(1f).toFloat()
    paint.isAntiAlias = true
  }

  fun clear() {
    removeAllViews()
    rowToIView.clear()
    iViewToRow.clear()
    pendingFocusView = null
    pendingFocusActionButton = false
  }

  fun setupWithView(
    view: IView,
    onClick: ((IView) -> Unit)? = null,
    actionListener: HierarchyActionListener? = null,
  ) {
    val hadFocus = hasFocus()
    var focusedTarget = pendingFocusView
    var focusActionButton = pendingFocusActionButton

    if (focusedTarget == null && hadFocus) {
      for ((row, model) in rowToIView) {
        if (row.actionsButton.hasFocus()) {
          focusedTarget = model
          focusActionButton = true
          break
        }
        if (row.labelView.hasFocus() || row.hasFocus()) {
          focusedTarget = model
          focusActionButton = false
          break
        }
      }
    }

    pendingFocusView = null
    pendingFocusActionButton = false

    removeAllViews()
    rowToIView.clear()
    iViewToRow.clear()

    this.onClick = onClick
    this.actionListener = actionListener
    addViews(view, 1)

    if (focusedTarget != null || hadFocus) {
      val targetRow = focusedTarget?.let { iViewToRow[it] } ?: (getChildAt(0) as? HierarchyRow)
      val focusView =
        if (focusActionButton && targetRow?.actionsButton?.visibility == View.VISIBLE) {
          targetRow.actionsButton
        } else {
          targetRow?.labelView
        }
      focusView?.post { focusView.requestFocus() }
    }
  }

  private fun addViews(view: IView, depth: Int) {
    val row =
      HierarchyRow(context, depth, dp16).apply {
        labelView.text = view.tag
        labelView.setOnClickListener(clickListener)

        if (actionListener != null) {
          actionsButton.visibility = View.VISIBLE
          val contentDesc =
            context.getString(R.string.content_desc_uidesigner_view_actions, view.tag)
          actionsButton.contentDescription = contentDesc
          TooltipCompat.setTooltipText(actionsButton, contentDesc)
          actionsButton.setOnClickListener { anchor -> showRowActionsMenu(view, anchor) }
        } else {
          actionsButton.visibility = View.GONE
        }
      }
    addView(row)

    if (view is com.itsaky.androidide.inflater.IViewGroup) {
      row.descendantCount = computeChildCount(view)
      view.forEach { addViews(it, depth + 1) }
    }

    rowToIView[row] = view
    iViewToRow[view] = row
  }

  internal fun showRowActionsMenu(view: IView, anchor: View): PopupMenu? {
    val listener = this.actionListener ?: return null
    val popup = PopupMenu(context, anchor)
    popup.menu.apply {
      add(Menu.NONE, MENU_MOVE_UP, 0, R.string.action_uidesigner_move_up).isEnabled =
        listener.canMoveUp(view)
      add(Menu.NONE, MENU_MOVE_DOWN, 1, R.string.action_uidesigner_move_down).isEnabled =
        listener.canMoveDown(view)
      add(Menu.NONE, MENU_MOVE_TO_CONTAINER, 2, R.string.action_uidesigner_move_to_container)
        .isEnabled = listener.canMoveToContainer(view)
      if (listener.canAddChildWidget(view)) {
        add(Menu.NONE, MENU_ADD_CHILD, 3, R.string.action_uidesigner_add_child_widget)
      }
    }

    popup.setOnMenuItemClickListener { item ->
      when (item.itemId) {
        MENU_MOVE_UP -> {
          pendingFocusView = view
          pendingFocusActionButton = true
          listener.onMoveUp(view)
          true
        }
        MENU_MOVE_DOWN -> {
          pendingFocusView = view
          pendingFocusActionButton = true
          listener.onMoveDown(view)
          true
        }
        MENU_MOVE_TO_CONTAINER -> {
          pendingFocusView = view
          pendingFocusActionButton = true
          listener.onMoveToContainer(view)
          true
        }
        MENU_ADD_CHILD -> {
          listener.onAddChildWidget(view)
          true
        }
        else -> false
      }
    }

    popup.show()
    return popup
  }

  private fun computeChildCount(view: com.itsaky.androidide.inflater.IViewGroup): Int {
    var count = view.childCount
    view.forEachIndexed { index, child ->
      if (index != view.childCount - 1 && child is com.itsaky.androidide.inflater.IViewGroup) {
        count += computeChildCount(child)
      }
    }
    return count
  }

  override fun dispatchDraw(canvas: Canvas) {
    super.dispatchDraw(canvas)

    if (childCount == 0) {
      return
    }

    for (i in 0 until childCount) {
      drawView(getChildAt(i) as HierarchyRow, canvas)
    }
  }

  private fun drawView(view: HierarchyRow, canvas: Canvas) {

    val left = view.left
    val top = view.top
    val h = view.height

    val mid = top + (h / 2)
    val pX = left.toFloat()
    val pY = mid.toFloat()

    if (view.hasChildren) {
      canvas.drawRect(
        left - pointRadius,
        mid - pointRadius,
        left + pointRadius,
        mid + pointRadius,
        paint,
      )

      val endY = pY + (h * view.descendantCount)
      canvas.drawLine(pX, pY, pX, endY, paint)
    } else {
      canvas.drawCircle(pX, pY, pointRadius, paint)
    }
    if (view.depth > 1) {
      canvas.drawLine(pX - dp16, pY, pX, pY, paint)
    }
  }

  @SuppressLint("ViewConstructor")
  class HierarchyRow(context: Context, var depth: Int, private val offset: Int) :
    LinearLayout(context) {

    var descendantCount = 0
    val hasChildren: Boolean
      get() = descendantCount > 0

    val labelView: MaterialTextView
    val actionsButton: AppCompatImageButton

    init {
      orientation = HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      val rowHeight = SizeUtils.dp2px(48f)
      layoutParams =
        MarginLayoutParams(LayoutParams.MATCH_PARENT, rowHeight).apply {
          updateMarginsRelative(start = depth * offset)
        }

      labelView =
        MaterialTextView(context).apply {
          maxLines = 1
          isClickable = true
          isFocusable = true
          ellipsize = MIDDLE
          gravity = Gravity.CENTER_VERTICAL
          layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
          setBackgroundResource(R.drawable.bg_ripple)
          setTextAppearance(R.style.TextAppearance_Material3_BodyMedium)
          setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
          updatePaddingRelative(start = offset, end = offset / 2)
        }

      actionsButton =
        AppCompatImageButton(context).apply {
          isClickable = true
          isFocusable = true
          minimumWidth = rowHeight
          minimumHeight = rowHeight
          layoutParams = LayoutParams(rowHeight, rowHeight)
          setBackgroundResource(R.drawable.bg_ripple)
          setImageResource(R.drawable.ic_more_vert)
          imageTintList = ColorStateList.valueOf(context.resolveAttr(R.attr.colorOnSurface))
          visibility = View.GONE
        }

      addView(labelView)
      addView(actionsButton)
    }
  }
}
