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

package com.itsaky.androidide.debugger.jdwp

import com.itsaky.androidide.debugger.model.JdwpLocation
import org.slf4j.LoggerFactory
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class JdwpClassInfo(val refTypeTag: Byte, val typeId: Long, val status: Int)
data class JdwpMethodInfo(val methodId: Long, val name: String, val signature: String, val modBits: Int)
data class JdwpFieldInfo(val fieldId: Long, val name: String, val signature: String, val modBits: Int)
data class JdwpLineEntry(val codeIndex: Long, val lineNumber: Int)
data class JdwpLocalVarInfo(
  val codeIndex: Long,
  val name: String,
  val signature: String,
  val length: Int,
  val slot: Int
)
data class JdwpFrameInfo(val frameId: Long, val location: JdwpLocation)
data class JdwpThreadStatus(val threadStatus: Int, val suspendStatus: Int)

sealed class JdwpEvent {
  data class BreakpointHit(val requestId: Int, val threadId: Long, val location: JdwpLocation) : JdwpEvent()
  data class SingleStep(val requestId: Int, val threadId: Long, val location: JdwpLocation) : JdwpEvent()
  data class ClassPrepare(
    val requestId: Int,
    val threadId: Long,
    val refTypeTag: Byte,
    val typeId: Long,
    val signature: String,
    val status: Int
  ) : JdwpEvent()
  data class VmStart(val requestId: Int, val threadId: Long) : JdwpEvent()
  data class VmDeath(val requestId: Int) : JdwpEvent()
}

class JdwpException(val errorCode: Short, message: String) : IOException(message)

/**
 * Pure-Kotlin JDWP wire protocol client over a TCP loopback socket forwarded from ART.
 */
