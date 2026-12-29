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

package com.itsaky.androidide.terminal

import android.app.Application
import android.os.Build
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.activities.TerminalActivity
import com.itsaky.androidide.utils.Environment
import com.itsaky.androidide.utils.flashError
import com.termux.app.TermuxActivity
import com.termux.app.TermuxService
import com.termux.shared.shell.command.ExecutionCommand
import com.termux.shared.shell.command.ExecutionCommand.ExecutionState
import com.termux.shared.shell.command.ExecutionCommand.Runner
import com.termux.shared.shell.command.runner.app.AppShell
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties
import com.termux.shared.termux.shell.TermuxShellManager
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession
import com.termux.terminal.TerminalSession
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class IdesetupSessionLifecycleTest {

  private lateinit var service: TermuxService
  private lateinit var shellManager: TermuxShellManager
  private lateinit var tempDir: File

  @Before
  fun setUp() {
    tempDir = Files.createTempDirectory("idesetup-test").toFile()

    val controller = Robolectric.buildService(TermuxService::class.java)
    service = controller.get()

    shellManager = mockk(relaxed = true)
    val sessions = ArrayList<TermuxSession>()
    val tasks = ArrayList<AppShell>()
    val pendingCommands = ArrayList<ExecutionCommand>()
    TermuxShellManager::class.java.getDeclaredField("mTermuxSessions").apply {
      isAccessible = true
      set(shellManager, sessions)
    }
    TermuxShellManager::class.java.getDeclaredField("mTermuxTasks").apply {
      isAccessible = true
      set(shellManager, tasks)
    }
    TermuxShellManager::class.java.getDeclaredField("mPendingPluginExecutionCommands").apply {
      isAccessible = true
      set(shellManager, pendingCommands)
    }

    val properties = mockk<TermuxAppSharedProperties>(relaxed = true)
    every { properties.terminalTranscriptRows } returns 2000

    TermuxService::class.java.getDeclaredField("mShellManager").apply {
      isAccessible = true
      set(service, shellManager)
    }
    TermuxService::class.java.getDeclaredField("mProperties").apply {
      isAccessible = true
      set(service, properties)
    }
  }

  @After
  fun tearDown() {
    unmockkAll()
    tempDir.deleteRecursively()
  }

  @Test
  fun `createTermuxSession with wrapper registers IdesetupSession for lookup`() {
    val script = File(tempDir, "idesetup.sh").apply { writeText("#!/bin/sh\necho ok\n") }
    val terminalSession = mockk<TerminalSession>(relaxed = true)
    val command = ExecutionCommand(
      1,
      script.absolutePath,
      arrayOf("--help"),
      null,
      tempDir.absolutePath,
      Runner.TERMINAL_SESSION.runnerName,
      false
    )
    val plainSession = createPlainTermuxSession(terminalSession, command, service)

    mockkStatic(TermuxSession::class)
    mockkStatic(TermuxActivity::class)
    every {
      TermuxSession.execute(any(), any(), any(), any(), any(), any(), any())
    } returns plainSession
    every { TermuxActivity.updateTermuxActivityStyling(any(), any()) } just runs

    val created = service.createTermuxSession(command) { IdesetupSession.wrap(it, script) }

    assertThat(created).isInstanceOf(IdesetupSession::class.java)
    val lookedUp = service.getTermuxSessionForTerminalSession(terminalSession)
    assertThat(lookedUp).isSameInstanceAs(created)
    assertThat(lookedUp).isInstanceOf(IdesetupSession::class.java)
  }

  @Test
  fun `onSessionFinished propagates exit status for registered IdesetupSession`() {
    val script = File(tempDir, "idesetup-exit.sh").apply { writeText("#!/bin/sh\nexit 42\n") }
    val terminalSession = mockk<TerminalSession>(relaxed = true)
    every { terminalSession.exitStatus } returns 42
    every { terminalSession.isRunning } returns false

    val command = ExecutionCommand(
      2,
      script.absolutePath,
      emptyArray(),
      null,
      tempDir.absolutePath,
      Runner.TERMINAL_SESSION.runnerName,
      false
    )
    val idesetupSession = IdesetupSession.wrap(
      createPlainTermuxSession(terminalSession, command, service),
      script
    )!!
    shellManager.mTermuxSessions.add(idesetupSession)

    val activity = mockk<TerminalActivity>(relaxed = true)
    every { activity.termuxService } returns service
    every { activity.isVisible } returns false

    val client = IdeTerminalSessionClient(activity)
    client.onSessionFinished(terminalSession)

    verify(exactly = 1) { activity.setResult(42) }
  }

  @Test
  fun `onSessionFinished does not set result for plain TermuxSession`() {
    val terminalSession = mockk<TerminalSession>(relaxed = true)
    every { terminalSession.exitStatus } returns 7
    every { terminalSession.isRunning } returns false

    val command = ExecutionCommand(
      3,
      "/system/bin/sh",
      emptyArray(),
      null,
      tempDir.absolutePath,
      Runner.TERMINAL_SESSION.runnerName,
      false
    )
    val plainSession = createPlainTermuxSession(terminalSession, command, service)
    shellManager.mTermuxSessions.add(plainSession)

    val activity = mockk<TerminalActivity>(relaxed = true)
    every { activity.termuxService } returns service
    every { activity.isVisible } returns false

    val client = IdeTerminalSessionClient(activity)
    client.onSessionFinished(terminalSession)

    verify(exactly = 0) { activity.setResult(any()) }
  }

  @Test
  fun `removeTermuxSession finishes registered IdesetupSession and deletes temp script`() {
    val script = File(tempDir, "idesetup-cleanup.sh").apply { writeText("#!/bin/sh\n") }
    assertThat(script.exists()).isTrue()

    val terminalSession = mockk<TerminalSession>(relaxed = true)
    every { terminalSession.isRunning } returns false
    every { terminalSession.exitStatus } returns 0

    val command = ExecutionCommand(
      4,
      script.absolutePath,
      emptyArray(),
      null,
      tempDir.absolutePath,
      Runner.TERMINAL_SESSION.runnerName,
      false
    )
    command.setState(ExecutionState.EXECUTING)

    val idesetupSession = IdesetupSession.wrap(
      createPlainTermuxSession(terminalSession, command, service),
      script
    )!!
    shellManager.mTermuxSessions.add(idesetupSession)

    val removedIndex = service.removeTermuxSession(terminalSession)

    assertThat(removedIndex).isEqualTo(0)
    assertThat(script.exists()).isFalse()
    assertThat(shellManager.mTermuxSessions).isEmpty()
  }

  @Test
  fun `addIdesetupSession deletes temp script when createTermuxSession returns null`() {
    val script = File(tempDir, "idesetup-failed-launch.sh").apply { writeText("#!/bin/sh\n") }
    assertThat(script.exists()).isTrue()

    val originalHome = Environment.HOME
    try {
      Environment.HOME = tempDir

      mockkObject(IdesetupSession.Companion)
      every { IdesetupSession.createScript(any()) } returns script

      mockkStatic("com.itsaky.androidide.utils.FlashbarActivityUtilsKt")
      every { any<TerminalActivity>().flashError(any<Int>()) } just runs

      val mockTermuxService = mockk<TermuxService>(relaxed = true)
      every {
        mockTermuxService.createTermuxSession(
          any<String>(),
          any<Array<String>>(),
          any(),
          any<String>(),
          any<Boolean>(),
          any<String>(),
          any<TermuxService.TermuxSessionWrapper>()
        )
      } returns null

      val activity = spyk(TerminalActivity(), recordPrivateCalls = false)
      every { activity.termuxService } returns mockTermuxService

      val addMethod = TerminalActivity::class.java.getDeclaredMethod(
        "addIdesetupSession",
        Array<String>::class.java
      )
      addMethod.isAccessible = true
      addMethod.invoke(activity, arrayOf("--with-git"))

      assertThat(script.exists()).isFalse()
      verify(exactly = 1) {
        mockTermuxService.createTermuxSession(
          script.absolutePath,
          arrayOf("--with-git"),
          null,
          tempDir.absolutePath,
          false,
          "IDE setup",
          any<TermuxService.TermuxSessionWrapper>()
        )
      }
    } finally {
      Environment.HOME = originalHome
    }
  }

  private fun createPlainTermuxSession(
    terminalSession: TerminalSession,
    executionCommand: ExecutionCommand,
    client: TermuxSession.TermuxSessionClient
  ): TermuxSession {
    val constructor = TermuxSession::class.java.getDeclaredConstructor(
      TerminalSession::class.java,
      ExecutionCommand::class.java,
      TermuxSession.TermuxSessionClient::class.java,
      Boolean::class.javaPrimitiveType
    )
    constructor.isAccessible = true
    return constructor.newInstance(terminalSession, executionCommand, client, false)
  }
}
