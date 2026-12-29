package com.itsaky.androidide.fragments

import android.content.DialogInterface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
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
import com.itsaky.androidide.utils.RecentProjectsManager
import com.itsaky.androidide.utils.flashError
import com.itsaky.androidide.utils.flashSuccess
import com.itsaky.androidide.viewmodel.MainViewModel
import java.io.File
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.errors.InvalidRemoteException
import org.eclipse.jgit.api.errors.TransportException
import org.eclipse.jgit.lib.ProgressMonitor
import org.slf4j.LoggerFactory

internal enum class GitCloneValidationError {
  EMPTY_URL,
  INVALID_URL,
  TARGET_DIR_NOT_EMPTY,
}

internal sealed class GitCloneValidationResult {
  data class Valid(val normalizedUrl: String, val repoName: String, val targetDir: File) :
    GitCloneValidationResult()

  data class Invalid(val reason: GitCloneValidationError, val targetDirName: String? = null) :
    GitCloneValidationResult()
}

internal object GitCloneHelper {

  private val ALLOWED_SCHEMES = setOf("http", "https", "git", "ssh")
  private val SCP_SSH_REGEX = Regex("^[^/@:\\s]+@[^/@:\\s]+:([^:\\s].*)$")

  fun validateCloneRequest(rawUrl: String?, projectsDir: File): GitCloneValidationResult {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) {
      return GitCloneValidationResult.Invalid(GitCloneValidationError.EMPTY_URL)
    }

    if (trimmed.any { it.isWhitespace() }) {
      return GitCloneValidationResult.Invalid(GitCloneValidationError.INVALID_URL)
    }

    val normalizedUrl = trimmed.trimEnd('/')
    if (normalizedUrl.isEmpty()) {
      return GitCloneValidationResult.Invalid(GitCloneValidationError.INVALID_URL)
    }

    val lastSegment =
      extractLastPathSegment(normalizedUrl)
        ?: return GitCloneValidationResult.Invalid(GitCloneValidationError.INVALID_URL)

    val repoName =
      if (lastSegment.endsWith(".git", ignoreCase = true)) {
        lastSegment.dropLast(4)
      } else {
        lastSegment
      }

    if (!isSafeFolderName(repoName)) {
      return GitCloneValidationResult.Invalid(GitCloneValidationError.INVALID_URL)
    }

    val canonicalProjectsDir = projectsDir.canonicalFile
    val targetDir = File(canonicalProjectsDir, repoName).canonicalFile
    if (targetDir == canonicalProjectsDir || targetDir.parentFile != canonicalProjectsDir) {
      return GitCloneValidationResult.Invalid(GitCloneValidationError.INVALID_URL)
    }

    if (targetDir.exists()) {
      val isNonEmptyDir = targetDir.isDirectory && (targetDir.list()?.isNotEmpty() == true)
      if (!targetDir.isDirectory || isNonEmptyDir) {
        return GitCloneValidationResult.Invalid(
          reason = GitCloneValidationError.TARGET_DIR_NOT_EMPTY,
          targetDirName = repoName,
        )
      }
    }

