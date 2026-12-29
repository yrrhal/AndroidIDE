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

package com.itsaky.androidide.services.builder

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.lookup.Lookup
import com.itsaky.androidide.projects.builder.BuildService
import com.itsaky.androidide.services.ToolingServerNotStartedException
import com.itsaky.androidide.tooling.api.IProject
import com.itsaky.androidide.tooling.api.IToolingApiServer
import com.itsaky.androidide.tooling.api.messages.InitializeProjectParams
import com.itsaky.androidide.tooling.api.messages.result.InitializeResult
import com.itsaky.androidide.tooling.api.messages.result.TaskExecutionResult
import com.itsaky.androidide.utils.Environment
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(JUnit4::class)
class GradleBuildServiceTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private lateinit var service: GradleBuildService
  private var originalTmpDir: File? = null

  @Before
  fun setUp() {
    originalTmpDir = Environment.TMP_DIR
    Environment.TMP_DIR = tempFolder.newFolder("tmp")
    service = spyk(GradleBuildService())
    every { service.stopForeground(any<Int>()) } just Runs
  }

  @After
  fun tearDown() {
    Lookup.getDefault().unregister(BuildService.KEY_BUILD_SERVICE)
    Lookup.getDefault().unregister(BuildService.KEY_PROJECT_PROXY)
    Environment.TMP_DIR = originalTmpDir
    unmockkAll()
  }

  @Test
  fun `concurrent executeTasks and initializeProject fail immediately with BuildInProgressException without RPC`() {
    val server = mockk<IToolingApiServer>(relaxed = true)
    val projectProxy = mockk<IProject>(relaxed = true)
    val activeRemoteFuture = CompletableFuture<TaskExecutionResult>()

    every { server.executeTasks(any()) } returns activeRemoteFuture

    service.onListenerStarted(server, projectProxy, ByteArrayInputStream(ByteArray(0)))

    val firstBuild = service.executeTasks(":app:assembleDebug")
    assertThat(service.isBuildInProgress).isTrue()

    val overlappingTask = service.executeTasks(":app:test")
    assertThat(overlappingTask.isCompletedExceptionally).isTrue()
    val taskError = runCatching { overlappingTask.get(5, TimeUnit.SECONDS) }.exceptionOrNull()
    assertThat(taskError).isInstanceOf(ExecutionException::class.java)
    assertThat(taskError!!.cause).isInstanceOf(BuildInProgressException::class.java)

    val overlappingInit = service.initializeProject(InitializeProjectParams("/tmp/project"))
    assertThat(overlappingInit.isCompletedExceptionally).isTrue()
    val initError = runCatching { overlappingInit.get(5, TimeUnit.SECONDS) }.exceptionOrNull()
    assertThat(initError).isInstanceOf(ExecutionException::class.java)
    assertThat(initError!!.cause).isInstanceOf(BuildInProgressException::class.java)

    // Overlapping calls must not dispatch RPCs or reset active build state
    verify(exactly = 1) { server.executeTasks(any()) }
    verify(exactly = 0) { server.initialize(any()) }
    assertThat(service.isBuildInProgress).isTrue()

    activeRemoteFuture.complete(TaskExecutionResult.SUCCESS)
    assertThat(firstBuild.get(5, TimeUnit.SECONDS)).isEqualTo(TaskExecutionResult.SUCCESS)
    assertThat(service.isBuildInProgress).isFalse()
  }

  @Test
  fun `failed executeTasks and initializeProject propagate exceptions and reset isBuildInProgress`() {
    val server = mockk<IToolingApiServer>(relaxed = true)
    val projectProxy = mockk<IProject>(relaxed = true)

    val failedTaskFuture = CompletableFuture<TaskExecutionResult>().apply {
      completeExceptionally(IllegalStateException("remote task failure"))
    }
    val failedInitFuture = CompletableFuture<InitializeResult>().apply {
      completeExceptionally(IllegalStateException("remote init failure"))
    }
    every { server.executeTasks(any()) } returns failedTaskFuture
    every { server.initialize(any()) } returns failedInitFuture

    service.onListenerStarted(server, projectProxy, ByteArrayInputStream(ByteArray(0)))

    val taskFuture = service.executeTasks(":app:assembleDebug")
    val taskException = runCatching { taskFuture.get(5, TimeUnit.SECONDS) }.exceptionOrNull()
    assertThat(taskException).isInstanceOf(ExecutionException::class.java)
    assertThat(unwrapCause(taskException!!)).hasMessageThat().isEqualTo("remote task failure")
    assertThat(service.isBuildInProgress).isFalse()

    val initFuture = service.initializeProject(InitializeProjectParams("/tmp/project"))
    val initException = runCatching { initFuture.get(5, TimeUnit.SECONDS) }.exceptionOrNull()
    assertThat(initException).isInstanceOf(ExecutionException::class.java)
    assertThat(unwrapCause(initException!!)).hasMessageThat().isEqualTo("remote init failure")
    assertThat(service.isBuildInProgress).isFalse()
  }

  @Test
  fun `killing tooling process resets runner and service state, fails in-flight build, and allows fresh restart`() {
    val spawnedProcesses = mutableListOf<Process>()
    val runnerRef = arrayOfNulls<ToolingServerRunner>(2)
    val exitCount = AtomicInteger(0)
    val exitedLatch = CountDownLatch(1)

    service.envProvider = { emptyMap() }
    service.toolingServerRunnerFactory = { listener, observer ->
      val wrappedObserver = object : ToolingServerRunner.Observer by observer {
        override fun onServerExited(exitCode: Int) {
          observer.onServerExited(exitCode)
          exitCount.incrementAndGet()
          exitedLatch.countDown()
        }
      }
      val runnerIndex = spawnedProcesses.size
      ToolingServerRunner(listener, wrappedObserver) { _ ->
        val proc = ProcessBuilder("sleep", "60").start()
        spawnedProcesses.add(proc)
        proc
      }.also { runnerRef[runnerIndex] = it }
    }

    try {
      val firstStartedLatch = CountDownLatch(1)
      val firstPid = AtomicInteger(-1)
      service.startToolingServer { pid ->
        firstPid.set(pid)
        firstStartedLatch.countDown()
      }

      assertThat(firstStartedLatch.await(10, TimeUnit.SECONDS)).isTrue()
      assertThat(firstPid.get()).isGreaterThan(0)
      assertThat(service.isToolingServerStarted()).isTrue()
      assertThat(runnerRef[0]!!.isStarted).isTrue()
      assertThat(Lookup.getDefault().lookup(BuildService.KEY_PROJECT_PROXY)).isNotNull()

      // Start an in-flight build on a mock server before killing the process
      val hangingRemote = CompletableFuture<TaskExecutionResult>()
      val mockServer = mockk<IToolingApiServer>(relaxed = true)
      every { mockServer.executeTasks(any()) } returns hangingRemote
      service.onListenerStarted(
        mockServer,
        mockk(relaxed = true),
        ByteArrayInputStream(ByteArray(0))
      )
      val inFlightBuild = service.executeTasks(":app:assembleDebug")
      assertThat(service.isBuildInProgress).isTrue()

      // Kill the first tooling JVM process
      spawnedProcesses[0].destroyForcibly()

      assertThat(exitedLatch.await(10, TimeUnit.SECONDS)).isTrue()
      assertThat(exitCount.get()).isEqualTo(1)
      assertThat(runnerRef[0]!!.isStarted).isFalse()
      assertThat(runnerRef[0]!!.pid).isNull()
      assertThat(service.isToolingServerStarted()).isFalse()
      assertThat(service.isBuildInProgress).isFalse()
      assertThat(Lookup.getDefault().lookup(BuildService.KEY_PROJECT_PROXY)).isNull()

      val inFlightError = runCatching { inFlightBuild.get(5, TimeUnit.SECONDS) }.exceptionOrNull()
      assertThat(inFlightError).isInstanceOf(ExecutionException::class.java)
      assertThat(unwrapCause(inFlightError!!)).isInstanceOf(ToolingServerNotStartedException::class.java)

      // Restarting launches a fresh process with a new PID
      val secondStartedLatch = CountDownLatch(1)
      val secondPid = AtomicInteger(-1)
      service.startToolingServer { pid ->
        secondPid.set(pid)
        secondStartedLatch.countDown()
      }

      assertThat(secondStartedLatch.await(10, TimeUnit.SECONDS)).isTrue()
      assertThat(secondPid.get()).isGreaterThan(0)
      assertThat(secondPid.get()).isNotEqualTo(firstPid.get())
      assertThat(service.isToolingServerStarted()).isTrue()
      assertThat(runnerRef[1]!!.isStarted).isTrue()
    } finally {
      runnerRef.forEach { it?.release() }
      spawnedProcesses.forEach { it.destroyForcibly() }
    }
  }

  private fun unwrapCause(error: Throwable): Throwable {
    var current = error
    while (current.cause != null &&
      (current is ExecutionException || current is CompletionException)
    ) {
      current = current.cause!!
    }
    return current
  }
}
