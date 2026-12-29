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

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.activity.result.ActivityResultLauncher
import androidx.core.app.ActivityCompat
import com.itsaky.androidide.buildinfo.BuildInfo
import com.itsaky.androidide.resources.R.string

/**
 * Helper for just-in-time workspace permissions (`STORAGE` and `REQUEST_INSTALL_PACKAGES`).
 */
object WorkspacePermissionHelper {

  @JvmStatic
  fun isStoragePermissionGranted(context: Context): Boolean {
    if (isAtLeastR()) {
      return Environment.isExternalStorageManager()
    }

    return ActivityCompat.checkSelfPermission(
      context,
      Manifest.permission.READ_EXTERNAL_STORAGE
    ) == PackageManager.PERMISSION_GRANTED &&
      ActivityCompat.checkSelfPermission(
        context,
        Manifest.permission.WRITE_EXTERNAL_STORAGE
      ) == PackageManager.PERMISSION_GRANTED
  }

  @JvmStatic
  fun createStoragePermissionIntent(): Intent {
    return Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
      data = Uri.fromParts("package", BuildInfo.PACKAGE_NAME, null)
    }
  }

  @JvmStatic
  fun requestStoragePermission(
    context: Context,
    legacyLauncher: ActivityResultLauncher<Array<String>>,
    allFilesLauncher: ActivityResultLauncher<Intent>
  ) {
    val builder = DialogUtils.newMaterialDialogBuilder(context)
    builder.setTitle(string.permission_title_storage)
    builder.setMessage(string.msg_storage_permission_rationale)
    builder.setNegativeButton(android.R.string.cancel, null)
    builder.setPositiveButton(string.title_grant) { dialog, _ ->
      dialog.dismiss()
      if (isAtLeastR()) {
        try {
          allFilesLauncher.launch(createStoragePermissionIntent())
        } catch (_: ActivityNotFoundException) {
          try {
            allFilesLauncher.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
          } catch (_: ActivityNotFoundException) {
            flashError(string.msg_app_unavailable_for_intent)
          }
        }
      } else {
        legacyLauncher.launch(
          arrayOf(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
          )
        )
      }
    }
    builder.show()
  }

  @JvmStatic
  fun canRequestPackageInstalls(context: Context): Boolean {
    return context.packageManager.canRequestPackageInstalls()
  }

  @JvmStatic
  fun createUnknownAppSourcesIntent(): Intent {
    return Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
      data = Uri.fromParts("package", BuildInfo.PACKAGE_NAME, null)
    }
  }

  /**
   * Ensures [Manifest.permission.REQUEST_INSTALL_PACKAGES] is granted before installing an APK.
   *
   * @return `true` if the app can already request package installs, or `false` after prompting the
   * user to grant the permission in system settings.
   */
  @JvmStatic
  fun ensureInstallPackagesPermission(activity: Activity): Boolean {
    if (canRequestPackageInstalls(activity)) {
      return true
    }

    val builder = DialogUtils.newMaterialDialogBuilder(activity)
    builder.setTitle(string.permission_title_install_packages)
    builder.setMessage(string.msg_install_packages_permission_rationale)
    builder.setNegativeButton(android.R.string.cancel, null)
    builder.setPositiveButton(string.action_open_permission_settings) { dialog, _ ->
      dialog.dismiss()
      try {
        activity.startActivity(createUnknownAppSourcesIntent())
      } catch (_: ActivityNotFoundException) {
        flashError(string.msg_app_unavailable_for_intent)
      }
    }
    builder.show()
    return false
  }
}
