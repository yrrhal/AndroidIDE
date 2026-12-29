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

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.build.config.AUTH_PASS
import com.itsaky.androidide.build.config.AUTH_USER
import com.itsaky.androidide.build.config.KEY_BIN
import com.itsaky.androidide.build.config.KEY_SHA256
import com.itsaky.androidide.build.config.KEY_STORE_PASS
import com.itsaky.androidide.build.config.KEY_URL
import com.itsaky.androidide.build.config.signingKey
import com.itsaky.androidide.plugins.util.SigningKeyUtils.downloadSigningKey
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SigningKeyUtilsTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private lateinit var sslContext: SSLContext
  private lateinit var caCertPem: File
  private var httpsServer: HttpsServer? = null
  private var httpServer: HttpServer? = null

  private val downloadScript: File by lazy {
    val candidates =
      listOf(
        File("scripts/download_key.sh"),
        File("../../../scripts/download_key.sh"),
        File("../../scripts/download_key.sh"),
      )
    candidates.firstOrNull { it.isFile }?.canonicalFile
      ?: error("Could not locate scripts/download_key.sh from ${File(".").absolutePath}")
  }

  @Before
  fun setUp() {
    caCertPem = tempFolder.newFile("test-ca.pem")
    sslContext = createLoopbackSslContext(tempFolder.newFile("test-server.p12"), caCertPem)
  }

  @After
  fun tearDown() {
    httpsServer?.stop(0)
    httpServer?.stop(0)
  }

  @Test
  fun `downloads signing key over HTTPS with Basic auth, SHA-256 verification, and 0600 permissions`() {
    val payload = "mock-jks-keystore-bytes".toByteArray(StandardCharsets.UTF_8)
    val expectedSha256 = sha256Hex(payload)
    val receivedAuth = AtomicReference<String?>()

    val server = startHttpsServer { exchange ->
      receivedAuth.set(exchange.requestHeaders.getFirst("Authorization"))
      exchange.sendResponseHeaders(200, payload.size.toLong())
      exchange.responseBody.use { it.write(payload) }
    }

    val dest = File(tempFolder.newFolder("out"), "signing-key.jks")
    SigningKeyUtils.downloadSigningKeyFile(
      destination = dest,
      remoteUrl = "https://127.0.0.1:${server.address.port}/signing-key.jks",
      user = "ci-user",
      pass = "ci-secret",
      expectedSha256 = expectedSha256,
      connectionFactory = loopbackHttpsFactory(),
    )

    val expectedAuth =
      "Basic " +
        Base64.getEncoder().encodeToString("ci-user:ci-secret".toByteArray(StandardCharsets.UTF_8))
    assertThat(receivedAuth.get()).isEqualTo(expectedAuth)
    assertThat(dest.exists()).isTrue()
    assertThat(dest.readBytes()).isEqualTo(payload)

    try {
      val perms = Files.getPosixFilePermissions(dest.toPath())
      assertThat(PosixFilePermissions.toString(perms)).isEqualTo("rw-------")
    } catch (_: UnsupportedOperationException) {
      // Non-POSIX filesystem
    }
  }

  @Test
  fun `follows HTTPS redirect on same origin and preserves Authorization header`() {
    val payload = "redirected-keystore".toByteArray(StandardCharsets.UTF_8)
    val finalAuth = AtomicReference<String?>()

    val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.httpsConfigurator = HttpsConfigurator(sslContext)
    server.createContext("/start") { exchange ->
      exchange.responseHeaders.add("Location", "/final")
      exchange.sendResponseHeaders(302, -1)
      exchange.close()
    }
    server.createContext("/final") { exchange ->
      finalAuth.set(exchange.requestHeaders.getFirst("Authorization"))
      exchange.sendResponseHeaders(200, payload.size.toLong())
      exchange.responseBody.use { it.write(payload) }
    }
    server.start()
    httpsServer = server

    val dest = File(tempFolder.newFolder("redir-out"), "signing-key.jks")
    SigningKeyUtils.downloadSigningKeyFile(
      destination = dest,
      remoteUrl = "https://127.0.0.1:${server.address.port}/start",
      user = "redir-user",
      pass = "redir-pass",
      connectionFactory = loopbackHttpsFactory(),
    )

    val expectedAuth =
      "Basic " +
        Base64.getEncoder()
          .encodeToString("redir-user:redir-pass".toByteArray(StandardCharsets.UTF_8))
    assertThat(finalAuth.get()).isEqualTo(expectedAuth)
    assertThat(dest.readBytes()).isEqualTo(payload)
  }

  @Test
  fun `rejects HTTPS to HTTP downgrade redirect without contacting HTTP target`() {
    val httpHits = AtomicInteger(0)
    val plainServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    plainServer.createContext("/downgraded") { exchange ->
      httpHits.incrementAndGet()
      exchange.sendResponseHeaders(200, 0)
      exchange.close()
    }
    plainServer.start()
    httpServer = plainServer

    val server = startHttpsServer { exchange ->
      exchange.responseHeaders.add(
        "Location",
        "http://127.0.0.1:${plainServer.address.port}/downgraded",
      )
      exchange.sendResponseHeaders(302, -1)
      exchange.close()
    }

    val dest = File(tempFolder.newFolder("downgrade-out"), "signing-key.jks")
    val ex =
      assertThrows(GradleException::class.java) {
        SigningKeyUtils.downloadSigningKeyFile(
          destination = dest,
          remoteUrl = "https://127.0.0.1:${server.address.port}/key",
          user = "user",
          pass = "secret",
          connectionFactory = loopbackHttpsFactory(),
        )
      }

    assertThat(ex.message).contains("non-HTTPS redirect")
    assertThat(httpHits.get()).isEqualTo(0)
    assertThat(dest.exists()).isFalse()
  }

  @Test
  fun `rejects non-HTTPS URLs and URLs with whitespace or injected flags`() {
    val outDir = tempFolder.newFolder("invalid-url-out")
    val dest = File(outDir, "signing-key.jks")

    val invalidUrls =
      listOf(
        "http://127.0.0.1:8080/key",
        "file:///etc/passwd",
        "https://127.0.0.1:8443/key --dump-header /tmp/injected",
        "http://127.0.0.1:8080/key --dump-header /tmp/injected",
        "",
      )

    for (url in invalidUrls) {
      assertThrows(GradleException::class.java) {
        SigningKeyUtils.downloadSigningKeyFile(
          destination = dest,
          remoteUrl = url,
          user = "user",
          pass = "pass",
        )
      }
    }
    assertThat(dest.exists()).isFalse()
  }

  @Test
  fun `fails on non-200 HTTP response and leaves no partial file`() {
    val server = startHttpsServer { exchange ->
      val body = "unauthorized".toByteArray(StandardCharsets.UTF_8)
      exchange.sendResponseHeaders(401, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }

    val outDir = tempFolder.newFolder("err-out")
    val dest = File(outDir, "signing-key.jks")

    val ex =
      assertThrows(GradleException::class.java) {
        SigningKeyUtils.downloadSigningKeyFile(
          destination = dest,
          remoteUrl = "https://127.0.0.1:${server.address.port}/key",
          user = "user",
          pass = "wrong",
          connectionFactory = loopbackHttpsFactory(),
        )
      }

    assertThat(ex.message).contains("HTTP 401")
    assertThat(dest.exists()).isFalse()
    assertThat(outDir.listFiles()?.toList()).isEmpty()
  }

  @Test
  fun `fails on SHA-256 checksum mismatch and deletes partial file`() {
    val payload = "tampered-bytes".toByteArray(StandardCharsets.UTF_8)
    val server = startHttpsServer { exchange ->
      exchange.sendResponseHeaders(200, payload.size.toLong())
      exchange.responseBody.use { it.write(payload) }
    }

    val outDir = tempFolder.newFolder("checksum-out")
    val dest = File(outDir, "signing-key.jks")

    val ex =
      assertThrows(GradleException::class.java) {
        SigningKeyUtils.downloadSigningKeyFile(
          destination = dest,
          remoteUrl = "https://127.0.0.1:${server.address.port}/key",
          user = "user",
          pass = "pass",
          expectedSha256 = "0".repeat(64),
          connectionFactory = loopbackHttpsFactory(),
        )
      }

    assertThat(ex.message).contains("SHA-256 checksum mismatch")
    assertThat(dest.exists()).isFalse()
    assertThat(outDir.listFiles()?.toList()).isEmpty()
  }

  @Test
  fun `Project downloadSigningKey preserves KEY_BIN base64 decoding and debug fallback`() {
    val projectDir = tempFolder.newFolder("gradle-project-bin")
    val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
    val rawKey = "inline-base64-keystore".toByteArray(StandardCharsets.UTF_8)
    project.extensions.extraProperties.set(KEY_BIN, Base64.getEncoder().encodeToString(rawKey))

    project.downloadSigningKey()

    val keyFile = project.signingKey.get().asFile
    assertThat(keyFile.exists()).isTrue()
    assertThat(keyFile.readBytes()).isEqualTo(rawKey)

    // Unset signing variables should cleanly fall back without creating a signing key
    val fallbackDir = tempFolder.newFolder("gradle-project-fallback")
    val fallbackProject = ProjectBuilder.builder().withProjectDir(fallbackDir).build()
    fallbackProject.downloadSigningKey()
    assertThat(fallbackProject.signingKey.get().asFile.exists()).isFalse()

    // Non-HTTPS URL configured on Project must be rejected
    val nonHttpsDir = tempFolder.newFolder("gradle-project-http")
    val nonHttpsProject = ProjectBuilder.builder().withProjectDir(nonHttpsDir).build()
    nonHttpsProject.extensions.extraProperties.set(KEY_URL, "http://127.0.0.1:8080/key")
    nonHttpsProject.extensions.extraProperties.set(AUTH_USER, "user")
    nonHttpsProject.extensions.extraProperties.set(AUTH_PASS, "pass")
    assertThrows(GradleException::class.java) { nonHttpsProject.downloadSigningKey() }
    assertThat(nonHttpsProject.signingKey.get().asFile.exists()).isFalse()
  }

  @Test
  fun `isValidKeystoreFile validates JKS, PKCS12, empty, and corrupt files`() {
    val jksPass = "jks-pass"
    val jksFile =
      tempFolder.newFile("valid.jks").apply { writeBytes(createEmptyKeystoreBytes("JKS", jksPass)) }
    val p12Pass = "p12-pass"
    val p12File =
      tempFolder.newFile("valid.p12").apply {
        writeBytes(createEmptyKeystoreBytes("PKCS12", p12Pass))
      }
    val emptyFile = tempFolder.newFile("empty.jks")
    val corruptFile =
      tempFolder.newFile("corrupt.jks").apply { writeText("<html>502 Bad Gateway</html>") }
    val missingFile = File(tempFolder.root, "missing.jks")

    assertThat(SigningKeyUtils.isValidKeystoreFile(jksFile, jksPass)).isTrue()
    assertThat(SigningKeyUtils.isValidKeystoreFile(jksFile, "wrong-pass")).isFalse()
    assertThat(SigningKeyUtils.isValidKeystoreFile(jksFile, null)).isTrue()

    assertThat(SigningKeyUtils.isValidKeystoreFile(p12File, p12Pass)).isTrue()
    assertThat(SigningKeyUtils.isValidKeystoreFile(p12File, "wrong-pass")).isFalse()

    assertThat(SigningKeyUtils.isValidKeystoreFile(emptyFile, null)).isFalse()
    assertThat(SigningKeyUtils.isValidKeystoreFile(emptyFile, jksPass)).isFalse()

    assertThat(SigningKeyUtils.isValidKeystoreFile(corruptFile, jksPass)).isFalse()
    assertThat(SigningKeyUtils.isValidKeystoreFile(corruptFile, null)).isTrue()

    assertThat(SigningKeyUtils.isValidKeystoreFile(missingFile, null)).isFalse()
  }

  @Test
  fun `writeSigningKeyAtomically validates bytes and cleans up temp file on failure`() {
    val dir = tempFolder.newFolder("atomic_write")
    val dest = File(dir, "signing-key.jks")
    val pass = "storepass"
    val validBytes = createEmptyKeystoreBytes("JKS", pass)

    assertThrows(GradleException::class.java) {
      SigningKeyUtils.writeSigningKeyAtomically(dest, ByteArray(0), pass)
    }
    assertThat(dest.exists()).isFalse()
    assertThat(dir.listFiles()?.toList()).isEmpty()

    assertThrows(GradleException::class.java) {
      SigningKeyUtils.writeSigningKeyAtomically(dest, "not a keystore".toByteArray(), pass)
    }
    assertThat(dest.exists()).isFalse()
    assertThat(dir.listFiles()?.toList()).isEmpty()

    SigningKeyUtils.writeSigningKeyAtomically(dest, validBytes, pass)
    assertThat(dest.isFile).isTrue()
    assertThat(dest.readBytes()).isEqualTo(validBytes)
    assertThat(dir.listFiles()?.map { it.name }).containsExactly("signing-key.jks")
  }

  @Test
  fun `downloadSigningKey deletes corrupt cached keystore and downloads valid one in-process`() {
    val storePass = "gradle-store-pass"
    val validKeystore = createEmptyKeystoreBytes("JKS", storePass)
    val server = startHttpsServer { exchange ->
      val auth = exchange.requestHeaders.getFirst("Authorization")
      val expected =
        "Basic " +
          Base64.getEncoder()
            .encodeToString("graduser:gradpass".toByteArray(StandardCharsets.UTF_8))
      val (status, body) =
        if (auth == expected) {
          200 to validKeystore
        } else {
          401 to "Unauthorized".toByteArray(StandardCharsets.UTF_8)
        }
      exchange.sendResponseHeaders(status, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }

    val projectDir = tempFolder.newFolder("gradle_proj")
    val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
    val ext = project.extensions.extraProperties
    ext.set(KEY_URL, "https://127.0.0.1:${server.address.port}/signing-key.jks")
    ext.set(AUTH_USER, "graduser")
    ext.set(AUTH_PASS, "gradpass")
    ext.set(KEY_STORE_PASS, storePass)

    // Seed a corrupt cached keystore from an earlier failed build
    val cachedKeystore = project.signingKey.get().asFile
    cachedKeystore.parentFile.mkdirs()
    cachedKeystore.writeText("<html>500 Internal Server Error</html>")

    project.downloadSigningKey(loopbackHttpsFactory())

    assertThat(cachedKeystore.isFile).isTrue()
    assertThat(cachedKeystore.readBytes()).isEqualTo(validKeystore)
    assertThat(SigningKeyUtils.isValidKeystoreFile(cachedKeystore, storePass)).isTrue()
  }

  @Test
  fun `downloadSigningKey supports base64 KEY_BIN fallback atomically with storePass validation`() {
    val storePass = "bin-store-pass"
    val validKeystore = createEmptyKeystoreBytes("JKS", storePass)
    val projectDir = tempFolder.newFolder("gradle_proj_bin")
    val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
    val ext = project.extensions.extraProperties
    ext.set(KEY_BIN, Base64.getEncoder().encodeToString(validKeystore))
    ext.set(KEY_STORE_PASS, storePass)

    project.downloadSigningKey()

    val signingKeyFile = project.signingKey.get().asFile
    assertThat(signingKeyFile.isFile).isTrue()
    assertThat(signingKeyFile.readBytes()).isEqualTo(validKeystore)
  }

  @Test
  fun `downloadSigningKey rejects corrupt downloaded payload and leaves no file when storePass is set`() {
    val server = startHttpsServer { exchange ->
      val body = "not-a-valid-keystore".toByteArray(StandardCharsets.UTF_8)
      exchange.sendResponseHeaders(200, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }

    val projectDir = tempFolder.newFolder("gradle_proj_corrupt_dl")
    val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
    val ext = project.extensions.extraProperties
    ext.set(KEY_URL, "https://127.0.0.1:${server.address.port}/bad.jks")
    ext.set(AUTH_USER, "user")
    ext.set(AUTH_PASS, "pass")
    ext.set(KEY_STORE_PASS, "expected-pass")

    assertThrows(GradleException::class.java) { project.downloadSigningKey(loopbackHttpsFactory()) }

    val signingKeyFile = project.signingKey.get().asFile
    assertThat(signingKeyFile.exists()).isFalse()
    assertThat(signingKeyFile.parentFile.listFiles()?.toList()).isEmpty()
  }

  @Test
  fun `download_key script downloads HTTPS 200 atomically and skips existing non-empty file`() {
    val payload = createEmptyKeystoreBytes("JKS", "store-secret")
    val expectedSha256 = sha256Hex(payload)
    val hits = AtomicInteger(0)
    val server = startHttpsServer { exchange ->
      hits.incrementAndGet()
      val auth = exchange.requestHeaders.getFirst("Authorization")
      val expected =
        "Basic " +
          Base64.getEncoder().encodeToString("ciuser:cipass".toByteArray(StandardCharsets.UTF_8))
      val (status, body) =
        if (auth == expected) {
          200 to payload
        } else {
          401 to "Unauthorized".toByteArray(StandardCharsets.UTF_8)
        }
      exchange.sendResponseHeaders(status, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }

    val destDir = tempFolder.newFolder("signing")
    val dest = File(destDir, "signing-key.jks")
    val url = "https://127.0.0.1:${server.address.port}/keystore.jks"
    val env =
      mapOf(
        KEY_URL to url,
        AUTH_USER to "ciuser",
        AUTH_PASS to "cipass",
        KEY_SHA256 to expectedSha256,
      )

    val (code1, out1) = runDownloadScript(dest, env)
    assertThat(code1).isEqualTo(0)
    assertThat(out1).isEmpty()
    assertThat(dest.isFile).isTrue()
    assertThat(dest.readBytes()).isEqualTo(payload)
    assertThat(destDir.listFiles()?.map { it.name }).containsExactly("signing-key.jks")
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(dest.toPath())))
      .isEqualTo("rw-------")

    // Second call skips because dest is non-empty
    val (code2, _) = runDownloadScript(dest, env)
    assertThat(code2).isEqualTo(0)
    assertThat(hits.get()).isEqualTo(1)
  }

  @Test
  fun `download_key script cleans up on HTTP 404, HTTP 500, and empty 200 without creating destination`() {
    val server = startHttpsServer { exchange ->
      val (status, body) =
        when (exchange.requestURI.path) {
          "/404" -> 404 to "<html>Not Found</html>".toByteArray(StandardCharsets.UTF_8)
          "/500" -> 500 to "Internal Server Error".toByteArray(StandardCharsets.UTF_8)
          "/empty" -> 200 to ByteArray(0)
          else -> 200 to "ok".toByteArray(StandardCharsets.UTF_8)
        }
      exchange.sendResponseHeaders(status, if (body.isEmpty()) -1L else body.size.toLong())
      if (body.isNotEmpty()) {
        exchange.responseBody.use { it.write(body) }
      } else {
        exchange.responseBody.close()
      }
    }

    for (endpoint in listOf("/404", "/500", "/empty")) {
      val destDir = tempFolder.newFolder("out_${endpoint.removePrefix("/")}")
      val dest = File(destDir, "signing-key.jks")
      val env =
        mapOf(
          KEY_URL to "https://127.0.0.1:${server.address.port}$endpoint",
          AUTH_USER to "user",
          AUTH_PASS to "pass",
        )

      val (code, _) = runDownloadScript(dest, env)
      assertThat(code).isNotEqualTo(0)
      assertThat(dest.exists()).isFalse()
      assertThat(destDir.listFiles()?.toList()).isEmpty()
    }
  }

  @Test
  fun `download_key script replaces existing zero-byte file instead of skipping`() {
    val payload = createEmptyKeystoreBytes("PKCS12", "p12pass")
    val server = startHttpsServer { exchange ->
      exchange.sendResponseHeaders(200, payload.size.toLong())
      exchange.responseBody.use { it.write(payload) }
    }

    val destDir = tempFolder.newFolder("zero_byte")
    val dest = File(destDir, "signing-key.jks")
    dest.writeBytes(ByteArray(0))
    assertThat(dest.exists()).isTrue()
    assertThat(dest.length()).isEqualTo(0L)

    val (code, _) =
      runDownloadScript(
        dest,
        mapOf(
          KEY_URL to "https://127.0.0.1:${server.address.port}/key",
          AUTH_USER to "user",
          AUTH_PASS to "pass",
        ),
      )
    assertThat(code).isEqualTo(0)
    assertThat(dest.readBytes()).isEqualTo(payload)
  }

  @Test
  fun `download_key script hides credentials from curl argv and escapes special characters`() {
    val user = """ci"user\name%s"""
    val pass = """p@ss"word\with:colons%20and spaces"""
    val expectedAuth =
      "Basic " +
        Base64.getEncoder().encodeToString("$user:$pass".toByteArray(StandardCharsets.UTF_8))
    val receivedAuth = AtomicReference<String?>()
    val payload = "keystore-bytes".toByteArray(StandardCharsets.UTF_8)

    val server = startHttpsServer { exchange ->
      val auth = exchange.requestHeaders.getFirst("Authorization")
      receivedAuth.set(auth)
      val (status, body) =
        if (auth == expectedAuth) {
          200 to payload
        } else {
          401 to "Bad creds".toByteArray(StandardCharsets.UTF_8)
        }
      exchange.sendResponseHeaders(status, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }

    val shimDir = tempFolder.newFolder("shim_bin")
    val argvLog = File(tempFolder.root, "curl_argv.txt")
    val realCurl = listOf("/usr/bin/curl", "/bin/curl").first { File(it).canExecute() }
    val curlShim = File(shimDir, "curl")
    curlShim.writeText(
      """
      #!/bin/bash
      printf '%s\n' "$@" > "${argvLog.absolutePath}"
      exec "$realCurl" "$@"
      """
        .trimIndent() + "\n"
    )
    curlShim.setExecutable(true)

    val dest = File(tempFolder.newFolder("creds_test"), "signing-key.jks")
    val url = "https://127.0.0.1:${server.address.port}/key?a=1&b=*"
    val (code, output) =
      runDownloadScript(
        dest,
        mapOf(KEY_URL to url, AUTH_USER to user, AUTH_PASS to pass),
        prependPath = shimDir,
      )

    assertThat(code).isEqualTo(0)
    assertThat(output).isEmpty()
    assertThat(dest.readBytes()).isEqualTo(payload)
    assertThat(receivedAuth.get()).isEqualTo(expectedAuth)

    val argvLines = argvLog.readLines()
    assertThat(argvLines).contains("--config")
    assertThat(argvLines).contains("-")
    assertThat(argvLines).contains("--fail")
    assertThat(argvLines).contains("--proto")
    assertThat(argvLines).contains("=https")
    assertThat(argvLines).contains("--proto-redir")
    assertThat(argvLines).contains("--")
    assertThat(argvLines.last()).isEqualTo(url)
    assertThat(argvLines).doesNotContain("-u")
    assertThat(argvLines).doesNotContain("--user")
    assertThat(argvLines.joinToString("\n")).doesNotContain(user)
    assertThat(argvLines.joinToString("\n")).doesNotContain(pass)
  }

  @Test
  fun `download_key script prevents flag injection, non-HTTPS URLs, and positional credentials`() {
    val destDir = tempFolder.newFolder("flag_injection")
    val dest = File(destDir, "signing-key.jks")
    val injectedOut = File(destDir, "injected.txt")

    // Flag injection via URL starting with dash
    val (code1, _) =
      runDownloadScript(
        dest,
        mapOf(KEY_URL to "-o ${injectedOut.absolutePath}", AUTH_USER to "user", AUTH_PASS to "pass"),
      )
    assertThat(code1).isNotEqualTo(0)
    assertThat(dest.exists()).isFalse()
    assertThat(injectedOut.exists()).isFalse()

    // Non-HTTPS URL rejected
    val (code2, _) =
      runDownloadScript(
        dest,
        mapOf(KEY_URL to "http://127.0.0.1:8080/key", AUTH_USER to "user", AUTH_PASS to "pass"),
      )
    assertThat(code2).isNotEqualTo(0)
    assertThat(dest.exists()).isFalse()

    // Positional credentials rejected
    val (code3, _) =
      runDownloadScript(
        dest,
        mapOf(AUTH_USER to "user", AUTH_PASS to "pass"),
        extraArgs = listOf("https://127.0.0.1:8443/key", "pos-user", "pos-pass"),
      )
    assertThat(code3).isNotEqualTo(0)
    assertThat(dest.exists()).isFalse()
  }

  private fun createEmptyKeystoreBytes(type: String, password: String): ByteArray {
    val ks = KeyStore.getInstance(type)
    ks.load(null, password.toCharArray())
    return ByteArrayOutputStream().use { out ->
      ks.store(out, password.toCharArray())
      out.toByteArray()
    }
  }

  private fun runDownloadScript(
    dest: File,
    envOverrides: Map<String, String>,
    prependPath: File? = null,
    extraArgs: List<String> = emptyList(),
  ): Pair<Int, String> {
    val cmd = mutableListOf("bash", downloadScript.absolutePath, dest.absolutePath)
    cmd.addAll(extraArgs)
    val pb = ProcessBuilder(cmd)
    pb.redirectErrorStream(true)
    val env = pb.environment()
    env.remove(KEY_URL)
    env.remove(AUTH_USER)
    env.remove(AUTH_PASS)
    env.remove(KEY_SHA256)
    env["CURL_CA_BUNDLE"] = caCertPem.absolutePath
    env.putAll(envOverrides)
    if (prependPath != null) {
      val currentPath = env["PATH"] ?: "/usr/bin:/bin"
      env["PATH"] = "${prependPath.absolutePath}${File.pathSeparator}$currentPath"
    }
    val proc = pb.start()
    val output = proc.inputStream.bufferedReader().readText()
    val exitCode = proc.waitFor()
    return exitCode to output
  }

  private fun startHttpsServer(
    handler: (com.sun.net.httpserver.HttpExchange) -> Unit
  ): HttpsServer {
    val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.httpsConfigurator = HttpsConfigurator(sslContext)
    server.createContext("/") { exchange -> handler(exchange) }
    server.start()
    httpsServer = server
    return server
  }

  private fun loopbackHttpsFactory(): (URL) -> HttpURLConnection = { url ->
    val conn = url.openConnection() as HttpURLConnection
    if (conn is HttpsURLConnection) {
      conn.sslSocketFactory = sslContext.socketFactory
      conn.setHostnameVerifier { hostname, _ -> hostname == "127.0.0.1" }
    }
    conn
  }

  private fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    return digest.joinToString("") { "%02x".format(it) }
  }

  private fun createLoopbackSslContext(keystoreFile: File, certPemFile: File): SSLContext {
    if (keystoreFile.exists()) {
      keystoreFile.delete()
    }
    val password = "changeit".toCharArray()
    val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
    val process =
      ProcessBuilder(
          keytool,
          "-genkeypair",
          "-alias",
          "localhost",
          "-keyalg",
          "RSA",
          "-keysize",
          "2048",
          "-validity",
          "1",
          "-storetype",
          "PKCS12",
          "-keystore",
          keystoreFile.absolutePath,
          "-storepass",
          String(password),
          "-keypass",
          String(password),
          "-dname",
          "CN=127.0.0.1",
          "-ext",
          "SAN=IP:127.0.0.1",
        )
        .redirectErrorStream(true)
        .start()

    val output = process.inputStream.bufferedReader().readText()
    val exitCode = process.waitFor()
    check(exitCode == 0) { "keytool failed ($exitCode): $output" }

    val keyStore = KeyStore.getInstance("PKCS12")
    keystoreFile.inputStream().use { keyStore.load(it, password) }

    val cert = keyStore.getCertificate("localhost")
    val pem = buildString {
      append("-----BEGIN CERTIFICATE-----\n")
      append(
        Base64.getMimeEncoder(64, "\n".toByteArray(StandardCharsets.UTF_8))
          .encodeToString(cert.encoded)
      )
      append("\n-----END CERTIFICATE-----\n")
    }
    certPemFile.writeText(pem, StandardCharsets.UTF_8)

    val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
    kmf.init(keyStore, password)

    val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    tmf.init(keyStore)

    return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, tmf.trustManagers, null) }
  }
}
