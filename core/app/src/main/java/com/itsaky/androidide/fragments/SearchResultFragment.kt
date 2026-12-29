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
package com.itsaky.androidide.fragments

import android.os.Bundle
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import com.itsaky.androidide.adapters.SearchListAdapter
import com.itsaky.androidide.databinding.FragmentSearchResultsBinding
import com.itsaky.androidide.resources.R

class SearchResultFragment :
  EmptyStateFragment<FragmentSearchResultsBinding>(FragmentSearchResultsBinding::inflate) {

  private data class ReplaceBarState(
    val enabled: Boolean,
    val selectedMatches: Int,
    val selectedFiles: Int,
    val onReplaceSelected: (() -> Unit)?,
    val onReplaceAll: (() -> Unit)?
  )

  private var unsavedAdapter: SearchListAdapter? = null
  private var pendingReplaceBarState: ReplaceBarState? = null

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)

    val noOp: (Any) -> Unit = {}
    binding.searchResultsList.apply {
      layoutManager = LinearLayoutManager(requireContext())
      adapter = unsavedAdapter ?: SearchListAdapter(emptyMap(), noOp, noOp)
    }
    unsavedAdapter = null

    pendingReplaceBarState?.let {
      applyReplaceBarState(it)
      pendingReplaceBarState = null
    }

    checkIsEmpty()
  }

  override fun onDestroyView() {
    super.onDestroyView()
    unsavedAdapter = null
  }

  fun setAdapter(adapter: SearchListAdapter) {
    _binding?.searchResultsList?.let { list -> list.adapter = adapter }
      ?: run { unsavedAdapter = adapter }
    if (!adapter.isReplaceMode) {
      configureReplaceMode(enabled = false)
    }
    checkIsEmpty()
  }

  fun configureReplaceMode(
    enabled: Boolean,
    selectedMatches: Int = 0,
    selectedFiles: Int = 0,
    onReplaceSelected: (() -> Unit)? = null,
    onReplaceAll: (() -> Unit)? = null
  ) {
    val state = ReplaceBarState(
      enabled = enabled,
      selectedMatches = selectedMatches,
      selectedFiles = selectedFiles,
      onReplaceSelected = onReplaceSelected,
      onReplaceAll = onReplaceAll
    )
    if (_binding != null) {
      applyReplaceBarState(state)
    } else {
      pendingReplaceBarState = state
    }
  }

  fun updateReplaceSelectionSummary(selectedMatches: Int, selectedFiles: Int) {
    val b = _binding ?: return
    b.replaceSummary.text = getString(
      R.string.msg_replace_selection_summary,
      selectedMatches,
      selectedFiles
    )
    b.btnReplaceSelected.isEnabled = selectedMatches > 0
  }

  private fun applyReplaceBarState(state: ReplaceBarState) {
    val b = _binding ?: return
    if (!state.enabled) {
      b.replaceBar.visibility = View.GONE
      b.btnReplaceSelected.setOnClickListener(null)
      b.btnReplaceAll.setOnClickListener(null)
      return
    }

    b.replaceBar.visibility = View.VISIBLE
    updateReplaceSelectionSummary(state.selectedMatches, state.selectedFiles)
    b.btnReplaceSelected.setOnClickListener { state.onReplaceSelected?.invoke() }
    b.btnReplaceAll.setOnClickListener { state.onReplaceAll?.invoke() }
  }

  private fun checkIsEmpty() {
    emptyStateViewModel.isEmpty.value = _binding?.searchResultsList?.adapter?.itemCount == 0
  }
}