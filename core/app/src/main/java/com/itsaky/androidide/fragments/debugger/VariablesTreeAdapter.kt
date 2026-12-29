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

package com.itsaky.androidide.fragments.debugger

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.blankj.utilcode.util.SizeUtils
import com.itsaky.androidide.databinding.ItemDebuggerVariableBinding
import com.itsaky.androidide.debugger.model.DebugVariable

/**
 * Expandable tree RecyclerView adapter for local variables and lazily loaded object fields /
 * array elements.
 */
class VariablesTreeAdapter(
  private val onExpandRequested: (position: Int, variable: DebugVariable) -> Unit
) : RecyclerView.Adapter<VariablesTreeAdapter.VariableViewHolder>() {

  private val visibleItems = mutableListOf<DebugVariable>()

  fun submitRootVariables(variables: List<DebugVariable>) {
    visibleItems.clear()
    visibleItems.addAll(variables)
    notifyDataSetChanged()
  }

  /**
   * Inserts loaded [children] directly below [parentPosition] and marks the parent expanded.
   */
  fun setExpandedChildren(parentPosition: Int, children: List<DebugVariable>) {
    if (parentPosition !in visibleItems.indices) return
    val parent = visibleItems[parentPosition]
    if (parent.isExpanded) return
    visibleItems[parentPosition] = parent.copy(isExpanded = true, children = children)
    if (children.isNotEmpty()) {
      visibleItems.addAll(parentPosition + 1, children)
    }
    notifyDataSetChanged()
  }

  /**
   * Collapses an expanded variable node and removes all its visible descendants.
   */
  fun collapseAt(parentPosition: Int) {
    if (parentPosition !in visibleItems.indices) return
    val parent = visibleItems[parentPosition]
    if (!parent.isExpanded) return
    visibleItems[parentPosition] = parent.copy(isExpanded = false)
    var removeIdx = parentPosition + 1
    while (removeIdx < visibleItems.size && visibleItems[removeIdx].depth > parent.depth) {
      visibleItems.removeAt(removeIdx)
    }
    notifyDataSetChanged()
  }

  override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VariableViewHolder {
    val binding = ItemDebuggerVariableBinding.inflate(
      LayoutInflater.from(parent.context),
      parent,
      false
    )
    return VariableViewHolder(binding)
  }

  override fun getItemCount(): Int = visibleItems.size

  override fun onBindViewHolder(holder: VariableViewHolder, position: Int) {
    val variable = visibleItems[position]
    holder.bind(variable) {
      val currentPos = holder.bindingAdapterPosition
      if (currentPos == RecyclerView.NO_POSITION) return@bind
      val item = visibleItems[currentPos]
      if (!item.isExpandable) return@bind
      if (item.isExpanded) {
        collapseAt(currentPos)
      } else if (item.children.isNotEmpty()) {
        setExpandedChildren(currentPos, item.children)
      } else {
        onExpandRequested(currentPos, item)
      }
    }
  }

  class VariableViewHolder(
    private val binding: ItemDebuggerVariableBinding
  ) : RecyclerView.ViewHolder(binding.root) {

    fun bind(variable: DebugVariable, onClick: () -> Unit) {
      val indentPx = SizeUtils.dp2px((variable.depth * 14).toFloat())
      binding.root.setPaddingRelative(
        indentPx + SizeUtils.dp2px(6f),
        binding.root.paddingTop,
        binding.root.paddingEnd,
        binding.root.paddingBottom
      )

      binding.varExpandIndicator.text = when {
        !variable.isExpandable -> ""
        variable.isExpanded -> "▾"
        else -> "▸"
      }
      binding.varName.text = "${variable.name} ="
      binding.varValue.text = if (variable.typeName.isNotEmpty()) {
        "${variable.value} (${variable.typeName})"
      } else {
        variable.value
      }
      binding.root.setOnClickListener { onClick() }
    }
  }
}
