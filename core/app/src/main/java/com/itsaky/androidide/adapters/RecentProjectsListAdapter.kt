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

package com.itsaky.androidide.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.itsaky.androidide.databinding.LayoutRecentProjectItemBinding
import com.itsaky.androidide.models.RecentProject
import com.itsaky.androidide.utils.RecentProjectsManager

/**
 * Adapter for displaying recently opened, created, or cloned projects on the home screen.
 */
class RecentProjectsListAdapter(
  private val onProjectClick: (RecentProject) -> Unit,
  private val onRemoveClick: (RecentProject) -> Unit
) : ListAdapter<RecentProject, RecentProjectsListAdapter.VH>(DIFF_CALLBACK) {

  class VH(val binding: LayoutRecentProjectItemBinding) : RecyclerView.ViewHolder(binding.root)

  companion object {
    private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<RecentProject>() {
      override fun areItemsTheSame(oldItem: RecentProject, newItem: RecentProject): Boolean {
        return oldItem.path == newItem.path
      }

      override fun areContentsTheSame(oldItem: RecentProject, newItem: RecentProject): Boolean {
        return oldItem == newItem
      }
    }
  }

  override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
    val binding = LayoutRecentProjectItemBinding.inflate(
      LayoutInflater.from(parent.context),
      parent,
      false
    )
    return VH(binding)
  }

  override fun onBindViewHolder(holder: VH, position: Int) {
    val project = getItem(position)
    holder.binding.apply {
      projectName.text = project.name
      projectPath.text = RecentProjectsManager.formatReadablePath(project.path)
      root.setOnClickListener { onProjectClick(project) }
      removeProject.setOnClickListener { onRemoveClick(project) }
    }
  }
}
