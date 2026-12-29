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
import com.itsaky.androidide.build.config.KEY_STORE_PASS
import com.itsaky.androidide.build.config.KEY_URL
import com.itsaky.androidide.build.config.signingKey
import com.itsaky.androidide.plugins.util.SigningKeyUtils.downloadSigningKey
import com.sun.net.httpserver.HttpServer
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class SigningKeyUtilsTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private val downloadScript: File by lazy {
    val candidates = listOf(
      File("scripts/download_key.sh"),
      File("../../../scripts/download_key.sh"),
      File("../../scripts/download_key.sh")
    )
    candidates.firstOrNull { it.isFile }?.canonicalFile
      ?: error("Could not locate scripts/download_key.sh from ${File(".").absolutePath}")
  }

  private fun createEmptyKeystoreBytes(type: String, password: String): ByteArray {
    val ks = KeyStore.getInstance(type)
    ks.load(null, password.toCharArray())
    return ByteArrayOutputStream().use { out ->
      ks.store(out, password.toCharArray())
      out.toByteArray()
    }
  }

  private fun startMockServer(
    handler: (path: String, query: String?, authHeader: String?) -> Pair<Int, ByteArray>
  ): HttpServer {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/") { exchange ->
      val auth = exchange.requestHeaders.getFirst("Authorization")
      val (status, body) = handler(exchange.requestURI.path, exchange.requestURI.rawQuery, auth)
      exchange.sendResponseHeaders(status, if (body.isEmpty()) -1L else body.size.toLong())
      if (body.isNotEmpty()) {
        exchange.responseBody.use { it.write(body) }
      } else {
        exchange.responseBody.close()
      }
    }
    server.start()
    return server
  }

  private fun runDownloadScript(
    dest: File,
    envOverrides: Map<String, String>,
    prependPath: File? = null
  ): Pair<Int, String> {
    val pb = ProcessBuilder("bash", downloadScript.absolutePath, dest.absolutePath)
    pb.redirectErrorStream(true)
    val env = pb.environment()
    env.remove(KEY_URL)
    env.remove(AUTH_USER)
    env.remove(AUTH_PASS)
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

  @Test
  fun `download_key script downloads HTTP 200 atomically and skips existing non-empty file`() {
    val payload = createEmptyKeystoreBytes("JKS", "store-secret")
    val hits = AtomicInteger(0)
    val server = startMockServer { _, _, auth ->
      hits.incrementAndGet()
      val expected = "Basic " + Base64.getEncoder()
        .encodeToString("ciuser:cipass".toByteArray(StandardCharsets.UTF_8))
      if (auth == expected) 200 to payload else 401 to "Unauthorized".toByteArray()
    }

    try {
      val destDir = tempFolder.newFolder("signing")
      val dest = File(destDir, "signing-key.jks")
      val url = "http://127.0.0.1:${server.address.port}/keystore.jks"
      val env = mapOf(
        KEY_URL to url,
        AUTH_USER to "ciuser",
        AUTH_PASS to "cipass"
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
    } finally {
      server.stop(0)
    }
  }

  @Test
  fun `download_key script cleans up on HTTP 404 and HTTP 500 without creating destination`() {
    val server = startMockServer { path, _, _ ->
      when (path) {
        "/404" -> 404 to "<html>Not Found</html>".toByteArray()
        "/500" -> 500 to "Internal Server Error".toByteArray()
        "/empty" -> 200 to ByteArray(0)
        else -> 200 to "ok".toByteArray()
      }
    }

    try {
      for (endpoint in listOf("/404", "/500", "/empty")) {
        val destDir = tempFolder.newFolder("out_${endpoint.removePrefix("/")}")
        val dest = File(destDir, "signing-key.jks")
        val env = mapOf(
          KEY_URL to "http://127.0.0.1:${server.address.port}$endpoint",
          AUTH_USER to "user",
          AUTH_PASS to "pass"
        )

        val (code, _) = runDownloadScript(dest, env)
        assertThat(code).isNotEqualTo(0)
        assertThat(dest.exists()).isFalse()
        assertThat(destDir.listFiles()?.toList()).isEmpty()
      }
    } finally {
      server.stop(0)
    }
  }

  @Test
  fun `download_key script replaces existing zero-byte file instead of skipping`() {
    val payload = createEmptyKeystoreBytes("PKCS12", "p12pass")
    val server = startMockServer { _, _, _ -> 200 to payload }

    try {
      val destDir = tempFolder.newFolder("zero_byte")
      val dest = File(destDir, "signing-key.jks")
      dest.writeBytes(ByteArray(0))
      assertThat(dest.exists()).isTrue()
      assertThat(dest.length()).isEqualTo(0L)

      val (code, _) = runDownloadScript(
        dest,
        mapOf(
          KEY_URL to "http://127.0.0.1:${server.address.port}/key",
          AUTH_USER to "user",
          AUTH_PASS to "pass"
        )
      )
      assertThat(code).isEqualTo(0)
      assertThat(dest.readBytes()).isEqualTo(payload)
    } finally {
      server.stop(0)
    }
  }

  @Test
  fun `download_key script hides credentials from curl argv and escapes special characters`() {
    val user = """ci"user\name%s"""
    val pass = """p@ss"word\with:colons%20and spaces"""
    val expectedAuth = "Basic " + Base64.getEncoder()
      .encodeToString("$user:$pass".toByteArray(StandardCharsets.UTF_8))
    val receivedAuth = AtomicReference<String?>()
    val payload = "keystore-bytes".toByteArray()

    val server = startMockServer { _, _, auth ->
      receivedAuth.set(auth)
      if (auth == expectedAuth) 200 to payload else 401 to "Bad creds".toByteArray()
    }

    try {
      val shimDir = tempFolder.newFolder("shim_bin")
      val argvLog = File(tempFolder.root, "curl_argv.txt")
      val realCurl = listOf("/usr/bin/curl", "/bin/curl").first { File(it).canExecute() }
      val curlShim = File(shimDir, "curl")
      curlShim.writeText(
        """
        #!/bin/bash
        printf '%s\n' "$@" > "${argvLog.absolutePath}"
        exec "$realCurl" "$@"
        """.trimIndent() + "\n"
      )
      curlShim.setExecutable(true)

      val dest = File(tempFolder.newFolder("creds_test"), "signing-key.jks")
      val url = "http://127.0.0.1:${server.address.port}/key?a=1&b=*"
      val (code, output) = runDownloadScript(
        dest,
        mapOf(
          KEY_URL to url,
          AUTH_USER to user,
          AUTH_PASS to pass
        ),
        prependPath = shimDir
      )

      assertThat(code).isEqualTo(0)
      assertThat(output).isEmpty()
      assertThat(dest.readBytes()).isEqualTo(payload)
      assertThat(receivedAuth.get()).isEqualTo(expectedAuth)

      val argvLines = argvLog.readLines()
      assertThat(argvLines).contains("--config")
      assertThat(argvLines).contains("-")
      assertThat(argvLines).contains("--fail")
      assertThat(argvLines).contains("--")
      assertThat(argvLines.last()).isEqualTo(url)
      assertThat(argvLines).doesNotContain("-u")
      assertThat(argvLines).doesNotContain("--user")
      assertThat(argvLines.joinToString("\n")).doesNotContain(user)
      assertThat(argvLines.joinToString("\n")).doesNotContain(pass)
    } finally {
      server.stop(0)
    }
  }

  @Test
  fun `download_key script prevents flag injection via URL starting with dash`() {
    val destDir = tempFolder.newFolder("flag_injection")
    val dest = File(destDir, "signing-key.jks")
    val injectedOut = File(destDir, "injected.txt")

    val (code, _) = runDownloadScript(
      dest,
      mapOf(
        KEY_URL to "-o ${injectedOut.absolutePath}",
        AUTH_USER to "user",
        AUTH_PASS to "pass"
      )
    )

    assertThat(code).isNotEqualTo(0)
    assertThat(dest.exists()).isFalse()
    assertThat(injectedOut.exists()).isFalse()
  }

  @Test
  fun `isValidKeystoreFile validates JKS, PKCS12, empty, and corrupt files`() {
    val jksPass = "jks-pass"
    val jksFile = tempFolder.newFile("valid.jks").apply {
      writeBytes(createEmptyKeystoreBytes("JKS", jksPass))
    }
    val p12Pass = "p12-pass"
    val p12File = tempFolder.newFile("valid.p12").apply {
      writeBytes(createEmptyKeystoreBytes("PKCS12", p12Pass))
    }
    val emptyFile = tempFolder.newFile("empty.jks")
    val corruptFile = tempFolder.newFile("corrupt.jks").apply {
      writeText("<html>502 Bad Gateway</html>")
    }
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
  fun `downloadSigningKey deletes corrupt cached keystore and downloads valid one via env`() {
    val storePass = "gradle-store-pass"
    val validKeystore = createEmptyKeystoreBytes("JKS", storePass)
    val server = startMockServer { _, _, auth ->
      val expected = "Basic " + Base64.getEncoder()
        .encodeToString("graduser:gradpass".toByteArray(StandardCharsets.UTF_8))
      if (auth == expected) 200 to validKeystore else 401 to "Unauthorized".toByteArray()
    }

    try {
      val projectDir = tempFolder.newFolder("gradle_proj")
      val scriptsDir = File(projectDir, "scripts").apply { mkdirs() }
      val copiedScript = File(scriptsDir, "download_key.sh")
      downloadScript.copyTo(copiedScript, overwrite = true)
      copiedScript.setExecutable(true)

      val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
      val ext = project.extensions.extraProperties
      ext.set(KEY_URL, "http://127.0.0.1:${server.address.port}/signing-key.jks")
      ext.set(AUTH_USER, "graduser")
      ext.set(AUTH_PASS, "gradpass")
      ext.set(KEY_STORE_PASS, storePass)

      // Seed a corrupt cached keystore from an earlier failed build
      val cachedKeystore = project.signingKey.get().asFile
      cachedKeystore.parentFile.mkdirs()
      cachedKeystore.writeText("<html>500 Internal Server Error</html>")

      project.downloadSigningKey()

      assertThat(cachedKeystore.isFile).isTrue()
      assertThat(cachedKeystore.readBytes()).isEqualTo(validKeystore)
      assertThat(SigningKeyUtils.isValidKeystoreFile(cachedKeystore, storePass)).isTrue()
    } finally {
      server.stop(0)
    }
  }

  @Test
  fun `downloadSigningKey supports base64 KEY_BIN fallback atomically`() {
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
  fun `downloadSigningKey passes credentials only via environment and not CLI args`() {
    val storePass = "env-only-pass"
    val validKeystore = createEmptyKeystoreBytes("JKS", storePass)
    val projectDir = tempFolder.newFolder("gradle_proj_env_spy")
    val scriptsDir = File(projectDir, "scripts").apply { mkdirs() }
    val argvFile = File(projectDir, "script_argv.txt")
    val envFile = File(projectDir, "script_env.txt")
    val payloadFile = File(projectDir, "payload.jks").apply { writeBytes(validKeystore) }

    val spyScript = File(scriptsDir, "download_key.sh")
    spyScript.writeText(
      """
      #!/bin/bash
      set -euo pipefail
      printf '%s\n' "$@" > "${argvFile.absolutePath}"
      printf 'URL=%s\nUSER=%s\nPASS=%s\n' "${'$'}{IDE_SIGNING_URL:-}" "${'$'}{IDE_SIGNING_AUTH_USER:-}" "${'$'}{IDE_SIGNING_AUTH_PASS:-}" > "${envFile.absolutePath}"
      mkdir -p "$(dirname -- "$1")"
      cp "${payloadFile.absolutePath}" "$1"
      """.trimIndent() + "\n"
    )
    spyScript.setExecutable(true)

    val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
    val ext = project.extensions.extraProperties
    ext.set(KEY_URL, "https://example.invalid/key.jks")
    ext.set(AUTH_USER, "secret-user")
    ext.set(AUTH_PASS, "secret-pass")
    ext.set(KEY_STORE_PASS, storePass)

    project.downloadSigningKey()

    val signingKeyFile = project.signingKey.get().asFile
    assertThat(argvFile.readLines()).containsExactly(signingKeyFile.absolutePath)
    assertThat(envFile.readLines()).containsExactly(
      "URL=https://example.invalid/key.jks",
      "USER=secret-user",
      "PASS=secret-pass"
    )
  }

  @Test
  fun `downloadSigningKey deletes corrupt downloaded payload and throws when store pass is set`() {
    val server = startMockServer { _, _, _ ->
      200 to "not-a-valid-keystore".toByteArray()
    }

    try {
      val projectDir = tempFolder.newFolder("gradle_proj_corrupt_dl")
      val scriptsDir = File(projectDir, "scripts").apply { mkdirs() }
      val copiedScript = File(scriptsDir, "download_key.sh")
      downloadScript.copyTo(copiedScript, overwrite = true)
      copiedScript.setExecutable(true)

      val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
      val ext = project.extensions.extraProperties
      ext.set(KEY_URL, "http://127.0.0.1:${server.address.port}/bad.jks")
      ext.set(AUTH_USER, "user")
      ext.set(AUTH_PASS, "pass")
      ext.set(KEY_STORE_PASS, "expected-pass")

      assertThrows(GradleException::class.java) {
        project.downloadSigningKey()
      }

      assertThat(project.signingKey.get().asFile.exists()).isFalse()
    } finally {
      server.stop(0)
    }
  }

  @Test
  fun `downloadSigningKey returns cleanly when no signing properties are configured`() {
    val projectDir = tempFolder.newFolder("gradle_proj_no_env")
    val project = ProjectBuilder.builder().withProjectDir(projectDir).build()

    project.downloadSigningKey()

    assertThat(project.signingKey.get().asFile.exists()).isFalse()
  }
}
