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
import android.content.Intent
import android.os.IBinder
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.logsender.ILogSender
import com.itsaky.androidide.logsender.LogSender
import com.itsaky.androidide.logsender.socket.SenderInfoCommand
import com.itsaky.androidide.models.LogLine
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LogReceiverServiceTest {

  private class FakeLogSender(
    private val pkg: String,
    private val senderId: String = UUID.randomUUID().toString(),
    private val processId: Int = 4321,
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

  @Test
  fun testOnBindRejectsNonSelfUidForLogConsumerAndResetsOnUnbind() {
    val controller = Robolectric.buildService(LogReceiverService::class.java).create()
    val service = controller.get()
    service.isLogSenderEnabled = { true }
    service.myUidProvider = { 10000 }

    val consumerIntent = Intent(LogReceiverService.ACTION_CONNECT_LOG_CONSUMER)

    try {
      // Non-self UID is rejected
      service.callingUidProvider = { 10001 }
      assertNull(service.onBind(consumerIntent))

      // Self UID is accepted
      service.callingUidProvider = { 10000 }
      assertNotNull(service.onBind(consumerIntent))

      // Second concurrent consumer bind is rejected while bound
      assertNull(service.onBind(consumerIntent))

      // Unbinding resets isBoundToConsumer so self UID can rebind
      service.onUnbind(consumerIntent)
      assertNotNull(service.onBind(consumerIntent))
    } finally {
      controller.destroy()
    }
  }

  @Test
  fun `onUnbind resets consumer binding state and allows consumer rebind`() {
    val controller = Robolectric.buildService(LogReceiverService::class.java)
    val service = controller.create().get()
    service.isLogSenderEnabled = { true }
    service.myUidProvider = { 10000 }
    service.callingUidProvider = { 10000 }
    try {
      val consumerIntent = Intent(LogReceiverService.ACTION_CONNECT_LOG_CONSUMER)

      val firstBinder = service.onBind(consumerIntent) as? LogReceiverImpl
      assertThat(firstBinder).isNotNull()

      service.setConsumer { /* no-op */ }
      assertThat(firstBinder!!.consumer).isNotNull()

      // While bound, a second consumer bind is rejected
      assertThat(service.onBind(consumerIntent)).isNull()

      // Unbinding resets isBoundToConsumer and clears consumer
      val allowRebind = service.onUnbind(consumerIntent)
      assertThat(allowRebind).isTrue()
      assertThat(firstBinder.consumer).isNull()

      // Subsequent consumer bind succeeds
      val reboundBinder = service.onBind(consumerIntent)
      assertThat(reboundBinder).isSameInstanceAs(firstBinder)
    } finally {
      controller.destroy()
    }
  }

  @Test
  fun testLookupRegistrationAndBindFilteringByEnabledFlagAndAction() {
    val controller = Robolectric.buildService(LogReceiverService::class.java).create()
    val service = controller.get()

    try {
      assertThat(lookupLogService()).isSameInstanceAs(service)

      // Disabled log sender rejects all binds
      service.isLogSenderEnabled = { false }
      assertNull(service.onBind(Intent(LogSender.SERVICE_ACTION)))
      assertNull(service.onBind(Intent(LogReceiverService.ACTION_CONNECT_LOG_CONSUMER)))

      // Enabled log sender rejects unknown or null actions
      service.isLogSenderEnabled = { true }
      assertNull(service.onBind(null))
      assertNull(service.onBind(Intent("com.example.UNKNOWN_ACTION")))

      // Accepts LogSender.SERVICE_ACTION
      assertNotNull(service.onBind(Intent(LogSender.SERVICE_ACTION)))
    } finally {
      controller.destroy()
    }

    assertThat(lookupLogService()).isNull()
  }

  @Test
  fun testClientRegistrationRoutesLogMessagesToConsumerAndDisconnectAllNotifiesSender() {
    val controller = Robolectric.buildService(LogReceiverService::class.java).create()
    val service = controller.get()
    service.isLogSenderEnabled = { true }
    service.myUidProvider = { 10000 }
    service.callingUidProvider = { 10000 }

    val clientPkg = "com.example.logclient"
    shadowOf(service.packageManager).setPackagesForUid(android.os.Binder.getCallingUid(), clientPkg)

    val received = CopyOnWriteArrayList<LogLine>()
    val messageLatch = CountDownLatch(1)

    try {
      // Bind consumer and register callback
      val consumerIntent = Intent(LogReceiverService.ACTION_CONNECT_LOG_CONSUMER)
      val binder = service.onBind(consumerIntent) as LogReceiverImpl
      service.setConsumer { line ->
        received.add(line)
        messageLatch.countDown()
      }

      // Connect a sender via binder and stream a log line over loopback
      val sender = FakeLogSender(clientPkg)
      binder.connect(sender)
      assertThat(sender.startLatch.await(5, TimeUnit.SECONDS)).isTrue()

      val port = sender.startedPort.get()
      val token = sender.receivedToken.get()
      assertThat(port).isGreaterThan(0)
      assertThat(token).isNotEmpty()

      Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
        OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8).apply {
          write(SenderInfoCommand(sender.id, clientPkg, token).toString() + "\n")
          write("12-29 04:00:00.000 4321 4321 I SampleTag routed-log-message\n")
          flush()
        }
        assertThat(messageLatch.await(5, TimeUnit.SECONDS)).isTrue()
      }

      assertThat(received).isNotEmpty()
      assertThat(received.first().formattedTagAndMessage()).contains("routed-log-message")

      // disconnectAll notifies connected senders
      service.disconnectAll()
      assertThat(sender.disconnected.get()).isEqualTo(1)
    } finally {
      controller.destroy()
    }
  }

  @Test
  fun `LogReceiverImpl close disconnects all connected senders`() {
    val receiver =
      LogReceiverImpl(
        packagesForUidProvider = { arrayOf("com.example.connected") },
        callingUidProvider = { 10001 },
      )
    val disconnected = AtomicBoolean(false)
    val connectLatch = CountDownLatch(1)

    val fakeSender =
      object : ILogSender.Stub() {
        private val senderId = UUID.randomUUID().toString()

        override fun ping() {}

        override fun startReader(port: Int, token: String?) {}

        override fun getPid(): Int = 1234

        override fun getPackageName(): String = "com.example.connected"

        override fun getId(): String = senderId

        override fun onDisconnect() {
          disconnected.set(true)
        }
      }

    try {
      receiver.connectionObserver = { params ->
        if (params.totalConnections > 0) {
          connectLatch.countDown()
        }
      }
      receiver.acceptSenders()

      // Wait briefly for MultiLogSenderHandler to bind its ServerSocket
      val deadline = System.currentTimeMillis() + 5000
      while (receiver.getSenderHandlerPort() == -1 && System.currentTimeMillis() < deadline) {
        Thread.sleep(20)
      }

      receiver.connect(fakeSender)
      assertThat(connectLatch.await(5, TimeUnit.SECONDS)).isTrue()

      receiver.close()
      assertThat(disconnected.get()).isTrue()
    } finally {
      receiver.close()
    }
  }
}
