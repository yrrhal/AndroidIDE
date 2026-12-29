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

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import com.itsaky.androidide.R.string
import com.itsaky.androidide.services.InstallationResultReceiver
import org.slf4j.LoggerFactory

/**
 * Structured result returned by [InstallationResultHandler.onResult].
 */
sealed class InstallationResult {

  data class Success(val packageName: String?) : InstallationResult()

  object PendingUserAction : InstallationResult()

  data class Failure(
    val status: Int,
    val message: String?,
    val packageName: String? = null
  ) : InstallationResult() {

    val isAborted: Boolean
      get() = status == PackageInstaller.STATUS_FAILURE_ABORTED
  }
}

/**
 * Handles result of APK installation.
 *
 * @author Akash Yadav
 */
object InstallationResultHandler {

  private const val INSTALL_PACKAGE_REQ_CODE = 2304
  private const val INSTALL_PACKAGE_ACTION = "com.itsaky.androidide.installer.INSTALL_PACKAGE"
  private const val URI_GRANT_FLAGS =
    Intent.FLAG_GRANT_READ_URI_PERMISSION or
      Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
      Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
      Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

  private val log = LoggerFactory.getLogger(InstallationResultHandler::class.java)

  @JvmStatic
  fun createEditorActivitySender(context: Context): IntentSender {
    val intent = Intent(context, InstallationResultReceiver::class.java)
    intent.action = INSTALL_PACKAGE_ACTION
    val flags =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
      } else {
        PendingIntent.FLAG_UPDATE_CURRENT
      }
    return PendingIntent.getBroadcast(
      context,
      INSTALL_PACKAGE_REQ_CODE,
      intent,
      flags
    )
      .intentSender
  }

  @JvmStatic
  fun onResult(context: Context?, intent: Intent?): InstallationResult? {
    if (context == null || intent == null || intent.action != INSTALL_PACKAGE_ACTION) {
      log.warn("Invalid broadcast received. action={}", intent?.action)
      return null
    }

    val extras =
      intent.extras
        ?: run {
          log.warn("Invalid intent received in broadcast")
          return null
        }

    val packageName = extras.getString(PackageInstaller.EXTRA_PACKAGE_NAME)
    val status = extras.getInt(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)
    val message = extras.getString(PackageInstaller.EXTRA_STATUS_MESSAGE)
    return when (status) {
      PackageInstaller.STATUS_PENDING_USER_ACTION -> {
        val confirmIntent =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelable(Intent.EXTRA_INTENT, Intent::class.java)
          } else {
            @Suppress("DEPRECATION")
            extras.getParcelable(Intent.EXTRA_INTENT)
          }

        if (confirmIntent != null) {
          val sanitizedIntent = sanitizeConfirmationIntent(context, confirmIntent)
          if (sanitizedIntent != null) {
            context.startActivity(sanitizedIntent)
          }
        }
        InstallationResult.PendingUserAction
      }

      PackageInstaller.STATUS_SUCCESS -> {
        log.info("Package installed successfully!")
        InstallationResult.Success(packageName)
      }

      PackageInstaller.STATUS_FAILURE,
      PackageInstaller.STATUS_FAILURE_ABORTED,
      PackageInstaller.STATUS_FAILURE_BLOCKED,
      PackageInstaller.STATUS_FAILURE_CONFLICT,
      PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
      PackageInstaller.STATUS_FAILURE_INVALID,
      PackageInstaller.STATUS_FAILURE_STORAGE -> {
        log.error("Package installation failed with status code {} and message {}", status, message)
        InstallationResult.Failure(
          status = status,
          message = message,
          packageName = packageName
        )
      }

      else -> {
        log.warn("Invalid status code received in broadcast: {}", status)
        null
      }
    }
  }

  @JvmStatic
  fun formatFailureMessage(context: Context, failure: InstallationResult.Failure): String {
    val title = context.getString(string.title_installation_failed)
    val detail = failure.message?.trim()?.takeIf { it.isNotEmpty() }
      ?: when (failure.status) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> "Installation cancelled"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "Installation blocked"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "Package conflicts with an existing installation"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "Package is incompatible with this device"
        PackageInstaller.STATUS_FAILURE_INVALID -> "Invalid APK file"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "Insufficient storage"
        else -> null
      }

    return if (detail != null) "$title: $detail" else title
  }

  private fun sanitizeConfirmationIntent(context: Context, confirmIntent: Intent): Intent? {
    val sanitizedIntent = Intent(confirmIntent).apply {
      selector = null
      flags = (flags and URI_GRANT_FLAGS.inv()) or Intent.FLAG_ACTIVITY_NEW_TASK
    }

    val resolveInfo =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.packageManager.resolveActivity(
          sanitizedIntent,
          PackageManager.ResolveInfoFlags.of(0)
        )
      } else {
        @Suppress("DEPRECATION")
        context.packageManager.resolveActivity(sanitizedIntent, 0)
      }

    val activityInfo = resolveInfo?.activityInfo
    if (activityInfo == null) {
      log.warn("Rejected installation confirmation intent that did not resolve to any activity")
      return null
    }

    if (activityInfo.packageName.isNullOrEmpty() || activityInfo.packageName == context.packageName) {
      log.warn(
        "Rejected installation confirmation intent targeting own or invalid package: {}",
        activityInfo.packageName
      )
      return null
    }

    if (!activityInfo.exported) {
      log.warn(
        "Rejected installation confirmation intent targeting non-exported activity: {}/{}",
        activityInfo.packageName,
        activityInfo.name
      )
      return null
    }

    return sanitizedIntent
  }
}
