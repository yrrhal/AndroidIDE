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

package com.itsaky.androidide.services.log

import android.app.Application
import android.os.IBinder
import com.itsaky.androidide.logsender.ILogSender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LogReceiverAuthTest {

  private class FakeLogSender(
    private val pkg: String,
    private val senderId: String = UUID.randomUUID().toString(),
    private val processId: Int = 1234
  ) : ILogSender {
    val startedPort = AtomicInteger(-1)
    val receivedToken = AtomicReference<String?>(null)
    val startLatch = CountDownLatch(1)
    val disconnected = AtomicInteger(0)

    override fun asBinder(): IBinder? = null
    override fun ping() {}
    override fun startReader(port: Int, token: String?) {
      startedPort.set(port)
      receivedToken.set(token)
      startLatch.countDown()
    }
    override fun getPid(): Int = processId
    override fun getPackageName(): String = pkg
    override fun getId(): String = senderId
    override fun onDisconnect() {
      disconnected.incrementAndGet()
    }
  }

  private fun awaitPort(receiver: LogReceiverImpl): Int {
    val deadline = System.currentTimeMillis() + 5_000
    while (System.currentTimeMillis() < deadline) {
      val port = receiver.getSenderHandlerPort()
      if (port > 0) {
        return port
      }
      Thread.sleep(20)
    }
    throw AssertionError("LogReceiverImpl did not start server socket in time")
  }

  @Test
  fun testLogSendersRegistryTokenValidationAndReplacement() {
    val registry = LogSendersRegistry()
    val sender1 = FakeLogSender("com.example.app")
    val caching1 = CachingLogSender(sender1, 12345, "token-one", false)
    registry.put(caching1)

    assertTrue(registry.isValidSender(sender1.id, "token-one"))
    assertFalse(registry.isValidSender(sender1.id, "wrong-token"))
    assertFalse(registry.isValidSender(sender1.id, ""))
    assertFalse(registry.isValidSender(UUID.randomUUID().toString(), "token-one"))

    // Replacing same package with new senderId invalidates old senderId and token
    val sender2 = FakeLogSender("com.example.app")
    val caching2 = CachingLogSender(sender2, 12345, "token-two", false)
    registry.put(caching2)

    assertFalse(registry.isValidSender(sender1.id, "token-one"))
    assertFalse(registry.isValidSender(sender1.id, "token-two"))
    assertTrue(registry.isValidSender(sender2.id, "token-two"))

    registry.remove("com.example.app")
    assertFalse(registry.isValidSender(sender2.id, "token-two"))
  }

  @Test
  fun testConnectAndDisconnectEnforceCallingUidOwnership() {
    val uidA = 10100
    val uidB = 10200
    val currentUid = AtomicInteger(uidA)
    val packagesByUid = mapOf(
      uidA to arrayOf("com.example.appA"),
      uidB to arrayOf("com.example.appB")
    )

    val receiver = LogReceiverImpl(
      packagesForUidProvider = { uid -> packagesByUid[uid] },
      callingUidProvider = { currentUid.get() }
    )

    try {
      receiver.acceptSenders()
      awaitPort(receiver)
      receiver.startReaders()

      // Unauthorized UID B tries to connect claiming App A's package -> rejected
      currentUid.set(uidB)
      val spoofedSender = FakeLogSender("com.example.appA")
      receiver.connect(spoofedSender)
      assertFalse(spoofedSender.startLatch.await(300, TimeUnit.MILLISECONDS))
      assertEquals(0, receiver.getRegisteredSenderCount())

      // Authorized UID A connects for App A -> accepted and receives random session token
      currentUid.set(uidA)
      val validSenderA = FakeLogSender("com.example.appA")
      receiver.connect(validSenderA)
      assertTrue(validSenderA.startLatch.await(3, TimeUnit.SECONDS))
      val tokenA = validSenderA.receivedToken.get()
      assertNotNull(tokenA)
      assertTrue("Session token should be at least 32 hex chars", tokenA!!.length >= 32)
      assertTrue(receiver.isValidSenderToken(validSenderA.id, tokenA))
      assertEquals(1, receiver.getRegisteredSenderCount())

      // Unauthorized UID B tries to disconnect App A -> rejected, App A remains registered
      currentUid.set(uidB)
      receiver.disconnect("com.example.appA", validSenderA.id)
      Thread.sleep(200)
      assertEquals(1, receiver.getRegisteredSenderCount())
      assertTrue(receiver.isValidSenderToken(validSenderA.id, tokenA))

      // Authorized UID A tries to disconnect with wrong senderId -> rejected
      currentUid.set(uidA)
      receiver.disconnect("com.example.appA", UUID.randomUUID().toString())
      Thread.sleep(200)
      assertEquals(1, receiver.getRegisteredSenderCount())

      // Authorized UID A disconnects its own package and senderId -> accepted
      val disconnectLatch = CountDownLatch(1)
      receiver.connectionObserver = { params ->
        if (params.totalConnections == 0) {
          disconnectLatch.countDown()
        }
      }
      receiver.disconnect("com.example.appA", validSenderA.id)
      assertTrue(disconnectLatch.await(3, TimeUnit.SECONDS))
      assertEquals(0, receiver.getRegisteredSenderCount())
      assertFalse(receiver.isValidSenderToken(validSenderA.id, tokenA))
    } finally {
      receiver.close()
    }
  }

  @Test
  fun testTokensAreUniquePerSession() {
    val uidA = 10100
    val receiver = LogReceiverImpl(
      packagesForUidProvider = { uid -> if (uid == uidA) arrayOf("com.example.appA") else null },
      callingUidProvider = { uidA }
    )

    try {
      receiver.acceptSenders()
      awaitPort(receiver)
      receiver.startReaders()

      val sender1 = FakeLogSender("com.example.appA")
      receiver.connect(sender1)
      assertTrue(sender1.startLatch.await(3, TimeUnit.SECONDS))

      val sender2 = FakeLogSender("com.example.appA")
      receiver.connect(sender2)
      assertTrue(sender2.startLatch.await(3, TimeUnit.SECONDS))

      assertNotEquals(sender1.receivedToken.get(), sender2.receivedToken.get())
    } finally {
      receiver.close()
    }
  }
}
