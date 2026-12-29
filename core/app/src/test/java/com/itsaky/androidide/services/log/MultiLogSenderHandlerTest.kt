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

import com.itsaky.androidide.logsender.socket.SenderInfoCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MultiLogSenderHandlerTest {

  private fun awaitPort(handler: MultiLogSenderHandler): Int {
    val deadline = System.currentTimeMillis() + 5_000
    while (System.currentTimeMillis() < deadline) {
      val port = handler.getPort()
      if (port > 0) {
        return port
      }
      Thread.sleep(20)
    }
    throw AssertionError("MultiLogSenderHandler did not bind a port in time")
  }

  @Test
  fun testBindsStrictlyToLoopbackAndRejectsUnauthenticatedClients() {
    val received = CopyOnWriteArrayList<String>()
    val validId = UUID.randomUUID().toString()
    val validToken = "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4"
    val latch = CountDownLatch(1)

    val handler = MultiLogSenderHandler(
      consumer = { line ->
        received.add(line.toString())
        latch.countDown()
      },
      authenticator = { id, token -> id == validId && token == validToken },
      handshakeTimeoutMs = 300
    )

    try {
      handler.start()
      val port = awaitPort(handler)

      val bindAddress = handler.getBindAddress()
      assertNotNull(bindAddress)
      assertTrue("ServerSocket must bind to loopback address", bindAddress!!.isLoopbackAddress)

      // 1. Slow client that never sends handshake should time out and not block the accept loop
      val slowSocket = Socket(InetAddress.getLoopbackAddress(), port)

      // 2. Malformed input client (empty line, missing slash, 2-segment command)
      Socket(InetAddress.getLoopbackAddress(), port).use { bad ->
        OutputStreamWriter(bad.getOutputStream(), StandardCharsets.UTF_8).apply {
          write("/sender:${UUID.randomUUID()}\n")
          flush()
        }
        // Server should close the socket cleanly
        assertEquals(-1, bad.getInputStream().read())
      }

      // 3. Unauthenticated client (wrong token)
      Socket(InetAddress.getLoopbackAddress(), port).use { unauth ->
        val cmd = SenderInfoCommand(validId, "com.example.app", "wrong-token")
        OutputStreamWriter(unauth.getOutputStream(), StandardCharsets.UTF_8).apply {
          write(cmd.toString() + "\n")
          write("12-29 03:50:00.000 100 100 D FakeTag injected-log\n")
          flush()
        }
        assertEquals(-1, unauth.getInputStream().read())
      }

      // 4. Valid authenticated client succeeds while slowSocket is still open/timing out
      Socket(InetAddress.getLoopbackAddress(), port).use { valid ->
        val cmd = SenderInfoCommand(validId, "com.example.app", validToken)
        OutputStreamWriter(valid.getOutputStream(), StandardCharsets.UTF_8).apply {
          write(cmd.toString() + "\n")
          write("12-29 03:50:01.000 200 200 I AuthTag authentic-message\n")
          flush()
        }
        assertTrue("Authenticated log line should be received", latch.await(3, TimeUnit.SECONDS))
      }

      // Verify slowSocket is closed by server after handshake timeout
      slowSocket.soTimeout = 2_000
      assertEquals(-1, slowSocket.getInputStream().read())
      slowSocket.close()

      assertEquals(1, received.size)
      assertTrue(received[0].contains("authentic-message"))
      assertTrue(handler.isAlive())
    } finally {
      handler.close()
    }
  }

  @Test
  fun testConcurrentClientsStreamSimultaneouslyAndCloseCleanlyOnEof() {
    val id1 = UUID.randomUUID().toString()
    val id2 = UUID.randomUUID().toString()
    val token1 = "11111111111111111111111111111111"
    val token2 = "22222222222222222222222222222222"
    val validTokens = mapOf(id1 to token1, id2 to token2)

    val received = CopyOnWriteArrayList<String>()
    val latch = CountDownLatch(2)

    val handler = MultiLogSenderHandler(
      consumer = { line ->
        received.add(line.toString())
        latch.countDown()
      },
      authenticator = { id, token -> validTokens[id] == token },
      handshakeTimeoutMs = 1_000
    )

    try {
      handler.start()
      val port = awaitPort(handler)

      val client1 = Socket(InetAddress.getLoopbackAddress(), port)
      val client2 = Socket(InetAddress.getLoopbackAddress(), port)

      val writer1 = OutputStreamWriter(client1.getOutputStream(), StandardCharsets.UTF_8)
      val writer2 = OutputStreamWriter(client2.getOutputStream(), StandardCharsets.UTF_8)

      // Both clients connect and authenticate before sending log lines
      writer1.write(SenderInfoCommand(id1, "com.example.one", token1).toString() + "\n")
      writer1.flush()

      writer2.write(SenderInfoCommand(id2, "com.example.two", token2).toString() + "\n")
      writer2.flush()

      // Client 2 sends first while Client 1 is still connected and idle (proves accept loop isn't blocked)
      writer2.write("12-29 03:51:00.000 101 101 D TagTwo from-client-2\n")
      writer2.flush()

      writer1.write("12-29 03:51:01.000 102 102 D TagOne from-client-1\n")
      writer1.flush()

      assertTrue("Both concurrent clients should deliver logs", latch.await(3, TimeUnit.SECONDS))

      // Closing both clients sends EOF; handlers should exit cleanly without spinning
      client1.close()
      client2.close()

      assertEquals(2, received.size)
      assertTrue(received.any { it.contains("from-client-1") })
      assertTrue(received.any { it.contains("from-client-2") })
    } finally {
      handler.close()
    }
  }
}
