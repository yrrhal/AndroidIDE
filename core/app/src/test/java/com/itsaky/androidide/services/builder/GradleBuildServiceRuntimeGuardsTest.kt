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

package com.itsaky.androidide.services.builder

import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.tooling.api.messages.result.BuildInfo
import com.itsaky.androidide.tooling.api.messages.result.BuildResult
import com.termux.app.TermuxService
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class GradleBuildServiceRuntimeGuardsTest {

  @Test
  fun `merged manifest declares specialUse foreground service types and permission`() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val pm = app.packageManager

    val packageInfo = pm.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
    assertThat(packageInfo.requestedPermissions?.toList())
      .contains("android.permission.FOREGROUND_SERVICE_SPECIAL_USE")

    val gradleServiceInfo = pm.getServiceInfo(ComponentName(app, GradleBuildService::class.java), 0)
    assertThat(gradleServiceInfo.foregroundServiceType)
      .isEqualTo(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)

    val termuxServiceInfo = pm.getServiceInfo(ComponentName(app, TermuxService::class.java), 0)
    assertThat(termuxServiceInfo.foregroundServiceType)
      .isEqualTo(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
  }

  @Test
  fun `GradleBuildService stays out of foreground on create and promotes with immutable PendingIntent during active build`() {
    val controller = Robolectric.buildService(GradleBuildService::class.java).create()
    val service = controller.get()
    try {
      service.onBind(Intent())
      val shadowService = shadowOf(service)
      assertThat(shadowService.lastForegroundNotification).isNull()

      service.prepareBuild(BuildInfo(listOf(":app:assembleDebug")))

      val notification = shadowService.lastForegroundNotification
      assertThat(notification).isNotNull()
      assertThat(notification.contentIntent).isNotNull()
      assertThat(notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)).isTrue()

      val shadowPendingIntent = shadowOf(notification.contentIntent)
      assertThat(shadowPendingIntent.flags and PendingIntent.FLAG_IMMUTABLE)
        .isEqualTo(PendingIntent.FLAG_IMMUTABLE)
      assertThat(shadowPendingIntent.flags and PendingIntent.FLAG_UPDATE_CURRENT)
        .isEqualTo(PendingIntent.FLAG_UPDATE_CURRENT)

      service.onBuildSuccessful(BuildResult(listOf(":app:assembleDebug")))
      assertThat(shadowService.isForegroundStopped).isTrue()
      assertThat(shadowService.notificationShouldRemoved).isTrue()
    } finally {
      controller.destroy()
    }
  }
}
