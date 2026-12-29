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

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.errors.TransportException
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.dircache.DirCacheIterator
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import org.eclipse.jgit.treewalk.CanonicalTreeParser
import org.eclipse.jgit.treewalk.EmptyTreeIterator
import org.eclipse.jgit.treewalk.FileTreeIterator
import org.eclipse.jgit.treewalk.filter.PathFilter
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Stateless JGit repository service.
 *
 * Every method opens and deterministically closes its [Repository] and [Git] handles
 * to avoid file descriptor leaks. Callers should execute all methods on a background
 * I/O dispatcher.
 */
class GitRepositoryService {

  companion object {
    private const val MAX_UNTRACKED_DIFF_BYTES = 128 * 1024
  }

  fun isGitRepository(projectDir: File): Boolean {
    return File(projectDir, Constants.DOT_GIT).exists()
  }

  fun initRepository(projectDir: File) {
    Git.init()
      .setDirectory(projectDir)
      .call()
      .use { /* initialized and closed */ }
  }

  fun getStatus(projectDir: File): GitRepoStatus {
    if (!isGitRepository(projectDir)) {
      return GitRepoStatus(isGitRepository = false)
    }

    return withGit(projectDir) { git ->
      val repo = git.repository
      val fullBranch = repo.fullBranch
      val isDetached = fullBranch != null && !fullBranch.startsWith(Constants.R_HEADS)
      val currentBranch = if (isDetached) {
        repo.branch?.take(7)
      } else {
        repo.branch
      }

      val status = git.status().call()

      val staged = buildList {
        status.added.sorted().forEach { add(GitFileStatus(it, GitChangeType.ADDED, isStaged = true)) }
        status.changed.sorted().forEach { add(GitFileStatus(it, GitChangeType.MODIFIED, isStaged = true)) }
        status.removed.sorted().forEach { add(GitFileStatus(it, GitChangeType.DELETED, isStaged = true)) }
      }

      val unstaged = buildList {
        status.conflicting.sorted().forEach { add(GitFileStatus(it, GitChangeType.CONFLICTING, isStaged = false)) }
        status.modified.sorted()
          .filterNot { it in status.conflicting }
          .forEach { add(GitFileStatus(it, GitChangeType.MODIFIED, isStaged = false)) }
        status.missing.sorted()
          .filterNot { it in status.conflicting }
          .forEach { add(GitFileStatus(it, GitChangeType.DELETED, isStaged = false)) }
      }

      val untracked = status.untracked.sorted().map {
        GitFileStatus(it, GitChangeType.UNTRACKED, isStaged = false)
      }

      val remotes = repo.remoteNames
      val remoteName = when {
        remotes.contains(Constants.DEFAULT_REMOTE_NAME) -> Constants.DEFAULT_REMOTE_NAME
        remotes.isNotEmpty() -> remotes.first()
        else -> null
      }

      GitRepoStatus(
        isGitRepository = true,
        currentBranch = currentBranch,
        isDetachedHead = isDetached,
        staged = staged,
        unstaged = unstaged,
        untracked = untracked,
        hasRemote = remoteName != null,
        remoteName = remoteName
      )
    }
  }

  fun stageFile(projectDir: File, path: String) {
    withGit(projectDir) { git ->
      val target = File(projectDir, path)
      if (!target.exists()) {
        git.rm()
          .setCached(true)
          .addFilepattern(path)
          .call()
      } else {
        git.add()
          .addFilepattern(path)
          .call()
      }
    }
  }

  fun unstageFile(projectDir: File, path: String) {
    withGit(projectDir) { git ->
      val headId = git.repository.resolve(Constants.HEAD)
      if (headId == null) {
        git.rm()
          .setCached(true)
          .addFilepattern(path)
          .call()
      } else {
        git.reset()
          .addPath(path)
          .call()
      }
    }
  }

