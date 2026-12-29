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

import android.app.Activity
import android.app.Application
import android.os.Build
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.resources.R
import java.io.File
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import org.eclipse.jgit.api.errors.InvalidRemoteException
import org.eclipse.jgit.api.errors.TransportException
import org.eclipse.jgit.lib.ProgressMonitor
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class GitCloneHelperTest {

  private lateinit var tempRoot: File
  private lateinit var projectsDir: File

  @Before
  fun setUp() {
    tempRoot = Files.createTempDirectory("git-clone-helper-test").toFile()
    projectsDir = File(tempRoot, "AndroidIDEProjects").apply { mkdirs() }
  }

  @After
  fun tearDown() {
    tempRoot.deleteRecursively()
  }

  @Test
  fun `validateCloneRequest trims whitespace and strips trailing slashes`() {
    val result =
      GitCloneHelper.validateCloneRequest(
        rawUrl = "   https://github.com/example/my-app///   ",
        projectsDir = projectsDir,
      )

    assertThat(result).isInstanceOf(GitCloneValidationResult.Valid::class.java)
    val valid = result as GitCloneValidationResult.Valid
    assertThat(valid.normalizedUrl).isEqualTo("https://github.com/example/my-app")
    assertThat(valid.repoName).isEqualTo("my-app")
    assertThat(valid.targetDir).isEqualTo(File(projectsDir.canonicalFile, "my-app"))
  }

  @Test
  fun `validateCloneRequest handles dot git suffix with trailing slash`() {
    val result =
      GitCloneHelper.validateCloneRequest(
        rawUrl = "https://github.com/example/sample-repo.git/",
        projectsDir = projectsDir,
      )

    assertThat(result).isInstanceOf(GitCloneValidationResult.Valid::class.java)
    val valid = result as GitCloneValidationResult.Valid
    assertThat(valid.normalizedUrl).isEqualTo("https://github.com/example/sample-repo.git")
    assertThat(valid.repoName).isEqualTo("sample-repo")
    assertThat(valid.targetDir).isEqualTo(File(projectsDir.canonicalFile, "sample-repo"))
  }

  @Test
  fun `validateCloneRequest accepts scp style ssh urls`() {
    val result =
      GitCloneHelper.validateCloneRequest(
        rawUrl = "git@github.com:example/android-ide.git/",
        projectsDir = projectsDir,
      )

    assertThat(result).isInstanceOf(GitCloneValidationResult.Valid::class.java)
    val valid = result as GitCloneValidationResult.Valid
    assertThat(valid.normalizedUrl).isEqualTo("git@github.com:example/android-ide.git")
    assertThat(valid.repoName).isEqualTo("android-ide")
    assertThat(valid.targetDir).isEqualTo(File(projectsDir.canonicalFile, "android-ide"))
  }

  @Test
  fun `validateCloneRequest rejects blank and null urls`() {
    listOf(null, "", "   ", "\t\n").forEach { rawUrl ->
      val result = GitCloneHelper.validateCloneRequest(rawUrl, projectsDir)
      assertThat(result)
        .isEqualTo(GitCloneValidationResult.Invalid(GitCloneValidationError.EMPTY_URL))
    }
  }

  @Test
  fun `validateCloneRequest rejects malformed urls and unsafe path segments`() {
    val invalidUrls =
      listOf(
        "not a url",
        "github.com/user/repo",
        "https://github.com",
        "https://github.com/",
        "https://github.com/user/my repo",
        "ftp://example.com/user/repo.git",
        "file:///tmp/repo.git",
        "https://github.com/user/.git",
        "https://github.com/user/.git/",
        "https://github.com/user/.",
        "https://github.com/user/..",
        "https://github.com/user/..git",
        "https://github.com/user/repo?ref=main",
        "https://github.com/user/repo#readme",
        "git@github.com:..",
      )

    invalidUrls.forEach { rawUrl ->
      val result = GitCloneHelper.validateCloneRequest(rawUrl, projectsDir)
      assertThat(result)
        .isEqualTo(GitCloneValidationResult.Invalid(GitCloneValidationError.INVALID_URL))
    }
  }

  @Test
  fun `validateCloneRequest rejects non empty target directory but allows empty existing directory`() {
    val emptyExisting = File(projectsDir, "empty-repo").apply { mkdirs() }
    val emptyResult =
      GitCloneHelper.validateCloneRequest(
        rawUrl = "https://github.com/example/empty-repo.git",
        projectsDir = projectsDir,
      )
    assertThat(emptyResult).isInstanceOf(GitCloneValidationResult.Valid::class.java)
    assertThat((emptyResult as GitCloneValidationResult.Valid).targetDir)
      .isEqualTo(emptyExisting.canonicalFile)

    val nonEmptyExisting =
      File(projectsDir, "existing-repo").apply {
        mkdirs()
        File(this, "README.md").writeText("hello")
      }
    assertThat(nonEmptyExisting.exists()).isTrue()

    val nonEmptyResult =
      GitCloneHelper.validateCloneRequest(
        rawUrl = "https://github.com/example/existing-repo.git",
        projectsDir = projectsDir,
      )
    assertThat(nonEmptyResult)
      .isEqualTo(
        GitCloneValidationResult.Invalid(
          reason = GitCloneValidationError.TARGET_DIR_NOT_EMPTY,
          targetDirName = "existing-repo",
        )
      )
  }

  @Test
  fun `progress monitor tracks cumulative work and switches indeterminate safely`() {
    val activity =
      Robolectric.buildActivity(Activity::class.java).create().start().resume().visible().get()
    activity.setTheme(com.google.android.material.R.style.Theme_Material3_DayNight)

    val progress = LinearProgressIndicator(activity)
    val message = TextView(activity)
    val container =
      FrameLayout(activity).apply {
        addView(progress)
        addView(message)
      }
    activity.setContentView(container)

    val monitor =
      MainFragment.GitCloneProgressMonitor(
        progress = progress,
        message = message,
        uiRunner = { it() },
      )

    // Indeterminate before first task
    assertThat(progress.isIndeterminate).isTrue()

    // start(totalTasks) should stay indeterminate and not overwrite max with totalTasks
    monitor.start(4)
    assertThat(progress.isIndeterminate).isTrue()

    // Determinate task: switches from indeterminate to determinate and accumulates deltas
    monitor.beginTask("Receiving objects", 100)
    assertThat(message.text.toString()).isEqualTo("Receiving objects")
    assertThat(progress.isIndeterminate).isFalse()
    assertThat(progress.max).isEqualTo(100)
    assertThat(progress.progress).isEqualTo(0)

    monitor.update(25)
    assertThat(progress.progress).isEqualTo(25)

    monitor.update(40)
    assertThat(progress.progress).isEqualTo(65)

    // Clamps above totalWork
    monitor.update(100)
    assertThat(progress.progress).isEqualTo(100)

    monitor.endTask()
    assertThat(progress.progress).isEqualTo(100)

    // Determinate -> Indeterminate transition on a visible indicator must not throw
    assertThat(progress.visibility).isEqualTo(View.VISIBLE)
    monitor.beginTask("Resolving deltas", ProgressMonitor.UNKNOWN)
    assertThat(message.text.toString()).isEqualTo("Resolving deltas")
    assertThat(progress.isIndeterminate).isTrue()
    assertThat(progress.visibility).isEqualTo(View.VISIBLE)

    // Updates during unknown totalWork keep indeterminate mode
    monitor.update(10)
    assertThat(progress.isIndeterminate).isTrue()

    // Indeterminate -> Determinate transition resets cumulative progress for new task
    monitor.beginTask("Checking out files", 50)
    assertThat(progress.isIndeterminate).isFalse()
    assertThat(progress.max).isEqualTo(50)
    assertThat(progress.progress).isEqualTo(0)

    monitor.update(15)
    assertThat(progress.progress).isEqualTo(15)

    monitor.endTask()
    assertThat(progress.progress).isEqualTo(50)

    assertThat(monitor.isCancelled).isFalse()
    monitor.cancel()
    assertThat(monitor.isCancelled).isTrue()
  }

  @Test
  fun `cleanupPartialCloneDir removes newly created child dir and guards pre existing or outside paths`() {
    val partialDir =
      File(projectsDir, "partial-repo").apply {
        mkdirs()
        File(this, ".git").mkdirs()
        File(this, ".git/HEAD").writeText("ref: refs/heads/main")
      }

    val deleted =
      GitCloneHelper.cleanupPartialCloneDir(
        targetDir = partialDir,
        projectsDir = projectsDir,
        existedBeforeClone = false,
      )
    assertThat(deleted).isTrue()
    assertThat(partialDir.exists()).isFalse()

    // Pre-existing directory must never be deleted
    val preExistingDir =
      File(projectsDir, "pre-existing").apply {
        mkdirs()
        File(this, "keep.txt").writeText("keep")
      }
    val deletedPreExisting =
      GitCloneHelper.cleanupPartialCloneDir(
        targetDir = preExistingDir,
        projectsDir = projectsDir,
        existedBeforeClone = true,
      )
    assertThat(deletedPreExisting).isFalse()
    assertThat(preExistingDir.exists()).isTrue()

    // Projects root directory itself must never be deleted
    val deletedRoot =
      GitCloneHelper.cleanupPartialCloneDir(
        targetDir = projectsDir,
        projectsDir = projectsDir,
        existedBeforeClone = false,
      )
    assertThat(deletedRoot).isFalse()
    assertThat(projectsDir.exists()).isTrue()

    // Directory outside projectsDir must never be deleted
    val outsideDir =
      File(tempRoot, "outside-repo").apply {
        mkdirs()
        File(this, "file.txt").writeText("outside")
      }
    val deletedOutside =
      GitCloneHelper.cleanupPartialCloneDir(
        targetDir = outsideDir,
        projectsDir = projectsDir,
        existedBeforeClone = false,
      )
    assertThat(deletedOutside).isFalse()
    assertThat(outsideDir.exists()).isTrue()
  }

  @Test
  fun `resolveCloneErrorMessageRes maps common jgit failures to plain language strings`() {
    assertThat(
        GitCloneHelper.resolveCloneErrorMessageRes(InvalidRemoteException("Invalid remote: origin"))
      )
      .isEqualTo(R.string.git_clone_error_invalid_remote)

    assertThat(
        GitCloneHelper.resolveCloneErrorMessageRes(
          TransportException("https://github.com/org/private.git: not authorized")
        )
      )
      .isEqualTo(R.string.git_clone_error_auth)

    assertThat(
        GitCloneHelper.resolveCloneErrorMessageRes(
          TransportException("https://github.com/org/missing.git: repository not found")
        )
      )
      .isEqualTo(R.string.git_clone_error_not_found)

    assertThat(
        GitCloneHelper.resolveCloneErrorMessageRes(
          TransportException("connection error", UnknownHostException("github.com"))
        )
      )
      .isEqualTo(R.string.git_clone_error_network)

    assertThat(
        GitCloneHelper.resolveCloneErrorMessageRes(
          RuntimeException("wrapped", SocketTimeoutException("Read timed out"))
        )
      )
      .isEqualTo(R.string.git_clone_error_network)

    assertThat(GitCloneHelper.resolveCloneErrorMessageRes(RuntimeException("Custom error details")))
      .isNull()

    assertThat(GitCloneHelper.resolveCloneErrorMessageRes(null))
      .isEqualTo(R.string.git_clone_error_unknown)
  }
}
