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
import com.itsaky.androidide.tooling.api.ForwardingToolingApiClient
import com.itsaky.androidide.tooling.api.IProject
import com.itsaky.androidide.tooling.api.IToolingApiClient
import com.itsaky.androidide.tooling.api.IToolingApiServer
import com.itsaky.androidide.utils.Environment
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test

class ToolingServerRunnerTest {

  @Before
  fun setUp() {
    Environment.JAVA = File("java")
    Environment.TOOLING_API_JAR = File("tooling-api.jar")
  }

  private class FakeProcess(private val exitLatch: CountDownLatch, private val exitCodeValue: Int) :
    Process() {

    private val input = ByteArrayInputStream(ByteArray(0))
    private val error = ByteArrayInputStream(ByteArray(0))
    private val output = ByteArrayOutputStream()
    @Volatile var destroyed = false

    override fun getOutputStream(): OutputStream = output

    override fun getInputStream(): InputStream = input

    override fun getErrorStream(): InputStream = error

    override fun waitFor(): Int {
      exitLatch.await(5, TimeUnit.SECONDS)
      return exitCodeValue
    }

    override fun exitValue(): Int = exitCodeValue

    override fun destroy() {
      destroyed = true
      exitLatch.countDown()
    }
  }

  @Test
  fun `startAsync propagates startup failure to listener and observer`() = runBlocking {
    val expectedError = IllegalStateException("spawn failed")
    val listenerFailure = AtomicReference<Throwable?>()
    val observerFailure = AtomicReference<Throwable?>()
    val exitCount = AtomicInteger(0)

    val listener =
      object : ToolingServerRunner.OnServerStartListener {
        override fun onServerStarted(pid: Int) {
          throw AssertionError("onServerStarted should not be called on startup failure")
        }

        override fun onServerStartFailed(error: Throwable) {
          listenerFailure.set(error)
        }
      }

    val observer =
      object : ToolingServerRunner.Observer {
        override fun onListenerStarted(
          server: IToolingApiServer,
          projectProxy: IProject,
          errorStream: InputStream,
        ) = Unit

        override fun onServerExited(exitCode: Int) {
          exitCount.incrementAndGet()
        }

        override fun onServerStartFailed(error: Throwable) {
          observerFailure.set(error)
        }

        override fun getClient(): IToolingApiClient = ForwardingToolingApiClient(null)
      }

    val runner =
      ToolingServerRunner(
        listener = listener,
        observer = observer,
        processStarter = { _ -> throw expectedError },
        pidProvider = { 1234 },
      )

    runner.startAsync(emptyMap()).join()

    assertThat(runner.isStarted).isFalse()
    assertThat(runner.pid).isNull()
    assertThat(listenerFailure.get()).isSameInstanceAs(expectedError)
    assertThat(observerFailure.get()).isSameInstanceAs(expectedError)
    assertThat(exitCount.get()).isEqualTo(0)
  }

  @Test
  fun `process exit resets isStarted and pid and notifies observer`() = runBlocking {
    val exitLatch = CountDownLatch(1)
    val startedLatch = CountDownLatch(1)
    val exitedCode = AtomicInteger(Int.MIN_VALUE)
    val exitNotifications = AtomicInteger(0)
    val startFailures = AtomicInteger(0)
    val startedPid = AtomicInteger(-1)

    val fakeProcess = FakeProcess(exitLatch = exitLatch, exitCodeValue = 137)

    val listener =
      ToolingServerRunner.OnServerStartListener { pid ->
        startedPid.set(pid)
        startedLatch.countDown()
      }

    val observer =
      object : ToolingServerRunner.Observer {
        override fun onListenerStarted(
          server: IToolingApiServer,
          projectProxy: IProject,
          errorStream: InputStream,
        ) = Unit

        override fun onServerExited(exitCode: Int) {
          exitedCode.set(exitCode)
          exitNotifications.incrementAndGet()
        }

        override fun onServerStartFailed(error: Throwable) {
          startFailures.incrementAndGet()
        }

        override fun getClient(): IToolingApiClient = ForwardingToolingApiClient(null)
      }

    val runner =
      ToolingServerRunner(
        listener = listener,
        observer = observer,
        processStarter = { _ -> fakeProcess },
        pidProvider = { 4242 },
      )

    val job = runner.startAsync(emptyMap())
    assertThat(startedLatch.await(5, TimeUnit.SECONDS)).isTrue()
    assertThat(startedPid.get()).isEqualTo(4242)
    assertThat(runner.isStarted).isTrue()
    assertThat(runner.pid).isEqualTo(4242)

    exitLatch.countDown()
    job.join()

    assertThat(runner.isStarted).isFalse()
    assertThat(runner.pid).isNull()
    assertThat(exitedCode.get()).isEqualTo(137)
    assertThat(exitNotifications.get()).isEqualTo(1)
    assertThat(startFailures.get()).isEqualTo(0)
  }
}
