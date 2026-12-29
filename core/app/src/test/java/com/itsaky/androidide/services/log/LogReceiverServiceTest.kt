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
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.logsender.ILogSender
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LogReceiverServiceTest {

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
  fun `LogReceiverImpl close disconnects all connected senders`() {
    val receiver = LogReceiverImpl(
      packagesForUidProvider = { arrayOf("com.example.connected") },
      callingUidProvider = { 10001 }
    )
    val disconnected = AtomicBoolean(false)
    val connectLatch = CountDownLatch(1)

    val fakeSender = object : ILogSender.Stub() {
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
