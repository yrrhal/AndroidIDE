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

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import com.google.android.material.button.MaterialButton
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.flashbar.Flashbar.Companion.DURATION_INDEFINITE
import com.itsaky.androidide.flashbar.Flashbar.DismissEvent
import com.itsaky.androidide.flashbar.Flashbar.Gravity
import com.itsaky.androidide.flashbar.Flashbar.OnBarDismissListener
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAccessibilityManager
import org.robolectric.shadows.ShadowChoreographer
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(
  application = Application::class,
  sdk = [29],
  shadows = [FlashbarTimeoutAccessibilityTest.TestableAccessibilityManagerShadow::class]
)
class FlashbarTimeoutAccessibilityTest {

  private lateinit var activity: TestMaterialActivity

  @Before
  fun setUp() {
    TestableAccessibilityManagerShadow.reset()
    ShadowChoreographer.reset()
    activity = Robolectric.buildActivity(TestMaterialActivity::class.java).setup().get()
  }

  @After
  fun tearDown() {
    ShadowChoreographer.reset()
    TestableAccessibilityManagerShadow.reset()
  }

  @Test
  fun `API 29+ queries AccessibilityManager with text, icon, and control flags`() {
    TestableAccessibilityManagerShadow.recommendedTimeoutOverride = { _, _ -> 10_000 }

    val flashbar = Flashbar.Builder(activity)
      .gravity(Gravity.TOP)
      .duration(2000L)
      .message("Project initialization failed")
      .showIcon()
      .showDismissAction(true)
      .build()

    val resolved = flashbar.flashbarContainerView.resolveEffectiveDuration()

    assertThat(resolved).isEqualTo(10_000L)
    assertThat(TestableAccessibilityManagerShadow.lastOriginalTimeout).isEqualTo(2000)
    assertThat(TestableAccessibilityManagerShadow.lastContentFlags).isEqualTo(
      AccessibilityManager.FLAG_CONTENT_TEXT or
        AccessibilityManager.FLAG_CONTENT_ICONS or
        AccessibilityManager.FLAG_CONTENT_CONTROLS
    )
  }

  @Test
  fun `API 29+ passes only text flag when no icon or actions are visible`() {
    TestableAccessibilityManagerShadow.recommendedTimeoutOverride = { original, _ -> original }

    val flashbar = Flashbar.Builder(activity)
      .gravity(Gravity.TOP)
      .duration(2000L)
      .message("Plain message")
      .build()

    val resolved = flashbar.flashbarContainerView.resolveEffectiveDuration()

    assertThat(resolved).isEqualTo(2000L)
    assertThat(TestableAccessibilityManagerShadow.lastContentFlags)
      .isEqualTo(AccessibilityManager.FLAG_CONTENT_TEXT)
  }

  @Test
  fun `API 29+ treats Int MAX_VALUE and non-positive recommended timeouts as indefinite`() {
    val flashbar = Flashbar.Builder(activity)
      .gravity(Gravity.TOP)
      .duration(2000L)
      .message("Error message")
      .build()

    TestableAccessibilityManagerShadow.recommendedTimeoutOverride = { _, _ -> Int.MAX_VALUE }
    assertThat(flashbar.flashbarContainerView.resolveEffectiveDuration())
      .isEqualTo(DURATION_INDEFINITE)

    TestableAccessibilityManagerShadow.recommendedTimeoutOverride = { _, _ -> 0 }
    assertThat(flashbar.flashbarContainerView.resolveEffectiveDuration())
      .isEqualTo(DURATION_INDEFINITE)

    TestableAccessibilityManagerShadow.recommendedTimeoutOverride = { _, _ -> -500 }
    assertThat(flashbar.flashbarContainerView.resolveEffectiveDuration())
      .isEqualTo(DURATION_INDEFINITE)
  }

