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

package com.itsaky.androidide.git

import android.app.Application
import android.view.ContextThemeWrapper
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.fragments.MainFragment
import org.eclipse.jgit.lib.ProgressMonitor
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GitCloneProgressMonitorTest {

  private fun createMonitor(): Triple<MainFragment.GitCloneProgressMonitor, LinearProgressIndicator, TextView> {
    val baseContext = ApplicationProvider.getApplicationContext<Application>()
    val themedContext = ContextThemeWrapper(
      baseContext,
      com.google.android.material.R.style.Theme_Material3_DayNight
    )
    val progress = LinearProgressIndicator(themedContext)
    val message = TextView(themedContext)
    return Triple(MainFragment.GitCloneProgressMonitor(progress, message), progress, message)
  }

  @Test
  fun `accumulates incremental deltas smoothly up to totalWork`() {
    val (monitor, progress, message) = createMonitor()

    monitor.start(2)
    monitor.beginTask("Receiving objects", 100)
    shadowOf(Looper.getMainLooper()).idle()

    assertThat(progress.isIndeterminate).isFalse()
    assertThat(progress.max).isEqualTo(100)
    assertThat(progress.progress).isEqualTo(0)
    assertThat(message.text.toString()).isEqualTo("Receiving objects (0%)")

    monitor.update(25)
    shadowOf(Looper.getMainLooper()).idle()
    assertThat(progress.progress).isEqualTo(25)
    assertThat(message.text.toString()).isEqualTo("Receiving objects (25%)")

    // Second delta of 15 must accumulate to 40, NOT overwrite with 15
    monitor.update(15)
    shadowOf(Looper.getMainLooper()).idle()
    assertThat(progress.progress).isEqualTo(40)
    assertThat(message.text.toString()).isEqualTo("Receiving objects (40%)")

    monitor.endTask()
    shadowOf(Looper.getMainLooper()).idle()
    assertThat(progress.progress).isEqualTo(100)
    assertThat(message.text.toString()).isEqualTo("Receiving objects (100%)")
  }

  @Test
  fun `switches to indeterminate mode when totalWork is UNKNOWN`() {
    val (monitor, progress, message) = createMonitor()

    monitor.beginTask("Counting objects", ProgressMonitor.UNKNOWN)
    shadowOf(Looper.getMainLooper()).idle()

    assertThat(progress.isIndeterminate).isTrue()
    assertThat(message.text.toString()).isEqualTo("Counting objects")

    monitor.update(5)
    shadowOf(Looper.getMainLooper()).idle()
    assertThat(progress.isIndeterminate).isTrue()

    // Next task with known totalWork returns to determinate mode
    monitor.beginTask("Resolving deltas", 50)
    shadowOf(Looper.getMainLooper()).idle()
    assertThat(progress.isIndeterminate).isFalse()
    assertThat(progress.max).isEqualTo(50)
    assertThat(progress.progress).isEqualTo(0)
  }

  @Test
  fun `cancel marks monitor as cancelled`() {
    val (monitor, _, _) = createMonitor()
    assertThat(monitor.isCancelled).isFalse()
    monitor.cancel()
    assertThat(monitor.isCancelled).isTrue()
  }
}
