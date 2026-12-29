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

package com.itsaky.androidide.utils

import android.app.Application
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.flashbar.Flashbar
import com.itsaky.androidide.flashbar.FlashbarView
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.Q])
class FlashbarActivityUtilsAccessibilityTest {

  private fun createThemedActivity(): AppCompatActivity {
    val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
    controller.get().setTheme(com.itsaky.androidide.resources.R.style.Theme_AndroidIDE)
    return controller.setup().get()
  }

  private fun findLatestFlashbarView(activity: AppCompatActivity): FlashbarView {
    val decor = activity.window.decorView as ViewGroup
    val found = mutableListOf<FlashbarView>()
    fun walk(view: View) {
      if (view is FlashbarView) {
        found.add(view)
      }
      if (view is ViewGroup) {
        for (i in 0 until view.childCount) {
          walk(view.getChildAt(i))
        }
      }
    }
    walk(decor)
    assertThat(found).isNotEmpty()
    return found.last()
  }

  @Test
  fun `flashError uses assertive live region`() {
    val activity = createThemedActivity()
    activity.flashError("Build failed")

    val flashbarView = findLatestFlashbarView(activity)
    val textContainer =
      flashbarView.findViewById<LinearLayout>(
        com.itsaky.androidide.flashbar.R.id.fbTextContainer
      )
    assertThat(textContainer.accessibilityLiveRegion)
      .isEqualTo(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE)
  }

  @Test
  fun `flashSuccess and flashInfo use polite live region`() {
    val activity = createThemedActivity()
    activity.flashSuccess("Build succeeded")

    val successContainer =
      findLatestFlashbarView(activity).findViewById<LinearLayout>(
        com.itsaky.androidide.flashbar.R.id.fbTextContainer
      )
    assertThat(successContainer.accessibilityLiveRegion)
      .isEqualTo(View.ACCESSIBILITY_LIVE_REGION_POLITE)

    activity.flashInfo("Indexing complete")
    val infoContainer =
      findLatestFlashbarView(activity).findViewById<LinearLayout>(
        com.itsaky.androidide.flashbar.R.id.fbTextContainer
      )
    assertThat(infoContainer.accessibilityLiveRegion)
      .isEqualTo(View.ACCESSIBILITY_LIVE_REGION_POLITE)
  }

  @Test
  fun `flashProgress uses polite live region`() {
    val activity = createThemedActivity()
    var captured: Flashbar? = null
    activity.flashProgress(configure = { message("Syncing project") }) { bar ->
      captured = bar
    }

    assertThat(captured).isNotNull()
    val container =
      captured!!.flashbarView.findViewById<LinearLayout>(
        com.itsaky.androidide.flashbar.R.id.fbTextContainer
      )
    assertThat(container.accessibilityLiveRegion)
      .isEqualTo(View.ACCESSIBILITY_LIVE_REGION_POLITE)
  }
}
