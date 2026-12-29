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

package com.itsaky.androidide.e2e

import android.app.Activity
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.Stage
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.R
import com.itsaky.androidide.activities.MainActivity
import com.itsaky.androidide.activities.OnboardingActivity
import com.itsaky.androidide.preferences.internal.StatPreferences
import com.itsaky.androidide.testing.android.getActivityInStage
import com.itsaky.androidide.testing.android.launchAndroidIDE
import com.itsaky.androidide.testing.android.rules.AndroidIDEOnboardingRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end instrumentation tests covering cold launch from
 * [com.itsaky.androidide.activities.SplashActivity] through [OnboardingActivity] to [MainActivity].
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class AppLaunchAndOnboardingTest {

  @get:Rule val onboardingRule = AndroidIDEOnboardingRule(completeOnboarding = true)

  @Test
  fun coldLaunch_whenSetupCompleted_transitionsToMainActivity() {
    val device = launchAndroidIDE(fromLauncher = false, clearTasks = true)
    device.waitForIdle()

    val resumedMain = waitForResumedActivity<MainActivity>(timeoutMs = 15_000L)
    assertThat(resumedMain).isNotNull()

    onView(withId(R.id.toolbar)).check(matches(isDisplayed()))
    onView(withId(R.id.main)).check(matches(isDisplayed()))
    onView(withId(R.id.actions)).check(matches(isDisplayed()))

    resumedMain?.finish()
  }

  @Test
  fun coldLaunch_whenConsentNotShown_staysOnOnboardingActivity() {
    StatPreferences.statConsentDialogShown = false

    val device = launchAndroidIDE(fromLauncher = false, clearTasks = true)
    device.waitForIdle()

    val resumedOnboarding = waitForResumedActivity<OnboardingActivity>(timeoutMs = 15_000L)
    assertThat(resumedOnboarding).isNotNull()

    resumedOnboarding?.finish()
  }

  private inline fun <reified T : Activity> waitForResumedActivity(timeoutMs: Long): T? {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
      val current = getActivityInStage<Activity>(Stage.RESUMED)
      if (current is T && !current.isFinishing) {
        return current
      }
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()
      Thread.sleep(100)
    }
    return null
  }
}
