package com.itsaky.androidide.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.itsaky.androidide.activities.MainActivity
import com.itsaky.androidide.adapters.MainActionsListAdapter
import com.itsaky.androidide.adapters.RecentProjectsListAdapter
import com.itsaky.androidide.app.BaseIDEActivity
import com.itsaky.androidide.common.databinding.LayoutDialogProgressBinding
import com.itsaky.androidide.databinding.FragmentMainBinding
import com.itsaky.androidide.models.MainScreenAction
import com.itsaky.androidide.models.RecentProject
import com.itsaky.androidide.preferences.databinding.LayoutDialogTextInputBinding
import com.itsaky.androidide.preferences.internal.GeneralPreferences
import com.itsaky.androidide.resources.R.string
import com.itsaky.androidide.tasks.runOnUiThread
import com.itsaky.androidide.utils.DialogUtils
import com.itsaky.androidide.utils.Environment
import com.itsaky.androidide.utils.ErrorContext
import com.itsaky.androidide.utils.GitCloneHelper
import com.itsaky.androidide.utils.RecentProjectsManager
import com.itsaky.androidide.utils.flashError
import com.itsaky.androidide.utils.flashSuccess
import com.itsaky.androidide.viewmodel.MainViewModel
import java.io.File
import java.util.concurrent.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.ProgressMonitor
import org.slf4j.LoggerFactory

class MainFragment : BaseFragment() {

  private val viewModel by viewModels<MainViewModel>(ownerProducer = { requireActivity() })
  private var binding: FragmentMainBinding? = null
  private var recentProjectsAdapter: RecentProjectsListAdapter? = null

  companion object {

    private val log = LoggerFactory.getLogger(MainFragment::class.java)
  }

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View {
    binding = FragmentMainBinding.inflate(inflater, container, false)
    return binding!!.root
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)

    val actions =
      MainScreenAction.primary().also { actions ->
        val onClick = { action: MainScreenAction, _: View ->
          when (action.id) {
            MainScreenAction.ACTION_CREATE_PROJECT -> showCreateProject()
            MainScreenAction.ACTION_OPEN_PROJECT -> pickDirectory()
            MainScreenAction.ACTION_CLONE_REPO -> cloneGitRepo()
          }
        }

        actions.forEach { action -> action.onClick = onClick }
      }

    binding!!.actions.adapter = MainActionsListAdapter(actions)

