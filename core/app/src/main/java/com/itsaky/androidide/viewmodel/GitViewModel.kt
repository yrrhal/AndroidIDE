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

package com.itsaky.androidide.viewmodel

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.itsaky.androidide.git.GitAuthor
import com.itsaky.androidide.git.GitBranchInfo
import com.itsaky.androidide.git.GitCredentials
import com.itsaky.androidide.git.GitFileStatus
import com.itsaky.androidide.git.GitRepoStatus
import com.itsaky.androidide.git.GitRepositoryService
import com.itsaky.androidide.git.MissingAuthorIdentityException
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

/** Remote operation type used when prompting for HTTPS credentials and retrying. */
enum class GitRemoteOperation {
  FETCH,
  PULL,
  PUSH,
}

/**
 * One-shot UI events emitted by [GitViewModel] for
 * [com.itsaky.androidide.fragments.sidebar.GitSidebarFragment].
 */
sealed class GitUiEvent {
  data class ShowDiff(val filePath: String, val diffText: String) : GitUiEvent()

  data class ShowBranches(val branches: List<GitBranchInfo>) : GitUiEvent()

  data class RequestAuthorIdentity(val pendingCommitMessage: String) : GitUiEvent()

  data class RequestCredentials(val operation: GitRemoteOperation) : GitUiEvent()

  data class CommitSucceeded(val shortHash: String) : GitUiEvent()

  data class BranchSwitched(val branchName: String) : GitUiEvent()

  data class BranchCreated(val branchName: String) : GitUiEvent()

  data class RepositoryInitialized(val projectDir: File) : GitUiEvent()

  data class SyncSucceeded(
    val operation: GitRemoteOperation,
    val summary: String,
    val hasConflicts: Boolean,
  ) : GitUiEvent()

  data class Error(val message: String) : GitUiEvent()
}

/**
 * Activity-scoped [ViewModel] backing the in-IDE Git sidebar panel.
 *
 * All JGit operations run on [Dispatchers.IO]. Optional HTTPS credentials are kept strictly in
 * session-scoped memory and cleared in [onCleared].
 */
class GitViewModel(private val service: GitRepositoryService = GitRepositoryService()) :
  ViewModel() {

  companion object {
    private val log = LoggerFactory.getLogger(GitViewModel::class.java)
  }

  private val _repoStatus = MutableLiveData<GitRepoStatus?>(null)
  val repoStatus: LiveData<GitRepoStatus?> = _repoStatus

  private val _isLoading = MutableLiveData(false)
  val isLoading: LiveData<Boolean> = _isLoading

  private val _event = MutableLiveData<GitUiEvent?>(null)
  val event: LiveData<GitUiEvent?> = _event

  // Session-scoped in-memory credentials; never persisted to plaintext storage or logged.
  private var sessionCredentials: GitCredentials? = null

  fun consumeEvent() {
    _event.value = null
  }

  fun updateSessionCredentials(credentials: GitCredentials?) {
    sessionCredentials = credentials
  }

  fun refresh(projectDir: File) {
    runGitTask {
      val status = service.getStatus(projectDir)
      _repoStatus.postValue(status)
    }
  }

  fun initRepository(projectDir: File) {
    runGitTask {
      service.initRepository(projectDir)
      val status = service.getStatus(projectDir)
      _repoStatus.postValue(status)
      _event.postValue(GitUiEvent.RepositoryInitialized(projectDir))
    }
  }

  fun toggleStage(projectDir: File, file: GitFileStatus) {
    runGitTask {
      if (file.isStaged) {
        service.unstageFile(projectDir, file.path)
      } else {
        service.stageFile(projectDir, file.path)
      }
      _repoStatus.postValue(service.getStatus(projectDir))
    }
  }

  fun loadDiff(projectDir: File, file: GitFileStatus) {
    runGitTask {
      val diff = service.getUnifiedDiff(projectDir, file)
      _event.postValue(GitUiEvent.ShowDiff(file.path, diff))
    }
  }

  fun commit(projectDir: File, message: String, author: GitAuthor? = null) {
    runGitTask {
      try {
        if (author != null) {
          service.setAuthorIdentity(projectDir, author)
        }
        val shortHash = service.commit(projectDir, message, author)
        _repoStatus.postValue(service.getStatus(projectDir))
        _event.postValue(GitUiEvent.CommitSucceeded(shortHash))
      } catch (_: MissingAuthorIdentityException) {
        _event.postValue(GitUiEvent.RequestAuthorIdentity(message))
      }
    }
  }

  fun loadBranches(projectDir: File) {
    runGitTask {
      val branches = service.listBranches(projectDir)
      _event.postValue(GitUiEvent.ShowBranches(branches))
    }
  }

  fun checkoutBranch(projectDir: File, branchName: String) {
    runGitTask {
      service.checkoutBranch(projectDir, branchName)
      _repoStatus.postValue(service.getStatus(projectDir))
      _event.postValue(GitUiEvent.BranchSwitched(branchName))
    }
  }

  fun createBranch(projectDir: File, branchName: String) {
    runGitTask {
      service.createAndCheckoutBranch(projectDir, branchName)
      _repoStatus.postValue(service.getStatus(projectDir))
      _event.postValue(GitUiEvent.BranchCreated(branchName))
    }
  }

  fun runRemoteOperation(
    projectDir: File,
    operation: GitRemoteOperation,
    credentials: GitCredentials? = null,
  ) {
    if (credentials != null) {
      sessionCredentials = credentials
    }
    val activeCredentials = credentials ?: sessionCredentials

    runGitTask {
      try {
        val result =
          when (operation) {
            GitRemoteOperation.FETCH -> service.fetch(projectDir, activeCredentials)
            GitRemoteOperation.PULL -> service.pull(projectDir, activeCredentials)
            GitRemoteOperation.PUSH -> service.push(projectDir, activeCredentials)
          }
        _repoStatus.postValue(service.getStatus(projectDir))
        _event.postValue(GitUiEvent.SyncSucceeded(operation, result.summary, result.hasConflicts))
      } catch (err: Throwable) {
        if (service.isAuthenticationError(err)) {
          _event.postValue(GitUiEvent.RequestCredentials(operation))
        } else {
          throw err
        }
      }
    }
  }

  private fun runGitTask(block: () -> Unit) {
    _isLoading.value = true
    viewModelScope.launch(Dispatchers.IO) {
      try {
        block()
      } catch (err: Throwable) {
        log.error("Git operation failed: {}", err.message)
        _event.postValue(GitUiEvent.Error(err.localizedMessage ?: err.javaClass.simpleName))
      } finally {
        _isLoading.postValue(false)
      }
    }
  }

  override fun onCleared() {
    sessionCredentials = null
    super.onCleared()
  }
}
