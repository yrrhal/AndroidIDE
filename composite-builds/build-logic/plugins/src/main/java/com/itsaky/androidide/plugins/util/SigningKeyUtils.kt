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

package com.itsaky.androidide.plugins.util

import com.itsaky.androidide.build.config.AUTH_PASS
import com.itsaky.androidide.build.config.AUTH_USER
import com.itsaky.androidide.build.config.KEY_BIN
import com.itsaky.androidide.build.config.KEY_STORE_PASS
import com.itsaky.androidide.build.config.KEY_URL
import com.itsaky.androidide.build.config.signingKey
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.invocation.Gradle
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyStore
import java.util.Base64

/**
 * Helper class for downloading and setting up the signing key.
 *
 * @author Akash Yadav
 */
object SigningKeyUtils {
  
  private val _warned = mutableMapOf<String, Boolean>()

  @JvmStatic
  fun Project.downloadSigningKey() {
    val signingKey = signingKey.get().asFile
    val storePass = getEnvOrProp(key = KEY_STORE_PASS, warn = false)

    if (isValidKeystoreFile(signingKey, storePass)) {
      logger.info("Skipping download as ${signingKey.name} file already exists.")
      return
    }

    if (signingKey.exists()) {
      logger.warn(
        "Existing signing key ${signingKey.name} is empty or invalid. Deleting before re-downloading."
      )
      if (!signingKey.delete()) {
        throw GradleException("Failed to delete invalid signing key file: ${signingKey.absolutePath}")
      }
    }

    signingKey.parentFile.mkdirs()

    getEnvOrProp(key = KEY_BIN, warn = false)?.also { bin ->
      val contents = try {
        Base64.getDecoder().decode(bin.trim())
      } catch (e: IllegalArgumentException) {
        throw GradleException("Failed to decode $KEY_BIN as Base64", e)
      }
      if (contents.isEmpty()) {
        throw GradleException("Decoded $KEY_BIN is empty")
      }
      writeSigningKeyAtomically(signingKey, contents, storePass)
      return
    }

    // URL to download the signing key
    val url = getEnvOrProp(KEY_URL) ?: return

    // Username and password required to download the keystore
    val user = getEnvOrProp(AUTH_USER) ?: return
    val pass = getEnvOrProp(AUTH_PASS) ?: return

    logger.info("Downloading signing key...")
    val result = exec {
      var rootGradle: Gradle? = gradle
      while (rootGradle?.parent != null) {
        rootGradle = rootGradle.parent
      }

      workingDir(rootGradle!!.rootProject.projectDir)
      environment(KEY_URL, url)
      environment(AUTH_USER, user)
      environment(AUTH_PASS, pass)
      commandLine("bash", "./scripts/download_key.sh", signingKey.absolutePath)
    }

    result.assertNormalExitValue()

    if (!isValidKeystoreFile(signingKey, storePass)) {
      signingKey.delete()
      throw GradleException(
        "Downloaded signing key at ${signingKey.absolutePath} is empty or not a valid keystore"
      )
    }
  }

  internal fun isValidKeystoreFile(file: File, storePass: String?): Boolean {
    if (!file.isFile || file.length() <= 0L) {
      return false
    }
    if (storePass.isNullOrBlank()) {
      return true
    }
    return try {
      KeyStore.getInstance(file, storePass.toCharArray())
      true
    } catch (_: Exception) {
      false
    }
  }

  internal fun writeSigningKeyAtomically(
    destination: File,
    contents: ByteArray,
    storePass: String?
  ) {
    if (contents.isEmpty()) {
      throw GradleException("Signing key contents must not be empty")
    }

    val parentDir = destination.parentFile
      ?: throw GradleException("Signing key destination has no parent directory: ${destination.absolutePath}")
    parentDir.mkdirs()

    val tmpPath = Files.createTempFile(parentDir.toPath(), ".signing-key-", ".tmp")
    try {
      try {
        Files.setPosixFilePermissions(tmpPath, PosixFilePermissions.fromString("rw-------"))
      } catch (_: UnsupportedOperationException) {
        // Non-POSIX filesystem; ignore permission setting failure
      }

      Files.write(tmpPath, contents)

      if (!isValidKeystoreFile(tmpPath.toFile(), storePass)) {
        throw GradleException("Decoded signing key is not a valid keystore")
      }

      try {
        Files.move(
          tmpPath,
          destination.toPath(),
          StandardCopyOption.REPLACE_EXISTING,
          StandardCopyOption.ATOMIC_MOVE
        )
      } catch (_: AtomicMoveNotSupportedException) {
        Files.move(tmpPath, destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
      }
    } finally {
      Files.deleteIfExists(tmpPath)
    }
  }

  internal fun Project.getEnvOrProp(key: String, warn: Boolean = true): String? {
    var value: String? = System.getenv(key)
    if (value.isNullOrBlank()) {
      value = project.properties[key] as? String?
    }

    if (value.isNullOrBlank()) {
      if (warn && _warned.putIfAbsent(key, true) != true) {
        logger.warn("$key is not set. Debug key will be used to sign the APK")
      }
      return null
    }
    return value
  }

}