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
import com.itsaky.androidide.tooling.api.IProject
import com.itsaky.androidide.tooling.api.IToolingApiServer
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
class GradleBuildServiceLifecycleTest {

  @After
  fun tearDown() {
    Lookup.getDefault().unregister(BuildService.KEY_PROJECT_PROXY)
    Lookup.getDefault().unregister(BuildService.KEY_BUILD_SERVICE)
  }

  private fun setPrivateField(target: Any, name: String, value: Any?) {
    val field = target.javaClass.getDeclaredField(name)
    field.isAccessible = true
    field.set(target, value)
  }

  private fun getPrivateField(target: Any, name: String): Any? {
    val field = target.javaClass.getDeclaredField(name)
    field.isAccessible = true
    return field.get(target)
  }

  @Test
  fun `onServerExited resets all service state and notifies event listener`() {
    val service = spyk(GradleBuildService())
    val server = mockk<IToolingApiServer>(relaxed = true)
    val projectProxy = mockk<IProject>(relaxed = true)
    val listener = mockk<GradleBuildService.EventListener>(relaxed = true)
    val runner = ToolingServerRunner(listener = null, observer = null)
    val outputJob = Job()

    service.setEventListener(listener)
    service.onListenerStarted(server, projectProxy, ByteArrayInputStream(ByteArray(0)))
    setPrivateField(service, "toolingServerRunner", runner)
    setPrivateField(service, "outputReaderJob", outputJob)
    (getPrivateField(service, "_isBuildInProgress") as AtomicBoolean).set(true)

    assertThat(service.isToolingServerStarted()).isTrue()
    assertThat(service.isBuildInProgress).isTrue()
    assertThat(Lookup.getDefault().lookup(BuildService.KEY_PROJECT_PROXY))
      .isSameInstanceAs(projectProxy)

    service.onServerExited(137)
    ShadowLooper.idleMainLooper()

    assertThat(service.isToolingServerStarted()).isFalse()
    assertThat(service.isBuildInProgress).isFalse()
    assertThat(getPrivateField(service, "server")).isNull()
    assertThat(getPrivateField(service, "toolingServerRunner")).isNull()
    assertThat(getPrivateField(service, "outputReaderJob")).isNull()
    assertThat(outputJob.isCancelled).isTrue()
    assertThat(Lookup.getDefault().lookup(BuildService.KEY_PROJECT_PROXY)).isNull()
    verify(exactly = 1) { listener.onServerExited(137) }
  }

  @Test
  fun `onServerStartFailed resets all service state and notifies event listener`() {
    val service = spyk(GradleBuildService())
    val server = mockk<IToolingApiServer>(relaxed = true)
    val projectProxy = mockk<IProject>(relaxed = true)
    val listener = mockk<GradleBuildService.EventListener>(relaxed = true)
    val runner = ToolingServerRunner(listener = null, observer = null)
    val outputJob = Job()
    val error = RuntimeException("startup failed")

    service.setEventListener(listener)
    service.onListenerStarted(server, projectProxy, ByteArrayInputStream(ByteArray(0)))
    setPrivateField(service, "toolingServerRunner", runner)
    setPrivateField(service, "outputReaderJob", outputJob)
    (getPrivateField(service, "_isBuildInProgress") as AtomicBoolean).set(true)

    service.onServerStartFailed(error)
    ShadowLooper.idleMainLooper()

    assertThat(service.isToolingServerStarted()).isFalse()
    assertThat(service.isBuildInProgress).isFalse()
    assertThat(getPrivateField(service, "server")).isNull()
    assertThat(getPrivateField(service, "toolingServerRunner")).isNull()
    assertThat(getPrivateField(service, "outputReaderJob")).isNull()
    assertThat(outputJob.isCancelled).isTrue()
    assertThat(Lookup.getDefault().lookup(BuildService.KEY_PROJECT_PROXY)).isNull()
    verify(exactly = 1) { listener.onServerStartFailed(error) }
  }
}