  @Test
  @Config(sdk = [28])
  fun `API 26 to 28 falls back to indefinite when accessibility or touch exploration is enabled`() {
    val am = activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    val shadowAm = shadowOf(am)

    val flashbar = Flashbar.Builder(activity)
      .gravity(Gravity.TOP)
      .duration(2000L)
      .message("Build failed")
      .build()

    // Disabled -> keeps configured timeout
    shadowAm.setEnabled(false)
    shadowAm.setTouchExplorationEnabled(false)
    assertThat(flashbar.flashbarContainerView.resolveEffectiveDuration()).isEqualTo(2000L)

    // Accessibility service enabled -> indefinite
    shadowAm.setEnabled(true)
    assertThat(flashbar.flashbarContainerView.resolveEffectiveDuration())
      .isEqualTo(DURATION_INDEFINITE)

    // Touch exploration enabled -> indefinite
    shadowAm.setEnabled(false)
    shadowAm.setTouchExplorationEnabled(true)
    assertThat(flashbar.flashbarContainerView.resolveEffectiveDuration())
      .isEqualTo(DURATION_INDEFINITE)
  }

  @Test
  fun `dismiss timer starts only after enter animation finishes`() {
    val dismissEvents = mutableListOf<DismissEvent>()
    var shownAtMillis = -1L
    val flashbar = Flashbar.Builder(activity)
      .gravity(Gravity.TOP)
      .duration(2000L)
      .message("Saved")
      .barShowListener(object : Flashbar.OnBarShowListener {
        override fun onShowing(bar: Flashbar) {}
        override fun onShowProgress(bar: Flashbar, progress: Float) {}
        override fun onShown(bar: Flashbar) {
          shownAtMillis = android.os.SystemClock.uptimeMillis()
        }
      })
      .barDismissListener(recordingDismissListener(dismissEvents))
      .build()

    // Pause animation frames to keep the enter animation in progress
    ShadowChoreographer.setPaused(true)
    showAndTriggerLayout(flashbar)

    // While enter animation is still running, bar is showing and timer has not started
    advanceMainLooper(1500L)
    assertThat(flashbar.isShowing()).isTrue()
    assertThat(flashbar.isShown()).isFalse()
    assertThat(shownAtMillis).isEqualTo(-1L)
    assertThat(dismissEvents).isEmpty()

    // Allow enter animation to finish; 2000ms timer starts only now
    ShadowChoreographer.setPaused(false)
    advanceMainLooper(16L)
    assertThat(flashbar.isShowing()).isFalse()
    assertThat(flashbar.isShown()).isTrue()
    assertThat(shownAtMillis).isGreaterThan(0L)

    // At 1900ms after enter animation finished, banner is still shown
    val remainingBefore1900 = (shownAtMillis + 1900L) - android.os.SystemClock.uptimeMillis()
    if (remainingBefore1900 > 0L) {
      advanceMainLooper(remainingBefore1900)
    }
    assertThat(flashbar.isShown()).isTrue()
    assertThat(dismissEvents).isEmpty()

    // Advance past the 2000ms post-animation window + exit animation to trigger timeout dismissal
    advanceMainLooper(500L)
    assertThat(flashbar.isShown()).isFalse()
    assertThat(dismissEvents).containsExactly(DismissEvent.TIMEOUT)
  }

  @Test
  fun `early programmatic dismiss during enter animation closes banner cleanly`() {
    val dismissEvents = mutableListOf<DismissEvent>()
    val flashbar = Flashbar.Builder(activity)
      .gravity(Gravity.TOP)
      .duration(2000L)
      .message("Dismissed early")
      .barDismissListener(recordingDismissListener(dismissEvents))
      .build()

    // Pause animation frames so we can invoke dismiss() mid-enter-animation
    ShadowChoreographer.setPaused(true)
    showAndTriggerLayout(flashbar)
    assertThat(flashbar.isShowing()).isTrue()
    assertThat(flashbar.isShown()).isFalse()

    flashbar.dismiss()

    // Allow enter animation and subsequent manual exit animation to complete
    ShadowChoreographer.setPaused(false)
    shadowOf(Looper.getMainLooper()).idle()
    advanceMainLooper(500L)
    assertThat(flashbar.isShown()).isFalse()
    assertThat(dismissEvents).containsExactly(DismissEvent.MANUAL)

    // Ensure no stale timeout callback fires later
    advanceMainLooper(3000L)
    assertThat(dismissEvents).containsExactly(DismissEvent.MANUAL)
  }

