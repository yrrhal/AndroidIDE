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
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Looper
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class ApkInstallerTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private lateinit var context: Context
  private lateinit var packageManager: PackageManager
  private lateinit var packageInstaller: PackageInstaller
  private lateinit var session: PackageInstaller.Session
  private lateinit var intentSender: IntentSender

  @Before
  fun setUp() {
    context = mockk(relaxed = true)
    packageManager = mockk(relaxed = true)
    packageInstaller = mockk(relaxed = true)
    session = mockk(relaxed = true)
    intentSender = mockk(relaxed = true)

    every { context.packageManager } returns packageManager
    every { packageManager.packageInstaller } returns packageInstaller
    every { context.getString(any()) } returns "Installation failed"
    every { packageInstaller.createSession(any()) } returns 101
    every { packageInstaller.openSession(101) } returns session
  }

  @Test
  fun `installApk rejects non-existent or non-apk files without creating session`() {
    val missingFile = File(tempFolder.root, "missing.apk")
    val callback = TrackingSessionCallback()

    ApkInstaller.installApk(context, intentSender, missingFile, callback)

    verify(exactly = 0) { packageInstaller.registerSessionCallback(any()) }
    verify(exactly = 0) { packageInstaller.createSession(any()) }
    assertThat(callback.destroyed).isTrue()
  }

  @Test
  fun `installApk abandons session and unregisters callback when addToSession fails on write`() {
    val apkFile = tempFolder.newFile("broken.apk").apply {
      writeBytes(byteArrayOf(1, 2, 3, 4))
    }
    every { session.openWrite(any(), any(), any()) } throws IOException("Disk full")

    val latch = CountDownLatch(1)
    every { session.abandon() } answers { latch.countDown() }

    val callback = TrackingSessionCallback()
    ApkInstaller.installApk(context, intentSender, apkFile, callback)

    awaitMainLooper { latch.count == 0L }

    verify(exactly = 1) { session.abandon() }
    verify(exactly = 1) { packageInstaller.unregisterSessionCallback(callback) }
    verify(exactly = 0) { session.commit(any()) }
    assertThat(callback.destroyed).isTrue()
  }

  @Test
  fun `installApk abandons session and unregisters callback when APK file is empty`() {
    val emptyApk = tempFolder.newFile("empty.apk")
    val latch = CountDownLatch(1)
    every { session.abandon() } answers { latch.countDown() }

    val callback = TrackingSessionCallback()
    ApkInstaller.installApk(context, intentSender, emptyApk, callback)

    awaitMainLooper { latch.count == 0L }

    verify(exactly = 1) { session.abandon() }
    verify(exactly = 1) { packageInstaller.unregisterSessionCallback(callback) }
    verify(exactly = 0) { session.commit(any()) }
    assertThat(callback.destroyed).isTrue()
  }

  @Test
  fun `installApk abandons session and unregisters callback when commit throws`() {
    val apkFile = tempFolder.newFile("commit-fail.apk").apply {
      writeBytes(byteArrayOf(5, 6, 7, 8))
    }
    val outStream = ByteArrayOutputStream()
    every { session.openWrite(any(), any(), any()) } returns outStream
    every { session.commit(intentSender) } throws SecurityException("Commit denied")

    val latch = CountDownLatch(1)
    every { session.abandon() } answers { latch.countDown() }

    val callback = TrackingSessionCallback()
    ApkInstaller.installApk(context, intentSender, apkFile, callback)

    awaitMainLooper { latch.count == 0L }

    verify(exactly = 1) { session.commit(intentSender) }
    verify(exactly = 1) { session.abandon() }
    verify(exactly = 1) { packageInstaller.unregisterSessionCallback(callback) }
    assertThat(callback.destroyed).isTrue()
  }

  @Test
  fun `installApk unregisters callback and abandons sessionId when openSession throws`() {
    val apkFile = tempFolder.newFile("open-fail.apk").apply {
      writeBytes(byteArrayOf(1, 2, 3))
    }
    every { packageInstaller.openSession(101) } throws IOException("Cannot open session")

    val callback = TrackingSessionCallback()
    ApkInstaller.installApk(context, intentSender, apkFile, callback)

    verify(exactly = 1) { packageInstaller.abandonSession(101) }
    verify(exactly = 1) { packageInstaller.unregisterSessionCallback(callback) }
    assertThat(callback.destroyed).isTrue()
  }

  @Test
  fun `installApk writes APK and commits session on success`() {
    val payload = byteArrayOf(10, 20, 30, 40)
    val apkFile = tempFolder.newFile("valid.apk").apply {
      writeBytes(payload)
    }
    val outStream = ByteArrayOutputStream()
    every { session.openWrite(apkFile.name, 0L, payload.size.toLong()) } returns outStream

    val latch = CountDownLatch(1)
    every { session.commit(intentSender) } answers { latch.countDown() }

    val callback = TrackingSessionCallback()
    ApkInstaller.installApk(context, intentSender, apkFile, callback)

    awaitMainLooper { latch.count == 0L }

    assertThat(outStream.toByteArray()).isEqualTo(payload)
    verify(exactly = 1) { session.fsync(outStream) }
    verify(exactly = 1) { session.commit(intentSender) }
    verify(exactly = 0) { session.abandon() }
    verify(exactly = 0) { packageInstaller.unregisterSessionCallback(callback) }
    assertThat(callback.destroyed).isFalse()
  }

  private fun awaitMainLooper(condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (!condition() && System.nanoTime() < deadline) {
      shadowOf(Looper.getMainLooper()).idle()
      Thread.sleep(10)
    }
    shadowOf(Looper.getMainLooper()).idle()
    assertThat(condition()).isTrue()
  }

  private class TrackingSessionCallback : SingleSessionCallback() {
    var destroyed = false

    override fun destroy() {
      destroyed = true
    }
  }
}
