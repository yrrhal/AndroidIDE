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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Dynamic ID sizes reported by the target VM via `VirtualMachine.IDSizes`.
 */
data class JdwpIdSizes(
  val fieldIdSize: Int = 8,
  val methodIdSize: Int = 8,
  val objectIdSize: Int = 8,
  val referenceTypeIdSize: Int = 8,
  val frameIdSize: Int = 8
)

/**
 * Framed JDWP command or reply packet.
 */
data class JdwpPacket(
  val id: Int,
  val flags: Byte,
  val commandSet: Byte = 0,
  val command: Byte = 0,
  val errorCode: Short = 0,
  val data: ByteArray = ByteArray(0)
) {
  val isReply: Boolean
    get() = (flags.toInt() and 0x80) != 0

  fun writeTo(out: OutputStream) {
    val totalLength = JdwpConstants.HEADER_LENGTH + data.size
    val dos = DataOutputStream(out)
    dos.writeInt(totalLength)
    dos.writeInt(id)
    dos.writeByte(flags.toInt())
    if (isReply) {
      dos.writeShort(errorCode.toInt())
    } else {
      dos.writeByte(commandSet.toInt())
      dos.writeByte(command.toInt())
    }
    if (data.isNotEmpty()) {
      dos.write(data)
    }
    dos.flush()
  }

  companion object {
    fun command(id: Int, commandSet: Byte, command: Byte, data: ByteArray = ByteArray(0)): JdwpPacket {
      return JdwpPacket(
        id = id,
        flags = 0,
        commandSet = commandSet,
        command = command,
        data = data
      )
    }

    fun reply(id: Int, errorCode: Short = 0, data: ByteArray = ByteArray(0)): JdwpPacket {
      return JdwpPacket(
        id = id,
        flags = JdwpConstants.FLAG_REPLY,
        errorCode = errorCode,
        data = data
      )
    }

    fun readFrom(input: InputStream): JdwpPacket {
      val dis = DataInputStream(input)
      val length = dis.readInt()
      if (length < JdwpConstants.HEADER_LENGTH) {
        throw IllegalStateException("Invalid JDWP packet length: $length")
      }
      val id = dis.readInt()
      val flags = dis.readByte()
      val isReply = (flags.toInt() and 0x80) != 0
      var commandSet: Byte = 0
      var command: Byte = 0
      var errorCode: Short = 0
      if (isReply) {
        errorCode = dis.readShort()
      } else {
        commandSet = dis.readByte()
        command = dis.readByte()
      }
      val payloadSize = length - JdwpConstants.HEADER_LENGTH
      val data = ByteArray(payloadSize)
      if (payloadSize > 0) {
        dis.readFully(data)
      }
      return JdwpPacket(
        id = id,
        flags = flags,
        commandSet = commandSet,
        command = command,
        errorCode = errorCode,
        data = data
      )
    }
  }
}

/**
 * Big-endian binary writer for JDWP packet payloads.
 */
class JdwpWriter(private val idSizes: JdwpIdSizes = JdwpIdSizes()) {
  private val baos = ByteArrayOutputStream()
  private val dos = DataOutputStream(baos)

  fun writeByte(value: Byte) = dos.writeByte(value.toInt())
  fun writeBoolean(value: Boolean) = dos.writeByte(if (value) 1 else 0)
  fun writeShort(value: Short) = dos.writeShort(value.toInt())
  fun writeInt(value: Int) = dos.writeInt(value)
  fun writeLong(value: Long) = dos.writeLong(value)

  fun writeString(value: String) {
    val bytes = value.toByteArray(Charsets.UTF_8)
    dos.writeInt(bytes.size)
    dos.write(bytes)
  }

  fun writeId(value: Long, size: Int) {
    when (size) {
      4 -> dos.writeInt(value.toInt())
      8 -> dos.writeLong(value)
      else -> {
        for (shift in (size - 1) downTo 0) {
          dos.writeByte(((value ushr (shift * 8)) and 0xFF).toInt())
        }
      }
    }
  }

