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
import com.itsaky.androidide.databinding.ItemDebuggerFrameBinding
import com.itsaky.androidide.debugger.model.DebugStackFrame

/**
 * RecyclerView adapter displaying clickable call stack frames in [DebuggerFragment].
 */
class StackFramesAdapter(
  private val onFrameClicked: (index: Int, frame: DebugStackFrame) -> Unit
) : RecyclerView.Adapter<StackFramesAdapter.FrameViewHolder>() {

  private var frames: List<DebugStackFrame> = emptyList()
  private var selectedIndex: Int = 0

  fun submitFrames(newFrames: List<DebugStackFrame>, selected: Int) {
    frames = newFrames
    selectedIndex = selected
    notifyDataSetChanged()
  }

  override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FrameViewHolder {
    val binding = ItemDebuggerFrameBinding.inflate(
      LayoutInflater.from(parent.context),
      parent,
      false
    )
    return FrameViewHolder(binding)
  }

  override fun getItemCount(): Int = frames.size

  override fun onBindViewHolder(holder: FrameViewHolder, position: Int) {
    val frame = frames[position]
    holder.bind(frame, position == selectedIndex) {
      onFrameClicked(position, frame)
    }
  }

  class FrameViewHolder(
    private val binding: ItemDebuggerFrameBinding
  ) : RecyclerView.ViewHolder(binding.root) {

    fun bind(frame: DebugStackFrame, isSelected: Boolean, onClick: () -> Unit) {
      val simpleClass = frame.className.substringAfterLast('.')
      binding.frameTitle.text = "$simpleClass.${frame.methodName}()"
      binding.frameSubtitle.text = buildString {
        append(frame.sourceFile ?: frame.className)
        if (frame.lineNumber > 0) {
          append(':')
          append(frame.lineNumber)
        }
      }
      binding.root.alpha = if (isSelected) 1.0f else 0.78f
      binding.root.setOnClickListener { onClick() }
    }
  }
}
