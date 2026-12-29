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

package com.itsaky.androidide.tooling.api

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.tooling.api.messages.LogMessageParams
import com.itsaky.androidide.tooling.api.messages.result.BuildInfo
import com.itsaky.androidide.tooling.api.messages.result.BuildResult
import com.itsaky.androidide.tooling.api.messages.result.GradleWrapperCheckResult
import com.itsaky.androidide.tooling.events.OperationDescriptor
import com.itsaky.androidide.tooling.events.ProgressEvent
import org.junit.Test
import java.util.concurrent.CompletableFuture

class ForwardingToolingApiClientTest {

  private class FakeDescriptor : OperationDescriptor() {
    override val name: String = "op"
    override val displayName: String = "Operation"
  }

  private class FakeProgressEvent : ProgressEvent() {
    override val displayName: String = "Progress"
    override val eventTime: Long = 1234L
    override val descriptor: OperationDescriptor = FakeDescriptor()
  }

  private class RecordingClient : IToolingApiClient {
    val logMessages = mutableListOf<LogMessageParams>()
    val outputs = mutableListOf<String>()
    val preparedBuilds = mutableListOf<BuildInfo>()
    val successfulBuilds = mutableListOf<BuildResult>()
    val failedBuilds = mutableListOf<BuildResult>()
    val progressEvents = mutableListOf<ProgressEvent>()
    var buildArgs: List<String> = listOf("--stacktrace")
    var wrapperOk: Boolean = true

    override fun logMessage(params: LogMessageParams) {
      logMessages.add(params)
    }

    override fun logOutput(line: String) {
      outputs.add(line)
    }

    override fun prepareBuild(buildInfo: BuildInfo) {
      preparedBuilds.add(buildInfo)
    }

    override fun onBuildSuccessful(result: BuildResult) {
      successfulBuilds.add(result)
    }

    override fun onBuildFailed(result: BuildResult) {
      failedBuilds.add(result)
    }

    override fun onProgressEvent(event: ProgressEvent) {
      progressEvents.add(event)
    }

    override fun getBuildArguments(): CompletableFuture<List<String>> {
      return CompletableFuture.completedFuture(buildArgs)
    }

    override fun checkGradleWrapperAvailability(): CompletableFuture<GradleWrapperCheckResult> {
      return CompletableFuture.completedFuture(GradleWrapperCheckResult(wrapperOk))
    }
  }

  @Test
  fun `forwards all callbacks and futures to delegate client`() {
    val delegate = RecordingClient()
    val forwarding = ForwardingToolingApiClient(delegate)

    val msg = LogMessageParams('I', "Tag", "hello")
    val buildInfo = BuildInfo(listOf(":app:assembleDebug"))
    val success = BuildResult(listOf(":app:assembleDebug"))
    val failure = BuildResult(listOf(":app:testDebugUnitTest"))
    val event = FakeProgressEvent()

    forwarding.logMessage(msg)
    forwarding.logOutput("line 1")
    forwarding.prepareBuild(buildInfo)
    forwarding.onBuildSuccessful(success)
    forwarding.onBuildFailed(failure)
    forwarding.onProgressEvent(event)

    assertThat(delegate.logMessages).containsExactly(msg)
    assertThat(delegate.outputs).containsExactly("line 1")
    assertThat(delegate.preparedBuilds).containsExactly(buildInfo)
    assertThat(delegate.successfulBuilds).containsExactly(success)
    assertThat(delegate.failedBuilds).containsExactly(failure)
    assertThat(delegate.progressEvents).containsExactly(event)
    assertThat(forwarding.getBuildArguments().get()).containsExactly("--stacktrace")
    assertThat(forwarding.checkGradleWrapperAvailability().get().isAvailable).isTrue()
  }

  @Test
  fun `returns safe defaults when delegate client is null or cleared`() {
    val forwarding = ForwardingToolingApiClient(null)

    // Void methods should be no-ops without throwing
    forwarding.logMessage(LogMessageParams('D', "Tag", "ignored"))
    forwarding.logOutput("ignored")
    forwarding.prepareBuild(BuildInfo(emptyList()))
    forwarding.onBuildSuccessful(BuildResult(emptyList()))
    forwarding.onBuildFailed(BuildResult(emptyList()))
    forwarding.onProgressEvent(FakeProgressEvent())

    assertThat(forwarding.getBuildArguments().get()).isEmpty()
    assertThat(forwarding.checkGradleWrapperAvailability().get().isAvailable).isFalse()

    // Reassigning and clearing client works dynamically
    val delegate = RecordingClient()
    forwarding.client = delegate
    forwarding.logOutput("captured")
    assertThat(delegate.outputs).containsExactly("captured")

    forwarding.client = null
    forwarding.logOutput("after clear")
    assertThat(delegate.outputs).containsExactly("captured")
    assertThat(forwarding.getBuildArguments().get()).isEmpty()
  }
}
