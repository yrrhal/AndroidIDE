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

/**
 * Standard JDWP wire protocol constants (JVM Tool Interface / ART JDWP).
 */
object JdwpConstants {

  val HANDSHAKE: ByteArray = "JDWP-Handshake".toByteArray(Charsets.US_ASCII)
  const val HEADER_LENGTH = 11
  const val FLAG_REPLY: Byte = 0x80.toByte()

  // Command Sets
  const val SET_VIRTUAL_MACHINE: Byte = 1
  const val SET_REFERENCE_TYPE: Byte = 2
  const val SET_CLASS_TYPE: Byte = 3
  const val SET_METHOD: Byte = 6
  const val SET_OBJECT_REFERENCE: Byte = 9
  const val SET_STRING_REFERENCE: Byte = 10
  const val SET_THREAD_REFERENCE: Byte = 11
  const val SET_ARRAY_REFERENCE: Byte = 13
  const val SET_EVENT_REQUEST: Byte = 15
  const val SET_STACK_FRAME: Byte = 16
  const val SET_EVENT: Byte = 64

  // VirtualMachine commands (Set 1)
  const val CMD_VM_VERSION: Byte = 1
  const val CMD_VM_CLASSES_BY_SIGNATURE: Byte = 2
  const val CMD_VM_ALL_THREADS: Byte = 4
  const val CMD_VM_DISPOSE: Byte = 6
  const val CMD_VM_ID_SIZES: Byte = 7
  const val CMD_VM_SUSPEND: Byte = 8
  const val CMD_VM_RESUME: Byte = 9

  // ReferenceType commands (Set 2)
  const val CMD_RT_SIGNATURE: Byte = 1
  const val CMD_RT_FIELDS: Byte = 4
  const val CMD_RT_METHODS: Byte = 5
  const val CMD_RT_SOURCE_FILE: Byte = 7

  // Method commands (Set 6)
  const val CMD_METHOD_LINE_TABLE: Byte = 1
  const val CMD_METHOD_VARIABLE_TABLE: Byte = 2
  const val CMD_METHOD_VARIABLE_TABLE_WITH_GENERIC: Byte = 5

  // ObjectReference commands (Set 9)
  const val CMD_OR_REFERENCE_TYPE: Byte = 1
  const val CMD_OR_GET_VALUES: Byte = 2

  // StringReference commands (Set 10)
  const val CMD_SR_VALUE: Byte = 1

  // ThreadReference commands (Set 11)
  const val CMD_TR_NAME: Byte = 1
  const val CMD_TR_SUSPEND: Byte = 2
  const val CMD_TR_RESUME: Byte = 3
  const val CMD_TR_STATUS: Byte = 4
  const val CMD_TR_FRAMES: Byte = 6

  // ArrayReference commands (Set 13)
  const val CMD_AR_LENGTH: Byte = 1
  const val CMD_AR_GET_VALUES: Byte = 2

  // EventRequest commands (Set 15)
  const val CMD_ER_SET: Byte = 1
  const val CMD_ER_CLEAR: Byte = 2

  // StackFrame commands (Set 16)
  const val CMD_SF_GET_VALUES: Byte = 1
  const val CMD_SF_THIS_OBJECT: Byte = 3

  // Event commands (Set 64)
  const val CMD_EVENT_COMPOSITE: Byte = 100

  // Event kinds
  const val EVENT_SINGLE_STEP: Byte = 1
  const val EVENT_BREAKPOINT: Byte = 2
  const val EVENT_CLASS_PREPARE: Byte = 8
  const val EVENT_VM_START: Byte = 90
  const val EVENT_VM_DEATH: Byte = 99

  // Suspend policies
  const val SUSPEND_NONE: Byte = 0
  const val SUSPEND_EVENT_THREAD: Byte = 1
  const val SUSPEND_ALL: Byte = 2

  // EventRequest modifier kinds
  const val MOD_COUNT: Byte = 1
  const val MOD_CLASS_MATCH: Byte = 5
  const val MOD_LOCATION_ONLY: Byte = 7
  const val MOD_STEP: Byte = 10