    recentProjectsAdapter =
      RecentProjectsListAdapter(
        onProjectClick = this::onRecentProjectClicked,
        onRemoveClick = this::onRemoveRecentProject,
      )
    binding!!.recentProjects.adapter = recentProjectsAdapter
    refreshRecentProjects()
  }

  override fun onResume() {
    super.onResume()
    refreshRecentProjects()
  }

  override fun onDestroyView() {
    super.onDestroyView()
    recentProjectsAdapter = null
    binding = null
  }

  private fun refreshRecentProjects() {
    val currentBinding = binding ?: return
    val projects = RecentProjectsManager.instance.getRecentProjects()
    recentProjectsAdapter?.submitList(projects)
    currentBinding.recentProjects.isVisible = projects.isNotEmpty()
    currentBinding.recentProjectsEmpty.isVisible = projects.isEmpty()
  }

  private fun onRecentProjectClicked(project: RecentProject) {
    val dir = File(project.path)
    if (dir.exists() && dir.isDirectory) {
      openProject(dir)
      return
    }

    val builder = DialogUtils.newMaterialDialogBuilder(requireContext())
    builder.setTitle(string.title_recent_project_missing)
    builder.setMessage(getString(string.msg_recent_project_missing, project.path))
    builder.setPositiveButton(string.remove) { _, _ -> onRemoveRecentProject(project) }
    builder.setNegativeButton(android.R.string.cancel, null)
    builder.show()
  }

  private fun onRemoveRecentProject(project: RecentProject) {
    RecentProjectsManager.instance.removeProject(project.path)
    refreshRecentProjects()
  }

  private fun pickDirectory() {
    pickDirectory(this::openProject)
  }

  private fun showCreateProject() {
    viewModel.setScreen(MainViewModel.SCREEN_TEMPLATE_LIST)
  }

  fun openProject(root: File) {
    (requireActivity() as MainActivity).openProject(root)
  }

  private fun cloneGitRepo() {
    val builder = DialogUtils.newMaterialDialogBuilder(requireContext())
    val binding = LayoutDialogTextInputBinding.inflate(layoutInflater)
    binding.name.setHint(string.git_clone_repo_url)

    builder.setView(binding.root)
    builder.setTitle(string.git_clone_repo)
    builder.setCancelable(true)
    builder.setPositiveButton(string.git_clone) { dialog, _ ->
      dialog.dismiss()
      val url = binding.name.editText?.text?.toString()
      doClone(url)
    }
    builder.setNegativeButton(android.R.string.cancel, null)
    builder.show()
  }

  private fun doClone(repo: String?) {
    val validation = GitCloneHelper.validateCloneTarget(Environment.PROJECTS_DIR, repo)
    val validTarget =
      when (validation) {
        is GitCloneHelper.TargetValidationResult.InvalidUrl -> {
          log.warn("Unable to clone repo. Invalid repo URL : '{}'", repo)
          flashError(string.git_clone_invalid_url)
          return
        }
        is GitCloneHelper.TargetValidationResult.TargetAlreadyExists -> {
          log.warn("Clone target already exists: {}", validation.targetDir.absolutePath)
          showCloneTargetExistsError(validation.repoName, validation.targetDir)
          return
        }
        is GitCloneHelper.TargetValidationResult.Valid -> validation
      }

    val url = validTarget.normalizedUrl
    val targetDir = validTarget.targetDir

    val builder = DialogUtils.newMaterialDialogBuilder(requireContext())
    val binding = LayoutDialogProgressBinding.inflate(layoutInflater)

    binding.message.visibility = View.VISIBLE

    builder.setTitle(string.git_clone_in_progress)
    builder.setMessage(url)
    builder.setView(binding.root)
    builder.setCancelable(false)

    val progress = GitCloneProgressMonitor(binding.progress, binding.message)
    val coroutineScope = (activity as? BaseIDEActivity?)?.activityScope ?: viewLifecycleScope

    var getDialog: Function0<AlertDialog?>? = null

    val cloneJob =
      coroutineScope.launch(Dispatchers.IO) {
        val git =
          try {
            Git.cloneRepository()
              .setURI(url)
              .setDirectory(targetDir)
              .setProgressMonitor(progress)
              .call()
          } catch (err: Throwable) {
            if (!progress.isCancelled) {
              log.error("Failed to clone repository: {}", url, err)
              withContext(Dispatchers.Main) {
                getDialog?.invoke()?.also { if (it.isShowing) it.dismiss() }
                if (isAdded) {
                  showCloneError(err)
                }
              }
            }
            null
          }

        try {
          git?.close()
        } finally {
          val success = git != null
          if (success) {
            RecentProjectsManager.instance.recordProject(targetDir)
          }
          withContext(Dispatchers.Main) {
            getDialog?.invoke()?.also { dialog -> if (dialog.isShowing) dialog.dismiss() }
            if (success && isAdded) {
              refreshRecentProjects()
              flashSuccess(string.git_clone_success)
              handleClonedProjectHandoff(targetDir)
            }
          }
        }
      }

    builder.setPositiveButton(android.R.string.cancel) { iface, _ ->
      iface.dismiss()
      progress.cancel()
      cloneJob.cancel(CancellationException("Cancelled by user"))
    }

    val dialog = builder.show()
    getDialog = { dialog }
  }

  private fun handleClonedProjectHandoff(targetDir: File) {
    if (GeneralPreferences.confirmProjectOpen) {
      val builder = DialogUtils.newMaterialDialogBuilder(requireContext())
      builder.setTitle(string.title_open_cloned_project)
      builder.setMessage(
        getString(
          string.msg_open_cloned_project,
          targetDir.name,
          RecentProjectsManager.formatReadablePath(targetDir.absolutePath),
        )
      )
      builder.setPositiveButton(string.open) { _, _ -> openProject(targetDir) }
      builder.setNegativeButton(android.R.string.cancel, null)
      builder.show()
    } else {
      openProject(targetDir)
    }
  }

  private fun showCloneTargetExistsError(repoName: String, targetDir: File) {
    val builder = DialogUtils.newMaterialDialogBuilder(requireContext())
    builder.setTitle(string.git_clone_failed)
    builder.setMessage(
      getString(
        string.git_clone_target_exists,
        repoName,
        RecentProjectsManager.formatReadablePath(targetDir.absolutePath),
      )
    )
    builder.setPositiveButton(android.R.string.ok, null)
    builder.show()
  }

  private fun showCloneError(error: Throwable?) {
    if (error == null) {
      flashError(string.git_clone_failed)
      return
    }

    DialogUtils.newErrorDialog(
        context = requireContext(),
        throwable = error,
        errorContext = ErrorContext.GIT_CLONE,
      )
      .show()
  }

  // TODO(itsaky) : Improve this implementation
  class GitCloneProgressMonitor(val progress: LinearProgressIndicator, val message: TextView) :
    ProgressMonitor {

    private var cancelled = false

    fun cancel() {
      cancelled = true
    }

    override fun start(totalTasks: Int) {
      runOnUiThread { progress.max = totalTasks }
    }

    override fun beginTask(title: String?, totalWork: Int) {
      runOnUiThread { message.text = title }
    }

    override fun update(completed: Int) {
      runOnUiThread { progress.progress = completed }
    }

    override fun showDuration(enabled: Boolean) {
      // no-op
    }

    override fun endTask() {}

    override fun isCancelled(): Boolean {
      return cancelled || Thread.currentThread().isInterrupted
    }
  }
}
