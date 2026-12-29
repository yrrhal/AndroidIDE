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
import com.itsaky.androidide.build.config.KEY_URL
import com.itsaky.androidide.build.config.signingKey
import com.itsaky.androidide.plugins.util.SigningKeyUtils.downloadSigningKey
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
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

class SigningKeyUtilsTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private lateinit var sslContext: SSLContext
  private var httpsServer: HttpsServer? = null
  private var httpServer: HttpServer? = null

  @Before
  fun setUp() {
    sslContext = createLoopbackSslContext(tempFolder.newFile("test-server.p12"))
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
      connectionFactory = loopbackHttpsFactory()
    )

    val expectedAuth = "Basic " + Base64.getEncoder()
      .encodeToString("ci-user:ci-secret".toByteArray(StandardCharsets.UTF_8))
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
      connectionFactory = loopbackHttpsFactory()
    )

    val expectedAuth = "Basic " + Base64.getEncoder()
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
        "http://127.0.0.1:${plainServer.address.port}/downgraded"
      )
      exchange.sendResponseHeaders(302, -1)
      exchange.close()
    }

    val dest = File(tempFolder.newFolder("downgrade-out"), "signing-key.jks")
    val ex = assertThrows(GradleException::class.java) {
      SigningKeyUtils.downloadSigningKeyFile(
        destination = dest,
        remoteUrl = "https://127.0.0.1:${server.address.port}/key",
        user = "user",
        pass = "secret",
        connectionFactory = loopbackHttpsFactory()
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

    val invalidUrls = listOf(
      "http://127.0.0.1:8080/key",
      "file:///etc/passwd",
      "https://127.0.0.1:8443/key --dump-header /tmp/injected",
      "http://127.0.0.1:8080/key --dump-header /tmp/injected",
      ""
    )

    for (url in invalidUrls) {
      assertThrows(GradleException::class.java) {
        SigningKeyUtils.downloadSigningKeyFile(
          destination = dest,
          remoteUrl = url,
          user = "user",
          pass = "pass"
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

    val ex = assertThrows(GradleException::class.java) {
      SigningKeyUtils.downloadSigningKeyFile(
        destination = dest,
        remoteUrl = "https://127.0.0.1:${server.address.port}/key",
        user = "user",
        pass = "wrong",
        connectionFactory = loopbackHttpsFactory()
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

    val ex = assertThrows(GradleException::class.java) {
      SigningKeyUtils.downloadSigningKeyFile(
        destination = dest,
        remoteUrl = "https://127.0.0.1:${server.address.port}/key",
        user = "user",
        pass = "pass",
        expectedSha256 = "0".repeat(64),
        connectionFactory = loopbackHttpsFactory()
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
    assertThrows(GradleException::class.java) {
      nonHttpsProject.downloadSigningKey()
    }
    assertThat(nonHttpsProject.signingKey.get().asFile.exists()).isFalse()
  }

  private fun startHttpsServer(handler: (com.sun.net.httpserver.HttpExchange) -> Unit): HttpsServer {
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

  private fun createLoopbackSslContext(keystoreFile: File): SSLContext {
    if (keystoreFile.exists()) {
      keystoreFile.delete()
    }
    val password = "changeit".toCharArray()
    val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
    val process = ProcessBuilder(
      keytool,
      "-genkeypair",
      "-alias", "localhost",
      "-keyalg", "RSA",
      "-keysize", "2048",
      "-validity", "1",
      "-storetype", "PKCS12",
      "-keystore", keystoreFile.absolutePath,
      "-storepass", String(password),
      "-keypass", String(password),
      "-dname", "CN=127.0.0.1",
      "-ext", "SAN=IP:127.0.0.1"
    ).redirectErrorStream(true).start()

    val output = process.inputStream.bufferedReader().readText()
    val exitCode = process.waitFor()
    check(exitCode == 0) { "keytool failed ($exitCode): $output" }

    val keyStore = KeyStore.getInstance("PKCS12")
    keystoreFile.inputStream().use { keyStore.load(it, password) }

    val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
    kmf.init(keyStore, password)

    val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    tmf.init(keyStore)

    return SSLContext.getInstance("TLS").apply {
      init(kmf.keyManagers, tmf.trustManagers, null)
    }
  }
}
