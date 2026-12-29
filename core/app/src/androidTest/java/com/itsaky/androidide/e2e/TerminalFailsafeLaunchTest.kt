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
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.longClick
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
import com.itsaky.androidide.activities.TerminalActivity
import com.itsaky.androidide.testing.android.getActivityInStage
import com.itsaky.androidide.testing.android.rules.AndroidIDEOnboardingRule
import com.termux.R as TermuxR
import com.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_ACTIVITY
import com.termux.view.TerminalView
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end instrumentation test covering launching [TerminalActivity] in failsafe mode from
 * [MainActivity] and verifying the terminal view renders without Termux bootstrap downloads.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class TerminalFailsafeLaunchTest {

  @get:Rule val onboardingRule = AndroidIDEOnboardingRule(completeOnboarding = true)

  @Test
  fun longPressTerminalAction_launchesTerminalActivityInFailsafeMode() {
    ActivityScenario.launch(MainActivity::class.java).use {
      onView(withId(R.id.toolbar_terminal_button))
        .check(matches(isDisplayed()))
        .perform(longClick())

      val terminalActivity = waitForResumedActivity<TerminalActivity>(timeoutMs = 15_000L)
      assertThat(terminalActivity).isNotNull()

      try {
        val isFailsafe =
          terminalActivity!!.intent.getBooleanExtra(TERMUX_ACTIVITY.EXTRA_FAILSAFE_SESSION, false)
        assertThat(isFailsafe).isTrue()

        onView(withId(TermuxR.id.terminal_view)).check(matches(isDisplayed()))

        val rendered =
          waitUntil(timeoutMs = 10_000L) {
            var isRendered = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
              val view = terminalActivity.findViewById<TerminalView>(TermuxR.id.terminal_view)
              isRendered = view != null && view.isShown && view.width > 0 && view.height > 0
            }
            isRendered
          }
        assertThat(rendered).isTrue()
      } finally {
        terminalActivity?.finish()
      }
    }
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

  private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
      if (condition()) {
        return true
      }
      Thread.sleep(100)
    }
    return false
  }
}
