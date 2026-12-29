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
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.activities.TerminalActivity
import com.itsaky.androidide.buildinfo.BuildInfo
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class WorkspaceOnboardingDefaultsTest {

  @Test
  fun `unknown app sources intent targets package settings`() {
    val intent = WorkspacePermissionHelper.createUnknownAppSourcesIntent()
    assertThat(intent.action).isEqualTo(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
    assertThat(intent.data?.scheme).isEqualTo("package")
    assertThat(intent.data?.schemeSpecificPart).isEqualTo(BuildInfo.PACKAGE_NAME)
  }

  @Test
  fun `storage permission intent targets all files access for package`() {
    val intent = WorkspacePermissionHelper.createStoragePermissionIntent()
    assertThat(intent.action).isEqualTo(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
    assertThat(intent.data?.scheme).isEqualTo("package")
    assertThat(intent.data?.schemeSpecificPart).isEqualTo(BuildInfo.PACKAGE_NAME)
  }

  @Test
  fun `createIdeSetupIntent includes idesetup extras only for auto install`() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val args = arrayOf("--sdk", "34.0.4", "--jdk", "17")

    val autoIntent =
      ToolchainSetupHelper.createIdeSetupIntent(context = context, autoInstall = true, args = args)
    assertThat(autoIntent.component?.className).isEqualTo(TerminalActivity::class.java.name)
    assertThat(autoIntent.getBooleanExtra(TerminalActivity.EXTRA_ONBOARDING_RUN_IDESETUP, false))
      .isTrue()
    assertThat(
        autoIntent
          .getStringArrayExtra(TerminalActivity.EXTRA_ONBOARDING_RUN_IDESETUP_ARGS)
          ?.toList()
      )
      .isEqualTo(args.toList())

    val manualIntent =
      ToolchainSetupHelper.createIdeSetupIntent(context = context, autoInstall = false, args = args)
    assertThat(manualIntent.component?.className).isEqualTo(TerminalActivity::class.java.name)
    assertThat(manualIntent.getBooleanExtra(TerminalActivity.EXTRA_ONBOARDING_RUN_IDESETUP, false))
      .isFalse()
    assertThat(
        manualIntent.getStringArrayExtra(TerminalActivity.EXTRA_ONBOARDING_RUN_IDESETUP_ARGS)
      )
      .isNull()
  }
}
