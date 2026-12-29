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

import com.google.common.truth.Truth.assertThat
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.transport.URIish
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GitRepositoryServiceTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private val service = GitRepositoryService()

  @Test
  fun `initRepository and status on non-git directory`() {
    val dir = tempFolder.newFolder("project")
    assertThat(service.isGitRepository(dir)).isFalse()
    assertThat(service.getStatus(dir).isGitRepository).isFalse()

    service.initRepository(dir)
    assertThat(service.isGitRepository(dir)).isTrue()

    val status = service.getStatus(dir)
    assertThat(status.isGitRepository).isTrue()
    assertThat(status.isClean).isTrue()
    assertThat(status.currentBranch).isNotEmpty()
  }

  @Test
  fun `stage, unstage, diff, and commit workflow`() {
    val dir = tempFolder.newFolder("repo")
    service.initRepository(dir)

    val file = File(dir, "README.md")
    file.writeText("Hello AndroidIDE\n")

    // Untracked file appears in untracked list and produces synthetic diff
    var status = service.getStatus(dir)
    assertThat(status.untracked.map { it.path }).containsExactly("README.md")
    val untrackedDiff = service.getUnifiedDiff(dir, status.untracked.first())
    assertThat(untrackedDiff).contains("+Hello AndroidIDE")

    // Stage file (on unborn branch)
    service.stageFile(dir, "README.md")
    status = service.getStatus(dir)
    assertThat(status.staged.map { it.path }).containsExactly("README.md")
    assertThat(status.untracked).isEmpty()
    val stagedDiff = service.getUnifiedDiff(dir, status.staged.first())
    assertThat(stagedDiff).contains("+Hello AndroidIDE")

    // Unstage on unborn branch moves back to untracked
    service.unstageFile(dir, "README.md")
    status = service.getStatus(dir)
    assertThat(status.staged).isEmpty()
    assertThat(status.untracked.map { it.path }).containsExactly("README.md")

    // Re-stage and commit without author throws MissingAuthorIdentityException
    // Override any host ~/.gitconfig by setting blank local user.name/email
    Git.open(dir).use { git ->
      git.repository.config.apply {
        setString("user", null, "name", "")
        setString("user", null, "email", "")
        save()
      }
    }
    service.stageFile(dir, "README.md")
    assertThrows(MissingAuthorIdentityException::class.java) {
      service.commit(dir, "Initial commit")
    }

    // Configure author and commit
    val author = GitAuthor("Test Dev", "dev@example.com")
    service.setAuthorIdentity(dir, author)
    assertThat(service.getAuthorIdentity(dir)).isEqualTo(author)

    val shortHash = service.commit(dir, "Initial commit")
    assertThat(shortHash).hasLength(7)

    status = service.getStatus(dir)
    assertThat(status.isClean).isTrue()

    // Modify committed file -> unstaged diff -> stage -> unstage
    file.writeText("Hello AndroidIDE\nSecond line\n")
    status = service.getStatus(dir)
    assertThat(status.unstaged.map { it.path }).containsExactly("README.md")
    val unstagedDiff = service.getUnifiedDiff(dir, status.unstaged.first())
    assertThat(unstagedDiff).contains("+Second line")

    service.stageFile(dir, "README.md")
    status = service.getStatus(dir)
    assertThat(status.staged.map { it.path }).containsExactly("README.md")
    assertThat(status.unstaged).isEmpty()

    service.unstageFile(dir, "README.md")
    status = service.getStatus(dir)
    assertThat(status.staged).isEmpty()
    assertThat(status.unstaged.map { it.path }).containsExactly("README.md")
  }

  @Test
  fun `branch list, create, and checkout`() {
    val dir = tempFolder.newFolder("branches")
    service.initRepository(dir)
    service.setAuthorIdentity(dir, GitAuthor("Test Dev", "dev@example.com"))
    File(dir, "file.txt").writeText("v1\n")
    service.stageFile(dir, "file.txt")
    service.commit(dir, "Initial commit")

    val initialBranch = service.getStatus(dir).currentBranch!!

    service.createAndCheckoutBranch(dir, "feature/git-ui")
    assertThat(service.getStatus(dir).currentBranch).isEqualTo("feature/git-ui")

    val branches = service.listBranches(dir)
    assertThat(branches.map { it.name }).containsExactly(initialBranch, "feature/git-ui")
    assertThat(branches.first { it.name == "feature/git-ui" }.isCurrent).isTrue()

    service.checkoutBranch(dir, initialBranch)
    assertThat(service.getStatus(dir).currentBranch).isEqualTo(initialBranch)
  }

  @Test
  fun `push, fetch, and pull against local bare remote`() {
    val remoteDir = tempFolder.newFolder("remote.git")
    Git.init().setBare(true).setDirectory(remoteDir).call().use { }

    val repoA = tempFolder.newFolder("repoA")
    service.initRepository(repoA)
    service.setAuthorIdentity(repoA, GitAuthor("Dev A", "a@example.com"))
    File(repoA, "app.txt").writeText("v1\n")
    service.stageFile(repoA, "app.txt")
    service.commit(repoA, "First commit")

    Git.open(repoA).use { git ->
      git.remoteAdd()
        .setName("origin")
        .setUri(URIish(remoteDir.toURI().toString()))
        .call()
    }

    assertThat(service.getStatus(repoA).hasRemote).isTrue()
    val pushResult = service.push(repoA)
    assertThat(pushResult.summary).contains("OK")

    // Clone into repoB and verify fetch & pull
    val repoB = tempFolder.newFolder("repoB")
    Git.cloneRepository()
      .setURI(remoteDir.toURI().toString())
      .setDirectory(repoB)
      .call()
      .use { }

    // Push a second commit from repoA
    File(repoA, "app.txt").writeText("v2\n")
    service.stageFile(repoA, "app.txt")
    service.commit(repoA, "Second commit")
    service.push(repoA)

    val fetchResult = service.fetch(repoB)
    assertThat(fetchResult.summary).isNotEmpty()

    val pullResult = service.pull(repoB)
    assertThat(pullResult.hasConflicts).isFalse()
    assertThat(File(repoB, "app.txt").readText()).isEqualTo("v2\n")
  }

  @Test
  fun `credentials toString redacts token`() {
    val creds = GitCredentials("alice", "ghp_super_secret_token_12345")
    assertThat(creds.toString()).doesNotContain("ghp_super_secret_token_12345")
    assertThat(creds.toString()).contains("alice")
  }
}
