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

package com.itsaky.androidide.fragments.sidebar

import android.graphics.Color
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import androidx.recyclerview.widget.DividerItemDecoration
import com.itsaky.androidide.R
import com.itsaky.androidide.adapters.GitStatusAdapter
import com.itsaky.androidide.adapters.GitStatusListItem
import com.itsaky.androidide.databinding.FragmentGitSidebarBinding
import com.itsaky.androidide.databinding.LayoutDialogGitAuthorBinding
import com.itsaky.androidide.databinding.LayoutDialogGitCredentialsBinding
import com.itsaky.androidide.databinding.LayoutDialogGitDiffBinding
import com.itsaky.androidide.fragments.EmptyStateFragment
import com.itsaky.androidide.git.GitAuthor
import com.itsaky.androidide.git.GitBranchInfo
import com.itsaky.androidide.git.GitCredentials
import com.itsaky.androidide.git.GitRepoStatus
import com.itsaky.androidide.preferences.databinding.LayoutDialogTextInputBinding
import com.itsaky.androidide.projects.IProjectManager
import com.itsaky.androidide.utils.DialogUtils
import com.itsaky.androidide.utils.flashError
import com.itsaky.androidide.utils.flashInfo
import com.itsaky.androidide.utils.flashSuccess
import com.itsaky.androidide.viewmodel.GitRemoteOperation
import com.itsaky.androidide.viewmodel.GitUiEvent
import com.itsaky.androidide.viewmodel.GitViewModel
import java.io.File

/**
 * Sidebar fragment providing in-IDE Git status, unified diff preview, staging, committing, branch
 * management, and remote fetch/pull/push controls.
 */
