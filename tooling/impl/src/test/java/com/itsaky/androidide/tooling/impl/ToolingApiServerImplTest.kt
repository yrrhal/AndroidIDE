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

package com.itsaky.androidide.tooling.impl

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.tooling.api.IToolingApiClient
import com.itsaky.androidide.tooling.api.messages.InitializeProjectParams
import com.itsaky.androidide.tooling.api.messages.TaskExecutionMessage
import com.itsaky.androidide.tooling.api.messages.result.BuildCancellationRequestResult.Reason
import com.itsaky.androidide.tooling.api.messages.result.GradleWrapperCheckResult
import com.itsaky.androidide.tooling.api.messages.result.TaskExecutionResult
import com.itsaky.androidide.tooling.impl.internal.ProjectImpl
import com.itsaky.androidide.tooling.impl.sync.RootModelBuilder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import java.lang.reflect.Field
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.gradle.tooling.BuildLauncher
import org.gradle.tooling.CancellationToken
import org.gradle.tooling.CancellationTokenSource
import org.gradle.tooling.GradleConnector
import org.gradle.tooling.ProjectConnection
import org.gradle.tooling.internal.consumer.DefaultGradleConnector
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class ToolingApiServerImplTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private lateinit var server: ToolingApiServerImpl
  private lateinit var client: IToolingApiClient

  @Before
  fun setUp() {
    server = ToolingApiServerImpl(ProjectImpl())
    client = mockk(relaxed = true)
    every { client.checkGradleWrapperAvailability() } returns
      CompletableFuture.completedFuture(GradleWrapperCheckResult(true))
    every { client.getBuildArguments() } returns CompletableFuture.completedFuture(emptyList())
    Main.client = client
    server.connect(client)
  }

  @After
  fun tearDown() {
    Main.client = null
    unmockkAll()
  }

  @Test
  fun `initialize clears buildCancellationToken when model building fails`() {
    val projectDir = tempFolder.newFolder("failed-init-project")
    val connector = mockk<GradleConnector>(relaxed = true)
    val connection = mockk<ProjectConnection>(relaxed = true)
    val tokenSource = mockk<CancellationTokenSource>(relaxed = true)
    val token = mockk<CancellationToken>(relaxed = true)

    every { tokenSource.token() } returns token
    every { connector.forProjectDirectory(projectDir) } returns connector
    every { connector.connect() } returns connection

    mockkStatic(GradleConnector::class)
    every { GradleConnector.newConnector() } returns connector
    every { GradleConnector.newCancellationTokenSource() } returns tokenSource

    mockkConstructor(RootModelBuilder::class)
    every { anyConstructed<RootModelBuilder>().build(any()) } throws RuntimeException("sync boom")

    val result =
      server.initialize(InitializeProjectParams(projectDir.absolutePath)).get(10, TimeUnit.SECONDS)

    assertThat(result.isSuccessful).isFalse()
    assertThat(result.failure).isEqualTo(TaskExecutionResult.Failure.UNKNOWN)
    assertThat(getCancellationTokenField(server)).isNull()
  }

  @Test
  fun `executeTasks clears buildCancellationToken when task execution fails`() {
    val connection = mockk<ProjectConnection>(relaxed = true)
    val launcher = mockk<BuildLauncher>(relaxed = true)
    val tokenSource = mockk<CancellationTokenSource>(relaxed = true)
    val token = mockk<CancellationToken>(relaxed = true)

    every { tokenSource.token() } returns token
    every { connection.newBuild() } returns launcher
    every { launcher.forTasks(*anyVararg<String>()) } returns launcher
    every { launcher.setStandardInput(any()) } returns launcher
    every { launcher.setStandardOutput(any()) } returns launcher
    every { launcher.setStandardError(any()) } returns launcher
    every { launcher.withCancellationToken(any()) } returns launcher
    every {
      launcher.addProgressListener(
        any<org.gradle.tooling.events.ProgressListener>(),
        any<Set<org.gradle.tooling.events.OperationType>>(),
      )
    } returns launcher
    every { launcher.withArguments(any<Iterable<String>>()) } returns launcher
    every { launcher.run() } throws RuntimeException("task failed")

    mockkStatic(GradleConnector::class)
    every { GradleConnector.newCancellationTokenSource() } returns tokenSource

    setPrivateField(server, "isInitialized", true)
    setPrivateField(server, "connection", connection)

    val result =
      server
        .executeTasks(TaskExecutionMessage(listOf(":app:assembleDebug")))
        .get(10, TimeUnit.SECONDS)

    assertThat(result.isSuccessful).isFalse()
    assertThat(result.failure).isEqualTo(TaskExecutionResult.Failure.UNKNOWN)
    assertThat(getCancellationTokenField(server)).isNull()
  }

  @Test
  fun `concurrent cancelCurrentBuild calls never throw NPE and cancel token once`() {
    val cancelCalls = AtomicInteger(0)
    val tokenSource = mockk<CancellationTokenSource>()
    every { tokenSource.cancel() } answers
      {
        Thread.sleep(20)
        cancelCalls.incrementAndGet()
        Unit
      }

    setPrivateField(server, "_buildCancellationToken", tokenSource)

    val threads = 12
    val readyLatch = CountDownLatch(threads)
    val startLatch = CountDownLatch(1)
    val executor = Executors.newFixedThreadPool(threads)

    try {
      val futures =
        (0 until threads).map {
          executor.submit<
            com.itsaky.androidide.tooling.api.messages.result.BuildCancellationRequestResult
          > {
            readyLatch.countDown()
            startLatch.await(5, TimeUnit.SECONDS)
            server.cancelCurrentBuild().get(10, TimeUnit.SECONDS)
          }
        }

      assertThat(readyLatch.await(5, TimeUnit.SECONDS)).isTrue()
      startLatch.countDown()

      val results = futures.map { it.get(10, TimeUnit.SECONDS) }
      val enqueuedCount = results.count { it.wasEnqueued }
      val noBuildCount =
        results.count { !it.wasEnqueued && it.failureReason == Reason.NO_RUNNING_BUILD }

      assertThat(enqueuedCount).isEqualTo(1)
      assertThat(noBuildCount).isEqualTo(threads - 1)
      assertThat(cancelCalls.get()).isEqualTo(1)
      assertThat(getCancellationTokenField(server)).isNull()
    } finally {
      executor.shutdownNow()
    }
  }

  @Test
  fun `cancelCurrentBuild error returns per-request message without mutating CANCELLATION_ERROR`() {
    val originalReasonMessage = Reason.CANCELLATION_ERROR.message

    val firstToken = mockk<CancellationTokenSource>()
    every { firstToken.cancel() } throws RuntimeException("first failure")
    setPrivateField(server, "_buildCancellationToken", firstToken)

    val firstResult = server.cancelCurrentBuild().get(10, TimeUnit.SECONDS)
    assertThat(firstResult.wasEnqueued).isFalse()
    assertThat(firstResult.failureReason).isEqualTo(Reason.CANCELLATION_ERROR)
    assertThat(firstResult.failureMessage).isEqualTo("$originalReasonMessage: first failure")
    assertThat(Reason.CANCELLATION_ERROR.message).isEqualTo(originalReasonMessage)

    val secondToken = mockk<CancellationTokenSource>()
    every { secondToken.cancel() } throws RuntimeException("second failure")
    setPrivateField(server, "_buildCancellationToken", secondToken)

    val secondResult = server.cancelCurrentBuild().get(10, TimeUnit.SECONDS)
    assertThat(secondResult.wasEnqueued).isFalse()
    assertThat(secondResult.failureReason).isEqualTo(Reason.CANCELLATION_ERROR)
    assertThat(secondResult.failureMessage).isEqualTo("$originalReasonMessage: second failure")
    assertThat(Reason.CANCELLATION_ERROR.message).isEqualTo(originalReasonMessage)

    verify(exactly = 1) { firstToken.cancel() }
    verify(exactly = 1) { secondToken.cancel() }
  }

  @Test
  fun `initialize configures DefaultGradleConnector daemonMaxIdleTime`() {
    val projectDir = tempFolder.newFolder("idle-timeout-project")
    val connector = mockk<DefaultGradleConnector>(relaxed = true)
    val connection = mockk<ProjectConnection>(relaxed = true)
    val tokenSource = mockk<CancellationTokenSource>(relaxed = true)
    val token = mockk<CancellationToken>(relaxed = true)

    every { tokenSource.token() } returns token
    every { connector.forProjectDirectory(projectDir) } returns connector
    every { connector.daemonMaxIdleTime(any(), any()) } returns connector
    every { connector.connect() } returns connection

    mockkStatic(GradleConnector::class)
    every { GradleConnector.newConnector() } returns connector
    every { GradleConnector.newCancellationTokenSource() } returns tokenSource

    mockkConstructor(RootModelBuilder::class)
    every { anyConstructed<RootModelBuilder>().build(any()) } returns ProjectImpl()

    val result =
      server.initialize(InitializeProjectParams(projectDir.absolutePath)).get(10, TimeUnit.SECONDS)

    assertThat(result.isSuccessful).isTrue()
    verify(exactly = 1) {
      connector.daemonMaxIdleTime(
        ToolingApiServerImpl.DAEMON_MAX_IDLE_TIME_MINUTES,
        TimeUnit.MINUTES,
      )
    }
  }

  private fun getCancellationTokenField(target: ToolingApiServerImpl): CancellationTokenSource? {
    val field: Field = ToolingApiServerImpl::class.java.getDeclaredField("_buildCancellationToken")
    field.isAccessible = true
    return field.get(target) as? CancellationTokenSource
  }

  private fun setPrivateField(target: Any, name: String, value: Any?) {
    val field: Field = target.javaClass.getDeclaredField(name)
    field.isAccessible = true
    field.set(target, value)
  }
}