  @Test
  fun `accessibility focus pauses dismissal timer and focus clear resumes it`() {
    val dismissEvents = mutableListOf<DismissEvent>()
    val flashbar = Flashbar.Builder(activity)
      .gravity(Gravity.TOP)
      .duration(2000L)
      .message("Focus pause test")
      .barDismissListener(recordingDismissListener(dismissEvents))
      .build()

    showAndTriggerLayout(flashbar)
    advanceMainLooper(300L)
    assertThat(flashbar.isShown()).isTrue()

    // Gain accessibility focus on flashbarView
    @Suppress("DEPRECATION")
    val focusedEvent = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
    flashbar.flashbarContainerView.onRequestSendAccessibilityEvent(flashbar.flashbarView, focusedEvent)

    // Advance well past 2000ms -> should remain shown while focused
    advanceMainLooper(5000L)
    assertThat(flashbar.isShown()).isTrue()
    assertThat(dismissEvents).isEmpty()

    // Clear accessibility focus -> timer resumes for 2000ms
    @Suppress("DEPRECATION")
    val clearedEvent =
      AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
    flashbar.flashbarContainerView.onRequestSendAccessibilityEvent(flashbar.flashbarView, clearedEvent)

    advanceMainLooper(1500L)
    assertThat(flashbar.isShown()).isTrue()

    advanceMainLooper(1000L)
    assertThat(flashbar.isShown()).isFalse()
    assertThat(dismissEvents).containsExactly(DismissEvent.TIMEOUT)
  }

  @Test
  fun `input focus pauses dismissal timer and focus clear resumes it`() {
    val dismissEvents = mutableListOf<DismissEvent>()
    val flashbar = Flashbar.Builder(activity)
      .gravity(Gravity.TOP)
      .duration(2000L)
      .message("Keyboard focus test")
      .showDismissAction(true)
      .barDismissListener(recordingDismissListener(dismissEvents))
      .build()

    showAndTriggerLayout(flashbar)
    advanceMainLooper(300L)
    assertThat(flashbar.isShown()).isTrue()

    val dismissButton = flashbar.flashbarView.findViewById<MaterialButton>(R.id.fbPrimaryAction)
    dismissButton.isFocusableInTouchMode = true
    assertThat(dismissButton.requestFocus()).isTrue()

    // Advance well past 2000ms while input-focused -> stays shown
    advanceMainLooper(5000L)
    assertThat(flashbar.isShown()).isTrue()
    assertThat(dismissEvents).isEmpty()

    // Move focus to an outside view -> timer resumes
    activity.outsideFocusableView.requestFocus()

    advanceMainLooper(1500L)
    assertThat(flashbar.isShown()).isTrue()

    advanceMainLooper(1000L)
    assertThat(flashbar.isShown()).isFalse()
    assertThat(dismissEvents).containsExactly(DismissEvent.TIMEOUT)
  }

  @Test
  fun `default dismiss button shows Close label and dismisses manually`() {
    val dismissEvents = mutableListOf<DismissEvent>()
    val flashbar = Flashbar.Builder(activity)
      .gravity(Gravity.TOP)
      .duration(2000L)
      .message("Error occurred")
      .showDismissAction(true)
      .barDismissListener(recordingDismissListener(dismissEvents))
      .build()

    showAndTriggerLayout(flashbar)
    advanceMainLooper(300L)
    assertThat(flashbar.isShown()).isTrue()

    val dismissButton = flashbar.flashbarView.findViewById<MaterialButton>(R.id.fbPrimaryAction)
    assertThat(dismissButton.visibility).isEqualTo(View.VISIBLE)
    assertThat(dismissButton.text.toString())
      .isEqualTo(activity.getString(com.itsaky.androidide.resources.R.string.btn_close))

    dismissButton.performClick()
    advanceMainLooper(400L)

    assertThat(flashbar.isShown()).isFalse()
    assertThat(dismissEvents).containsExactly(DismissEvent.MANUAL)
  }

