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

package com.itsaky.androidide.git

/**
 * Type of change detected for a file in the Git working tree or index.
 */
enum class GitChangeType(val shortCode: String) {
  ADDED("A"),
  MODIFIED("M"),
  DELETED("D"),
  RENAMED("R"),
  UNTRACKED("U"),
  CONFLICTING("!")
}

/**
 * Represents a single changed or untracked file entry in Git status.
 */
data class GitFileStatus(
  val path: String,
  val changeType: GitChangeType,
  val isStaged: Boolean
)

/**
 * Snapshot of the repository's current branch, working tree status, and remote state.
 */
data class GitRepoStatus(
  val isGitRepository: Boolean,
  val currentBranch: String? = null,
  val isDetachedHead: Boolean = false,
  val staged: List<GitFileStatus> = emptyList(),
  val unstaged: List<GitFileStatus> = emptyList(),
  val untracked: List<GitFileStatus> = emptyList(),
  val hasRemote: Boolean = false,
  val remoteName: String? = null
) {
  val isClean: Boolean
    get() = staged.isEmpty() && unstaged.isEmpty() && untracked.isEmpty()
}

/**
 * Represents a local Git branch.
 */
data class GitBranchInfo(
  val name: String,
  val fullName: String,
  val isCurrent: Boolean
)

/**
 * Git commit author identity.
 */
data class GitAuthor(
  val name: String,
  val email: String
)

/**
 * Session-scoped HTTPS credentials for Git remote operations.
 * Token is intentionally redacted in [toString] so it cannot leak into logs.
 */
data class GitCredentials(
  val username: String,
  val token: String
) {
  override fun toString(): String = "GitCredentials(username=$username, token=***)"
}

/**
 * Result of a remote fetch, pull, or push operation.
 */
data class GitSyncResult(
  val summary: String,
  val hasConflicts: Boolean = false
)

/**
 * Thrown when committing without a configured `user.name` or `user.email`.
 */
class MissingAuthorIdentityException :
  IllegalStateException("Git author name and email are not configured.")