class GitSidebarFragment :
  EmptyStateFragment<FragmentGitSidebarBinding>(FragmentGitSidebarBinding::inflate) {

  private val gitViewModel by viewModels<GitViewModel>(ownerProducer = { requireActivity() })

  private lateinit var statusAdapter: GitStatusAdapter

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)

    statusAdapter =
      GitStatusAdapter(
        onFileClick = { file ->
          currentProjectDir()?.let { dir -> gitViewModel.loadDiff(dir, file) }
        },
        onStageToggle = { file ->
          currentProjectDir()?.let { dir -> gitViewModel.toggleStage(dir, file) }
        },
      )

    binding.statusList.apply {
      adapter = statusAdapter
      addItemDecoration(DividerItemDecoration(requireContext(), DividerItemDecoration.VERTICAL))
    }

    binding.refreshButton.setOnClickListener {
      currentProjectDir()?.let { gitViewModel.refresh(it) }
    }

    binding.branchButton.setOnClickListener {
      currentProjectDir()?.let { gitViewModel.loadBranches(it) }
    }

    binding.fetchButton.setOnClickListener { triggerRemoteOperation(GitRemoteOperation.FETCH) }

    binding.pullButton.setOnClickListener { triggerRemoteOperation(GitRemoteOperation.PULL) }

    binding.pushButton.setOnClickListener { triggerRemoteOperation(GitRemoteOperation.PUSH) }

    binding.commitButton.setOnClickListener { performCommit() }

    gitViewModel.isLoading.observe(viewLifecycleOwner) { loading ->
      _binding?.apply {
        loadingIndicator.isVisible = loading
        refreshButton.isEnabled = !loading
        branchButton.isEnabled = !loading
        commitButton.isEnabled = !loading
        val hasRemote = gitViewModel.repoStatus.value?.hasRemote == true
        fetchButton.isEnabled = !loading && hasRemote
        pullButton.isEnabled = !loading && hasRemote
        pushButton.isEnabled = !loading && hasRemote
      }
    }

    gitViewModel.repoStatus.observe(viewLifecycleOwner) { status -> renderStatus(status) }

    gitViewModel.event.observe(viewLifecycleOwner) { event ->
      if (event == null) {
        return@observe
      }
      gitViewModel.consumeEvent()
      handleEvent(event)
    }

    val projectDir = currentProjectDir()
    if (projectDir == null) {
      showNotGitEmptyState(canInit = false)
    } else {
      gitViewModel.refresh(projectDir)
    }
  }

  override fun onResume() {
    super.onResume()
    currentProjectDir()?.let { gitViewModel.refresh(it) }
  }

  private fun currentProjectDir(): File? {
    return runCatching { IProjectManager.getInstance().projectDir }
      .getOrNull()
      ?.takeIf { it.exists() && it.isDirectory }
  }

  private fun renderStatus(status: GitRepoStatus?) {
    if (status == null || !status.isGitRepository) {
      showNotGitEmptyState(canInit = currentProjectDir() != null)
      return
    }

    emptyStateViewModel.isEmpty.value = false
    emptyStateBinding?.emptyView?.setAction(null, null)

    _binding?.apply {
      branchButton.text =
        when {
          status.isDetachedHead && !status.currentBranch.isNullOrBlank() ->
            getString(R.string.git_branch_detached, status.currentBranch)
          !status.currentBranch.isNullOrBlank() -> status.currentBranch
          else -> "HEAD"
        }

      val loading = gitViewModel.isLoading.value == true
      fetchButton.isEnabled = !loading && status.hasRemote
      pullButton.isEnabled = !loading && status.hasRemote
      pushButton.isEnabled = !loading && status.hasRemote

      val items = buildList {
        if (status.isClean) {
          add(GitStatusListItem.CleanMessage(getString(R.string.git_working_tree_clean)))
        } else {
          if (status.staged.isNotEmpty()) {
            add(
              GitStatusListItem.SectionHeader(
                getString(R.string.git_section_staged, status.staged.size)
              )
            )
            status.staged.forEach { add(GitStatusListItem.FileEntry(it)) }
          }
          if (status.unstaged.isNotEmpty()) {
            add(
              GitStatusListItem.SectionHeader(
                getString(R.string.git_section_unstaged, status.unstaged.size)
              )
            )
            status.unstaged.forEach { add(GitStatusListItem.FileEntry(it)) }
          }
          if (status.untracked.isNotEmpty()) {
            add(
              GitStatusListItem.SectionHeader(
                getString(R.string.git_section_untracked, status.untracked.size)
              )
            )
            status.untracked.forEach { add(GitStatusListItem.FileEntry(it)) }
          }
        }
      }

      statusAdapter.submitItems(items)
    }
  }

  private fun showNotGitEmptyState(canInit: Boolean) {
    emptyStateViewModel.emptyMessage.value = getString(R.string.git_not_a_repository)
    emptyStateViewModel.isEmpty.value = true
    if (canInit) {
      emptyStateBinding?.emptyView?.setAction(getString(R.string.git_init_repository)) {
        currentProjectDir()?.let { dir -> gitViewModel.initRepository(dir) }
      }
    } else {
      emptyStateBinding?.emptyView?.setAction(null, null)
    }
  }

  private fun performCommit() {
    val projectDir = currentProjectDir() ?: return
    val status = gitViewModel.repoStatus.value
    if (status == null || status.staged.isEmpty()) {
      flashInfo(R.string.git_commit_nothing_staged)
      return
    }

    val message = _binding?.commitMessage?.text?.toString()?.trim().orEmpty()
    if (message.isEmpty()) {
      flashError(R.string.git_commit_message_empty)
      return
    }

    gitViewModel.commit(projectDir, message)
  }

  private fun triggerRemoteOperation(operation: GitRemoteOperation) {
    val projectDir = currentProjectDir() ?: return
    val status = gitViewModel.repoStatus.value
    if (status == null || !status.hasRemote) {
      flashInfo(R.string.git_no_remote)
      return
    }
    gitViewModel.runRemoteOperation(projectDir, operation)
  }

  private fun handleEvent(event: GitUiEvent) {
    when (event) {
      is GitUiEvent.ShowDiff -> showDiffDialog(event.filePath, event.diffText)
      is GitUiEvent.ShowBranches -> showBranchPickerDialog(event.branches)
      is GitUiEvent.RequestAuthorIdentity -> showAuthorIdentityDialog(event.pendingCommitMessage)
      is GitUiEvent.RequestCredentials -> showCredentialsDialog(event.operation)
      is GitUiEvent.CommitSucceeded -> {
        _binding?.commitMessage?.setText("")
        flashSuccess(getString(R.string.git_commit_success, event.shortHash))
      }
      is GitUiEvent.BranchSwitched -> {
        flashSuccess(getString(R.string.git_branch_switched, event.branchName))
      }
      is GitUiEvent.BranchCreated -> {
        flashSuccess(getString(R.string.git_branch_created, event.branchName))
      }
      is GitUiEvent.RepositoryInitialized -> {
        flashSuccess(R.string.git_init_success)
      }
      is GitUiEvent.SyncSucceeded -> {
        if (event.hasConflicts) {
          flashError(R.string.git_pull_conflicts)
        } else {
          val message =
            when (event.operation) {
              GitRemoteOperation.FETCH -> getString(R.string.git_fetch_success)
              GitRemoteOperation.PULL -> getString(R.string.git_pull_success, event.summary)
              GitRemoteOperation.PUSH -> getString(R.string.git_push_success, event.summary)
            }
          flashSuccess(message)
        }
      }
      is GitUiEvent.Error -> {
        flashError(getString(R.string.git_operation_failed, event.message))
      }
    }
  }

  private fun showDiffDialog(filePath: String, diffText: String) {
    val dialogBinding = LayoutDialogGitDiffBinding.inflate(layoutInflater)
    dialogBinding.diffText.text =
      if (diffText.isBlank()) {
        getString(R.string.git_diff_empty)
      } else {
        formatColoredDiff(diffText)
      }

    DialogUtils.newMaterialDialogBuilder(requireContext())
      .setTitle(getString(R.string.git_diff_title, filePath))
      .setView(dialogBinding.root)
      .setPositiveButton(android.R.string.ok, null)
      .show()
  }

  private fun formatColoredDiff(diffText: String): CharSequence {
    val builder = SpannableStringBuilder()
    val lines = diffText.lines()
    lines.forEachIndexed { index, line ->
      val start = builder.length
      builder.append(line)
      if (index < lines.lastIndex) {
        builder.append('\n')
      }
      val color =
        when {
          line.startsWith("+") && !line.startsWith("+++") -> Color.parseColor("#2E7D32")
          line.startsWith("-") && !line.startsWith("---") -> Color.parseColor("#C62828")
          line.startsWith("@@") -> Color.parseColor("#1565C0")
          else -> null
        }
      if (color != null) {
        builder.setSpan(
          ForegroundColorSpan(color),
          start,
          builder.length,
          Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
      }
    }
    return builder
  }

  private fun showBranchPickerDialog(branches: List<GitBranchInfo>) {
    val projectDir = currentProjectDir() ?: return
    val labels =
      branches
        .map { branch -> if (branch.isCurrent) "• ${branch.name}" else branch.name }
        .toTypedArray()

    val builder =
      DialogUtils.newMaterialDialogBuilder(requireContext())
        .setTitle(R.string.git_branches_title)
        .setNeutralButton(R.string.git_branch_new) { _, _ -> showCreateBranchDialog(projectDir) }
        .setNegativeButton(android.R.string.cancel, null)

    if (labels.isNotEmpty()) {
      builder.setItems(labels) { dialog, which ->
        dialog.dismiss()
        val selected = branches[which]
        if (!selected.isCurrent) {
          gitViewModel.checkoutBranch(projectDir, selected.name)
        }
      }
    }

    builder.show()
  }

  private fun showCreateBranchDialog(projectDir: File) {
    val inputBinding = LayoutDialogTextInputBinding.inflate(layoutInflater)
    inputBinding.name.setHint(R.string.git_branch_name_hint)

    DialogUtils.newMaterialDialogBuilder(requireContext())
      .setTitle(R.string.git_branch_new)
      .setView(inputBinding.root)
      .setPositiveButton(R.string.git_branch_create) { dialog, _ ->
        dialog.dismiss()
        val branchName = inputBinding.name.editText?.text?.toString()?.trim().orEmpty()
        if (branchName.isEmpty()) {
          flashError(R.string.git_branch_invalid_name)
        } else {
          gitViewModel.createBranch(projectDir, branchName)
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showAuthorIdentityDialog(pendingCommitMessage: String) {
    val projectDir = currentProjectDir() ?: return
    val authorBinding = LayoutDialogGitAuthorBinding.inflate(layoutInflater)

    DialogUtils.newMaterialDialogBuilder(requireContext())
      .setTitle(R.string.git_author_title)
      .setView(authorBinding.root)
      .setPositiveButton(R.string.git_commit) { dialog, _ ->
        dialog.dismiss()
        val name = authorBinding.authorName.editText?.text?.toString()?.trim().orEmpty()
        val email = authorBinding.authorEmail.editText?.text?.toString()?.trim().orEmpty()
        if (name.isEmpty() || email.isEmpty()) {
          flashError(R.string.git_author_required)
        } else {
          gitViewModel.commit(projectDir, pendingCommitMessage, GitAuthor(name, email))
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showCredentialsDialog(operation: GitRemoteOperation) {
    val projectDir = currentProjectDir() ?: return
    val credBinding = LayoutDialogGitCredentialsBinding.inflate(layoutInflater)

    DialogUtils.newMaterialDialogBuilder(requireContext())
      .setTitle(R.string.git_credentials_title)
      .setMessage(R.string.git_credentials_message)
      .setView(credBinding.root)
      .setPositiveButton(android.R.string.ok) { dialog, _ ->
        dialog.dismiss()
        val username = credBinding.username.editText?.text?.toString()?.trim().orEmpty()
        val token = credBinding.token.editText?.text?.toString().orEmpty()
        gitViewModel.runRemoteOperation(
          projectDir = projectDir,
          operation = operation,
          credentials = GitCredentials(username, token),
        )
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }
}
