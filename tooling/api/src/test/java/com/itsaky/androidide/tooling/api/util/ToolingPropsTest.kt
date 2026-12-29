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

package com.itsaky.androidide.tooling.api.util

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.utils.AndroidPluginVersion
import org.junit.After
import org.junit.Before
import org.junit.Test

class ToolingPropsTest {

  private var prevTestEnv: String? = null
  private var prevLatestAgp: String? = null

  @Before
  fun saveProps() {
    prevTestEnv = System.getProperty(ToolingProps.TESTING_IS_TEST_ENV)
    prevLatestAgp = System.getProperty(ToolingProps.TESTING_LATEST_AGP_VERSION)
    System.clearProperty(ToolingProps.TESTING_IS_TEST_ENV)
    System.clearProperty(ToolingProps.TESTING_LATEST_AGP_VERSION)
  }

  @After
  fun restoreProps() {
    if (prevTestEnv == null) {
      System.clearProperty(ToolingProps.TESTING_IS_TEST_ENV)
    } else {
      System.setProperty(ToolingProps.TESTING_IS_TEST_ENV, prevTestEnv!!)
    }
    if (prevLatestAgp == null) {
      System.clearProperty(ToolingProps.TESTING_LATEST_AGP_VERSION)
    } else {
      System.setProperty(ToolingProps.TESTING_LATEST_AGP_VERSION, prevLatestAgp!!)
    }
  }

  @Test
  fun `propName formats category and name under ide tooling namespace`() {
    assertThat(ToolingProps.propName("testing", "isTestEnv"))
      .isEqualTo("ide.tooling.testing.isTestEnv")
    assertThat(ToolingProps.TESTING_IS_TEST_ENV).isEqualTo("ide.tooling.testing.isTestEnv")
    assertThat(ToolingProps.TESTING_LATEST_AGP_VERSION)
      .isEqualTo("ide.tooling.testing.latestAgpVersion")
  }

  @Test
  fun `latestTestedAgpVersion ignores override when not in test env`() {
    assertThat(ToolingProps.isTestEnv).isFalse()
    System.setProperty(ToolingProps.TESTING_LATEST_AGP_VERSION, "8.5.0")

    assertThat(ToolingProps.latestTestedAgpVersion).isEqualTo(AndroidPluginVersion.LATEST_TESTED)
  }

  @Test
  fun `latestTestedAgpVersion uses system property override when in test env`() {
    System.setProperty(ToolingProps.TESTING_IS_TEST_ENV, "true")
    assertThat(ToolingProps.isTestEnv).isTrue()

    // Falls back to LATEST_TESTED when version property is unset
    assertThat(ToolingProps.latestTestedAgpVersion).isEqualTo(AndroidPluginVersion.LATEST_TESTED)

    // Uses parsed override when set
    System.setProperty(ToolingProps.TESTING_LATEST_AGP_VERSION, "8.5.1")
    assertThat(ToolingProps.latestTestedAgpVersion).isEqualTo(AndroidPluginVersion.parse("8.5.1"))
  }
}