    return GitCloneValidationResult.Valid(
      normalizedUrl = normalizedUrl,
      repoName = repoName,
      targetDir = targetDir,
    )
  }

  private fun extractLastPathSegment(normalizedUrl: String): String? {
    if (normalizedUrl.contains("://")) {
      val uri =
        try {
          URI(normalizedUrl)
        } catch (_: URISyntaxException) {
          return null
        }

      val scheme = uri.scheme?.lowercase() ?: return null
      if (scheme !in ALLOWED_SCHEMES) {
        return null
      }

      if (uri.host.isNullOrBlank()) {
        return null
      }

      if (uri.rawQuery != null || uri.rawFragment != null) {
        return null
      }

      val path = uri.path?.trimEnd('/') ?: return null
      if (path.isEmpty()) {
        return null
      }

      val segment = path.substringAfterLast('/')
      return segment.takeIf { it.isNotEmpty() }
    }

    val scpMatch = SCP_SSH_REGEX.matchEntire(normalizedUrl) ?: return null
    val path = scpMatch.groupValues[1].trimEnd('/')
    if (path.isEmpty()) {
      return null
    }

    val segment = path.substringAfterLast('/')
    return segment.takeIf { it.isNotEmpty() }
  }

  private fun isSafeFolderName(name: String): Boolean {
    if (name.isBlank() || name == "." || name == "..") {
      return false
    }
    if (name.contains('/') || name.contains('\\') || name.contains('\u0000')) {
      return false
    }
    return true
  }

  fun cleanupPartialCloneDir(
    targetDir: File,
    projectsDir: File,
    existedBeforeClone: Boolean,
  ): Boolean {
    if (existedBeforeClone || !targetDir.exists()) {
      return false
    }

    val canonicalProjectsDir = projectsDir.canonicalFile
    val canonicalTargetDir = targetDir.canonicalFile
    if (
      canonicalTargetDir == canonicalProjectsDir ||
        canonicalTargetDir.parentFile != canonicalProjectsDir
    ) {
      return false
    }

    return canonicalTargetDir.deleteRecursively()
  }

  @StringRes
  fun resolveCloneErrorMessageRes(error: Throwable?): Int? {
    if (error == null) {
      return string.git_clone_error_unknown
    }

    val causes = generateSequence(error) { it.cause }.toList()
    val combinedMessage = causes.mapNotNull { it.message }.joinToString(" ").lowercase()

    if (causes.any { it is InvalidRemoteException }) {
      return string.git_clone_error_invalid_remote
    }

    val isAuthFailure =
      combinedMessage.contains("not authorized") ||
        combinedMessage.contains("authentication is required") ||
        combinedMessage.contains("auth fail") ||
        combinedMessage.contains("401") ||
        combinedMessage.contains("403")
    if (isAuthFailure) {
      return string.git_clone_error_auth
    }

    val isNotFound =
      combinedMessage.contains("not found") ||
        combinedMessage.contains("404") ||
        combinedMessage.contains("does not appear to be a git repository") ||
        combinedMessage.contains("repository not found")
    if (isNotFound) {
      return string.git_clone_error_not_found
    }

    val isNetworkFailure =
      causes.any {
        it is UnknownHostException ||
          it is ConnectException ||
          it is SocketTimeoutException ||
          it is NoRouteToHostException
      } ||
        combinedMessage.contains("cannot open git-upload-pack") ||
        combinedMessage.contains("timed out") ||
        combinedMessage.contains("network is unreachable")
    if (isNetworkFailure) {
      return string.git_clone_error_network
    }

    if (causes.any { it is TransportException } && error.localizedMessage.isNullOrBlank()) {
      return string.git_clone_error_network
    }

    return null
  }
}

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

  private fun cloneGitRepo(initialUrl: String? = null) {
    if (!isAdded || context == null) {
      return
    }

    val builder = DialogUtils.newMaterialDialogBuilder(requireContext())
    val binding = LayoutDialogTextInputBinding.inflate(layoutInflater)
    binding.name.setHint(string.git_clone_repo_url)
    if (!initialUrl.isNullOrBlank()) {
      binding.name.editText?.setText(initialUrl)
      binding.name.editText?.setSelection(initialUrl.length)
    }
    binding.name.editText?.doAfterTextChanged { binding.name.error = null }

    builder.setView(binding.root)
    builder.setTitle(string.git_clone_repo)
    builder.setCancelable(true)
    builder.setPositiveButton(string.git_clone, null)
    builder.setNegativeButton(android.R.string.cancel, null)

    val dialog = builder.show()
    dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
      val rawUrl = binding.name.editText?.text?.toString()
      when (
        val validation = GitCloneHelper.validateCloneRequest(rawUrl, Environment.PROJECTS_DIR)
      ) {
        is GitCloneValidationResult.Valid -> {
          binding.name.error = null
          dialog.dismiss()
          doClone(validation.normalizedUrl, validation.targetDir)
        }
        is GitCloneValidationResult.Invalid -> {
          binding.name.error =
            when (validation.reason) {
              GitCloneValidationError.EMPTY_URL -> getString(string.git_clone_error_empty_url)
              GitCloneValidationError.INVALID_URL -> getString(string.git_clone_error_invalid_url)
              GitCloneValidationError.TARGET_DIR_NOT_EMPTY ->
                getString(string.git_clone_error_dir_not_empty, validation.targetDirName.orEmpty())
            }
        }
      }
    }
  }

  private fun doClone(url: String, targetDir: File) {
    if (!isAdded || context == null) {
      return
    }

    val builder = DialogUtils.newMaterialDialogBuilder(requireContext())
    val binding = LayoutDialogProgressBinding.inflate(layoutInflater)

    binding.message.visibility = View.VISIBLE

    builder.setTitle(string.git_clone_in_progress)
    builder.setMessage(url)
    builder.setView(binding.root)
    builder.setCancelable(false)

    val targetExistedBeforeClone = targetDir.exists()
    val progress = GitCloneProgressMonitor(binding.progress, binding.message)
    val coroutineScope = (activity as? BaseIDEActivity?)?.activityScope ?: viewLifecycleScope

    var getDialog: Function0<AlertDialog?>? = null

    val cloneJob =
      coroutineScope.launch(Dispatchers.IO) {
        var git: Git? = null
        var cloneError: Throwable? = null

        try {
          git =
            Git.cloneRepository()
              .setURI(url)
              .setDirectory(targetDir)
              .setProgressMonitor(progress)
              .call()
        } catch (err: CancellationException) {
          throw err
        } catch (err: Throwable) {
          if (!progress.isCancelled) {
            log.error("Failed to clone repository: {}", url, err)
            cloneError = err
          }
        } finally {
          val success = git != null
          try {
            git?.close()
          } catch (closeErr: Throwable) {
            log.warn("Failed to close cloned Git repository", closeErr)
          }

          if (success) {
            RecentProjectsManager.instance.recordProject(targetDir)
          } else {
            withContext(NonCancellable + Dispatchers.IO) {
              GitCloneHelper.cleanupPartialCloneDir(
                targetDir = targetDir,
                projectsDir = Environment.PROJECTS_DIR,
                existedBeforeClone = targetExistedBeforeClone,
              )
            }
          }

          withContext(NonCancellable + Dispatchers.Main) {
            getDialog?.invoke()?.also { dialog -> if (dialog.isShowing) dialog.dismiss() }
            if (isAdded && context != null) {
              if (success) {
                refreshRecentProjects()
                flashSuccess(string.git_clone_success)
                handleClonedProjectHandoff(targetDir)
              } else if (cloneError != null) {
                showCloneError(cloneError, url)
              }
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
    if (!isAdded || context == null) {
      return
    }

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
      builder.setPositiveButton(string.open) { _, _ ->
        if (isAdded) {
          openProject(targetDir)
        }
      }
      builder.setNegativeButton(android.R.string.cancel, null)
      builder.show()
    } else {
      openProject(targetDir)
    }
  }

  private fun showCloneError(error: Throwable?, repoUrl: String) {
    if (!isAdded || context == null) {
      return
    }
    if (error == null) {
      flashError(string.git_clone_failed)
      return
    }

    val messageRes = GitCloneHelper.resolveCloneErrorMessageRes(error)
    val message =
      when {
        messageRes != null -> getString(messageRes)
        !error.localizedMessage.isNullOrBlank() -> error.localizedMessage!!
        else -> getString(string.git_clone_error_unknown)
      }

    val builder = DialogUtils.newMaterialDialogBuilder(requireContext())
    builder.setTitle(string.git_clone_failed)
    builder.setMessage(message)
    builder.setPositiveButton(string.git_clone_retry) { _, _ ->
      when (
        val validation = GitCloneHelper.validateCloneRequest(repoUrl, Environment.PROJECTS_DIR)
      ) {
        is GitCloneValidationResult.Valid -> doClone(validation.normalizedUrl, validation.targetDir)
        is GitCloneValidationResult.Invalid -> cloneGitRepo(repoUrl)
      }
    }
    builder.setNegativeButton(android.R.string.cancel, null)
    builder.show()
  }

  class GitCloneProgressMonitor(
    val progress: LinearProgressIndicator,
    val message: TextView,
    private val uiRunner: (() -> Unit) -> Unit = ::runOnUiThread,
  ) : ProgressMonitor {

    @Volatile private var cancelled = false
    private var currentTotalWork = ProgressMonitor.UNKNOWN
    private var currentCompletedWork = 0

    init {
      uiRunner { setIndeterminateMode() }
    }

    fun cancel() {
      cancelled = true
    }

    override fun start(totalTasks: Int) {
      currentTotalWork = ProgressMonitor.UNKNOWN
      currentCompletedWork = 0
      uiRunner { setIndeterminateMode() }
    }

    override fun beginTask(title: String?, totalWork: Int) {
      currentTotalWork = totalWork
      currentCompletedWork = 0
      val isIndeterminate = totalWork == ProgressMonitor.UNKNOWN || totalWork <= 0
      val targetMax = totalWork
      uiRunner {
        message.text = title
        if (isIndeterminate) {
          setIndeterminateMode()
        } else {
          progress.max = targetMax
          progress.setProgressCompat(0, false)
        }
      }
    }

    override fun update(completed: Int) {
      if (completed <= 0 || currentTotalWork == ProgressMonitor.UNKNOWN || currentTotalWork <= 0) {
        return
      }
      val nextCompleted =
        (currentCompletedWork.toLong() + completed.toLong())
          .coerceIn(0L, currentTotalWork.toLong())
          .toInt()
      currentCompletedWork = nextCompleted
      val targetProgress = nextCompleted
      val targetMax = currentTotalWork
      uiRunner {
        if (progress.max != targetMax) {
          progress.max = targetMax
        }
        progress.setProgressCompat(targetProgress, false)
      }
    }

    override fun showDuration(enabled: Boolean) {
      // no-op
    }

    override fun endTask() {
      if (currentTotalWork == ProgressMonitor.UNKNOWN || currentTotalWork <= 0) {
        return
      }
      currentCompletedWork = currentTotalWork
      val targetMax = currentTotalWork
      uiRunner {
        if (progress.max != targetMax) {
          progress.max = targetMax
        }
        progress.setProgressCompat(targetMax, false)
      }
    }

    override fun isCancelled(): Boolean {
      return cancelled || Thread.currentThread().isInterrupted
    }

    private fun setIndeterminateMode() {
      if (progress.isIndeterminate) {
        return
      }
      val previousVisibility = progress.visibility
      progress.visibility = View.INVISIBLE
      progress.isIndeterminate = true
      progress.visibility = previousVisibility
    }
  }
}
