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
import io.mockk.verify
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
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class GradleBuildServiceTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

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
  fun `build operations throw ToolingServerNotStartedException before server starts`() {
    assertThrows(ToolingServerNotStartedException::class.java) {
      service.metadata()
    }
    assertThrows(ToolingServerNotStartedException::class.java) {
      service.executeTasks(":app:assembleDebug")
    }
    assertThrows(ToolingServerNotStartedException::class.java) {
      service.initializeProject(InitializeProjectParams(tempFolder.root.absolutePath))
    }
    assertThrows(ToolingServerNotStartedException::class.java) {
      service.cancelCurrentBuild()
    }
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
    every { mockServer.cancelCurrentBuild() } returns CompletableFuture.completedFuture(cancelResult)
    every { mockServer.initialize(any()) } returns CompletableFuture.completedFuture(initResult)
    every { mockServer.executeTasks(any()) } returns taskFuture
    every { mockServer.shutdown() } returns CompletableFuture.completedFuture(null)

    service.onListenerStarted(mockServer, mockProject, ByteArrayInputStream(ByteArray(0)))

    assertThat(service.metadata().get(5, TimeUnit.SECONDS)).isEqualTo(metadata)
    assertThat(service.cancelCurrentBuild().get(5, TimeUnit.SECONDS)).isEqualTo(cancelResult)
    assertThat(
      service.initializeProject(InitializeProjectParams(tempFolder.root.absolutePath))
        .get(5, TimeUnit.SECONDS)
    ).isEqualTo(initResult)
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
}
