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

package com.itsaky.androidide.ui

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.itsaky.androidide.activities.editor.EditorHandlerActivity
import com.itsaky.androidide.databinding.LayoutQuickOpenDialogBinding
import com.itsaky.androidide.databinding.LayoutQuickOpenItemBinding
import com.itsaky.androidide.models.FileExtension
import com.itsaky.androidide.resources.R
import com.itsaky.androidide.utils.DialogUtils
import com.itsaky.androidide.utils.IndexedFile
import com.itsaky.androidide.utils.ProjectFileCache
import com.itsaky.androidide.utils.ProjectFileIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Modal quick file switcher dialog that indexes project files asynchronously and filters
 * them in real time by substring and fuzzy path matching.
 */
object QuickOpenDialog {

  fun show(
    activity: EditorHandlerActivity,
    projectDir: File,
    fileCache: ProjectFileCache,
    openedFiles: Set<String>,
    recentFiles: List<String>,
    onFileSelected: (File) -> Unit,
  ): AlertDialog {
    val binding = LayoutQuickOpenDialogBinding.inflate(LayoutInflater.from(activity))
    val dialogScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var dialog: AlertDialog? = null
    var indexedFiles: List<IndexedFile> = fileCache.getCached(projectDir) ?: emptyList()
    var isScanning = indexedFiles.isEmpty() && !fileCache.isValidFor(projectDir)
    var filterJob: Job? = null

    val adapter = QuickOpenAdapter { selected ->
      dialog?.dismiss()
      onFileSelected(selected.file)
    }

    binding.resultsList.layoutManager = LinearLayoutManager(activity)
    binding.resultsList.adapter = adapter

    fun renderResults(results: List<IndexedFile>) {
      adapter.submitList(results)
      val showEmpty = !isScanning && results.isEmpty()
      binding.emptyView.visibility = if (showEmpty) View.VISIBLE else View.GONE
      binding.resultsList.visibility = if (showEmpty) View.GONE else View.VISIBLE
    }

    fun scheduleFilter(query: String) {
      filterJob?.cancel()
      val snapshot = indexedFiles
      filterJob = dialogScope.launch {
        val ranked = withContext(Dispatchers.Default) {
          ProjectFileIndex.filterAndRank(
            files = snapshot,
            query = query,
            openedFiles = openedFiles,
            recentFiles = recentFiles,
          )
        }
        renderResults(ranked)
      }
    }

    binding.searchInput.doAfterTextChanged { editable ->
      scheduleFilter(editable?.toString().orEmpty())
    }

    binding.searchInput.setOnEditorActionListener { _, actionId, _ ->
      if (actionId == EditorInfo.IME_ACTION_GO ||
        actionId == EditorInfo.IME_ACTION_SEARCH ||
        actionId == EditorInfo.IME_ACTION_DONE
      ) {
        val first = adapter.firstItemOrNull()
        if (first != null) {
          dialog?.dismiss()
          onFileSelected(first.file)
          return@setOnEditorActionListener true
        }
      }
      false
    }

    dialog = DialogUtils.newMaterialDialogBuilder(activity)
      .setTitle(R.string.menu_quick_open)
      .setView(binding.root)
      .setNegativeButton(android.R.string.cancel, null)
      .create()

    dialog.setOnDismissListener {
      dialogScope.cancel()
    }

    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    dialog.show()

    binding.searchInput.post {
      binding.searchInput.requestFocus()
    }

    if (isScanning) {
      binding.loadingIndicator.visibility = View.VISIBLE
      dialogScope.launch {
        val scanned = withContext(Dispatchers.IO) {
          fileCache.getOrScan(projectDir)
        }
        indexedFiles = scanned
        isScanning = false
        binding.loadingIndicator.visibility = View.GONE
        scheduleFilter(binding.searchInput.text?.toString().orEmpty())
      }
    } else {
      scheduleFilter("")
    }

    return dialog
  }

  private class QuickOpenAdapter(
    private val onClick: (IndexedFile) -> Unit,
  ) : RecyclerView.Adapter<QuickOpenAdapter.ViewHolder>() {

    private var items: List<IndexedFile> = emptyList()

    @SuppressLint("NotifyDataSetChanged")
    fun submitList(newItems: List<IndexedFile>) {
      items = newItems
      notifyDataSetChanged()
    }

    fun firstItemOrNull(): IndexedFile? = items.firstOrNull()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
      val binding = LayoutQuickOpenItemBinding.inflate(
        LayoutInflater.from(parent.context),
        parent,
        false,
      )
      return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
      holder.bind(items[position], onClick)
    }

    override fun getItemCount(): Int = items.size

    class ViewHolder(
      private val binding: LayoutQuickOpenItemBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

      fun bind(item: IndexedFile, onClick: (IndexedFile) -> Unit) {
        binding.fileIcon.setImageResource(FileExtension.Factory.forFile(item.file).icon)
        binding.fileName.text = item.name
        binding.filePath.text = item.relativePath
        binding.root.setOnClickListener { onClick(item) }
      }
    }
  }
}
