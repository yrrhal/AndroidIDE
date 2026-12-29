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
import com.itsaky.androidide.logsender.socket.SocketCommandParser
import com.itsaky.androidide.models.LogLine
import com.itsaky.androidide.tasks.cancelIfActive
import java.lang.Thread.currentThread
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * Handles clients that connect to the log receiver.
 *
 * @author Akash Yadav
 */
class MultiLogSenderHandler(
  consumer: ((LogLine) -> Unit)? = null,
  private val authenticator: (senderId: String, token: String) -> Boolean = { _, _ -> false },
  private val handshakeTimeoutMs: Int = DEFAULT_HANDSHAKE_TIMEOUT_MS,
) : AutoCloseable {

  private val clients = ConcurrentHashMap<String, LogSenderHandler>()
  private val port = AtomicInteger(-1)
  private var isAlive = AtomicBoolean(false)
  @Volatile private var serverSocket: ServerSocket? = null

  private var logHandlerScope =
    CoroutineScope(Dispatchers.IO + CoroutineName("MultiLogSenderHandler"))

  internal var consumer: ((LogLine) -> Unit)? = consumer
    set(value) {
      field = value
      clients.forEach { (_, client) -> client.consumer = value }
    }

  companion object {
    private val log = LoggerFactory.getLogger(MultiLogSenderHandler::class.java)
    internal const val DEFAULT_HANDSHAKE_TIMEOUT_MS = 5_000
    private const val SERVER_BACKLOG = 50
  }

  fun getPort(): Int {
    return port.get()
  }

  internal fun getBindAddress(): InetAddress? {
    return serverSocket?.inetAddress
  }

  private suspend fun startAsync() =
    withContext(Dispatchers.IO) {
      val job = coroutineContext[Job]
      val server =
        try {
          ServerSocket(0, SERVER_BACKLOG, InetAddress.getLoopbackAddress())
        } catch (err: Exception) {
          log.error("Failed to start log receiver socket", err)
          return@withContext
        }

      serverSocket = server

      try {
        port.set(server.localPort)
        log.info("Starting log receiver server socket at port {}", getPort())

        while (job?.isCancelled != true && isAlive.get()) {
          val clientSocket =
            try {
              server.accept()
            } catch (err: SocketException) {
              if (!isAlive.get() || job?.isCancelled == true) {
                break
              }
              log.warn("Error accepting log sender client connection", err)
              continue
            }

          logHandlerScope.launch { handleClient(clientSocket) }
        }
      } catch (interrupt: InterruptedException) {
        log.warn("MultiLogSenderHandler thread has been interrupted")
        currentThread().interrupt()
      } catch (err: CancellationException) {
        throw err
      } catch (err: Throwable) {
        if (isAlive.get()) {
          log.error("An error occurred while accept log client connections", err)
        }
      } finally {
        serverSocket = null
        this@MultiLogSenderHandler.close()
        try {
          server.close()
        } catch (e: Exception) {
          log.warn("Failed to close server socket", e)
        }
      }
    }

  private suspend fun handleClient(clientSocket: Socket) {
    var accepted = false
    try {
      clientSocket.soTimeout = handshakeTimeoutMs
      val reader = clientSocket.getInputStream().bufferedReader()
      val senderInfoLine = reader.readLine()
      val command = SocketCommandParser.parse(senderInfoLine)
      if (command == null || command !is SenderInfoCommand) {
        log.error("Cannot accept log sender client. A sender must send the /sender command first.")
        return
      }

      if (!authenticator(command.senderId, command.token)) {
        log.warn("Rejecting unauthenticated log sender client: {}", command.senderId)
        return
      }

      // Clear handshake timeout for ongoing log streaming
      clientSocket.soTimeout = 0

      lateinit var handler: LogSenderHandler
      handler =
        LogSenderHandler(
          sender = command,
          socket = clientSocket,
          consumer = consumer,
          onClose = { senderId -> clients.remove(senderId, handler) },
          reader = reader,
        )

      log.info("A log sender has been connected")

      clients.put(command.senderId, handler)?.closeAndLogError()
      accepted = true
      handler.startAsync()
    } catch (err: CancellationException) {
      throw err
    } catch (err: Throwable) {
      log.warn("Failed to handle log sender client connection", err)
    } finally {
      if (!accepted) {
        try {
          clientSocket.close()
        } catch (e: Exception) {
          log.warn("Failed to close rejected client socket", e)
        }
      }
    }
  }

  internal fun removeClient(senderId: String) {
    clients.remove(senderId)?.closeAndLogError()
  }

  private fun removeAllClients() {
    this.clients.forEach { (_, handler) -> handler.closeAndLogError() }

    this.clients.clear()
  }

  fun start() {
    isAlive.set(true)
    logHandlerScope.launch { startAsync() }
  }

  fun isAlive() = isAlive.get()

  override fun close() {
    this.isAlive.set(false)
    try {
      this.serverSocket?.close()
    } catch (e: Exception) {
      log.warn("Failed to close server socket", e)
    }
    this.removeAllClients()
    this.consumer = null
    this.logHandlerScope.cancelIfActive()
  }

  private fun LogSenderHandler.closeAndLogError() {
    try {
      close()
    } catch (e: Exception) {
      log.warn("Failed to close", e)
    }
  }
}
