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
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.services.InstallationResultReceiver
import java.io.File
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class InstallationResultHandlerTest {

  private lateinit var application: Application

  companion object {
    private const val INSTALL_PACKAGE_ACTION = "com.itsaky.androidide.installer.INSTALL_PACKAGE"
    private const val EXTERNAL_INSTALLER_PKG = "com.android.packageinstaller"
    private const val EXTERNAL_EXPORTED_ACTIVITY = "com.android.packageinstaller.InstallStaging"
    private const val EXTERNAL_PRIVATE_ACTIVITY = "com.android.packageinstaller.InternalActivity"
    private const val INTERNAL_PRIVATE_ACTIVITY = "com.itsaky.androidide.activities.MainActivity"
    private const val INTERNAL_EXPORTED_ACTIVITY = "com.itsaky.androidide.activities.SplashActivity"
  }

  @Before
  fun setUp() {
    application = ApplicationProvider.getApplicationContext()
    val shadowPm = shadowOf(application.packageManager)

    shadowPm.addActivityIfNotPresent(
      ComponentName(EXTERNAL_INSTALLER_PKG, EXTERNAL_EXPORTED_ACTIVITY)
    )
    shadowPm.addOrUpdateActivity(
      ActivityInfo().apply {
        packageName = EXTERNAL_INSTALLER_PKG
        name = EXTERNAL_EXPORTED_ACTIVITY
        exported = true
      }
    )

    shadowPm.addActivityIfNotPresent(
      ComponentName(EXTERNAL_INSTALLER_PKG, EXTERNAL_PRIVATE_ACTIVITY)
    )
    shadowPm.addOrUpdateActivity(
      ActivityInfo().apply {
        packageName = EXTERNAL_INSTALLER_PKG
        name = EXTERNAL_PRIVATE_ACTIVITY
        exported = false
      }
    )

    shadowPm.addActivityIfNotPresent(
      ComponentName(application.packageName, INTERNAL_PRIVATE_ACTIVITY)
    )
    shadowPm.addOrUpdateActivity(
      ActivityInfo().apply {
        packageName = application.packageName
        name = INTERNAL_PRIVATE_ACTIVITY
        exported = false
      }
    )

    shadowPm.addActivityIfNotPresent(
      ComponentName(application.packageName, INTERNAL_EXPORTED_ACTIVITY)
    )
    shadowPm.addOrUpdateActivity(
      ActivityInfo().apply {
        packageName = application.packageName
        name = INTERNAL_EXPORTED_ACTIVITY
        exported = true
      }
    )
  }

  @Test
  fun `merged manifest keeps InstallationResultReceiver unexported`() {
    val receiverInfo =
      application.packageManager.getReceiverInfo(
        ComponentName(application, InstallationResultReceiver::class.java),
        PackageManager.MATCH_DISABLED_COMPONENTS,
      )
    assertThat(receiverInfo.exported).isFalse()
  }

  @Test
  fun `createEditorActivitySender creates explicit mutable PendingIntent on Android 12+`() {
    val sender = InstallationResultHandler.createEditorActivitySender(application)
    assertThat(sender).isNotNull()

    val broadcastIntent =
      Intent(application, InstallationResultReceiver::class.java).apply {
        action = INSTALL_PACKAGE_ACTION
      }
    val existingPendingIntent =
      PendingIntent.getBroadcast(
        application,
        2304,
        broadcastIntent,
        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_MUTABLE,
      )
    assertThat(existingPendingIntent).isNotNull()

    val shadowPendingIntent = shadowOf(existingPendingIntent)
    assertThat(shadowPendingIntent.savedIntent.component)
      .isEqualTo(ComponentName(application, InstallationResultReceiver::class.java))
    assertThat(shadowPendingIntent.savedIntent.action).isEqualTo(INSTALL_PACKAGE_ACTION)
    assertThat(shadowPendingIntent.flags and PendingIntent.FLAG_MUTABLE)
      .isEqualTo(PendingIntent.FLAG_MUTABLE)
    assertThat(shadowPendingIntent.flags and PendingIntent.FLAG_UPDATE_CURRENT)
      .isEqualTo(PendingIntent.FLAG_UPDATE_CURRENT)
  }

  @Test
  fun `onResult rejects nested intent targeting non-exported activity in own package`() {
    val maliciousIntent =
      Intent().apply {
        component = ComponentName(application.packageName, INTERNAL_PRIVATE_ACTIVITY)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
    val broadcast = createPendingUserActionBroadcast(maliciousIntent)

    val result = InstallationResultHandler.onResult(application, broadcast)
    assertThat(result).isEqualTo(InstallationResult.PendingUserAction)
    assertThat(shadowOf(application).nextStartedActivity).isNull()
  }

  @Test
  fun `onResult rejects nested intent targeting exported activity in own package`() {
    val ownExportedIntent =
      Intent().apply {
        component = ComponentName(application.packageName, INTERNAL_EXPORTED_ACTIVITY)
      }
    val broadcast = createPendingUserActionBroadcast(ownExportedIntent)

    val result = InstallationResultHandler.onResult(application, broadcast)
    assertThat(result).isEqualTo(InstallationResult.PendingUserAction)
    assertThat(shadowOf(application).nextStartedActivity).isNull()
  }

  @Test
  fun `onResult rejects nested intent targeting non-exported external activity`() {
    val nonExportedExternalIntent =
      Intent().apply {
        component = ComponentName(EXTERNAL_INSTALLER_PKG, EXTERNAL_PRIVATE_ACTIVITY)
      }
    val broadcast = createPendingUserActionBroadcast(nonExportedExternalIntent)

    val result = InstallationResultHandler.onResult(application, broadcast)
    assertThat(result).isEqualTo(InstallationResult.PendingUserAction)
    assertThat(shadowOf(application).nextStartedActivity).isNull()
  }

  @Test
  fun `onResult rejects unresolvable nested intent`() {
    val unresolvableIntent =
      Intent().apply {
        component = ComponentName("com.unknown.pkg", "com.unknown.pkg.DoesNotExist")
      }
    val broadcast = createPendingUserActionBroadcast(unresolvableIntent)

    val result = InstallationResultHandler.onResult(application, broadcast)
    assertThat(result).isEqualTo(InstallationResult.PendingUserAction)
    assertThat(shadowOf(application).nextStartedActivity).isNull()
  }

  @Test
  fun `onResult allows exported external activity and strips all URI grant flags`() {
    val confirmIntent =
      Intent().apply {
        component = ComponentName(EXTERNAL_INSTALLER_PKG, EXTERNAL_EXPORTED_ACTIVITY)
        data =
          Uri.parse(
            "content://${application.packageName}.providers.fileprovider/shared_files/test.txt"
          )
        addFlags(
          Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        )
      }
    val broadcast = createPendingUserActionBroadcast(confirmIntent)

    val result = InstallationResultHandler.onResult(application, broadcast)
    assertThat(result).isEqualTo(InstallationResult.PendingUserAction)

    val started = shadowOf(application).nextStartedActivity
    assertThat(started).isNotNull()
    assertThat(started.component)
      .isEqualTo(ComponentName(EXTERNAL_INSTALLER_PKG, EXTERNAL_EXPORTED_ACTIVITY))
    assertThat(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
      .isEqualTo(Intent.FLAG_ACTIVITY_NEW_TASK)
    assertThat(started.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isEqualTo(0)
    assertThat(started.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION).isEqualTo(0)
    assertThat(started.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION).isEqualTo(0)
    assertThat(started.flags and Intent.FLAG_GRANT_PREFIX_URI_PERMISSION).isEqualTo(0)
  }

  @Test
  fun `onResult returns Success with package name on STATUS_SUCCESS`() {
    val broadcast =
      Intent(INSTALL_PACKAGE_ACTION).apply {
        putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS)
        putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, "com.example.installed")
      }

    val result = InstallationResultHandler.onResult(application, broadcast)
    assertThat(result).isEqualTo(InstallationResult.Success("com.example.installed"))
    assertThat(shadowOf(application).nextStartedActivity).isNull()
  }

  @Test
  fun `onResult returns Failure with status and message for all STATUS_FAILURE codes`() {
    val failureCases =
      listOf(
        PackageInstaller.STATUS_FAILURE to "INSTALL_FAILED_INTERNAL_ERROR",
        PackageInstaller.STATUS_FAILURE_ABORTED to "INSTALL_FAILED_ABORTED: User cancelled",
        PackageInstaller.STATUS_FAILURE_BLOCKED to "INSTALL_FAILED_USER_RESTRICTED",
        PackageInstaller.STATUS_FAILURE_CONFLICT to "INSTALL_FAILED_UPDATE_INCOMPATIBLE",
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE to "INSTALL_FAILED_OLDER_SDK",
        PackageInstaller.STATUS_FAILURE_INVALID to "INSTALL_PARSE_FAILED_NO_CERTIFICATES",
        PackageInstaller.STATUS_FAILURE_STORAGE to "INSTALL_FAILED_INSUFFICIENT_STORAGE",
      )

    for ((status, message) in failureCases) {
      val broadcast =
        Intent(INSTALL_PACKAGE_ACTION).apply {
          putExtra(PackageInstaller.EXTRA_STATUS, status)
          putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, message)
          putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, "com.example.app")
        }

      val result = InstallationResultHandler.onResult(application, broadcast)
      assertThat(result)
        .isEqualTo(
          InstallationResult.Failure(
            status = status,
            message = message,
            packageName = "com.example.app",
          )
        )
      val failure = result as InstallationResult.Failure
      assertThat(failure.isAborted).isEqualTo(status == PackageInstaller.STATUS_FAILURE_ABORTED)
      assertThat(InstallationResultHandler.formatFailureMessage(application, failure))
        .contains(message)
      assertThat(shadowOf(application).nextStartedActivity).isNull()
    }
  }

  @Test
  fun `formatFailureMessage falls back to readable reason when status message is missing`() {
    val failure =
      InstallationResult.Failure(status = PackageInstaller.STATUS_FAILURE_CONFLICT, message = null)
    val formatted = InstallationResultHandler.formatFailureMessage(application, failure)
    assertThat(formatted).contains("conflicts")
  }

  @Test
  fun `onResult returns null for invalid action, missing extras, or unknown status`() {
    assertThat(InstallationResultHandler.onResult(null, Intent(INSTALL_PACKAGE_ACTION))).isNull()
    assertThat(InstallationResultHandler.onResult(application, null)).isNull()
    assertThat(InstallationResultHandler.onResult(application, Intent("wrong.action"))).isNull()
    assertThat(InstallationResultHandler.onResult(application, Intent(INSTALL_PACKAGE_ACTION)))
      .isNull()

    val unknownStatusIntent =
      Intent(INSTALL_PACKAGE_ACTION).apply { putExtra(PackageInstaller.EXTRA_STATUS, 9999) }
    assertThat(InstallationResultHandler.onResult(application, unknownStatusIntent)).isNull()

    val pendingWithoutIntent =
      Intent(INSTALL_PACKAGE_ACTION).apply {
        putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
      }
    assertThat(InstallationResultHandler.onResult(application, pendingWithoutIntent))
      .isEqualTo(InstallationResult.PendingUserAction)
    assertThat(shadowOf(application).nextStartedActivity).isNull()
  }

  @Test
  fun `IDEFileProvider rejects private internal files and root paths while allowing shared dir`() {
    val authority = "${application.packageName}.providers.fileprovider"

    val privateFile =
      File(application.filesDir, "private_secret.txt").apply {
        parentFile?.mkdirs()
        writeText("secret")
      }
    val rootFile = File("/etc/hosts")
    val sharedFile =
      File(File(application.filesDir, "shared"), "output.txt").apply {
        parentFile?.mkdirs()
        writeText("shared output")
      }

    var privateRejected = false
    try {
      FileProvider.getUriForFile(application, authority, privateFile)
    } catch (_: IllegalArgumentException) {
      privateRejected = true
    }
    assertThat(privateRejected).isTrue()

    var rootRejected = false
    try {
      FileProvider.getUriForFile(application, authority, rootFile)
    } catch (_: IllegalArgumentException) {
      rootRejected = true
    }
    assertThat(rootRejected).isTrue()

    val sharedUri = FileProvider.getUriForFile(application, authority, sharedFile)
    assertThat(sharedUri.toString()).contains("shared_files/output.txt")
  }

  private fun createPendingUserActionBroadcast(nestedIntent: Intent): Intent {
    return Intent(INSTALL_PACKAGE_ACTION).apply {
      putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
      putExtra(Intent.EXTRA_INTENT, nestedIntent)
    }
  }
}