class JdwpClient(
  private val host: String = "127.0.0.1",
  private val port: Int,
  private val connectTimeoutMs: Int = 5_000,
  private val commandTimeoutMs: Long = 10_000L
) : Closeable {

  private val log = LoggerFactory.getLogger(JdwpClient::class.java)
  private val nextPacketId = AtomicInteger(1)
  private val pendingReplies = ConcurrentHashMap<Int, CompletableFuture<JdwpPacket>>()
  private val closed = AtomicBoolean(false)
  private val writeLock = Any()

  private var socket: Socket? = null
  private var input: BufferedInputStream? = null
  private var output: BufferedOutputStream? = null
  private var readerThread: Thread? = null

  @Volatile
  var idSizes: JdwpIdSizes = JdwpIdSizes()
    private set

  @Volatile
  var onEvent: ((JdwpEvent) -> Unit)? = null

  @Volatile
  var onDisconnected: ((Throwable?) -> Unit)? = null

  val isConnected: Boolean
    get() = !closed.get() && socket?.isConnected == true && socket?.isClosed == false

  /**
   * Connects to the forwarded JDWP socket, performs the 14-byte JDWP handshake, starts the
   * packet reader loop, and queries `VirtualMachine.IDSizes`.
   */
  fun connect() {
    val sock = Socket()
    sock.tcpNoDelay = true
    sock.connect(InetSocketAddress(host, port), connectTimeoutMs)
    val bis = BufferedInputStream(sock.getInputStream())
    val bos = BufferedOutputStream(sock.getOutputStream())

    // Perform JDWP-Handshake
    bos.write(JdwpConstants.HANDSHAKE)
    bos.flush()

    val reply = ByteArray(JdwpConstants.HANDSHAKE.size)
    var read = 0
    while (read < reply.size) {
      val n = bis.read(reply, read, reply.size - read)
      if (n < 0) {
        sock.close()
        throw EOFException("Target VM closed connection during JDWP handshake")
      }
      read += n
    }
    if (!reply.contentEquals(JdwpConstants.HANDSHAKE)) {
      sock.close()
      throw IOException("Invalid JDWP handshake response from target VM")
    }

    this.socket = sock
    this.input = bis
    this.output = bos
    this.closed.set(false)

    val thread = Thread(::readLoop, "JdwpReader-$port").apply {
      isDaemon = true
      start()
    }
    this.readerThread = thread

    this.idSizes = queryIdSizes()
  }

  private fun readLoop() {
    val bis = input ?: return
    try {
      while (!closed.get()) {
        val packet = JdwpPacket.readFrom(bis)
        if (packet.isReply) {
          pendingReplies.remove(packet.id)?.complete(packet)
        } else if (packet.commandSet == JdwpConstants.SET_EVENT &&
          packet.command == JdwpConstants.CMD_EVENT_COMPOSITE
        ) {
          dispatchCompositeEvent(packet)
        }
      }
    } catch (err: Throwable) {
      if (!closed.get()) {
        log.debug("JDWP reader loop terminated: {}", err.message)
        failAllPending(err)
        onDisconnected?.invoke(err)
      }
    }
  }

  private fun dispatchCompositeEvent(packet: JdwpPacket) {
    try {
      val reader = JdwpReader(packet.data, idSizes)
      /* val suspendPolicy = */ reader.readByte()
      val count = reader.readInt()
      repeat(count) {
        val eventKind = reader.readByte()
        val requestId = reader.readInt()
        val event: JdwpEvent? = when (eventKind) {
          JdwpConstants.EVENT_BREAKPOINT -> {
            val threadId = reader.readObjectId()
            val location = reader.readLocation()
            JdwpEvent.BreakpointHit(requestId, threadId, location)
          }
          JdwpConstants.EVENT_SINGLE_STEP -> {
            val threadId = reader.readObjectId()
            val location = reader.readLocation()
            JdwpEvent.SingleStep(requestId, threadId, location)
          }
          JdwpConstants.EVENT_CLASS_PREPARE -> {
            val threadId = reader.readObjectId()
            val refTypeTag = reader.readByte()
            val typeId = reader.readReferenceTypeId()
            val signature = reader.readString()
            val status = reader.readInt()
            JdwpEvent.ClassPrepare(requestId, threadId, refTypeTag, typeId, signature, status)
          }
          JdwpConstants.EVENT_VM_START -> {
            val threadId = reader.readObjectId()
            JdwpEvent.VmStart(requestId, threadId)
          }
          JdwpConstants.EVENT_VM_DEATH -> JdwpEvent.VmDeath(requestId)
          else -> {
            log.debug("Ignoring unhandled JDWP event kind: {}", eventKind)
            return
          }
        }
        if (event != null) {
          onEvent?.invoke(event)
        }
      }
    } catch (err: Throwable) {
      log.warn("Failed to parse JDWP composite event", err)
    }
  }

  fun sendCommand(commandSet: Byte, command: Byte, payload: ByteArray = ByteArray(0)): JdwpPacket {
    if (closed.get()) {
      throw IOException("JDWP client is closed")
    }
    val bos = output ?: throw IOException("JDWP client is not connected")
    val packetId = nextPacketId.getAndIncrement()
    val future = CompletableFuture<JdwpPacket>()
    pendingReplies[packetId] = future

    val packet = JdwpPacket.command(packetId, commandSet, command, payload)
    try {
      synchronized(writeLock) {
        packet.writeTo(bos)
      }
    } catch (err: Throwable) {
      pendingReplies.remove(packetId)
      throw err
    }

    val reply = try {
      future.get(commandTimeoutMs, TimeUnit.MILLISECONDS)
    } catch (err: Throwable) {
      pendingReplies.remove(packetId)
      throw IOException("JDWP command ($commandSet:$command) failed: ${err.message}", err)
    }

    if (reply.errorCode != JdwpConstants.ERROR_NONE) {
      throw JdwpException(
        reply.errorCode,
        "JDWP error ${reply.errorCode} for command ($commandSet:$command)"
      )
    }
    return reply
  }

  private fun queryIdSizes(): JdwpIdSizes {
    val reply = sendCommand(JdwpConstants.SET_VIRTUAL_MACHINE, JdwpConstants.CMD_VM_ID_SIZES)
    val reader = JdwpReader(reply.data)
    return JdwpIdSizes(
      fieldIdSize = reader.readInt(),
      methodIdSize = reader.readInt(),
      objectIdSize = reader.readInt(),
      referenceTypeIdSize = reader.readInt(),
      frameIdSize = reader.readInt()
    )
  }

  fun classesBySignature(signature: String): List<JdwpClassInfo> {
    val writer = JdwpWriter(idSizes).apply { writeString(signature) }
    val reply = sendCommand(
      JdwpConstants.SET_VIRTUAL_MACHINE,
      JdwpConstants.CMD_VM_CLASSES_BY_SIGNATURE,
      writer.toByteArray()
    )
    val reader = JdwpReader(reply.data, idSizes)
    val count = reader.readInt()
    return List(count) {
      JdwpClassInfo(
        refTypeTag = reader.readByte(),
        typeId = reader.readReferenceTypeId(),
        status = reader.readInt()
      )
    }
  }

  fun allThreads(): List<Long> {
    val reply = sendCommand(JdwpConstants.SET_VIRTUAL_MACHINE, JdwpConstants.CMD_VM_ALL_THREADS)
    val reader = JdwpReader(reply.data, idSizes)
    val count = reader.readInt()
    return List(count) { reader.readObjectId() }
  }

  fun suspendVm() {
    sendCommand(JdwpConstants.SET_VIRTUAL_MACHINE, JdwpConstants.CMD_VM_SUSPEND)
  }

  fun resumeVm() {
    sendCommand(JdwpConstants.SET_VIRTUAL_MACHINE, JdwpConstants.CMD_VM_RESUME)
  }

  fun dispose() {
    sendCommand(JdwpConstants.SET_VIRTUAL_MACHINE, JdwpConstants.CMD_VM_DISPOSE)
  }

  fun referenceTypeSignature(typeId: Long): String {
    val writer = JdwpWriter(idSizes).apply { writeReferenceTypeId(typeId) }
    val reply = sendCommand(JdwpConstants.SET_REFERENCE_TYPE, JdwpConstants.CMD_RT_SIGNATURE, writer.toByteArray())
    return JdwpReader(reply.data, idSizes).readString()
  }

  fun referenceTypeSourceFile(typeId: Long): String? {
    return try {
      val writer = JdwpWriter(idSizes).apply { writeReferenceTypeId(typeId) }
      val reply = sendCommand(JdwpConstants.SET_REFERENCE_TYPE, JdwpConstants.CMD_RT_SOURCE_FILE, writer.toByteArray())
      JdwpReader(reply.data, idSizes).readString()
    } catch (_: JdwpException) {
      null
    }
  }

  fun referenceTypeMethods(typeId: Long): List<JdwpMethodInfo> {
    val writer = JdwpWriter(idSizes).apply { writeReferenceTypeId(typeId) }
    val reply = sendCommand(JdwpConstants.SET_REFERENCE_TYPE, JdwpConstants.CMD_RT_METHODS, writer.toByteArray())
    val reader = JdwpReader(reply.data, idSizes)
    val count = reader.readInt()
    return List(count) {
      JdwpMethodInfo(
        methodId = reader.readMethodId(),
        name = reader.readString(),
        signature = reader.readString(),
        modBits = reader.readInt()
      )
    }
  }

  fun referenceTypeFields(typeId: Long): List<JdwpFieldInfo> {
    val writer = JdwpWriter(idSizes).apply { writeReferenceTypeId(typeId) }
    val reply = sendCommand(JdwpConstants.SET_REFERENCE_TYPE, JdwpConstants.CMD_RT_FIELDS, writer.toByteArray())
    val reader = JdwpReader(reply.data, idSizes)
    val count = reader.readInt()
    return List(count) {
      JdwpFieldInfo(
        fieldId = reader.readFieldId(),
        name = reader.readString(),
        signature = reader.readString(),
        modBits = reader.readInt()
      )
    }
  }

  fun methodLineTable(typeId: Long, methodId: Long): List<JdwpLineEntry> {
    return try {
      val writer = JdwpWriter(idSizes).apply {
        writeReferenceTypeId(typeId)
        writeMethodId(methodId)
      }
      val reply = sendCommand(JdwpConstants.SET_METHOD, JdwpConstants.CMD_METHOD_LINE_TABLE, writer.toByteArray())
      val reader = JdwpReader(reply.data, idSizes)
      /* start = */ reader.readLong()
      /* end = */ reader.readLong()
      val count = reader.readInt()
      List(count) {
        JdwpLineEntry(codeIndex = reader.readLong(), lineNumber = reader.readInt())
      }
    } catch (_: JdwpException) {
      emptyList()
    }
  }

  fun methodVariableTable(typeId: Long, methodId: Long): List<JdwpLocalVarInfo> {
    return try {
      val writer = JdwpWriter(idSizes).apply {
        writeReferenceTypeId(typeId)
        writeMethodId(methodId)
      }
      val reply = sendCommand(JdwpConstants.SET_METHOD, JdwpConstants.CMD_METHOD_VARIABLE_TABLE, writer.toByteArray())
      val reader = JdwpReader(reply.data, idSizes)
      /* argCnt = */ reader.readInt()
      val slots = reader.readInt()
      List(slots) {
        JdwpLocalVarInfo(
          codeIndex = reader.readLong(),
          name = reader.readString(),
          signature = reader.readString(),
          length = reader.readInt(),
          slot = reader.readInt()
        )
      }
    } catch (_: JdwpException) {
      emptyList()
    }
  }

  fun threadName(threadId: Long): String {
    val writer = JdwpWriter(idSizes).apply { writeObjectId(threadId) }
    val reply = sendCommand(JdwpConstants.SET_THREAD_REFERENCE, JdwpConstants.CMD_TR_NAME, writer.toByteArray())
    return JdwpReader(reply.data, idSizes).readString()
  }

  fun threadStatus(threadId: Long): JdwpThreadStatus {
    val writer = JdwpWriter(idSizes).apply { writeObjectId(threadId) }
    val reply = sendCommand(JdwpConstants.SET_THREAD_REFERENCE, JdwpConstants.CMD_TR_STATUS, writer.toByteArray())
    val reader = JdwpReader(reply.data, idSizes)
    return JdwpThreadStatus(reader.readInt(), reader.readInt())
  }

  fun threadSuspend(threadId: Long) {
    val writer = JdwpWriter(idSizes).apply { writeObjectId(threadId) }
    sendCommand(JdwpConstants.SET_THREAD_REFERENCE, JdwpConstants.CMD_TR_SUSPEND, writer.toByteArray())
  }

  fun threadResume(threadId: Long) {
    val writer = JdwpWriter(idSizes).apply { writeObjectId(threadId) }
    sendCommand(JdwpConstants.SET_THREAD_REFERENCE, JdwpConstants.CMD_TR_RESUME, writer.toByteArray())
  }

  fun threadFrames(threadId: Long, startFrame: Int = 0, length: Int = -1): List<JdwpFrameInfo> {
    val writer = JdwpWriter(idSizes).apply {
      writeObjectId(threadId)
      writeInt(startFrame)
      writeInt(length)
    }
    val reply = sendCommand(JdwpConstants.SET_THREAD_REFERENCE, JdwpConstants.CMD_TR_FRAMES, writer.toByteArray())
    val reader = JdwpReader(reply.data, idSizes)
    val count = reader.readInt()
    return List(count) {
      JdwpFrameInfo(
        frameId = reader.readFrameId(),
        location = reader.readLocation()
      )
    }
  }

  fun stackFrameGetValues(threadId: Long, frameId: Long, slots: List<Pair<Int, Byte>>): List<JdwpValue> {
    if (slots.isEmpty()) return emptyList()
    val writer = JdwpWriter(idSizes).apply {
      writeObjectId(threadId)
      writeFrameId(frameId)
      writeInt(slots.size)
      for ((slot, tag) in slots) {
        writeInt(slot)
        writeByte(tag)
      }
    }
    val reply = sendCommand(JdwpConstants.SET_STACK_FRAME, JdwpConstants.CMD_SF_GET_VALUES, writer.toByteArray())
    val reader = JdwpReader(reply.data, idSizes)
    val count = reader.readInt()
    return List(count) { reader.readTaggedValue() }
  }

  fun stackFrameThisObject(threadId: Long, frameId: Long): JdwpValue.ObjectRef? {
    return try {
      val writer = JdwpWriter(idSizes).apply {
        writeObjectId(threadId)
        writeFrameId(frameId)
      }
      val reply = sendCommand(JdwpConstants.SET_STACK_FRAME, JdwpConstants.CMD_SF_THIS_OBJECT, writer.toByteArray())
      val value = JdwpReader(reply.data, idSizes).readTaggedValue()
      (value as? JdwpValue.ObjectRef)?.takeIf { it.objectId != 0L }
    } catch (_: JdwpException) {
      null
    }
  }

  fun objectReferenceType(objectId: Long): Pair<Byte, Long> {
    val writer = JdwpWriter(idSizes).apply { writeObjectId(objectId) }
    val reply = sendCommand(JdwpConstants.SET_OBJECT_REFERENCE, JdwpConstants.CMD_OR_REFERENCE_TYPE, writer.toByteArray())
    val reader = JdwpReader(reply.data, idSizes)
    return reader.readByte() to reader.readReferenceTypeId()
  }

  fun objectGetValues(objectId: Long, fieldIds: List<Long>): List<JdwpValue> {
    if (fieldIds.isEmpty()) return emptyList()
    val writer = JdwpWriter(idSizes).apply {
      writeObjectId(objectId)
      writeInt(fieldIds.size)
      for (fieldId in fieldIds) {
        writeFieldId(fieldId)
      }
    }
    val reply = sendCommand(JdwpConstants.SET_OBJECT_REFERENCE, JdwpConstants.CMD_OR_GET_VALUES, writer.toByteArray())
    val reader = JdwpReader(reply.data, idSizes)
    val count = reader.readInt()
    return List(count) { reader.readTaggedValue() }
  }

  fun stringValue(stringObjectId: Long): String {
    val writer = JdwpWriter(idSizes).apply { writeObjectId(stringObjectId) }
    val reply = sendCommand(JdwpConstants.SET_STRING_REFERENCE, JdwpConstants.CMD_SR_VALUE, writer.toByteArray())
    return JdwpReader(reply.data, idSizes).readString()
  }

  fun arrayLength(arrayObjectId: Long): Int {
    val writer = JdwpWriter(idSizes).apply { writeObjectId(arrayObjectId) }
    val reply = sendCommand(JdwpConstants.SET_ARRAY_REFERENCE, JdwpConstants.CMD_AR_LENGTH, writer.toByteArray())
    return JdwpReader(reply.data, idSizes).readInt()
  }

  fun arrayGetValues(arrayObjectId: Long, firstIndex: Int, length: Int): List<JdwpValue> {
    if (length <= 0) return emptyList()
    val writer = JdwpWriter(idSizes).apply {
      writeObjectId(arrayObjectId)
      writeInt(firstIndex)
      writeInt(length)
    }
    val reply = sendCommand(JdwpConstants.SET_ARRAY_REFERENCE, JdwpConstants.CMD_AR_GET_VALUES, writer.toByteArray())
    val reader = JdwpReader(reply.data, idSizes)
    val elemTag = reader.readByte()
    val count = reader.readInt()
    return List(count) {
      if (JdwpConstants.isObjectTag(elemTag)) {
        reader.readTaggedValue()
      } else {
        reader.readUntaggedValue(elemTag)
      }
    }
  }

  fun setBreakpoint(location: JdwpLocation, suspendPolicy: Byte = JdwpConstants.SUSPEND_ALL): Int {
    val writer = JdwpWriter(idSizes).apply {
      writeByte(JdwpConstants.EVENT_BREAKPOINT)
      writeByte(suspendPolicy)
      writeInt(1) // 1 modifier
      writeByte(JdwpConstants.MOD_LOCATION_ONLY)
      writeLocation(location)
    }
    val reply = sendCommand(JdwpConstants.SET_EVENT_REQUEST, JdwpConstants.CMD_ER_SET, writer.toByteArray())
    return JdwpReader(reply.data, idSizes).readInt()
  }

  fun setClassPrepareRequest(classPattern: String): Int {
    val writer = JdwpWriter(idSizes).apply {
      writeByte(JdwpConstants.EVENT_CLASS_PREPARE)
      writeByte(JdwpConstants.SUSPEND_EVENT_THREAD)
      writeInt(1)
      writeByte(JdwpConstants.MOD_CLASS_MATCH)
      writeString(classPattern)
    }
    val reply = sendCommand(JdwpConstants.SET_EVENT_REQUEST, JdwpConstants.CMD_ER_SET, writer.toByteArray())
    return JdwpReader(reply.data, idSizes).readInt()
  }

  fun setSingleStep(
    threadId: Long,
    depth: Int,
    size: Int = JdwpConstants.STEP_SIZE_LINE,
    suspendPolicy: Byte = JdwpConstants.SUSPEND_ALL
  ): Int {
    val writer = JdwpWriter(idSizes).apply {
      writeByte(JdwpConstants.EVENT_SINGLE_STEP)
      writeByte(suspendPolicy)
      writeInt(2) // Step + Count(1)
      writeByte(JdwpConstants.MOD_STEP)
      writeObjectId(threadId)
      writeInt(size)
      writeInt(depth)
      writeByte(JdwpConstants.MOD_COUNT)
      writeInt(1)
    }
    val reply = sendCommand(JdwpConstants.SET_EVENT_REQUEST, JdwpConstants.CMD_ER_SET, writer.toByteArray())
    return JdwpReader(reply.data, idSizes).readInt()
  }

  fun clearEventRequest(eventKind: Byte, requestId: Int) {
    val writer = JdwpWriter(idSizes).apply {
      writeByte(eventKind)
      writeInt(requestId)
    }
    sendCommand(JdwpConstants.SET_EVENT_REQUEST, JdwpConstants.CMD_ER_CLEAR, writer.toByteArray())
  }

  private fun failAllPending(err: Throwable) {
    for (id in pendingReplies.keys) {
      pendingReplies.remove(id)?.completeExceptionally(err)
    }
  }

  override fun close() {
    if (!closed.compareAndSet(false, true)) {
      return
    }
    failAllPending(IOException("JDWP client closed"))
    try {
      socket?.close()
    } catch (_: Throwable) {
    }
    socket = null
    input = null
    output = null
  }
}
