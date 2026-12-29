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

package com.itsaky.androidide.debugger

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.debugger.jdwp.JdwpClient
import com.itsaky.androidide.debugger.jdwp.JdwpConstants
import com.itsaky.androidide.debugger.jdwp.JdwpDebugSession
import com.itsaky.androidide.debugger.jdwp.JdwpIdSizes
import com.itsaky.androidide.debugger.jdwp.JdwpPacket
import com.itsaky.androidide.debugger.jdwp.JdwpReader
import com.itsaky.androidide.debugger.jdwp.JdwpWriter
import com.itsaky.androidide.debugger.model.Breakpoint
import com.itsaky.androidide.debugger.model.DebugSessionState
import com.itsaky.androidide.debugger.model.JdwpLocation
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class JdwpClientAndSessionTest {

  private lateinit var mockServer: MockJdwpServer

  @Before
  fun setUp() {
    mockServer = MockJdwpServer()
    mockServer.start()
  }

  @After
  fun tearDown() {
    mockServer.stop()
  }

  @Test
  fun `end to end breakpoint hit, inspection, object expansion, stepping, and clean detach`() {
    val verifiedEvents = CopyOnWriteArrayList<Triple<String, Int, Boolean>>()
    val client = JdwpClient(host = "127.0.0.1", port = mockServer.port, commandTimeoutMs = 5_000)
    val session = JdwpDebugSession(
      client = client,
      targetPackage = "com.example.demo",
      targetPid = 4242,
      sourceFileResolver = { _, sourceFile ->
        if (sourceFile == "MainActivity.kt") "/project/app/src/main/java/com/example/demo/MainActivity.kt" else null
      },
      onBreakpointVerificationChanged = { file, line, verified ->
        verifiedEvents.add(Triple(file, line, verified))
      }
    )

    val bp = Breakpoint(
      filePath = "/project/app/src/main/java/com/example/demo/MainActivity.kt",
      lineNumber = 42,
      className = "com.example.demo.MainActivity",
      enabled = true
    )

    session.start(initialBreakpoints = listOf(bp), resumeOnAttach = true)

    assertThat(session.snapshot.value.state).isEqualTo(DebugSessionState.RUNNING)
    assertThat(verifiedEvents).contains(Triple(bp.filePath, 42, true))
    assertThat(mockServer.breakpointSetCount.get()).isEqualTo(1)

    // Simulate ART hitting the breakpoint at line 42
    mockServer.sendBreakpointEvent(
      requestId = 1,
      threadId = MockJdwpServer.MAIN_THREAD_ID,
      location = JdwpLocation(
        JdwpConstants.TYPE_TAG_CLASS,
        MockJdwpServer.MAIN_ACTIVITY_CLASS_ID,
        MockJdwpServer.ON_CREATE_METHOD_ID,
        10L
      )
    )

    // Wait for session snapshot to transition to PAUSED
    waitUntil(3_000) { session.snapshot.value.state == DebugSessionState.PAUSED }

    val pausedSnap = session.snapshot.value
    assertThat(pausedSnap.state).isEqualTo(DebugSessionState.PAUSED)
    assertThat(pausedSnap.pausedFilePath).isEqualTo("/project/app/src/main/java/com/example/demo/MainActivity.kt")
    assertThat(pausedSnap.pausedLineNumber).isEqualTo(42)

    assertThat(pausedSnap.threads).hasSize(2)
    assertThat(pausedSnap.threads.first().name).isEqualTo("main")

    assertThat(pausedSnap.frames).hasSize(1)
    assertThat(pausedSnap.frames.first().className).isEqualTo("com.example.demo.MainActivity")
    assertThat(pausedSnap.frames.first().methodName).isEqualTo("onCreate")
    assertThat(pausedSnap.frames.first().lineNumber).isEqualTo(42)

    // Local variables: `this`, `count`, `greeting`, `user`
    val varsByName = pausedSnap.variables.associateBy { it.name }
    assertThat(varsByName.keys).containsAtLeast("this", "count", "greeting", "user")
    assertThat(varsByName["count"]!!.value).isEqualTo("42")
    assertThat(varsByName["greeting"]!!.value).isEqualTo("\"hello\"")
    assertThat(varsByName["user"]!!.isExpandable).isTrue()

    // Expand `user` object fields
    val userFields = session.expandVariable(varsByName["user"]!!)
    val fieldsByName = userFields.associateBy { it.name }
    assertThat(fieldsByName["name"]?.value).isEqualTo("\"Alice\"")
    assertThat(fieldsByName["age"]?.value).isEqualTo("30")
    assertThat(fieldsByName["name"]?.depth).isEqualTo(1)

    // Step Over, Step Into, Step Out
    session.stepOver()
    assertThat(mockServer.stepDepths).contains(JdwpConstants.STEP_DEPTH_OVER)

    // Simulate single-step completion at line 43
    mockServer.sendSingleStepEvent(
      requestId = 2,
      threadId = MockJdwpServer.MAIN_THREAD_ID,
      location = JdwpLocation(
        JdwpConstants.TYPE_TAG_CLASS,
        MockJdwpServer.MAIN_ACTIVITY_CLASS_ID,
        MockJdwpServer.ON_CREATE_METHOD_ID,
        14L
      )
    )
    waitUntil(3_000) {
      session.snapshot.value.state == DebugSessionState.PAUSED &&
        session.snapshot.value.pausedLineNumber == 43
    }
    assertThat(session.snapshot.value.pausedLineNumber).isEqualTo(43)

    session.stepInto()
    assertThat(mockServer.stepDepths).contains(JdwpConstants.STEP_DEPTH_INTO)

    session.resume()
    assertThat(session.snapshot.value.state).isEqualTo(DebugSessionState.RUNNING)

    session.pause()
    assertThat(session.snapshot.value.state).isEqualTo(DebugSessionState.PAUSED)

    // Cleanly detach
    session.close()
    assertThat(session.snapshot.value.state).isEqualTo(DebugSessionState.DISCONNECTED)
    assertThat(mockServer.disposed.get()).isTrue()
  }

  private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
      if (condition()) return
      Thread.sleep(20)
    }
  }

  /**
   * Minimal in-process JDWP wire-protocol server for deterministic unit testing.
   */
  private class MockJdwpServer {
    companion object {
      const val MAIN_ACTIVITY_CLASS_ID = 100L
      const val USER_CLASS_ID = 101L
      const val ON_CREATE_METHOD_ID = 200L
      const val MAIN_THREAD_ID = 300L
      const val WORKER_THREAD_ID = 301L
      const val TOP_FRAME_ID = 400L
      const val THIS_OBJECT_ID = 500L
      const val GREETING_STRING_ID = 501L
      const val USER_OBJECT_ID = 502L
      const val ALICE_STRING_ID = 503L
      const val USER_FIELD_NAME_ID = 601L
      const val USER_FIELD_AGE_ID = 602L
    }

    private val idSizes = JdwpIdSizes(8, 8, 8, 8, 8)
    private val serverSocket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val port: Int = serverSocket.localPort

    private val running = AtomicBoolean(false)
    private var serverThread: Thread? = null
    private var clientSocket: Socket? = null
    private var clientOut: OutputStream? = null
    private val nextRequestId = AtomicInteger(1)
    private val writeLock = Any()

    val breakpointSetCount = AtomicInteger(0)
    val stepDepths = CopyOnWriteArrayList<Int>()
    val disposed = AtomicBoolean(false)

    fun start() {
      running.set(true)
      serverThread = Thread({
        try {
          val sock = serverSocket.accept()
          clientSocket = sock
          val inp = BufferedInputStream(sock.getInputStream())
          val out = BufferedOutputStream(sock.getOutputStream())
          clientOut = out

          val handshake = ByteArray(JdwpConstants.HANDSHAKE.size)
          var read = 0
          while (read < handshake.size) {
            val n = inp.read(handshake, read, handshake.size - read)
            if (n < 0) return@Thread
            read += n
          }
          synchronized(writeLock) {
            out.write(JdwpConstants.HANDSHAKE)
            out.flush()
          }

          while (running.get() && !sock.isClosed) {
            val pkt = JdwpPacket.readFrom(inp)
            val reply = handleCommand(pkt)
            synchronized(writeLock) {
              reply.writeTo(out)
            }
          }
        } catch (_: Throwable) {
        }
      }, "MockJdwpServer").apply {
        isDaemon = true
        start()
      }
    }

    fun sendBreakpointEvent(requestId: Int, threadId: Long, location: JdwpLocation) {
      val writer = JdwpWriter(idSizes).apply {
        writeByte(JdwpConstants.SUSPEND_ALL)
        writeInt(1)
        writeByte(JdwpConstants.EVENT_BREAKPOINT)
        writeInt(requestId)
        writeObjectId(threadId)
        writeLocation(location)
      }
      val pkt = JdwpPacket.command(
        id = 9000 + requestId,
        commandSet = JdwpConstants.SET_EVENT,
        command = JdwpConstants.CMD_EVENT_COMPOSITE,
        data = writer.toByteArray()
      )
      synchronized(writeLock) {
        clientOut?.let { pkt.writeTo(it) }
      }
    }

    fun sendSingleStepEvent(requestId: Int, threadId: Long, location: JdwpLocation) {
      val writer = JdwpWriter(idSizes).apply {
        writeByte(JdwpConstants.SUSPEND_ALL)
        writeInt(1)
        writeByte(JdwpConstants.EVENT_SINGLE_STEP)
        writeInt(requestId)
        writeObjectId(threadId)
        writeLocation(location)
      }
      val pkt = JdwpPacket.command(
        id = 9500 + requestId,
        commandSet = JdwpConstants.SET_EVENT,
        command = JdwpConstants.CMD_EVENT_COMPOSITE,
        data = writer.toByteArray()
      )
      synchronized(writeLock) {
        clientOut?.let { pkt.writeTo(it) }
      }
    }

    private fun handleCommand(pkt: JdwpPacket): JdwpPacket {
      val reader = JdwpReader(pkt.data, idSizes)
      val writer = JdwpWriter(idSizes)

      when (pkt.commandSet) {
        JdwpConstants.SET_VIRTUAL_MACHINE -> when (pkt.command) {
          JdwpConstants.CMD_VM_ID_SIZES -> {
            repeat(5) { writer.writeInt(8) }
          }
          JdwpConstants.CMD_VM_CLASSES_BY_SIGNATURE -> {
            val sig = reader.readString()
            if (sig == "Lcom/example/demo/MainActivity;") {
              writer.writeInt(1)
              writer.writeByte(JdwpConstants.TYPE_TAG_CLASS)
              writer.writeReferenceTypeId(MAIN_ACTIVITY_CLASS_ID)
              writer.writeInt(7)
            } else {
              writer.writeInt(0)
            }
          }
          JdwpConstants.CMD_VM_ALL_THREADS -> {
            writer.writeInt(2)
            writer.writeObjectId(MAIN_THREAD_ID)
            writer.writeObjectId(WORKER_THREAD_ID)
          }
          JdwpConstants.CMD_VM_DISPOSE -> {
            disposed.set(true)
          }
          JdwpConstants.CMD_VM_SUSPEND, JdwpConstants.CMD_VM_RESUME -> Unit
        }

        JdwpConstants.SET_REFERENCE_TYPE -> when (pkt.command) {
          JdwpConstants.CMD_RT_SIGNATURE -> {
            val id = reader.readReferenceTypeId()
            val sig = if (id == USER_CLASS_ID) "Lcom/example/demo/User;" else "Lcom/example/demo/MainActivity;"
            writer.writeString(sig)
          }
          JdwpConstants.CMD_RT_SOURCE_FILE -> {
            val id = reader.readReferenceTypeId()
            writer.writeString(if (id == USER_CLASS_ID) "User.kt" else "MainActivity.kt")
          }
          JdwpConstants.CMD_RT_METHODS -> {
            writer.writeInt(1)
            writer.writeMethodId(ON_CREATE_METHOD_ID)
            writer.writeString("onCreate")
            writer.writeString("(Landroid/os/Bundle;)V")
            writer.writeInt(1)
          }
          JdwpConstants.CMD_RT_FIELDS -> {
            writer.writeInt(2)
            writer.writeFieldId(USER_FIELD_NAME_ID)
            writer.writeString("name")
            writer.writeString("Ljava/lang/String;")
            writer.writeInt(2)
            writer.writeFieldId(USER_FIELD_AGE_ID)
            writer.writeString("age")
            writer.writeString("I")
            writer.writeInt(2)
          }
        }

        JdwpConstants.SET_METHOD -> when (pkt.command) {
          JdwpConstants.CMD_METHOD_LINE_TABLE -> {
            writer.writeLong(0L)
            writer.writeLong(20L)
            writer.writeInt(2)
            writer.writeLong(10L)
            writer.writeInt(42)
            writer.writeLong(14L)
            writer.writeInt(43)
          }
          JdwpConstants.CMD_METHOD_VARIABLE_TABLE -> {
            writer.writeInt(1)
            writer.writeInt(3)
            // count: int
            writer.writeLong(0L); writer.writeString("count"); writer.writeString("I"); writer.writeInt(20); writer.writeInt(1)
            // greeting: String
            writer.writeLong(0L); writer.writeString("greeting"); writer.writeString("Ljava/lang/String;"); writer.writeInt(20); writer.writeInt(2)
            // user: User
            writer.writeLong(0L); writer.writeString("user"); writer.writeString("Lcom/example/demo/User;"); writer.writeInt(20); writer.writeInt(3)
          }
        }

        JdwpConstants.SET_THREAD_REFERENCE -> when (pkt.command) {
          JdwpConstants.CMD_TR_NAME -> {
            val tid = reader.readObjectId()
            writer.writeString(if (tid == MAIN_THREAD_ID) "main" else "worker-1")
          }
          JdwpConstants.CMD_TR_STATUS -> {
            writer.writeInt(1) // RUNNING
            writer.writeInt(1) // SUSPENDED
          }
          JdwpConstants.CMD_TR_FRAMES -> {
            writer.writeInt(1)
            writer.writeFrameId(TOP_FRAME_ID)
            writer.writeLocation(
              JdwpLocation(
                JdwpConstants.TYPE_TAG_CLASS,
                MAIN_ACTIVITY_CLASS_ID,
                ON_CREATE_METHOD_ID,
                if (stepDepths.isEmpty()) 10L else 14L
              )
            )
          }
        }

        JdwpConstants.SET_STACK_FRAME -> when (pkt.command) {
          JdwpConstants.CMD_SF_THIS_OBJECT -> {
            writer.writeByte(JdwpConstants.TAG_OBJECT)
            writer.writeObjectId(THIS_OBJECT_ID)
          }
          JdwpConstants.CMD_SF_GET_VALUES -> {
            writer.writeInt(3)
            writer.writeByte(JdwpConstants.TAG_INT); writer.writeInt(42)
            writer.writeByte(JdwpConstants.TAG_STRING); writer.writeObjectId(GREETING_STRING_ID)
            writer.writeByte(JdwpConstants.TAG_OBJECT); writer.writeObjectId(USER_OBJECT_ID)
          }
        }

        JdwpConstants.SET_OBJECT_REFERENCE -> when (pkt.command) {
          JdwpConstants.CMD_OR_REFERENCE_TYPE -> {
            val objId = reader.readObjectId()
            writer.writeByte(JdwpConstants.TYPE_TAG_CLASS)
            writer.writeReferenceTypeId(if (objId == USER_OBJECT_ID) USER_CLASS_ID else MAIN_ACTIVITY_CLASS_ID)
          }
          JdwpConstants.CMD_OR_GET_VALUES -> {
            writer.writeInt(2)
            writer.writeByte(JdwpConstants.TAG_STRING); writer.writeObjectId(ALICE_STRING_ID)
            writer.writeByte(JdwpConstants.TAG_INT); writer.writeInt(30)
          }
        }

        JdwpConstants.SET_STRING_REFERENCE -> when (pkt.command) {
          JdwpConstants.CMD_SR_VALUE -> {
            val strId = reader.readObjectId()
            writer.writeString(if (strId == ALICE_STRING_ID) "Alice" else "hello")
          }
        }

        JdwpConstants.SET_EVENT_REQUEST -> when (pkt.command) {
          JdwpConstants.CMD_ER_SET -> {
            val eventKind = reader.readByte()
            /* suspendPolicy = */ reader.readByte()
            val modCount = reader.readInt()
            if (eventKind == JdwpConstants.EVENT_BREAKPOINT) {
              breakpointSetCount.incrementAndGet()
            } else if (eventKind == JdwpConstants.EVENT_SINGLE_STEP && modCount > 0) {
              val modKind = reader.readByte()
              if (modKind == JdwpConstants.MOD_STEP) {
                reader.readObjectId() // threadId
                reader.readInt() // size
                val depth = reader.readInt()
                stepDepths.add(depth)
              }
            }
            writer.writeInt(nextRequestId.getAndIncrement())
          }
          JdwpConstants.CMD_ER_CLEAR -> Unit
        }
      }

      return JdwpPacket.reply(pkt.id, JdwpConstants.ERROR_NONE, writer.toByteArray())
    }

    fun stop() {
      running.set(false)
      runCatching { clientSocket?.close() }
      runCatching { serverSocket.close() }
    }
  }
}