  fun writeObjectId(id: Long) = writeId(id, idSizes.objectIdSize)
  fun writeReferenceTypeId(id: Long) = writeId(id, idSizes.referenceTypeIdSize)
  fun writeMethodId(id: Long) = writeId(id, idSizes.methodIdSize)
  fun writeFieldId(id: Long) = writeId(id, idSizes.fieldIdSize)
  fun writeFrameId(id: Long) = writeId(id, idSizes.frameIdSize)

  fun writeLocation(location: JdwpLocation) {
    writeByte(location.typeTag)
    writeReferenceTypeId(location.classId)
    writeMethodId(location.methodId)
    writeLong(location.codeIndex)
  }

  fun toByteArray(): ByteArray {
    dos.flush()
    return baos.toByteArray()
  }
}

/**
 * Big-endian binary reader for JDWP packet payloads.
 */
class JdwpReader(
  bytes: ByteArray,
  private val idSizes: JdwpIdSizes = JdwpIdSizes()
) {
  private val dis = DataInputStream(ByteArrayInputStream(bytes))

  fun readByte(): Byte = dis.readByte()
  fun readBoolean(): Boolean = dis.readByte().toInt() != 0
  fun readShort(): Short = dis.readShort()
  fun readChar(): Char = dis.readChar()
  fun readInt(): Int = dis.readInt()
  fun readLong(): Long = dis.readLong()
  fun readFloat(): Float = dis.readFloat()
  fun readDouble(): Double = dis.readDouble()

  fun readString(): String {
    val len = dis.readInt()
    if (len <= 0) return ""
    val buf = ByteArray(len)
    dis.readFully(buf)
    return String(buf, Charsets.UTF_8)
  }

  fun readId(size: Int): Long = when (size) {
    4 -> dis.readInt().toLong() and 0xFFFFFFFFL
    8 -> dis.readLong()
    else -> {
      var result = 0L
      repeat(size) {
        result = (result shl 8) or (dis.readUnsignedByte().toLong() and 0xFFL)
      }
      result
    }
  }

  fun readObjectId(): Long = readId(idSizes.objectIdSize)
  fun readReferenceTypeId(): Long = readId(idSizes.referenceTypeIdSize)
  fun readMethodId(): Long = readId(idSizes.methodIdSize)
  fun readFieldId(): Long = readId(idSizes.fieldIdSize)
  fun readFrameId(): Long = readId(idSizes.frameIdSize)

  fun readLocation(): JdwpLocation {
    val typeTag = readByte()
    val classId = readReferenceTypeId()
    val methodId = readMethodId()
    val codeIndex = readLong()
    return JdwpLocation(typeTag, classId, methodId, codeIndex)
  }

  fun readTaggedValue(): JdwpValue {
    val tag = readByte()
    return readUntaggedValue(tag)
  }

  fun readUntaggedValue(tag: Byte): JdwpValue = when (tag) {
    JdwpConstants.TAG_BYTE -> JdwpValue.Primitive(tag, readByte().toString())
    JdwpConstants.TAG_BOOLEAN -> JdwpValue.Primitive(tag, readBoolean().toString())
    JdwpConstants.TAG_CHAR -> JdwpValue.Primitive(tag, "'${readChar()}'")
    JdwpConstants.TAG_SHORT -> JdwpValue.Primitive(tag, readShort().toString())
    JdwpConstants.TAG_INT -> JdwpValue.Primitive(tag, readInt().toString())
    JdwpConstants.TAG_LONG -> JdwpValue.Primitive(tag, readLong().toString())
    JdwpConstants.TAG_FLOAT -> JdwpValue.Primitive(tag, readFloat().toString())
    JdwpConstants.TAG_DOUBLE -> JdwpValue.Primitive(tag, readDouble().toString())
    JdwpConstants.TAG_VOID -> JdwpValue.Primitive(tag, "void")
    else -> JdwpValue.ObjectRef(tag, readObjectId())
  }
}

sealed class JdwpValue(val tag: Byte) {
  class Primitive(tag: Byte, val formatted: String) : JdwpValue(tag)
  class ObjectRef(tag: Byte, val objectId: Long) : JdwpValue(tag)
}
