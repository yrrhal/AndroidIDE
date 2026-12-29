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

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstaller.Session
import android.content.pm.PackageInstaller.SessionCallback
import android.text.TextUtils
import androidx.core.content.FileProvider
import com.itsaky.androidide.resources.R
import com.itsaky.androidide.tasks.executeAsyncProvideError
import com.itsaky.androidide.tasks.runOnUiThread
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletionException
import org.slf4j.LoggerFactory

/**
 * Utility class for installing APKs.
 *
 * @author Akash Yadav
 */
object ApkInstaller {

  private val log = LoggerFactory.getLogger(ApkInstaller::class.java)
  private const val DEBUG_FALLBACK_INSTALLER = false

  /**
   * Starts a session-based package installation workflow.
   *
   * @param context The context.
   * @param sender The componenent which is requesting the installation. This component receives the
   *   installation result.
   * @param apk The APK file to install.
   */
  @JvmStatic
  fun installApk(context: Context, sender: IntentSender, apk: File, callback: SessionCallback) {
    if (!apk.exists() || !apk.isFile || apk.extension != "apk") {
      log.error("File is not an APK: {}", apk)
      (callback as? SingleSessionCallback)?.destroy()
      showInstallError(context, "Invalid APK file: ${apk.name}")
      return
    }

    log.info("Installing APK: {}", apk)

    if (isMiui() || DEBUG_FALLBACK_INSTALLER) {
      log.warn(
        "Cannot use session-based installer on this device. Falling back to intent-based installer."
      )

      try {
        @Suppress("DEPRECATION") val intent = Intent(Intent.ACTION_INSTALL_PACKAGE)
        val authority = "${context.packageName}.providers.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, apk)
        intent.setDataAndType(uri, "application/vnd.android.package-archive")
        intent.flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
        context.startActivity(intent)
      } catch (e: Exception) {
        log.warn("Failed to start installation intent", e)
        (callback as? SingleSessionCallback)?.destroy()
        showInstallError(context, e.message)
      }

      return
    }

    var installer: PackageInstaller? = null
    var callbackRegistered = false
    var sessionId: Int? = null
    var session: Session? = null
    try {
      installer = context.packageManager.packageInstaller
      installer.registerSessionCallback(callback)
      callbackRegistered = true
      val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
      sessionId = installer.createSession(params)
      val openedSession = installer.openSession(sessionId)
      session = openedSession
      executeAsyncProvideError(
        callable = {
          addToSession(openedSession, apk)
          openedSession
        }
      ) { result, error ->
        if (error != null || result == null) {
          val cause = unwrapThrowable(error)
          log.error("Failed to write APK to installation session", cause)
          cleanupFailedSession(installer, callback, openedSession, sessionId)
          showInstallError(context, cause?.message)
          return@executeAsyncProvideError
        }

        try {
          result.commit(sender)
          log.info("Started package install session")
        } catch (e: Exception) {
          log.error("Failed to commit package install session", e)
          cleanupFailedSession(installer, callback, result, sessionId)
          showInstallError(context, e.message)
        }
      }
    } catch (io: IOException) {
      log.error("Package installation failed", io)
      cleanupFailedSession(
        installer = if (callbackRegistered) installer else null,
        callback = callback,
        session = session,
        sessionId = sessionId,
      )
      showInstallError(context, io.message)
    } catch (runtime: RuntimeException) {
      log.error("Package installation failed", runtime)
      cleanupFailedSession(
        installer = if (callbackRegistered) installer else null,
        callback = callback,
        session = session,
        sessionId = sessionId,
      )
      showInstallError(context, runtime.message)
    }
  }

  private fun cleanupFailedSession(
    installer: PackageInstaller?,
    callback: SessionCallback,
    session: Session?,
    sessionId: Int?,
  ) {
    if (session != null) {
      try {
        session.abandon()
      } catch (e: Exception) {
        log.warn("Failed to abandon installation session", e)
      }
    } else if (installer != null && sessionId != null) {
      try {
        installer.abandonSession(sessionId)
      } catch (e: Exception) {
        log.warn("Failed to abandon installation session {}", sessionId, e)
      }
    }

    if (installer != null) {
      try {
        installer.unregisterSessionCallback(callback)
      } catch (e: Exception) {
        log.warn("Failed to unregister installation session callback", e)
      }
    }

    (callback as? SingleSessionCallback)?.destroy()
  }

  private fun unwrapThrowable(throwable: Throwable?): Throwable? {
    var current = throwable
    while (current is CompletionException && current.cause != null) {
      current = current.cause
    }
    return current
  }

  private fun showInstallError(context: Context, detail: String? = null) {
    val baseTitle =
      try {
        context.getString(R.string.title_installation_failed)
      } catch (_: Exception) {
        "Installation failed"
      }
    val message =
      if (!detail.isNullOrBlank()) {
        "$baseTitle: ${detail.trim()}"
      } else {
        baseTitle
      }

    runOnUiThread {
      if (context is Activity) {
        context.flashError(message)
      } else {
        flashError(message)
      }
    }
  }

  private fun addToSession(session: Session, apk: File) {
    val length = apk.length()
    if (length == 0L) {
      throw RuntimeException("File is empty (has length 0)")
    }
    session.openWrite(apk.name, 0, length).use { outStream ->
      apk.inputStream().use { inStream ->
        val bytes = ByteArray(8 * 1024)
        var n: Int = inStream.read(bytes)
        var count = n
        while (n >= 0) {
          outStream.write(bytes, 0, n)
          n = inStream.read(bytes)
          count += n
        }
      }
      session.fsync(outStream)
    }
  }

  fun isMiui(): Boolean {
    return !TextUtils.isEmpty(getSystemProperty("ro.miui.ui.version.name"))
  }

  @SuppressLint("PrivateApi")
  fun getSystemProperty(key: String?): String? {
    return try {
      Class.forName("android.os.SystemProperties")
        .getDeclaredMethod("get", String::class.java)
        .invoke(null, key) as String
    } catch (e: Exception) {
      log.warn("Unable to use SystemProperties.get", e)
      null
    }
  }
}
