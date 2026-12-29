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

package com.itsaky.androidide.actions.build

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.resources.R.string
import com.itsaky.androidide.actions.ActionData
import com.itsaky.androidide.activities.editor.EditorHandlerActivity
import com.itsaky.androidide.lookup.Lookup
import com.itsaky.androidide.projects.android.AndroidModule
import com.itsaky.androidide.projects.builder.BuildService
import com.itsaky.androidide.services.ToolingServerNotStartedException
import com.itsaky.androidide.services.builder.BuildInProgressException
import com.itsaky.androidide.tooling.api.messages.result.TaskExecutionResult
import com.itsaky.androidide.tooling.api.models.BasicAndroidVariantMetadata
import com.itsaky.androidide.utils.flashError
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(JUnit4::class)
class QuickRunWithCancellationActionTest {

  @After
  fun tearDown() {
    Lookup.getDefault().unregister(BuildService.KEY_BUILD_SERVICE)
    unmockkAll()
  }

  @Test
  fun `onModuleSelected surfaces visible error message when executeTasks fails exceptionally`() {
    val flashed = invokeOnModuleSelectedWithError(
      BuildInProgressException("A build is already running!")
    )
    assertThat(flashed).isEqualTo("A build is already running!")
  }

  @Test
  fun `onModuleSelected surfaces tooling unavailable message on ToolingServerNotStartedException`() {
    val flashed = invokeOnModuleSelectedWithError(
      ToolingServerNotStartedException()
    )
    assertThat(flashed).isEqualTo("Tooling API server is unavailable")
  }

  private fun invokeOnModuleSelectedWithError(error: Throwable): String {
    mockkStatic(Color::class)
    every { Color.parseColor(any()) } returns 0
    mockkStatic(ContextCompat::class)
    every { ContextCompat.getDrawable(any(), any()) } returns mockk<Drawable>(relaxed = true)

    val context = mockk<Context>(relaxed = true)
    every { context.getString(any()) } returns "Quick Run"
    val action = QuickRunWithCancellationAction(context, 0)

    val buildService = mockk<BuildService>()
    every { buildService.isToolingServerStarted() } returns true
    every { buildService.executeTasks(":app:assembleDebug") } returns
      CompletableFuture<TaskExecutionResult>().apply {
        completeExceptionally(error)
      }
    Lookup.getDefault().update(BuildService.KEY_BUILD_SERVICE, buildService)

    val activity = mockk<EditorHandlerActivity>(relaxed = true)
    every { activity.getString(string.msg_tooling_server_unavailable) } returns
      "Tooling API server is unavailable"
    coEvery { activity.saveAllResult() } returns mockk(relaxed = true)

    val data = ActionData().apply {
      put(Context::class.java, activity)
    }

    val errorLatch = CountDownLatch(1)
    val flashedMessage = slot<String>()
    mockkStatic("com.itsaky.androidide.utils.FlashbarActivityUtilsKt")
    every { any<Activity>().flashError(capture(flashedMessage)) } answers {
      errorLatch.countDown()
    }

    val onModuleSelected = QuickRunWithCancellationAction::class.java.getDeclaredMethod(
      "onModuleSelected",
      ActionData::class.java,
      AndroidModule::class.java,
      BasicAndroidVariantMetadata::class.java,
      String::class.java
    )
    onModuleSelected.isAccessible = true
    onModuleSelected.invoke(
      action,
      data,
      mockk<AndroidModule>(relaxed = true),
      mockk<BasicAndroidVariantMetadata>(relaxed = true),
      ":app:assembleDebug"
    )

    assertThat(errorLatch.await(10, TimeUnit.SECONDS)).isTrue()
    return flashedMessage.captured
  }
}
