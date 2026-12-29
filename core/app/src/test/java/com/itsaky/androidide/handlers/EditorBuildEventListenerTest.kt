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

package com.itsaky.androidide.handlers

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.activities.editor.EditorHandlerActivity
import com.itsaky.androidide.viewmodel.EditorViewModel
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EditorBuildEventListenerTest {

  @Test
  fun `onServerExited resets build and init flags and triggers activity handler`() {
    val viewModel =
      EditorViewModel().apply {
        isBuildInProgress = true
        isInitializing = true
      }
    val activity = mockk<EditorHandlerActivity>(relaxed = true)
    every { activity.editorViewModel } returns viewModel

    val listener = EditorBuildEventListener()
    listener.setActivity(activity)

    listener.onServerExited(137)

    assertThat(viewModel.isBuildInProgress).isFalse()
    assertThat(viewModel.isInitializing).isFalse()
    verify(exactly = 1) { activity.onToolingServerExited(137) }
  }

  @Test
  fun `onServerStartFailed resets build and init flags and triggers activity handler`() {
    val viewModel =
      EditorViewModel().apply {
        isBuildInProgress = true
        isInitializing = true
      }
    val activity = mockk<EditorHandlerActivity>(relaxed = true)
    every { activity.editorViewModel } returns viewModel

    val listener = EditorBuildEventListener()
    listener.setActivity(activity)

    val error = IllegalStateException("failed to start")
    listener.onServerStartFailed(error)

    assertThat(viewModel.isBuildInProgress).isFalse()
    assertThat(viewModel.isInitializing).isFalse()
    verify(exactly = 1) { activity.onToolingServerStartFailed(error) }
  }
}
