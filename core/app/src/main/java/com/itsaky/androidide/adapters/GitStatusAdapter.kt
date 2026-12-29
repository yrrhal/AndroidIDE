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

import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.itsaky.androidide.R
import com.itsaky.androidide.databinding.LayoutGitSectionHeaderBinding
import com.itsaky.androidide.databinding.LayoutGitStatusItemBinding
import com.itsaky.androidide.git.GitChangeType
import com.itsaky.androidide.git.GitFileStatus

sealed class GitStatusListItem {
  data class SectionHeader(val title: String) : GitStatusListItem()

  data class FileEntry(val status: GitFileStatus) : GitStatusListItem()

  data class CleanMessage(val message: String) : GitStatusListItem()
}

/** RecyclerView adapter displaying grouped Git working tree status entries. */
class GitStatusAdapter(
  private val onFileClick: (GitFileStatus) -> Unit,
  private val onStageToggle: (GitFileStatus) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

  companion object {
    private const val VIEW_TYPE_HEADER = 0
    private const val VIEW_TYPE_FILE = 1
    private const val VIEW_TYPE_CLEAN = 2

    private val COLOR_ADDED = Color.parseColor("#2E7D32")
    private val COLOR_MODIFIED = Color.parseColor("#EF6C00")
    private val COLOR_DELETED = Color.parseColor("#C62828")
    private val COLOR_UNTRACKED = Color.parseColor("#1565C0")
    private val COLOR_CONFLICT = Color.parseColor("#AD1457")
  }

  private val items = mutableListOf<GitStatusListItem>()

  fun submitItems(newItems: List<GitStatusListItem>) {
    items.clear()
    items.addAll(newItems)
    notifyDataSetChanged()
  }

  override fun getItemViewType(position: Int): Int =
    when (items[position]) {
      is GitStatusListItem.SectionHeader -> VIEW_TYPE_HEADER
      is GitStatusListItem.FileEntry -> VIEW_TYPE_FILE
      is GitStatusListItem.CleanMessage -> VIEW_TYPE_CLEAN
    }

  override fun getItemCount(): Int = items.size

  override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
    val inflater = LayoutInflater.from(parent.context)
    return when (viewType) {
      VIEW_TYPE_HEADER,
      VIEW_TYPE_CLEAN -> {
        HeaderViewHolder(LayoutGitSectionHeaderBinding.inflate(inflater, parent, false))
      }
      else -> {
        FileViewHolder(LayoutGitStatusItemBinding.inflate(inflater, parent, false))
      }
    }
  }

  override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
    when (val item = items[position]) {
      is GitStatusListItem.SectionHeader -> {
        (holder as HeaderViewHolder).binding.sectionTitle.text = item.title
      }
      is GitStatusListItem.CleanMessage -> {
        (holder as HeaderViewHolder).binding.sectionTitle.text = item.message
      }
      is GitStatusListItem.FileEntry -> {
        val status = item.status
        val binding = (holder as FileViewHolder).binding
        binding.statusBadge.text = status.changeType.shortCode
        binding.statusBadge.setTextColor(colorForChangeType(status.changeType))
        binding.filePath.text = status.path

        binding.stageToggle.setOnCheckedChangeListener(null)
        binding.stageToggle.isChecked = status.isStaged
        binding.stageToggle.contentDescription =
          binding.root.context.getString(
            if (status.isStaged) R.string.git_unstage_file else R.string.git_stage_file
          )
        binding.stageToggle.setOnCheckedChangeListener { _, _ -> onStageToggle(status) }

        binding.root.setOnClickListener { onFileClick(status) }
      }
    }
  }

  private fun colorForChangeType(type: GitChangeType): Int =
    when (type) {
      GitChangeType.ADDED -> COLOR_ADDED
      GitChangeType.MODIFIED,
      GitChangeType.RENAMED -> COLOR_MODIFIED
      GitChangeType.DELETED -> COLOR_DELETED
      GitChangeType.UNTRACKED -> COLOR_UNTRACKED
      GitChangeType.CONFLICTING -> COLOR_CONFLICT
    }

  private class HeaderViewHolder(val binding: LayoutGitSectionHeaderBinding) :
    RecyclerView.ViewHolder(binding.root)

  private class FileViewHolder(val binding: LayoutGitStatusItemBinding) :
    RecyclerView.ViewHolder(binding.root)
}
