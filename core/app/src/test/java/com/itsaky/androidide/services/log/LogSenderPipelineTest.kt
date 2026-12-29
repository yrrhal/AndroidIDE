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

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.logsender.socket.SenderInfoCommand
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test

class LogSenderPipelineTest {

  @Test
  fun `LogSenderHandler exits cleanly on EOF without busy-spinning`() = runBlocking {
    val received = CopyOnWriteArrayList<String>()
    val closedLatch = CountDownLatch(1)

    ServerSocket(0).use { server ->
      val port = server.localPort
      val clientWriter = Socket(InetAddress.getLocalHost(), port)
      val serverSideSocket = server.accept()

      clientWriter.getOutputStream().use { out ->
        out.write("01-01 12:00:00.000 100 100 I TestTag: first-line\n".toByteArray())
        out.flush()
      }
      clientWriter.close()

      val sender = SenderInfoCommand(UUID.randomUUID().toString(), "com.example.eof")
      val handler =
        LogSenderHandler(
          sender = sender,
          socket = serverSideSocket,
          consumer = { line -> received.add(line.toString()) },
          onClose = { closedLatch.countDown() },
        )

      // Must complete quickly on EOF rather than spinning forever
      withTimeout(3000) { handler.startAsync() }

      assertThat(closedLatch.await(2, TimeUnit.SECONDS)).isTrue()
      assertThat(received).hasSize(1)
      assertThat(received[0]).contains("first-line")
    }
  }

  @Test
  fun `MultiLogSenderHandler preserves initial log bytes and handles concurrent clients`() {
    val received = CopyOnWriteArrayList<String>()
    val expectedLinesLatch = CountDownLatch(3)

    val multiHandler =
      MultiLogSenderHandler(
        consumer = { line ->
          received.add(line.toString())
          expectedLinesLatch.countDown()
        },
        authenticator = { _, _ -> true },
      )

    try {
      multiHandler.start()

      // Wait for server socket port to be bound
      val deadline = System.currentTimeMillis() + 5000
      while (multiHandler.getPort() == -1 && System.currentTimeMillis() < deadline) {
        Thread.sleep(20)
      }
      val port = multiHandler.getPort()
      assertThat(port).isGreaterThan(0)

      val id1 = UUID.randomUUID().toString()
      val id2 = UUID.randomUUID().toString()

      // Client 1 sends handshake AND initial log line in the exact same write/packet
      // and stays open while Client 2 connects and streams concurrently.
      Socket(InetAddress.getLoopbackAddress(), port).use { client1 ->
        val out1 = OutputStreamWriter(client1.getOutputStream())
        out1.write(
          "${SenderInfoCommand(id1, "com.example.app1")}\n01-01 12:00:00.001 101 101 I App1: initial-from-app1\n"
        )
        out1.flush()

        Socket(InetAddress.getLoopbackAddress(), port).use { client2 ->
          val out2 = OutputStreamWriter(client2.getOutputStream())
          out2.write(
            "${SenderInfoCommand(id2, "com.example.app2")}\n01-01 12:00:00.002 102 102 I App2: initial-from-app2\n"
          )
          out2.flush()

          // Client 1 sends another line while client 2 is still connected
          out1.write("01-01 12:00:00.003 101 101 I App1: second-from-app1\n")
          out1.flush()

          assertThat(expectedLinesLatch.await(5, TimeUnit.SECONDS)).isTrue()
        }
      }

      assertThat(received.any { it.contains("initial-from-app1") }).isTrue()
      assertThat(received.any { it.contains("initial-from-app2") }).isTrue()
      assertThat(received.any { it.contains("second-from-app1") }).isTrue()
    } finally {
      multiHandler.close()
    }
  }
}
