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

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.app.BaseApplication
import com.itsaky.androidide.lookup.Lookup
import com.itsaky.androidide.projects.builder.BuildService
import com.itsaky.androidide.projects.internal.ProjectManagerImpl
import com.itsaky.androidide.services.ToolingServerNotStartedException
import com.itsaky.androidide.tooling.api.ForwardingToolingApiClient
import com.itsaky.androidide.tooling.api.IProject
import com.itsaky.androidide.tooling.api.IToolingApiServer
import com.itsaky.androidide.tooling.api.messages.InitializeProjectParams
import com.itsaky.androidide.tooling.api.messages.LogMessageParams
import com.itsaky.androidide.tooling.api.messages.result.BuildCancellationRequestResult
import com.itsaky.androidide.tooling.api.messages.result.BuildInfo
import com.itsaky.androidide.tooling.api.messages.result.BuildResult
import com.itsaky.androidide.tooling.api.messages.result.InitializeResult
import com.itsaky.androidide.tooling.api.messages.result.TaskExecutionResult
import com.itsaky.androidide.tooling.api.models.ToolingServerMetadata
import com.itsaky.androidide.tooling.events.ProgressEvent
import com.itsaky.androidide.utils.Environment
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import io.mockk.verify
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.isActive
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class GradleBuildServiceTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private lateinit var controller: ServiceController<GradleBuildService>
  private lateinit var service: GradleBuildService
  private var previousTmpDir: File? = null

  @Before
  fun setUp() {
    previousTmpDir = Environment.TMP_DIR
    Environment.TMP_DIR = tempFolder.newFolder("tmp")
    controller = Robolectric.buildService(GradleBuildService::class.java).create()
    service = controller.get()
  }

  @After
  fun tearDown() {
    try {
      controller.destroy()
    } finally {
      previousTmpDir?.let { Environment.TMP_DIR = it }
      Lookup.getDefault().unregister(BuildService.KEY_BUILD_SERVICE)
      Lookup.getDefault().unregister(BuildService.KEY_PROJECT_PROXY)
      unmockkAll()
    }
  }

  @Test
  fun `onCreate registers service in Lookup without foreground mode and onDestroy cleans up scope and server`() {
    assertThat(Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)).isSameInstanceAs(service)
    assertThat(service.isToolingServerStarted()).isFalse()
    assertThat(service.isBuildInProgress).isFalse()
    assertThat(service.buildServiceScope.isActive).isTrue()
    assertThat(shadowOf(service).lastForegroundNotification).isNull()
    val notificationManager =
      service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    assertThat(
        notificationManager.getNotificationChannel(
          BaseApplication.NOTIFICATION_GRADLE_BUILD_SERVICE
        )
      )
      .isNotNull()
    assertThat(service.onStartCommand(Intent(), 0, 1)).isEqualTo(Service.START_NOT_STICKY)

    val binder = service.onBind(Intent()) as GradleServiceBinder
    assertThat(binder.service).isSameInstanceAs(service)
    assertThat(shadowOf(service).lastForegroundNotification).isNull()

    val mockServer = mockk<IToolingApiServer>()
    val mockProject = mockk<IProject>()
    every { mockServer.shutdown() } returns CompletableFuture.completedFuture(null)

    service.onListenerStarted(mockServer, mockProject, ByteArrayInputStream(ByteArray(0)))
    assertThat(service.isToolingServerStarted()).isTrue()
    assertThat(Lookup.getDefault().lookup(BuildService.KEY_PROJECT_PROXY))
      .isSameInstanceAs(mockProject)

    val client = service.getClient() as ForwardingToolingApiClient
    assertThat(client.client).isSameInstanceAs(service)

    controller.destroy()

    assertThat(service.isToolingServerStarted()).isFalse()
    assertThat(service.buildServiceScope.isActive).isFalse()
    assertThat(binder.service).isNull()
    assertThat(client.client).isNull()
    assertThat(Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)).isNull()
    assertThat(Lookup.getDefault().lookup(BuildService.KEY_PROJECT_PROXY)).isNull()
    verify(exactly = 1) { mockServer.shutdown() }
  }

  @Test
  fun `build operations fail with ToolingServerNotStartedException before server starts`() {
    assertThrows(ToolingServerNotStartedException::class.java) { service.metadata() }
    assertThrows(ToolingServerNotStartedException::class.java) { service.cancelCurrentBuild() }

    val executeFuture = service.executeTasks(":app:assembleDebug")
    assertThat(executeFuture.isCompletedExceptionally).isTrue()
    val executeError = runCatching { executeFuture.get(5, TimeUnit.SECONDS) }.exceptionOrNull()
    assertThat(executeError).isInstanceOf(ExecutionException::class.java)
    assertThat(unwrapCause(executeError!!))
      .isInstanceOf(ToolingServerNotStartedException::class.java)

    val initFuture =
      service.initializeProject(InitializeProjectParams(tempFolder.root.absolutePath))
    assertThat(initFuture.isCompletedExceptionally).isTrue()
    val initError = runCatching { initFuture.get(5, TimeUnit.SECONDS) }.exceptionOrNull()
    assertThat(initError).isInstanceOf(ExecutionException::class.java)
    assertThat(unwrapCause(initError!!)).isInstanceOf(ToolingServerNotStartedException::class.java)
  }

  @Test
  fun `delegates metadata, cancelCurrentBuild, initializeProject, and executeTasks with build-in-progress state`() {
    val mockServer = mockk<IToolingApiServer>()
    val mockProject = mockk<IProject>()
    val metadata = ToolingServerMetadata(1234)
    val cancelResult = BuildCancellationRequestResult(true, null)
    val initResult = InitializeResult(isSuccessful = true)
    val taskFuture = CompletableFuture<TaskExecutionResult>()

    every { mockServer.metadata() } returns CompletableFuture.completedFuture(metadata)
    every { mockServer.cancelCurrentBuild() } returns
      CompletableFuture.completedFuture(cancelResult)
    every { mockServer.initialize(any()) } returns CompletableFuture.completedFuture(initResult)
    every { mockServer.executeTasks(any()) } returns taskFuture
    every { mockServer.shutdown() } returns CompletableFuture.completedFuture(null)

    service.onListenerStarted(mockServer, mockProject, ByteArrayInputStream(ByteArray(0)))

    assertThat(service.metadata().get(5, TimeUnit.SECONDS)).isEqualTo(metadata)
    assertThat(service.cancelCurrentBuild().get(5, TimeUnit.SECONDS)).isEqualTo(cancelResult)
    assertThat(
        service
          .initializeProject(InitializeProjectParams(tempFolder.root.absolutePath))
          .get(5, TimeUnit.SECONDS)
      )
      .isEqualTo(initResult)
    assertThat(service.isBuildInProgress).isFalse()

    // Execute tasks and complete future cleanly
    val resultFuture = service.executeTasks(":app:assembleDebug")
    taskFuture.complete(TaskExecutionResult.SUCCESS)
    assertThat(resultFuture.get(5, TimeUnit.SECONDS)).isEqualTo(TaskExecutionResult.SUCCESS)
    assertThat(service.isBuildInProgress).isFalse()
  }

  @Test
  fun `forwards build lifecycle callbacks to EventListener on UI thread`() {
    val listener = mockk<GradleBuildService.EventListener>(relaxed = true)
    val buildInfo = BuildInfo(listOf(":app:assembleDebug"))
    val successResult = BuildResult(listOf(":app:assembleDebug"))
    val failResult = BuildResult(listOf(":app:testDebugUnitTest"))
    val progressEvent = mockk<ProgressEvent>()

    service.setEventListener(listener)
    service.logMessage(LogMessageParams('I', "TestTag", "info"))
    service.logMessage(LogMessageParams('D', "TestTag", "debug"))
    service.logMessage(LogMessageParams('W', "TestTag", "warn"))
    service.logMessage(LogMessageParams('E', "TestTag", "error"))
    service.logMessage(LogMessageParams('T', "TestTag", "trace"))
    service.logOutput("Compiling...")
    service.prepareBuild(buildInfo)
    service.onProgressEvent(progressEvent)
    service.onBuildSuccessful(successResult)
    service.onBuildFailed(failResult)

    shadowOf(service.mainLooper).idle()

    verify(exactly = 1) { listener.onOutput("Compiling...") }
    verify(exactly = 1) { listener.prepareBuild(buildInfo) }
    verify(exactly = 1) { listener.onProgressEvent(progressEvent) }
    verify(exactly = 1) { listener.onBuildSuccessful(successResult.tasks) }
    verify(exactly = 1) { listener.onBuildFailed(failResult.tasks) }

    // Clearing listener stops forwarding
    service.setEventListener(null)
    service.logOutput("Ignored")
    shadowOf(service.mainLooper).idle()
    verify(exactly = 0) { listener.onOutput("Ignored") }
  }

  @Test
  fun `checkGradleWrapperAvailability returns true when wrapper files exist`() {
    val projectDir = tempFolder.newFolder("sample-project")
    File(projectDir, "gradlew").createNewFile()
    File(projectDir, "gradle/wrapper").mkdirs()
    File(projectDir, "gradle/wrapper/gradle-wrapper.jar").createNewFile()
    File(projectDir, "gradle/wrapper/gradle-wrapper.properties").createNewFile()

    ProjectManagerImpl.getInstance().openProject(projectDir)

    val checkResult = service.checkGradleWrapperAvailability().get(5, TimeUnit.SECONDS)
    assertThat(checkResult.isAvailable).isTrue()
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

    val failedTaskFuture =
      CompletableFuture<TaskExecutionResult>().apply {
        completeExceptionally(IllegalStateException("remote task failure"))
      }
    val failedInitFuture =
      CompletableFuture<InitializeResult>().apply {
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
      val wrappedObserver =
        object : ToolingServerRunner.Observer by observer {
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
        }
        .also { runnerRef[runnerIndex] = it }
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
        ByteArrayInputStream(ByteArray(0)),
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
      assertThat(unwrapCause(inFlightError!!))
        .isInstanceOf(ToolingServerNotStartedException::class.java)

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

  @Test
  fun `foreground mode is scoped to active builds and demoted on completion, failure, and cancellation`() {
    val mockServer = mockk<IToolingApiServer>(relaxed = true)
    val mockProject = mockk<IProject>(relaxed = true)
    val firstTaskFuture = CompletableFuture<TaskExecutionResult>()
    val failingTaskFuture = CompletableFuture<TaskExecutionResult>()
    val cancelledTaskFuture = CompletableFuture<TaskExecutionResult>()

    every { mockServer.executeTasks(any()) } returnsMany
      listOf(firstTaskFuture, failingTaskFuture, cancelledTaskFuture)
    every { mockServer.shutdown() } returns CompletableFuture.completedFuture(null)

    service.onListenerStarted(mockServer, mockProject, ByteArrayInputStream(ByteArray(0)))
    val shadowService = shadowOf(service)
    assertThat(shadowService.lastForegroundNotification).isNull()

    // 1. Successful build promotes to foreground and demotes on completion while keeping server
    // alive
    val build1 = service.executeTasks(":app:assembleDebug")
    assertThat(service.isBuildInProgress).isTrue()
    assertThat(shadowService.lastForegroundNotification).isNotNull()
    assertThat(
        shadowService.lastForegroundNotification.extras.getBoolean(
          Notification.EXTRA_PROGRESS_INDETERMINATE
        )
      )
      .isTrue()
    assertThat(shadowService.isForegroundStopped).isFalse()

    firstTaskFuture.complete(TaskExecutionResult.SUCCESS)
    assertThat(build1.get(5, TimeUnit.SECONDS)).isEqualTo(TaskExecutionResult.SUCCESS)
    assertThat(service.isBuildInProgress).isFalse()
    assertThat(service.isToolingServerStarted()).isTrue()
    assertThat(shadowService.isForegroundStopped).isTrue()
    assertThat(shadowService.notificationShouldRemoved).isTrue()

    // 2. Failed build promotes to foreground and demotes on failure while keeping server alive
    val build2 = service.executeTasks(":app:testDebugUnitTest")
    assertThat(shadowService.isForegroundStopped).isFalse()
    failingTaskFuture.completeExceptionally(IllegalStateException("build failed"))
    assertThat(runCatching { build2.get(5, TimeUnit.SECONDS) }.isFailure).isTrue()
    assertThat(service.isBuildInProgress).isFalse()
    assertThat(service.isToolingServerStarted()).isTrue()
    assertThat(shadowService.isForegroundStopped).isTrue()
    assertThat(shadowService.notificationShouldRemoved).isTrue()

    // 3. Cancelled build future demotes from foreground
    val build3 = service.executeTasks(":app:lintDebug")
    assertThat(shadowService.isForegroundStopped).isFalse()
    build3.cancel(true)
    assertThat(service.isBuildInProgress).isFalse()
    assertThat(service.isToolingServerStarted()).isTrue()
    assertThat(shadowService.isForegroundStopped).isTrue()
    assertThat(shadowService.notificationShouldRemoved).isTrue()
  }

  @Test
  fun `ToolingServerRunner command includes explicit JVM heap and metaspace caps before jar`() {
    val command =
      ToolingServerRunner.buildToolingCommand(
        javaExecutable = "/usr/bin/java",
        toolingApiJar = "/tmp/tooling-api-all.jar",
      )
    val heapIdx = command.indexOf(ToolingServerRunner.TOOLING_JVM_MAX_HEAP)
    val metaspaceIdx = command.indexOf(ToolingServerRunner.TOOLING_JVM_MAX_METASPACE)
    val jarIdx = command.indexOf("-jar")

    assertThat(command.first()).isEqualTo("/usr/bin/java")
    assertThat(heapIdx).isGreaterThan(0)
    assertThat(metaspaceIdx).isGreaterThan(0)
    assertThat(jarIdx).isGreaterThan(heapIdx)
    assertThat(jarIdx).isGreaterThan(metaspaceIdx)
    assertThat(command[heapIdx]).startsWith("-Xmx")
    assertThat(command[metaspaceIdx]).startsWith("-XX:MaxMetaspaceSize=")
    assertThat(command[jarIdx + 1]).isEqualTo("/tmp/tooling-api-all.jar")
  }

  @Test
  fun `onDestroy waits for bounded server shutdown before cancelling buildServiceScope`() {
    assertThat(service.shutdownTimeoutMs).isEqualTo(GradleBuildService.DEFAULT_SHUTDOWN_TIMEOUT_MS)
    assertThat(service.shutdownTimeoutMs).isGreaterThan(1_000L)

    val mockServer = mockk<IToolingApiServer>()
    val mockProject = mockk<IProject>()
    val shutdownCompleted = CountDownLatch(1)
    every { mockServer.shutdown() } answers
      {
        CompletableFuture.supplyAsync {
          Thread.sleep(150)
          shutdownCompleted.countDown()
          null
        }
      }

    service.onListenerStarted(mockServer, mockProject, ByteArrayInputStream(ByteArray(0)))
    assertThat(service.buildServiceScope.isActive).isTrue()

    controller.destroy()

    assertThat(shutdownCompleted.count).isEqualTo(0L)
    assertThat(service.buildServiceScope.isActive).isFalse()
    verify(exactly = 1) { mockServer.shutdown() }
  }

  private fun unwrapCause(error: Throwable): Throwable {
    var current = error
    while (
      current.cause != null && (current is ExecutionException || current is CompletionException)
    ) {
      current = current.cause!!
    }
    return current
  }
}