  // Step size & depth
  const val STEP_SIZE_MIN: Int = 0
  const val STEP_SIZE_LINE: Int = 1

  const val STEP_DEPTH_INTO: Int = 0
  const val STEP_DEPTH_OVER: Int = 1
  const val STEP_DEPTH_OUT: Int = 2

  // Type tags
  const val TYPE_TAG_CLASS: Byte = 1
  const val TYPE_TAG_INTERFACE: Byte = 2
  const val TYPE_TAG_ARRAY: Byte = 3

  // JDWP Value tags
  const val TAG_ARRAY: Byte = '['.code.toByte()
  const val TAG_BYTE: Byte = 'B'.code.toByte()
  const val TAG_CHAR: Byte = 'C'.code.toByte()
  const val TAG_OBJECT: Byte = 'L'.code.toByte()
  const val TAG_FLOAT: Byte = 'F'.code.toByte()
  const val TAG_DOUBLE: Byte = 'D'.code.toByte()
  const val TAG_INT: Byte = 'I'.code.toByte()
  const val TAG_LONG: Byte = 'J'.code.toByte()
  const val TAG_SHORT: Byte = 'S'.code.toByte()
  const val TAG_VOID: Byte = 'V'.code.toByte()
  const val TAG_BOOLEAN: Byte = 'Z'.code.toByte()
  const val TAG_STRING: Byte = 's'.code.toByte()
  const val TAG_THREAD: Byte = 't'.code.toByte()
  const val TAG_THREAD_GROUP: Byte = 'g'.code.toByte()
  const val TAG_CLASS_LOADER: Byte = 'l'.code.toByte()
  const val TAG_CLASS_OBJECT: Byte = 'c'.code.toByte()

  // Error codes
  const val ERROR_NONE: Short = 0

  fun threadStatusName(status: Int): String = when (status) {
    0 -> "ZOMBIE"
    1 -> "RUNNING"
    2 -> "SLEEPING"
    3 -> "MONITOR"
    4 -> "WAIT"
    else -> "UNKNOWN($status)"
  }

  fun isObjectTag(tag: Byte): Boolean = when (tag) {
    TAG_OBJECT, TAG_ARRAY, TAG_STRING, TAG_THREAD, TAG_THREAD_GROUP,
    TAG_CLASS_LOADER, TAG_CLASS_OBJECT -> true
    else -> false
  }

  /**
   * Converts a JVM signature (e.g. `Ljava/lang/String;`, `[I`, `I`) to a readable type name.
   */
  fun formatSignature(signature: String): String {
    if (signature.isEmpty()) return ""
    var dims = 0
    var idx = 0
    while (idx < signature.length && signature[idx] == '[') {
      dims++
      idx++
    }
    val base = when (signature.getOrNull(idx)) {
      'B' -> "byte"
      'C' -> "char"
      'D' -> "double"
      'F' -> "float"
      'I' -> "int"
      'J' -> "long"
      'S' -> "short"
      'Z' -> "boolean"
      'V' -> "void"
      'L' -> signature.substring(idx + 1).removeSuffix(";").replace('/', '.')
      else -> signature.substring(idx)
    }
    return base + "[]".repeat(dims)
  }

  /**
   * Converts a binary class name (e.g. `com.example.MainActivity`) to a JNI signature
   * (`Lcom/example/MainActivity;`).
   */
  fun classNameToSignature(className: String): String {
    val trimmed = className.trim()
    if (trimmed.startsWith("L") && trimmed.endsWith(";")) {
      return trimmed
    }
    return "L${trimmed.replace('.', '/')};"
  }

  /**
   * Converts a JNI signature (`Lcom/example/MainActivity;`) to a binary class name.
   */
  fun signatureToClassName(signature: String): String {
    return if (signature.startsWith("L") && signature.endsWith(";")) {
      signature.substring(1, signature.length - 1).replace('/', '.')
    } else {
      signature.replace('/', '.')
    }
  }
}
