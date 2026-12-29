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

package com.itsaky.androidide.flashbar

import android.app.Application
import android.content.Context
import android.os.Build
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAccessibilityManager

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.Q])
class FlashbarAccessibilityTest {

  private fun createThemedActivity(): AppCompatActivity {
    val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
    controller.get().setTheme(com.itsaky.androidide.resources.R.style.Theme_AndroidIDE)
    return controller.setup().get()
  }

  @Test
  fun `flash_bar_view defaults fbTextContainer to polite live region`() {
    val activity = createThemedActivity()
    val flashbar =
      Flashbar.Builder(activity)
        .title("Build status")
        .message("Build succeeded")
        .build()

    val textContainer = flashbar.flashbarView.findViewById<LinearLayout>(R.id.fbTextContainer)
    assertThat(textContainer).isNotNull()
    assertThat(textContainer.accessibilityLiveRegion)
      .isEqualTo(View.ACCESSIBILITY_LIVE_REGION_POLITE)
  }

  @Test
  fun `Flashbar Builder can configure assertive live region`() {
    val activity = createThemedActivity()
    val flashbar =
      Flashbar.Builder(activity)
        .message("Build failed")
        .accessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE)
        .build()

    val textContainer = flashbar.flashbarView.findViewById<LinearLayout>(R.id.fbTextContainer)
    assertThat(textContainer.accessibilityLiveRegion)
      .isEqualTo(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE)
  }

  @Test
  fun `show dispatches live region content update after attachment without stealing focus`() {
    val activity = createThemedActivity()
    val editorField = EditText(activity)
    activity.setContentView(editorField)
    editorField.requestFocus()
    assertThat(editorField.hasFocus()).isTrue()

    val accessibilityManager =
      activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    val shadowAm = shadowOf(accessibilityManager)
    shadowAm.setEnabled(true)

    val flashbar =
      Flashbar.Builder(activity)
        .title("Saved")
        .message("MainActivity.kt saved")
        .duration(2000L)
        .build()

    val dispatchedEvents = mutableListOf<AccessibilityEvent>()
    val textContainer = flashbar.flashbarView.findViewById<LinearLayout>(R.id.fbTextContainer)
    textContainer.accessibilityDelegate =
      object : View.AccessibilityDelegate() {
        override fun sendAccessibilityEventUnchecked(host: View, event: AccessibilityEvent) {
          @Suppress("DEPRECATION")
          dispatchedEvents.add(AccessibilityEvent.obtain(event))
          super.sendAccessibilityEventUnchecked(host, event)
        }
      }

    flashbar.show()

    val decorView = activity.window.decorView
    decorView.measure(
      View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
    )
    decorView.layout(0, 0, 1080, 1920)
    decorView.viewTreeObserver.dispatchOnGlobalLayout()

    assertThat(dispatchedEvents).isNotEmpty()
    val contentChanged =
      dispatchedEvents.firstOrNull {
        it.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
      }
    assertThat(contentChanged).isNotNull()
    assertThat(contentChanged!!.contentChangeTypes and AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE)
      .isEqualTo(AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE)
    assertThat(editorField.hasFocus()).isTrue()
  }

  @Test
  @Config(
    application = Application::class,
    sdk = [Build.VERSION_CODES.Q],
    shadows = [RecommendedTimeoutShadowAccessibilityManager::class]
  )
  fun `resolveEffectiveDuration scales transient timeouts on Android 10+ when accessibility is enabled`() {
    val activity = createThemedActivity()
    val accessibilityManager =
      activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    val shadowAm = shadowOf(accessibilityManager)
    RecommendedTimeoutShadowAccessibilityManager.recommendedTimeoutMs = 10_000

    val container = FlashbarContainerView(activity)
    val flashbarView = FlashbarView(activity).apply { init(Flashbar.Gravity.TOP) }
    container.attach(flashbarView)

    // When accessibility is disabled, duration is unchanged
    shadowAm.setEnabled(false)
    assertThat(container.resolveEffectiveDuration(2000L)).isEqualTo(2000L)
    assertThat(container.resolveEffectiveDuration(3500L)).isEqualTo(3500L)

    // When accessibility is enabled on API 29+, transient timeouts scale to recommended timeout
    shadowAm.setEnabled(true)
    assertThat(container.resolveEffectiveDuration(2000L)).isEqualTo(10_000L)
    assertThat(container.resolveEffectiveDuration(3500L)).isEqualTo(10_000L)

    // Indefinite duration is never scaled
    assertThat(container.resolveEffectiveDuration(Flashbar.DURATION_INDEFINITE))
      .isEqualTo(Flashbar.DURATION_INDEFINITE)
  }

  @Implements(AccessibilityManager::class)
  class RecommendedTimeoutShadowAccessibilityManager : ShadowAccessibilityManager() {
    companion object {
      var recommendedTimeoutMs: Int = 10_000
    }

    @Implementation
    fun getRecommendedTimeoutMillis(originalTimeout: Int, @Suppress("UNUSED_PARAMETER") uiContentFlags: Int): Int {
      return maxOf(originalTimeout, recommendedTimeoutMs)
    }
  }
}
