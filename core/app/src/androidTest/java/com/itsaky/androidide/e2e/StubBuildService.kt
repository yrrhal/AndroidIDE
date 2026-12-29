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

package com.itsaky.androidide.e2e

import com.itsaky.androidide.projects.builder.BuildService
import com.itsaky.androidide.tooling.api.messages.InitializeProjectParams
import com.itsaky.androidide.tooling.api.messages.result.BuildCancellationRequestResult
import com.itsaky.androidide.tooling.api.messages.result.InitializeResult
import com.itsaky.androidide.tooling.api.messages.result.TaskExecutionResult
import com.itsaky.androidide.tooling.api.models.ToolingServerMetadata
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Deterministic offline [BuildService] stub for `:core:app` instrumentation tests.
 *
 * Allows tests to inspect initialization/task requests and control completion timing without
 * spawning a real Gradle daemon or requiring network access.
 */
class StubBuildService(private val toolingServerStarted: Boolean = true) : BuildService {

  private val buildInProgress = AtomicBoolean(false)

  @Volatile
  var lastInitParams: InitializeProjectParams? = null
    private set

  @Volatile
  var lastExecutedTasks: List<String> = emptyList()
    private set

  @Volatile var nextInitFuture: CompletableFuture<InitializeResult>? = null

  @Volatile var nextTasksFuture: CompletableFuture<TaskExecutionResult>? = null

  override val isBuildInProgress: Boolean
    get() = buildInProgress.get()

  fun setBuildInProgress(inProgress: Boolean) {
    buildInProgress.set(inProgress)
  }

  override fun isToolingServerStarted(): Boolean = toolingServerStarted

  override fun metadata(): CompletableFuture<ToolingServerMetadata> {
    return CompletableFuture.completedFuture(
      ToolingServerMetadata(pid = android.os.Process.myPid())
    )
  }

  override fun initializeProject(
    params: InitializeProjectParams
  ): CompletableFuture<InitializeResult> {
    lastInitParams = params
    return nextInitFuture
      ?: CompletableFuture.completedFuture(InitializeResult(isSuccessful = false))
  }

  override fun executeTasks(vararg tasks: String): CompletableFuture<TaskExecutionResult> {
    lastExecutedTasks = tasks.toList()
    return nextTasksFuture
      ?: CompletableFuture.completedFuture(TaskExecutionResult(isSuccessful = true, failure = null))
  }

  override fun cancelCurrentBuild(): CompletableFuture<BuildCancellationRequestResult> {
    buildInProgress.set(false)
    return CompletableFuture.completedFuture(BuildCancellationRequestResult(wasEnqueued = true))
  }
}