  @Test
  fun `custom primary action overrides default dismiss action and disabled flag hides it`() {
    val customActionBar = Flashbar.Builder(activity)
      .gravity(Gravity.TOP)
      .duration(2000L)
      .message("File deleted")
      .showDismissAction(true)
      .primaryActionText("Undo")
      .build()

    val customButton =
      customActionBar.flashbarView.findViewById<MaterialButton>(R.id.fbPrimaryAction)
    assertThat(customButton.visibility).isEqualTo(View.VISIBLE)
    assertThat(customButton.text.toString()).isEqualTo("Undo")

    val noDismissBar = Flashbar.Builder(activity)
      .gravity(Gravity.TOP)
      .duration(DURATION_INDEFINITE)
      .message("Syncing")
      .showDismissAction(false)
      .build()

    val hiddenButton =
      noDismissBar.flashbarView.findViewById<MaterialButton>(R.id.fbPrimaryAction)
    assertThat(hiddenButton.visibility).isEqualTo(View.GONE)
  }

  @Test
  fun `detaching container cancels pending dismiss callbacks`() {
    val dismissEvents = mutableListOf<DismissEvent>()
    val flashbar = Flashbar.Builder(activity)
      .gravity(Gravity.TOP)
      .duration(2000L)
      .message("Detach test")
      .barDismissListener(recordingDismissListener(dismissEvents))
      .build()

    showAndTriggerLayout(flashbar)
    advanceMainLooper(300L)
    assertThat(flashbar.isShown()).isTrue()

    val container = flashbar.flashbarContainerView
    (container.parent as android.view.ViewGroup).removeView(container)

    advanceMainLooper(5000L)
    assertThat(dismissEvents).isEmpty()
  }

  private fun showAndTriggerLayout(flashbar: Flashbar) {
    flashbar.show()
    val decorView = activity.window.decorView
    decorView.measure(
      View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
    )
    decorView.layout(0, 0, 1080, 1920)
    decorView.viewTreeObserver.dispatchOnGlobalLayout()
  }

  private fun advanceMainLooper(millis: Long) {
    shadowOf(Looper.getMainLooper()).idleFor(millis, TimeUnit.MILLISECONDS)
  }

  private fun recordingDismissListener(events: MutableList<DismissEvent>): OnBarDismissListener {
    return object : OnBarDismissListener {
      override fun onDismissing(bar: Flashbar, isSwiped: Boolean) {}
      override fun onDismissProgress(bar: Flashbar, progress: Float) {}
      override fun onDismissed(bar: Flashbar, event: DismissEvent) {
        events.add(event)
      }
    }
  }

  class TestMaterialActivity : Activity() {
    lateinit var outsideFocusableView: View

    override fun onCreate(savedInstanceState: Bundle?) {
      setTheme(com.google.android.material.R.style.Theme_Material3_Light_NoActionBar)
      super.onCreate(savedInstanceState)
      val container = FrameLayout(this)
      outsideFocusableView = View(this).apply {
        isFocusable = true
        isFocusableInTouchMode = true
      }
      container.addView(outsideFocusableView)
      setContentView(container)
    }
  }

  @Implements(AccessibilityManager::class)
  class TestableAccessibilityManagerShadow : ShadowAccessibilityManager() {

    @Implementation(minSdk = 29)
    fun getRecommendedTimeoutMillis(originalTimeout: Int, uiContentFlags: Int): Int {
      lastOriginalTimeout = originalTimeout
      lastContentFlags = uiContentFlags
      return recommendedTimeoutOverride?.invoke(originalTimeout, uiContentFlags) ?: originalTimeout
    }

    companion object {
      var recommendedTimeoutOverride: ((Int, Int) -> Int)? = null
      var lastOriginalTimeout: Int? = null
      var lastContentFlags: Int? = null

      fun reset() {
        recommendedTimeoutOverride = null
        lastOriginalTimeout = null
        lastContentFlags = null
      }
    }
  }
}
