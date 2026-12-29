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
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.Stage
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.R
import com.itsaky.androidide.activities.MainActivity
import com.itsaky.androidide.activities.PreferencesActivity
import com.itsaky.androidide.resources.R.string as resString
import com.itsaky.androidide.testing.android.getActivityInStage
import com.itsaky.androidide.testing.android.rules.AndroidIDEOnboardingRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end instrumentation tests covering [MainActivity] navigation across the main screen,
 * template list screen, and [PreferencesActivity].
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class MainNavigationTest {

  @get:Rule val onboardingRule = AndroidIDEOnboardingRule(completeOnboarding = true)

  @Test
  fun mainActivity_navigatesAcrossMainTemplateListAndPreferences() {
    ActivityScenario.launch(MainActivity::class.java).use {
      onView(withId(R.id.main)).check(matches(isDisplayed()))
      onView(withId(R.id.actions)).check(matches(isDisplayed()))

      // Navigate to template list screen
      onView(withText(resString.create_project)).perform(click())
      onView(withId(R.id.template_list)).check(matches(isDisplayed()))
      onView(withId(R.id.list)).check(matches(isDisplayed()))
      onView(withId(R.id.exit_button)).check(matches(isDisplayed()))

      // Return to main screen
      onView(withId(R.id.exit_button)).perform(click())
      onView(withId(R.id.main)).check(matches(isDisplayed()))

      // Navigate to PreferencesActivity from toolbar
      onView(withId(R.id.action_preferences)).perform(click())
      val prefsActivity = waitForResumedActivity<PreferencesActivity>(timeoutMs = 10_000L)
      assertThat(prefsActivity).isNotNull()

      onView(withText(R.string.ide_preferences)).check(matches(isDisplayed()))

      prefsActivity?.finish()
      val mainAgain = waitForResumedActivity<MainActivity>(timeoutMs = 10_000L)
      assertThat(mainAgain).isNotNull()
      onView(withId(R.id.main)).check(matches(isDisplayed()))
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
}
