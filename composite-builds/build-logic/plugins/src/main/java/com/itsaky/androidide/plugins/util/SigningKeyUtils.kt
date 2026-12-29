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
import com.itsaky.androidide.build.config.KEY_SHA256
import com.itsaky.androidide.build.config.KEY_STORE_PASS
import com.itsaky.androidide.build.config.KEY_URL
import com.itsaky.androidide.build.config.signingKey
import java.io.File
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.DigestInputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import org.gradle.api.GradleException
import org.gradle.api.Project

/**
 * Helper class for downloading and setting up the signing key.
 *
 * @author Akash Yadav
 */
object SigningKeyUtils {

  private const val CONNECT_TIMEOUT_MS = 30_000
  private const val READ_TIMEOUT_MS = 30_000
  private const val MAX_REDIRECTS = 5
  private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")

  private val _warned = mutableMapOf<String, Boolean>()

  @JvmStatic
  fun Project.downloadSigningKey() {
    downloadSigningKey { it.openConnection() as HttpURLConnection }
  }

  internal fun Project.downloadSigningKey(connectionFactory: (URL) -> HttpURLConnection) {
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
        throw GradleException(
          "Failed to delete invalid signing key file: ${signingKey.absolutePath}"
        )
      }
    }

    signingKey.parentFile.mkdirs()

    getEnvOrProp(key = KEY_BIN, warn = false)?.also { bin ->
      val contents =
        try {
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
    val expectedSha256 = getEnvOrProp(key = KEY_SHA256, warn = false)

    logger.info("Downloading signing key...")
    downloadSigningKeyFile(
      destination = signingKey,
      remoteUrl = url,
      user = user,
      pass = pass,
      expectedSha256 = expectedSha256,
      storePass = storePass,
      connectionFactory = connectionFactory,
    )
  }

  internal fun downloadSigningKeyFile(
    destination: File,
    remoteUrl: String,
    user: String,
    pass: String,
    expectedSha256: String? = null,
    storePass: String? = null,
    connectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
  ) {
    val normalizedSha256 =
      expectedSha256?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT)
    if (normalizedSha256 != null && !SHA256_HEX_REGEX.matches(normalizedSha256)) {
      throw GradleException(
        "Invalid $KEY_SHA256 value: expected a 64-character hexadecimal SHA-256 digest."
      )
    }

    val initialUri = parseAndValidateHttpsUri(remoteUrl, "signing key URL")
    val authHeader =
      "Basic " +
        Base64.getEncoder().encodeToString("$user:$pass".toByteArray(StandardCharsets.UTF_8))

    val targetFile = destination.absoluteFile
    val parentDir =
      targetFile.parentFile
        ?: throw GradleException(
          "Destination file must have a parent directory: ${targetFile.path}"
        )
    parentDir.mkdirs()

    var currentUri = initialUri
    var redirects = 0

    while (true) {
      val connection = connectionFactory(currentUri.toURL())
      var tempPath: Path? = null
      try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.requestMethod = "GET"

        if (isSameOrigin(initialUri, currentUri)) {
          connection.setRequestProperty("Authorization", authHeader)
        }

        val statusCode = connection.responseCode
        if (isRedirect(statusCode)) {
          if (redirects >= MAX_REDIRECTS) {
            throw GradleException(
              "Too many redirects while downloading signing key (max $MAX_REDIRECTS)."
            )
          }
          val location =
            connection.getHeaderField("Location")
              ?: throw GradleException(
                "Redirect response ($statusCode) missing Location header while downloading signing key."
              )
          val nextUri = resolveAndValidateRedirectUri(currentUri, location)
          currentUri = nextUri
          redirects++
          continue
        }

        if (statusCode != HttpURLConnection.HTTP_OK) {
          throw GradleException("Failed to download signing key: HTTP $statusCode")
        }

        tempPath = createOwnerOnlyTempFile(parentDir.toPath())
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newOutputStream(tempPath).buffered().use { out ->
          DigestInputStream(connection.inputStream, digest).use { input -> input.transferTo(out) }
          out.flush()
        }

        if (normalizedSha256 != null) {
          val actualSha256 = toHexSha256(digest.digest())
          if (actualSha256 != normalizedSha256) {
            throw GradleException(
              "SHA-256 checksum mismatch for signing key: expected $normalizedSha256, actual $actualSha256"
            )
          }
        }

        if (!isValidKeystoreFile(tempPath.toFile(), storePass)) {
          throw GradleException(
            "Downloaded signing key at ${targetFile.absolutePath} is empty or not a valid keystore"
          )
        }

        moveAtomically(tempPath, targetFile.toPath())
        tempPath = null
        return
      } finally {
        connection.disconnect()
        if (tempPath != null) {
          Files.deleteIfExists(tempPath)
        }
      }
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
    storePass: String?,
  ) {
    if (contents.isEmpty()) {
      throw GradleException("Signing key contents must not be empty")
    }

    val parentDir =
      destination.parentFile
        ?: throw GradleException(
          "Signing key destination has no parent directory: ${destination.absolutePath}"
        )
    parentDir.mkdirs()

    val tmpPath = createOwnerOnlyTempFile(parentDir.toPath())
    try {
      Files.write(tmpPath, contents)

      if (!isValidKeystoreFile(tmpPath.toFile(), storePass)) {
        throw GradleException("Decoded signing key is not a valid keystore")
      }

      moveAtomically(tmpPath, destination.toPath())
    } finally {
      Files.deleteIfExists(tmpPath)
    }
  }

  private fun parseAndValidateHttpsUri(rawUrl: String, label: String): URI {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) {
      throw GradleException("Invalid $label: URL must not be empty or contain whitespace.")
    }
    val uri =
      try {
        URI(trimmed)
      } catch (e: URISyntaxException) {
        throw GradleException("Invalid $label syntax.", e)
      }
    if (!"https".equals(uri.scheme, ignoreCase = true) || uri.host.isNullOrBlank()) {
      throw GradleException("Invalid $label: only HTTPS URLs with a valid host are allowed.")
    }
    return uri
  }

  private fun resolveAndValidateRedirectUri(currentUri: URI, location: String): URI {
    val trimmed = location.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) {
      throw GradleException("Invalid redirect Location header while downloading signing key.")
    }
    val resolved =
      try {
        currentUri.resolve(trimmed)
      } catch (e: IllegalArgumentException) {
        throw GradleException("Invalid redirect Location header while downloading signing key.", e)
      }
    if (!"https".equals(resolved.scheme, ignoreCase = true) || resolved.host.isNullOrBlank()) {
      throw GradleException("Refusing non-HTTPS redirect while downloading signing key.")
    }
    return resolved
  }

  private fun isRedirect(statusCode: Int): Boolean {
    return statusCode == HttpURLConnection.HTTP_MOVED_PERM ||
      statusCode == HttpURLConnection.HTTP_MOVED_TEMP ||
      statusCode == HttpURLConnection.HTTP_SEE_OTHER ||
      statusCode == 307 ||
      statusCode == 308
  }

  private fun isSameOrigin(a: URI, b: URI): Boolean {
    return a.scheme.equals(b.scheme, ignoreCase = true) &&
      a.host.equals(b.host, ignoreCase = true) &&
      effectivePort(a) == effectivePort(b)
  }

  private fun effectivePort(uri: URI): Int {
    if (uri.port != -1) {
      return uri.port
    }
    return if ("https".equals(uri.scheme, ignoreCase = true)) 443 else 80
  }

  private fun createOwnerOnlyTempFile(dir: Path): Path {
    return try {
      val attrs = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
      Files.createTempFile(dir, ".signing-key-", ".tmp", attrs)
    } catch (_: UnsupportedOperationException) {
      val path = Files.createTempFile(dir, ".signing-key-", ".tmp")
      val file = path.toFile()
      file.setReadable(false, false)
      file.setReadable(true, true)
      file.setWritable(false, false)
      file.setWritable(true, true)
      file.setExecutable(false, false)
      path
    }
  }

  private fun moveAtomically(source: Path, target: Path) {
    try {
      Files.move(
        source,
        target,
        StandardCopyOption.REPLACE_EXISTING,
        StandardCopyOption.ATOMIC_MOVE,
      )
    } catch (_: AtomicMoveNotSupportedException) {
      Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
    }
  }

  private fun toHexSha256(bytes: ByteArray): String {
    var checksum = BigInteger(1, bytes).toString(16)
    while (checksum.length < 64) {
      checksum = "0$checksum"
    }
    return checksum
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
