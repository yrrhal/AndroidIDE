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
import android.app.Service
import android.content.Intent
import android.os.Build
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.lookup.Lookup
import com.itsaky.androidide.preferences.internal.BuildPreferences
import com.itsaky.androidide.preferences.internal.DevOpsPreferences
import com.itsaky.androidide.projects.builder.BuildService
import com.itsaky.androidide.projects.internal.ProjectManagerImpl
import com.itsaky.androidide.resources.R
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
import com.itsaky.androidide.utils.ConnectionInfo
import com.itsaky.androidide.utils.Environment
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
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
  private var previousInitScript: File? = null
  private var previousAapt2: File? = null

  @Before
  fun setUp() {
    previousTmpDir = Environment.TMP_DIR
    previousInitScript = Environment.INIT_SCRIPT
    previousAapt2 = Environment.AAPT2
    Environment.TMP_DIR = tempFolder.newFolder("tmp")
    Environment.INIT_SCRIPT = tempFolder.newFile("init.gradle")
    Environment.AAPT2 = tempFolder.newFile("aapt2")
    controller = Robolectric.buildService(GradleBuildService::class.java).create()
    service = controller.get()
  }

  @After
  fun tearDown() {
    try {
      controller.destroy()
    } finally {
      previousTmpDir?.let { Environment.TMP_DIR = it }
      previousInitScript?.let { Environment.INIT_SCRIPT = it }
      previousAapt2?.let { Environment.AAPT2 = it }
      Lookup.getDefault().unregister(BuildService.KEY_BUILD_SERVICE)
      Lookup.getDefault().unregister(BuildService.KEY_PROJECT_PROXY)
      unmockkAll()
    }
  }

  @Test
  fun `onCreate registers service in Lookup and onDestroy unregisters and shuts down server`() {
    assertThat(Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)).isSameInstanceAs(service)
    assertThat(service.isToolingServerStarted()).isFalse()
    assertThat(service.isBuildInProgress).isFalse()
    assertThat(service.onStartCommand(Intent(), 0, 1)).isEqualTo(Service.START_NOT_STICKY)

    val binder = service.onBind(Intent()) as GradleServiceBinder
    assertThat(binder.service).isSameInstanceAs(service)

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
  fun `getBuildArguments appends --offline and notifies listener when offline with auto-offline enabled`() {
    mockBuildPreferences(offline = false, autoOffline = true)
    service.connectionInfoProvider = { ConnectionInfo.UNKNOWN }
    val listener = mockk<GradleBuildService.EventListener>(relaxed = true)
    service.setEventListener(listener)

    val args = service.getBuildArguments().get(5, TimeUnit.SECONDS)
    shadowOf(service.mainLooper).idle()

    assertThat(args).contains("--offline")
    assertThat(service.lastBuildUsedOffline).isTrue()
    assertThat(service.lastBuildAutoOffline).isTrue()
    val expectedNotice = service.getString(R.string.msg_auto_offline_enabled)
    verify(exactly = 1) { listener.onOutput(expectedNotice) }
    verify(exactly = 1) { listener.onAutoOfflineModeActivated(expectedNotice) }
  }

  @Test
  fun `getBuildArguments omits --offline when forced online even when disconnected or UNKNOWN`() {
    mockBuildPreferences(offline = false, autoOffline = false)
    service.connectionInfoProvider = { ConnectionInfo.UNKNOWN }
    val listener = mockk<GradleBuildService.EventListener>(relaxed = true)
    service.setEventListener(listener)

    val args = service.getBuildArguments().get(5, TimeUnit.SECONDS)
    shadowOf(service.mainLooper).idle()

    assertThat(args).doesNotContain("--offline")
    assertThat(service.lastBuildUsedOffline).isFalse()
    assertThat(service.lastBuildAutoOffline).isFalse()
    verify(exactly = 0) { listener.onOutput(any()) }
    verify(exactly = 0) { listener.onAutoOfflineModeActivated(any()) }
  }

  @Test
  fun `getBuildArguments appends --offline when manual offline mode is enabled even when online`() {
    mockBuildPreferences(offline = true, autoOffline = false)
    service.connectionInfoProvider = {
      ConnectionInfo(
        isConnected = true,
        isCellularTransport = false,
        isMeteredConnection = false,
        isBackgroundDataRestricted = false,
      )
    }
    val listener = mockk<GradleBuildService.EventListener>(relaxed = true)
    service.setEventListener(listener)

    val args = service.getBuildArguments().get(5, TimeUnit.SECONDS)
    shadowOf(service.mainLooper).idle()

    assertThat(args).contains("--offline")
    assertThat(service.lastBuildUsedOffline).isTrue()
    assertThat(service.lastBuildAutoOffline).isFalse()
    verify(exactly = 0) { listener.onAutoOfflineModeActivated(any()) }
  }

  @Test
  fun `getBuildArguments omits --offline when online with auto-offline enabled`() {
    mockBuildPreferences(offline = false, autoOffline = true)
    service.connectionInfoProvider = {
      ConnectionInfo(
        isConnected = true,
        isCellularTransport = false,
        isMeteredConnection = false,
        isBackgroundDataRestricted = false,
      )
    }
    val listener = mockk<GradleBuildService.EventListener>(relaxed = true)
    service.setEventListener(listener)

    val args = service.getBuildArguments().get(5, TimeUnit.SECONDS)
    shadowOf(service.mainLooper).idle()

    assertThat(args).doesNotContain("--offline")
    assertThat(service.lastBuildUsedOffline).isFalse()
    assertThat(service.lastBuildAutoOffline).isFalse()
    verify(exactly = 0) { listener.onAutoOfflineModeActivated(any()) }
  }

  @Test
  fun `auto-offline notice queued before prepareBuild is flushed after prepareBuild`() {
    mockBuildPreferences(offline = false, autoOffline = true)
    service.connectionInfoProvider = { ConnectionInfo.UNKNOWN }
    val listener = mockk<GradleBuildService.EventListener>(relaxed = true)
    service.setEventListener(listener)

    val server = mockk<IToolingApiServer>(relaxed = true)
    val taskFuture = CompletableFuture<TaskExecutionResult>()
    every { server.executeTasks(any()) } returns taskFuture
    service.onListenerStarted(server, mockk(relaxed = true), ByteArrayInputStream(ByteArray(0)))

    service.executeTasks(":app:assembleDebug")

    // Simulate executeTasks() order: getBuildArguments() runs before prepareBuild()
    val args = service.getBuildArguments().get(5, TimeUnit.SECONDS)
    shadowOf(service.mainLooper).idle()
    assertThat(args).contains("--offline")
    verify(exactly = 0) { listener.onAutoOfflineModeActivated(any()) }

    val buildInfo = BuildInfo(listOf(":app:assembleDebug"))
    service.prepareBuild(buildInfo)
    shadowOf(service.mainLooper).idle()

    val expectedNotice = service.getString(R.string.msg_auto_offline_enabled)
    verify(exactly = 1) { listener.prepareBuild(buildInfo) }
    verify(exactly = 1) { listener.onOutput(expectedNotice) }
    verify(exactly = 1) { listener.onAutoOfflineModeActivated(expectedNotice) }

    taskFuture.complete(TaskExecutionResult.SUCCESS)
  }

  private fun mockBuildPreferences(offline: Boolean, autoOffline: Boolean) {
    mockkObject(BuildPreferences, DevOpsPreferences)
    every { DevOpsPreferences.logsenderEnabled } returns false
    every { BuildPreferences.isStacktraceEnabled } returns false
    every { BuildPreferences.isInfoEnabled } returns false
    every { BuildPreferences.isDebugEnabled } returns false
    every { BuildPreferences.isScanEnabled } returns false
    every { BuildPreferences.isWarningModeAllEnabled } returns false
    every { BuildPreferences.isBuildCacheEnabled } returns false
    every { BuildPreferences.isOfflineEnabled } returns offline
    every { BuildPreferences.isAutoOfflineEnabled } returns autoOffline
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