  fun getUnifiedDiff(projectDir: File, file: GitFileStatus): String {
    if (file.changeType == GitChangeType.UNTRACKED && !file.isStaged) {
      return formatUntrackedFileDiff(projectDir, file.path)
    }

    return withGit(projectDir) { git ->
      val repo = git.repository
      val out = ByteArrayOutputStream()

      DiffFormatter(out).use { formatter ->
        formatter.setRepository(repo)
        formatter.pathFilter = PathFilter.create(file.path)

        if (file.isStaged) {
          val headId = repo.resolve(Constants.HEAD)
          val newTree = DirCacheIterator(repo.readDirCache())
          if (headId == null) {
            formatter.format(EmptyTreeIterator(), newTree)
          } else {
            repo.newObjectReader().use { reader ->
              RevWalk(repo).use { revWalk ->
                val commit = revWalk.parseCommit(headId)
                val oldTree = CanonicalTreeParser().apply {
                  reset(reader, commit.tree.id)
                }
                formatter.format(oldTree, newTree)
              }
            }
          }
        } else {
          val oldTree = DirCacheIterator(repo.readDirCache())
          val newTree = FileTreeIterator(repo)
          formatter.format(oldTree, newTree)
        }
        formatter.flush()
      }

      out.toString(StandardCharsets.UTF_8.name())
    }
  }

  fun getAuthorIdentity(projectDir: File): GitAuthor? {
    return withGit(projectDir) { git ->
      val config = git.repository.config
      val name = config.getString("user", null, "name")?.trim()
      val email = config.getString("user", null, "email")?.trim()
      if (!name.isNullOrEmpty() && !email.isNullOrEmpty()) {
        GitAuthor(name, email)
      } else {
        null
      }
    }
  }

  fun setAuthorIdentity(projectDir: File, author: GitAuthor) {
    require(author.name.isNotBlank()) { "Author name must not be blank" }
    require(author.email.isNotBlank()) { "Author email must not be blank" }

    withGit(projectDir) { git ->
      val config = git.repository.config
      config.setString("user", null, "name", author.name.trim())
      config.setString("user", null, "email", author.email.trim())
      config.save()
    }
  }

  fun commit(projectDir: File, message: String, author: GitAuthor? = null): String {
    require(message.isNotBlank()) { "Commit message must not be blank" }

    return withGit(projectDir) { git ->
      val resolvedAuthor = author ?: run {
        val config = git.repository.config
        val name = config.getString("user", null, "name")?.trim()
        val email = config.getString("user", null, "email")?.trim()
        if (!name.isNullOrEmpty() && !email.isNullOrEmpty()) {
          GitAuthor(name, email)
        } else {
          null
        }
      } ?: throw MissingAuthorIdentityException()

      val commitCommand = git.commit()
        .setMessage(message.trim())
        .setAuthor(resolvedAuthor.name, resolvedAuthor.email)
        .setCommitter(resolvedAuthor.name, resolvedAuthor.email)

      val revCommit = commitCommand.call()
      revCommit.abbreviate(7).name()
    }
  }

  fun listBranches(projectDir: File): List<GitBranchInfo> {
    return withGit(projectDir) { git ->
      val fullBranch = git.repository.fullBranch
      git.branchList().call().map { ref ->
        val shortName = Repository.shortenRefName(ref.name)
        GitBranchInfo(
          name = shortName,
          fullName = ref.name,
          isCurrent = ref.name == fullBranch
        )
      }.sortedBy { it.name }
    }
  }

  fun checkoutBranch(projectDir: File, branchName: String) {
    require(branchName.isNotBlank()) { "Branch name must not be blank" }
    withGit(projectDir) { git ->
      git.checkout()
        .setName(branchName)
        .call()
    }
  }

  fun createAndCheckoutBranch(projectDir: File, branchName: String) {
    val trimmed = branchName.trim()
    require(trimmed.isNotEmpty() && Repository.isValidRefName(Constants.R_HEADS + trimmed)) {
      "Invalid branch name: $branchName"
    }

    withGit(projectDir) { git ->
      val headId = git.repository.resolve(Constants.HEAD)
      if (headId == null) {
        git.checkout()
          .setOrphan(true)
          .setName(trimmed)
          .call()
      } else {
        git.checkout()
          .setCreateBranch(true)
          .setName(trimmed)
          .call()
      }
    }
  }

  fun fetch(projectDir: File, credentials: GitCredentials? = null): GitSyncResult {
    return withGit(projectDir) { git ->
      val cmd = git.fetch()
      credentials?.toProvider()?.let { cmd.setCredentialsProvider(it) }
      val result = cmd.call()
      val updates = result.trackingRefUpdates.size
      val summary = if (updates > 0) {
        "Updated $updates ref(s)"
      } else {
        "Already up to date"
      }
      GitSyncResult(summary = summary)
    }
  }

