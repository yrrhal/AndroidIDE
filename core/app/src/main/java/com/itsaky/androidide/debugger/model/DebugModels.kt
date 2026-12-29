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

package com.itsaky.androidide.debugger.model

/**
 * Persistent line breakpoint associated with a project source file.
 *
 * @property filePath Absolute path (or project-relative normalized path) to the source file.
 * @property lineNumber 1-based source line number.
 * @property className Optional JVM binary class name (e.g. `com.example.MainActivity`).
 * @property enabled Whether this breakpoint is enabled.
 * @property verified Whether the active JDWP session confirmed a valid bytecode location.
 */
data class Breakpoint(
  val filePath: String,
  val lineNumber: Int,
  val className: String? = null,
  val enabled: Boolean = true,
  val verified: Boolean = false
)

/**
 * Lifecycle state of a JDWP/JDI debug session.
 */
enum class DebugSessionState {
  DISCONNECTED,
  CONNECTING,
  RUNNING,
  PAUSED,
  ERROR
}

/**
 * Low-level JDWP bytecode location.
 */
data class JdwpLocation(
  val typeTag: Byte,
  val classId: Long,
  val methodId: Long,
  val codeIndex: Long
)

/**
 * Thread discovered in the target ART/JVM process.
 */
data class DebugThread(
  val id: Long,
  val name: String,
  val status: String,
  val suspended: Boolean
)

/**
 * Single frame in a suspended thread's call stack.
 */
data class DebugStackFrame(
  val frameId: Long,
  val threadId: Long,
  val className: String,
  val methodName: String,
  val sourceFile: String?,
  val lineNumber: Int,
  val location: JdwpLocation
) {
  val displayLabel: String
    get() {
      val simpleClass = className.substringAfterLast('.')
      val loc = when {
        sourceFile != null && lineNumber > 0 -> "$sourceFile:$lineNumber"
        sourceFile != null -> sourceFile
        lineNumber > 0 -> "line $lineNumber"
        else -> "unknown"
      }
      return "$simpleClass.$methodName ($loc)"
    }
}

/**
 * Local variable, `this` reference, object field, or array element inspected via JDWP.
 */
data class DebugVariable(
  val name: String,
  val typeName: String,
  val value: String,
  val tag: Byte,
  val objectId: Long = 0L,
  val isExpandable: Boolean = false,
  val depth: Int = 0,
  val isExpanded: Boolean = false,
  val children: List<DebugVariable> = emptyList()
)

/**
 * Running debuggable process discovered via Wireless ADB.
 */
data class DebuggableProcess(
  val pid: Int,
  val packageName: String,
  val processName: String = packageName
)

/**
 * Local wireless ADB endpoint discovered via mDNS or entered manually.
 */
data class AdbEndpoint(
  val host: String,
  val port: Int,
  val serviceName: String? = null
)

/**
 * Precondition validation result before launching a debug build.
 */
sealed class DebugPreconditionResult {
  object Ready : DebugPreconditionResult()
  data class NotDebuggable(val variantName: String, val message: String) : DebugPreconditionResult()
  data class WirelessAdbNotPaired(val message: String) : DebugPreconditionResult()
  data class AdbUnavailable(val message: String) : DebugPreconditionResult()
}

/**
 * Immutable UI snapshot emitted by the debugger service whenever session state changes.
 */
data class DebugSessionSnapshot(
  val state: DebugSessionState = DebugSessionState.DISCONNECTED,
  val targetPackage: String? = null,
  val targetPid: Int? = null,
  val activeThreadId: Long? = null,
  val pausedFilePath: String? = null,
  val pausedLineNumber: Int? = null,
  val threads: List<DebugThread> = emptyList(),
  val frames: List<DebugStackFrame> = emptyList(),
  val selectedFrameIndex: Int = 0,
  val variables: List<DebugVariable> = emptyList(),
  val statusMessage: String? = null,
  val errorMessage: String? = null
)
