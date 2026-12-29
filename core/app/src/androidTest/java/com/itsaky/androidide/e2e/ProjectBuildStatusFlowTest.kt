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

import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.Visibility
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withEffectiveVisibility
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.R
import com.itsaky.androidide.activities.editor.EditorActivityKt
import com.itsaky.androidide.lookup.Lookup
import com.itsaky.androidide.projects.IProjectManager
import com.itsaky.androidide.projects.builder.BuildService
import com.itsaky.androidide.resources.R.string as resString
import com.itsaky.androidide.testing.android.rules.AndroidIDEOnboardingRule
import com.itsaky.androidide.testing.android.rules.OfflineFixtureProjectRule
import com.itsaky.androidide.tooling.api.messages.result.InitializeResult
import java.util.concurrent.CompletableFuture
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * End-to-end instrumentation test covering
 * [com.itsaky.androidide.activities.editor.ProjectHandlerActivity] project sync and build status UI
 * feedback using a local offline fixture and [StubBuildService].
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class ProjectBuildStatusFlowTest {

  private val onboardingRule = AndroidIDEOnboardingRule(completeOnboarding = true)
  private val fixtureRule = OfflineFixtureProjectRule(projectNamePrefix = "build-status-e2e")

  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(onboardingRule).around(fixtureRule)

  @After
  fun cleanUpLookup() {
    Lookup.getDefault().unregister(BuildService.KEY_BUILD_SERVICE)
  }

  @Test
  fun initializeProject_updatesProgressIndicatorAndStatusText() {
    val pendingInitFuture = CompletableFuture<InitializeResult>()
    val stubBuildService =
      StubBuildService(toolingServerStarted = true).apply { nextInitFuture = pendingInitFuture }
    Lookup.getDefault().update(BuildService.KEY_BUILD_SERVICE, stubBuildService)
    IProjectManager.getInstance().openProject(fixtureRule.projectDir)

    ActivityScenario.launch(EditorActivityKt::class.java).use { scenario ->
      scenario.onActivity { activity -> activity.initializeProject() }

      // Verify sync/initialization request was dispatched to BuildService
      assertThat(stubBuildService.lastInitParams).isNotNull()
      assertThat(stubBuildService.lastInitParams?.directory)
        .isEqualTo(fixtureRule.projectDir.absolutePath)

      // Verify progress indicator is visible and status text shows initializing state
      val initializingShown =
        waitUntil(timeoutMs = 10_000L) {
          var matched = false
          scenario.onActivity { activity ->
            val progressVisible = activity.content.progressIndicator.visibility == View.VISIBLE
            val expectedText = activity.getString(resString.msg_initializing_project)
            val actualText =
              activity.content.bottomSheet.binding.buildStatus.statusText.text.toString()
            matched = progressVisible && actualText == expectedText
          }
          matched
        }
      assertThat(initializingShown).isTrue()

      onView(withId(R.id.statusText))
        .check(matches(isDisplayed()))
        .check(matches(withText(resString.msg_initializing_project)))
      onView(withId(R.id.progress_indicator))
        .check(matches(withEffectiveVisibility(Visibility.VISIBLE)))

      // Complete initialization and verify status transitions and progress hides
      pendingInitFuture.complete(InitializeResult(isSuccessful = false, failure = null))

      val finishedShown =
        waitUntil(timeoutMs = 10_000L) {
          var matched = false
          scenario.onActivity { activity ->
            val progressHidden = activity.content.progressIndicator.visibility == View.GONE
            val expectedText = activity.getString(resString.msg_project_initialization_failed)
            val actualText =
              activity.content.bottomSheet.binding.buildStatus.statusText.text.toString()
            matched = progressHidden && actualText == expectedText
          }
          matched
        }
      assertThat(finishedShown).isTrue()

      onView(withId(R.id.statusText))
        .check(matches(withText(resString.msg_project_initialization_failed)))
      onView(withId(R.id.progress_indicator))
        .check(matches(withEffectiveVisibility(Visibility.GONE)))

      // Verify build-in-progress status UI feedback
      val buildStatusMessage = "BUILD SUCCESSFUL in 1s"
      scenario.onActivity { activity ->
        activity.editorViewModel.isBuildInProgress = true
        activity.setStatus(buildStatusMessage)
      }
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()

      onView(withId(R.id.progress_indicator))
        .check(matches(withEffectiveVisibility(Visibility.VISIBLE)))
      onView(withId(R.id.statusText)).check(matches(withText(buildStatusMessage)))

      scenario.onActivity { activity -> activity.editorViewModel.isBuildInProgress = false }
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()

      onView(withId(R.id.progress_indicator))
        .check(matches(withEffectiveVisibility(Visibility.GONE)))
    }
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
