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
import com.itsaky.androidide.activities.editor.EditorActivityKt
import com.itsaky.androidide.lookup.Lookup
import com.itsaky.androidide.projects.builder.BuildService
import com.itsaky.androidide.testing.android.getActivityInStage
import com.itsaky.androidide.testing.android.rules.AndroidIDEOnboardingRule
import com.itsaky.androidide.testing.android.rules.OfflineFixtureProjectRule
import com.itsaky.androidide.utils.RecentProjectsManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * End-to-end instrumentation test covering opening a local offline fixture project from
 * [MainActivity] into [EditorActivityKt], opening a Java source file, inserting text, and saving
 * edits to disk.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class ProjectOpenAndEditorFlowTest {

  private val onboardingRule = AndroidIDEOnboardingRule(completeOnboarding = true)
  private val fixtureRule = OfflineFixtureProjectRule(projectNamePrefix = "editor-e2e")

  @get:Rule val ruleChain: RuleChain = RuleChain.outerRule(onboardingRule).around(fixtureRule)

  @After
  fun cleanUpLookup() {
    Lookup.getDefault().unregister(BuildService.KEY_BUILD_SERVICE)
  }

  @Test
  fun openLocalFixtureProject_editSourceFile_andSaveToDisk() {
    Lookup.getDefault().update(BuildService.KEY_BUILD_SERVICE, StubBuildService())
    RecentProjectsManager.instance.recordProject(fixtureRule.projectDir)

    ActivityScenario.launch(MainActivity::class.java).use {
      // Open the seeded fixture project from the Recent Projects list in MainActivity
      onView(withText(fixtureRule.projectDir.name)).check(matches(isDisplayed())).perform(click())

      val editorActivity = waitForResumedActivity<EditorActivityKt>(timeoutMs = 15_000L)
      assertThat(editorActivity).isNotNull()

      try {
        // Open the fixture MainActivity.java file (idempotent if startup entry file already opened
        // it)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
          editorActivity!!.openFile(fixtureRule.mainActivityFile)
        }

        val loaded =
          waitUntil(timeoutMs = 10_000L) {
            var hasInitialText = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
              val text = editorActivity?.getCurrentEditor()?.editor?.text?.toString()
              hasInitialText = text?.contains("Hello AndroidIDE") == true
            }
            hasInitialText
          }
        assertThat(loaded).isTrue()

        onView(withId(R.id.tabs)).check(matches(isDisplayed()))

        // Insert text into the editor
        val editMarker = "// E2E_INSTRUMENTATION_EDIT"
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
          val editor = requireNotNull(editorActivity?.getCurrentEditor()?.editor)
          editor.text.insert(0, 0, "$editMarker\n")
        }

        // Persist edits to disk
        runBlocking {
          editorActivity!!.saveAll(notify = false, requestSync = false, processResources = false)
        }

        val savedContent = fixtureRule.mainActivityFile.readText()
        assertThat(savedContent).contains(editMarker)
        assertThat(savedContent).contains("Hello AndroidIDE")
      } finally {
        editorActivity?.finish()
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
