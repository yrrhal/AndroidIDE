/**
 * This file is part of AndroidIDE.
 *
 * AndroidIDE is free software: you can redistribute it and/or modify it under the terms of the GNU
 * General Public License as published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * AndroidIDE is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
 * even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndroidIDE. If not,
 * see <https:></https:>//www.gnu.org/licenses/>.
 */
package com.itsaky.androidide.adapters

import android.graphics.PorterDuff.Mode.SRC_ATOP
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView.Adapter
import androidx.recyclerview.widget.RecyclerView.ViewHolder
import com.blankj.utilcode.util.ThreadUtils
import com.itsaky.androidide.R
import com.itsaky.androidide.adapters.SearchListAdapter.VH
import com.itsaky.androidide.databinding.LayoutSearchResultGroupBinding
import com.itsaky.androidide.databinding.LayoutSearchResultItemBinding
import com.itsaky.androidide.models.FileExtension
import com.itsaky.androidide.models.SearchResult
import com.itsaky.androidide.syntax.colorschemes.SchemeAndroidIDE
import com.itsaky.androidide.syntax.highlighters.JavaHighlighter
import com.itsaky.androidide.utils.resolveAttr
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CompletableFuture

class SearchListAdapter(
  private val results: Map<File, List<SearchResult>?>,
  private val onFileClick: (File) -> Unit,
  private val onMatchClick: (SearchResult) -> Unit,
  private val keys: List<File>,
  val isReplaceMode: Boolean = false,
  private val onSelectionChanged: ((selectedMatches: Int, selectedFiles: Int) -> Unit)? = null,
) : Adapter<VH>() {

  private val selectedMatches: MutableSet<SearchResult> =
    Collections.newSetFromMap(IdentityHashMap())

  init {
    if (isReplaceMode) {
      results.values.forEach { list -> list?.let { selectedMatches.addAll(it) } }
    }
  }

  constructor(
    results: Map<File, List<SearchResult>?>,
    onFileClick: (File) -> Unit,
    onMatchClick: (SearchResult) -> Unit,
  ) : this(results, onFileClick, onMatchClick, results.keys.toList(), false, null)

  constructor(
    results: Map<File, List<SearchResult>?>,
    onFileClick: (File) -> Unit,
    onMatchClick: (SearchResult) -> Unit,
    isReplaceMode: Boolean,
    onSelectionChanged: ((selectedMatches: Int, selectedFiles: Int) -> Unit)? = null,
  ) : this(
    results,
    onFileClick,
    onMatchClick,
    results.keys.toList(),
    isReplaceMode,
    onSelectionChanged,
  )

  fun getSelectedResults(): Map<File, List<SearchResult>> {
    val selected = LinkedHashMap<File, List<SearchResult>>()
    for (file in keys) {
      val matches = results[file].orEmpty().filter { selectedMatches.contains(it) }
      if (matches.isNotEmpty()) {
        selected[file] = matches
      }
    }
    return selected
  }

  fun getAllResults(): Map<File, List<SearchResult>> {
    val all = LinkedHashMap<File, List<SearchResult>>()
    for (file in keys) {
      val matches = results[file].orEmpty()
      if (matches.isNotEmpty()) {
        all[file] = matches
      }
    }
    return all
  }

  fun getSelectedMatchCount(): Int = selectedMatches.size

  fun getSelectedFileCount(): Int {
    var count = 0
    for (file in keys) {
      if (results[file].orEmpty().any { selectedMatches.contains(it) }) {
        count++
      }
    }
    return count
  }

  private fun notifySelectionChanged() {
    onSelectionChanged?.invoke(getSelectedMatchCount(), getSelectedFileCount())
  }

  override fun onCreateViewHolder(p1: ViewGroup, p2: Int): VH {
    return VH(LayoutSearchResultGroupBinding.inflate(LayoutInflater.from(p1.context), p1, false))
  }

  override fun onBindViewHolder(p1: VH, p2: Int) {
    val binding = p1.binding
    val file = keys[p2]
    val matches = results[file] ?: listOf()
    val color = binding.icon.context.resolveAttr(R.attr.colorPrimary)
    binding.title.text = file.name
    binding.icon.setImageResource(FileExtension.Factory.forFile(file).icon)
    binding.icon.setColorFilter(color, SRC_ATOP)

    val childAdapter = ChildAdapter(matches) { notifySelectionChanged() }
    binding.items.layoutManager = LinearLayoutManager(binding.items.context)
    binding.items.adapter = childAdapter

    if (isReplaceMode) {
      binding.fileCheckbox.visibility = View.VISIBLE
      val fileCheckListener =
        android.widget.CompoundButton.OnCheckedChangeListener { _, isChecked ->
          if (isChecked) {
            selectedMatches.addAll(matches)
          } else {
            matches.forEach { selectedMatches.remove(it) }
          }
          childAdapter.notifyDataSetChanged()
          notifySelectionChanged()
        }
      childAdapter.onFileCheckboxSync = { updateFileCheckbox(binding, matches, fileCheckListener) }
      updateFileCheckbox(binding, matches, fileCheckListener)
    } else {
      binding.fileCheckbox.setOnCheckedChangeListener(null)
      binding.fileCheckbox.visibility = View.GONE
    }

    binding.item.setOnClickListener { onFileClick(file) }
  }

  private fun updateFileCheckbox(
    binding: LayoutSearchResultGroupBinding,
    matches: List<SearchResult>,
    listener: android.widget.CompoundButton.OnCheckedChangeListener?,
  ) {
    val allSelected = matches.isNotEmpty() && matches.all { selectedMatches.contains(it) }
    binding.fileCheckbox.setOnCheckedChangeListener(null)
    binding.fileCheckbox.isChecked = allSelected
    binding.fileCheckbox.setOnCheckedChangeListener(listener)
  }

  override fun getItemCount(): Int {
    return results.size
  }

  inner class ChildAdapter(
    val matches: List<SearchResult>,
    private val onMatchSelectionToggled: () -> Unit,
  ) : Adapter<ChildVH>() {

    var onFileCheckboxSync: (() -> Unit)? = null

    override fun onCreateViewHolder(p1: ViewGroup, p2: Int): ChildVH {
      return ChildVH(
        LayoutSearchResultItemBinding.inflate(LayoutInflater.from(p1.context), p1, false)
      )
    }

    override fun onBindViewHolder(p1: ChildVH, p2: Int) {
      val match = matches[p2]
      val binding = p1.binding
      CompletableFuture.runAsync {
        try {
          val scheme = SchemeAndroidIDE.newInstance(binding.text.context)
          val sb = JavaHighlighter().highlight(scheme, match.line, match.match)
          ThreadUtils.runOnUiThread { binding.text.text = sb }
        } catch (e: Exception) {
          ThreadUtils.runOnUiThread { binding.text.text = match.line ?: match.match }
        }
      }

      if (isReplaceMode) {
        binding.matchCheckbox.visibility = View.VISIBLE
        binding.matchCheckbox.setOnCheckedChangeListener(null)
        binding.matchCheckbox.isChecked = selectedMatches.contains(match)
        binding.matchCheckbox.setOnCheckedChangeListener { _, isChecked ->
          if (isChecked) {
            selectedMatches.add(match)
          } else {
            selectedMatches.remove(match)
          }
          onFileCheckboxSync?.invoke()
          onMatchSelectionToggled()
        }

        val preview = match.previewLine ?: match.replacement
        if (preview != null) {
          binding.replacementPreview.visibility = View.VISIBLE
          binding.replacementPreview.text = "→ $preview"
        } else {
          binding.replacementPreview.visibility = View.GONE
        }
      } else {
        binding.matchCheckbox.setOnCheckedChangeListener(null)
        binding.matchCheckbox.visibility = View.GONE
        binding.replacementPreview.visibility = View.GONE
      }

      binding.root.setOnClickListener { onMatchClick(match) }
    }

    override fun getItemCount(): Int {
      return matches.size
    }
  }

  class VH(val binding: LayoutSearchResultGroupBinding) : ViewHolder(binding.root)

  class ChildVH(val binding: LayoutSearchResultItemBinding) : ViewHolder(binding.root)
}
