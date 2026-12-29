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
import com.itsaky.androidide.databinding.LayoutDialogGitCloneBinding
import com.itsaky.androidide.models.MainScreenAction
import com.itsaky.androidide.models.RecentProject
import com.itsaky.androidide.preferences.internal.GeneralPreferences
import com.itsaky.androidide.resources.R.string
import com.itsaky.androidide.tasks.runOnUiThread
import com.itsaky.androidide.utils.DialogUtils
import com.itsaky.androidide.utils.Environment
import com.itsaky.androidide.utils.ErrorContext
import com.itsaky.androidide.utils.GitCloneHelper
import com.itsaky.androidide.utils.RecentProjectsManager
import com.itsaky.androidide.utils.UserFacingErrorMapper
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
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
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
    val binding = LayoutDialogGitCloneBinding.inflate(layoutInflater)

    builder.setView(binding.root)
    builder.setTitle(string.git_clone_repo)
    builder.setCancelable(true)
    builder.setPositiveButton(string.git_clone) { dialog, _ ->
      dialog.dismiss()
      val url = binding.repoUrl.editText?.text?.toString()
      val destinationName = binding.destinationName.editText?.text?.toString()
      val username = binding.username.editText?.text?.toString()
      val token = binding.token.editText?.text?.toString()
      doClone(repo = url, destinationName = destinationName, username = username, token = token)
    }
    builder.setNegativeButton(android.R.string.cancel, null)
    builder.show()
  }

  private fun doClone(
    repo: String?,
    destinationName: String? = null,
    username: String? = null,
    token: String? = null,
  ) {
    val url = GitCloneHelper.normalizeCloneUrl(repo)
    if (url == null) {
      log.warn("Unable to clone repo. Invalid repo URL.")
      flashError(string.git_clone_invalid_url)
      return
    }

    val customDestination = destinationName?.trim()?.takeIf { it.isNotEmpty() }
    val repoName =
      if (customDestination != null) {
        if (
          customDestination.contains('/') ||
            customDestination.contains('\\') ||
            customDestination == "." ||
            customDestination == ".."
        ) {
          flashError(string.git_clone_invalid_destination)
          return
        }
        customDestination
      } else {
        val extracted = GitCloneHelper.extractRepoName(url)
        if (extracted.isBlank() || extracted == "." || extracted == "..") {
          log.warn("Unable to clone repo. Invalid repo URL.")
          flashError(string.git_clone_invalid_url)
          return
        }
        extracted
      }

    val targetDir = File(Environment.PROJECTS_DIR, repoName)
    if (targetDir.exists()) {
      log.warn("Clone target already exists: {}", targetDir.absolutePath)
      showCloneTargetExistsError(repoName, targetDir)
      return
    }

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

    val trimmedUser = username?.trim().orEmpty()
    val rawToken = token.orEmpty()
    val hasCredentials = trimmedUser.isNotEmpty() || rawToken.isNotEmpty()

    val cloneJob =
      coroutineScope.launch(Dispatchers.IO) {
        val git =
          try {
            val cloneCommand =
              Git.cloneRepository().setURI(url).setDirectory(targetDir).setProgressMonitor(progress)

            if (hasCredentials) {
              cloneCommand.setCredentialsProvider(
                UsernamePasswordCredentialsProvider(trimmedUser, rawToken)
              )
            }

            cloneCommand.call()
          } catch (err: Throwable) {
            if (!progress.isCancelled) {
              log.error("Failed to clone repository: {}", err.message)
              withContext(Dispatchers.Main) {
                getDialog?.invoke()?.also { if (it.isShowing) it.dismiss() }
                if (isAdded) {
                  showCloneError(err, rawToken)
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

  private fun showCloneError(error: Throwable?, secretToRedact: String = "") {
    if (error == null) {
      flashError(string.git_clone_failed)
      return
    }

    val context = requireContext()
    val mapped = UserFacingErrorMapper.map(context, error, ErrorContext.GIT_CLONE)
    val safeError =
      if (secretToRedact.isNotEmpty()) {
        mapped.copy(
          summary = mapped.summary.replace(secretToRedact, "***"),
          recoveryHint = mapped.recoveryHint?.replace(secretToRedact, "***"),
          technicalDetails = mapped.technicalDetails?.replace(secretToRedact, "***"),
        )
      } else {
        mapped
      }

    DialogUtils.newErrorDialog(context = context, error = safeError).show()
  }

  class GitCloneProgressMonitor(val progress: LinearProgressIndicator, val message: TextView) :
    ProgressMonitor {

    private var cancelled = false
    private var totalWork: Int = ProgressMonitor.UNKNOWN
    private var completedWork: Int = 0
    private var currentTaskTitle: String = ""

    fun cancel() {
      cancelled = true
    }

    override fun start(totalTasks: Int) {
      // Individual task work totals are supplied in beginTask()
    }

    override fun beginTask(title: String?, totalWork: Int) {
      this.currentTaskTitle = title?.trim().orEmpty()
      this.totalWork = totalWork
      this.completedWork = 0

      val taskTitle = this.currentTaskTitle
      val taskTotal = this.totalWork

      runOnUiThread {
        if (taskTotal == ProgressMonitor.UNKNOWN || taskTotal <= 0) {
          progress.isIndeterminate = true
          message.text = taskTitle
        } else {
          progress.isIndeterminate = false
          progress.max = taskTotal
          progress.progress = 0
          message.text = formatTaskMessage(taskTitle, 0)
        }
      }
    }

    override fun update(completed: Int) {
      if (completed <= 0) {
        return
      }

      completedWork += completed
      val taskTotal = this.totalWork
      if (taskTotal == ProgressMonitor.UNKNOWN || taskTotal <= 0) {
        return
      }

      val clamped = completedWork.coerceIn(0, taskTotal)
      val percent = ((clamped.toLong() * 100L) / taskTotal.toLong()).toInt().coerceIn(0, 100)
      val taskTitle = this.currentTaskTitle

      runOnUiThread {
        progress.isIndeterminate = false
        progress.max = taskTotal
        progress.progress = clamped
        message.text = formatTaskMessage(taskTitle, percent)
      }
    }

    override fun showDuration(enabled: Boolean) {
      // no-op
    }

    override fun endTask() {
      val taskTotal = this.totalWork
      if (taskTotal == ProgressMonitor.UNKNOWN || taskTotal <= 0) {
        return
      }

      completedWork = taskTotal
      val taskTitle = this.currentTaskTitle

      runOnUiThread {
        progress.isIndeterminate = false
        progress.max = taskTotal
        progress.progress = taskTotal
        message.text = formatTaskMessage(taskTitle, 100)
      }
    }

    override fun isCancelled(): Boolean {
      return cancelled || Thread.currentThread().isInterrupted
    }

    private fun formatTaskMessage(title: String, percent: Int): String {
      return if (title.isNotEmpty()) "$title ($percent%)" else "$percent%"
    }
  }
}