  fun pull(projectDir: File, credentials: GitCredentials? = null): GitSyncResult {
    return withGit(projectDir) { git ->
      val cmd = git.pull()
      credentials?.toProvider()?.let { cmd.setCredentialsProvider(it) }
      val result = cmd.call()
      val mergeResult = result.mergeResult
      val hasConflicts = mergeResult?.conflicts?.isNotEmpty() == true
      val statusText = mergeResult?.mergeStatus?.toString()
        ?: if (result.isSuccessful) "Up to date" else "Failed"

      if (!result.isSuccessful && !hasConflicts) {
        throw IllegalStateException("Pull failed: $statusText")
      }

      GitSyncResult(summary = statusText, hasConflicts = hasConflicts)
    }
  }

  fun push(projectDir: File, credentials: GitCredentials? = null): GitSyncResult {
    return withGit(projectDir) { git ->
      val cmd = git.push()
      credentials?.toProvider()?.let { cmd.setCredentialsProvider(it) }
      val results = cmd.call()

      val statuses = mutableListOf<String>()
      val errors = mutableListOf<String>()

      for (pushResult in results) {
        for (update in pushResult.remoteUpdates) {
          when (update.status) {
            RemoteRefUpdate.Status.OK -> statuses.add("${Repository.shortenRefName(update.remoteName)}: OK")
            RemoteRefUpdate.Status.UP_TO_DATE -> statuses.add("${Repository.shortenRefName(update.remoteName)}: up to date")
            RemoteRefUpdate.Status.NOT_ATTEMPTED -> Unit
            else -> {
              val detail = update.message?.takeIf { it.isNotBlank() } ?: update.status.name
              errors.add("${Repository.shortenRefName(update.remoteName)}: $detail")
            }
          }
        }
      }

      if (errors.isNotEmpty()) {
        throw IllegalStateException(errors.joinToString("; "))
      }

      val summary = if (statuses.isNotEmpty()) {
        statuses.joinToString(", ")
      } else {
        "Up to date"
      }
      GitSyncResult(summary = summary)
    }
  }

  fun isAuthenticationError(error: Throwable): Boolean {
    var current: Throwable? = error
    while (current != null) {
      val msg = current.message.orEmpty().lowercase()
      if (current is TransportException && (
          msg.contains("not authorized") ||
          msg.contains("authentication is required") ||
          msg.contains("auth fail") ||
          msg.contains("401") ||
          msg.contains("403") ||
          msg.contains("credentials")
        )
      ) {
        return true
      }
      current = current.cause
    }
    return false
  }

  private fun formatUntrackedFileDiff(projectDir: File, relativePath: String): String {
    val file = File(projectDir, relativePath)
    if (!file.exists() || !file.isFile) {
      return ""
    }
    if (file.length() > MAX_UNTRACKED_DIFF_BYTES) {
      return "--- /dev/null\n+++ b/$relativePath\n@@ -0,0 +1 @@\n+[File too large to preview (${file.length()} bytes)]\n"
    }

    val bytes = file.readBytes()
    if (bytes.any { it == 0.toByte() }) {
      return "--- /dev/null\n+++ b/$relativePath\nBinary file\n"
    }

    val content = String(bytes, StandardCharsets.UTF_8)
    val lines = if (content.isEmpty()) emptyList() else content.lines()
    return buildString {
      appendLine("diff --git a/$relativePath b/$relativePath")
      appendLine("new file")
      appendLine("--- /dev/null")
      appendLine("+++ b/$relativePath")
      if (lines.isNotEmpty()) {
        appendLine("@@ -0,0 +1,${lines.size} @@")
        lines.forEach { line -> appendLine("+$line") }
      }
    }
  }

  private fun GitCredentials.toProvider(): UsernamePasswordCredentialsProvider {
    return UsernamePasswordCredentialsProvider(username, token)
  }

  private inline fun <T> withGit(projectDir: File, block: (Git) -> T): T {
    val gitDir = File(projectDir, Constants.DOT_GIT)
    val repository = FileRepositoryBuilder()
      .setGitDir(gitDir)
      .setWorkTree(projectDir)
      .readEnvironment()
      .build()
    return repository.use { repo ->
      Git(repo).use { git ->
        block(git)
      }
    }
  }
}
