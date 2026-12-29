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

import com.itsaky.androidide.debugger.model.Breakpoint
import com.itsaky.androidide.debugger.model.DebugSessionSnapshot
import com.itsaky.androidide.debugger.model.DebugSessionState
import com.itsaky.androidide.debugger.model.DebugStackFrame
import com.itsaky.androidide.debugger.model.DebugThread
import com.itsaky.androidide.debugger.model.DebugVariable
import com.itsaky.androidide.debugger.model.JdwpLocation
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.io.Closeable
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages an interactive JDWP debugging session: breakpoint synchronization,
 * deferred class-prepare breakpoints, thread/frame/variable inspection, object
 * field expansion, stepping (over/into/out), resume/pause, and clean detach.
 */
class JdwpDebugSession(
  private val client: JdwpClient,
  private val targetPackage: String,
  private val targetPid: Int,
  private val sourceFileResolver: (className: String, sourceFile: String?) -> String? = { _, _ -> null },
  private val onBreakpointVerificationChanged: (filePath: String, lineNumber: Int, verified: Boolean) -> Unit = { _, _, _ -> }
) : Closeable {

  private val log = LoggerFactory.getLogger(JdwpDebugSession::class.java)
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineName("JdwpDebugSession"))

  private val _snapshot = MutableStateFlow(
    DebugSessionSnapshot(
      state = DebugSessionState.CONNECTING,
      targetPackage = targetPackage,
      targetPid = targetPid
    )
  )
  val snapshot: StateFlow<DebugSessionSnapshot> = _snapshot.asStateFlow()

  private data class BreakpointKey(val filePath: String, val lineNumber: Int)
  private data class InstalledBreakpoint(val breakpoint: Breakpoint, val requestId: Int)

  private val installedBreakpoints = ConcurrentHashMap<BreakpointKey, InstalledBreakpoint>()
  private val deferredBreakpoints = ConcurrentHashMap<BreakpointKey, Breakpoint>()
  private val classPrepareRequests = ConcurrentHashMap<String, Int>()
  private var activeStepRequestId: Int? = null

  private val methodCache = ConcurrentHashMap<Long, List<JdwpMethodInfo>>()
  private val lineTableCache = ConcurrentHashMap<Pair<Long, Long>, List<JdwpLineEntry>>()
  private val classSignatureCache = ConcurrentHashMap<Long, String>()
  private val sourceFileCache = ConcurrentHashMap<Long, String>()

  val isActive: Boolean
    get() = client.isConnected && _snapshot.value.state != DebugSessionState.DISCONNECTED

  /**
   * Connects the underlying [JdwpClient], installs [initialBreakpoints], and resumes the VM
   * if it was launched waiting for debugger.
   */
  fun start(initialBreakpoints: List<Breakpoint> = emptyList(), resumeOnAttach: Boolean = true) {
    client.onEvent = ::handleJdwpEvent
    client.onDisconnected = { err ->
      log.info("JDWP session disconnected: {}", err?.message ?: "closed")
      _snapshot.value = DebugSessionSnapshot(
        state = DebugSessionState.DISCONNECTED,
        statusMessage = err?.message
      )
    }

    client.connect()

    initialBreakpoints.filter { it.enabled }.forEach { bp ->
      installBreakpoint(bp)
    }

    if (resumeOnAttach) {
      runCatching { client.resumeVm() }
    }

    _snapshot.value = DebugSessionSnapshot(
      state = DebugSessionState.RUNNING,
      targetPackage = targetPackage,
      targetPid = targetPid,
      statusMessage = "Attached to $targetPackage (PID $targetPid)"
    )
  }

  /**
   * Installs a breakpoint into the active JDWP session (or defers it via `CLASS_PREPARE`
   * if the target class has not been loaded yet).
   */
  fun installBreakpoint(breakpoint: Breakpoint): Boolean {
    if (!client.isConnected || !breakpoint.enabled) {
      return false
    }
    val key = BreakpointKey(breakpoint.filePath, breakpoint.lineNumber)
    // Remove any existing request for the same line
    removeBreakpoint(breakpoint.filePath, breakpoint.lineNumber)

    val className = breakpoint.className ?: return false
    val signature = JdwpConstants.classNameToSignature(className)

    val loadedClasses = runCatching { client.classesBySignature(signature) }.getOrDefault(emptyList())
    if (loadedClasses.isEmpty()) {
      deferredBreakpoints[key] = breakpoint
      classPrepareRequests.computeIfAbsent(className) {
        runCatching { client.setClassPrepareRequest(className) }.getOrDefault(-1)
      }
      onBreakpointVerificationChanged(breakpoint.filePath, breakpoint.lineNumber, false)
      return false
    }

    val location = resolveLineLocation(loadedClasses.first(), breakpoint.lineNumber)
    if (location == null) {
      deferredBreakpoints[key] = breakpoint
      onBreakpointVerificationChanged(breakpoint.filePath, breakpoint.lineNumber, false)
      return false
    }

    val requestId = client.setBreakpoint(location)
    installedBreakpoints[key] = InstalledBreakpoint(breakpoint.copy(verified = true), requestId)
    deferredBreakpoints.remove(key)
    onBreakpointVerificationChanged(breakpoint.filePath, breakpoint.lineNumber, true)
    return true
  }

  /**
   * Removes a breakpoint from the active JDWP session.
   */
  fun removeBreakpoint(filePath: String, lineNumber: Int) {
    val key = BreakpointKey(filePath, lineNumber)
    deferredBreakpoints.remove(key)
    val installed = installedBreakpoints.remove(key) ?: return
    if (client.isConnected) {
      runCatching {
        client.clearEventRequest(JdwpConstants.EVENT_BREAKPOINT, installed.requestId)
      }
    }
  }

  fun resume() {
    if (!client.isConnected) return
    clearActiveStepRequest()
    client.resumeVm()
    _snapshot.value = _snapshot.value.copy(
      state = DebugSessionState.RUNNING,
      pausedFilePath = null,
      pausedLineNumber = null,
      frames = emptyList(),
      variables = emptyList(),
      statusMessage = "Running ($targetPackage)"
    )
  }

  fun pause() {
    if (!client.isConnected) return
    client.suspendVm()
    refreshPausedState(preferredThreadId = null)
  }

  fun stepOver() = performStep(JdwpConstants.STEP_DEPTH_OVER)
  fun stepInto() = performStep(JdwpConstants.STEP_DEPTH_INTO)
  fun stepOut() = performStep(JdwpConstants.STEP_DEPTH_OUT)

  private fun performStep(depth: Int) {
    if (!client.isConnected) return
    val threadId = _snapshot.value.activeThreadId ?: _snapshot.value.threads.firstOrNull()?.id ?: return
    clearActiveStepRequest()
    activeStepRequestId = client.setSingleStep(threadId = threadId, depth = depth)
    client.resumeVm()
    _snapshot.value = _snapshot.value.copy(
      state = DebugSessionState.RUNNING,
      pausedFilePath = null,
      pausedLineNumber = null
    )
  }

  private fun clearActiveStepRequest() {
    val reqId = activeStepRequestId ?: return
    activeStepRequestId = null
    if (client.isConnected) {
      runCatching { client.clearEventRequest(JdwpConstants.EVENT_SINGLE_STEP, reqId) }
    }
  }

  /**
   * Selects a different thread while paused and refreshes its stack frames & local variables.
   */
  fun selectThread(threadId: Long) {
    if (!client.isConnected || _snapshot.value.state != DebugSessionState.PAUSED) return
    refreshPausedState(preferredThreadId = threadId)
  }

  /**
   * Selects a stack frame in the current thread and loads its local variables.
   */
  fun selectFrame(frameIndex: Int) {
    if (!client.isConnected || _snapshot.value.state != DebugSessionState.PAUSED) return
    val current = _snapshot.value
    val frame = current.frames.getOrNull(frameIndex) ?: return
    val variables = loadVariablesForFrame(frame)
    val resolvedFile = sourceFileResolver(frame.className, frame.sourceFile)
    _snapshot.value = current.copy(
      selectedFrameIndex = frameIndex,
      pausedFilePath = resolvedFile ?: current.pausedFilePath,
      pausedLineNumber = frame.lineNumber.takeIf { it > 0 } ?: current.pausedLineNumber,
      variables = variables
    )
  }

  /**
   * Lazily expands an object or array [variable] by querying its fields or elements over JDWP.
   */
  fun expandVariable(variable: DebugVariable): List<DebugVariable> {
    if (!client.isConnected || variable.objectId == 0L || !variable.isExpandable) {
      return emptyList()
    }
    return try {
      if (variable.tag == JdwpConstants.TAG_ARRAY) {
        expandArray(variable.objectId, variable.depth + 1)
      } else {
        expandObjectFields(variable.objectId, variable.depth + 1)
      }
    } catch (err: Throwable) {
      log.warn("Failed to expand variable '{}'", variable.name, err)
      emptyList()
    }
  }

  private fun expandArray(arrayId: Long, childDepth: Int): List<DebugVariable> {
    val len = client.arrayLength(arrayId)
    val fetchCount = len.coerceAtMost(MAX_ARRAY_PREVIEW)
    if (fetchCount <= 0) return emptyList()
    val values = client.arrayGetValues(arrayId, 0, fetchCount)
    return values.mapIndexed { idx, jdwpVal ->
      formatJdwpValue(name = "[$idx]", declaredType = "", value = jdwpVal, depth = childDepth)
    }
  }

  private fun expandObjectFields(objectId: Long, childDepth: Int): List<DebugVariable> {
    val (_, classId) = client.objectReferenceType(objectId)
    val fields = client.referenceTypeFields(classId)
      .filter { !Modifier.isStatic(it.modBits) }
    if (fields.isEmpty()) return emptyList()
    val values = client.objectGetValues(objectId, fields.map { it.fieldId })
    return fields.zip(values).map { (field, jdwpVal) ->
      formatJdwpValue(
        name = field.name,
        declaredType = JdwpConstants.formatSignature(field.signature),
        value = jdwpVal,
        depth = childDepth
      )
    }
  }

  private fun handleJdwpEvent(event: JdwpEvent) {
    when (event) {
      is JdwpEvent.BreakpointHit -> {
        scope.launch {
          refreshPausedState(preferredThreadId = event.threadId)
        }
      }
      is JdwpEvent.SingleStep -> {
        activeStepRequestId = null
        scope.launch {
          refreshPausedState(preferredThreadId = event.threadId)
        }
      }
      is JdwpEvent.ClassPrepare -> {
        scope.launch {
          val className = JdwpConstants.signatureToClassName(event.signature)
          val matching = deferredBreakpoints.values.filter { it.className == className }
          matching.forEach { bp ->
            val location = resolveLineLocation(
              JdwpClassInfo(event.refTypeTag, event.typeId, event.status),
              bp.lineNumber
            )
            if (location != null) {
              val reqId = runCatching { client.setBreakpoint(location) }.getOrNull()
              if (reqId != null) {
                val key = BreakpointKey(bp.filePath, bp.lineNumber)
                installedBreakpoints[key] = InstalledBreakpoint(bp.copy(verified = true), reqId)
                deferredBreakpoints.remove(key)
                onBreakpointVerificationChanged(bp.filePath, bp.lineNumber, true)
              }
            }
          }
          runCatching { client.threadResume(event.threadId) }
        }
      }
      is JdwpEvent.VmStart -> {
        // Initial VM_START event; ignore or resume if already running
      }
      is JdwpEvent.VmDeath -> {
        _snapshot.value = DebugSessionSnapshot(
          state = DebugSessionState.DISCONNECTED,
          statusMessage = "Target VM exited"
        )
      }
    }
  }

  private fun refreshPausedState(preferredThreadId: Long?) {
    if (!client.isConnected) return
    try {
      val threadIds = client.allThreads()
      val threads = threadIds.mapNotNull { tid ->
        runCatching {
          val name = client.threadName(tid)
          val status = client.threadStatus(tid)
          DebugThread(
            id = tid,
            name = name,
            status = JdwpConstants.threadStatusName(status.threadStatus),
            suspended = status.suspendStatus != 0
          )
        }.getOrNull()
      }

      val activeTid = preferredThreadId
        ?: threads.firstOrNull { it.name == "main" }?.id
        ?: threads.firstOrNull()?.id

      val rawFrames = if (activeTid != null) {
        runCatching { client.threadFrames(activeTid, 0, MAX_FRAMES) }.getOrDefault(emptyList())
      } else {
        emptyList()
      }

      val frames = rawFrames.map { frame ->
        val classId = frame.location.classId
        val methodId = frame.location.methodId
        val sig = classSignatureCache.computeIfAbsent(classId) {
          runCatching { client.referenceTypeSignature(it) }.getOrDefault("Ljava/lang/Object;")
        }
        val className = JdwpConstants.signatureToClassName(sig)
        val sourceFile = sourceFileCache.computeIfAbsent(classId) {
          client.referenceTypeSourceFile(it) ?: ""
        }.ifEmpty { null }
        val methods = methodCache.computeIfAbsent(classId) {
          runCatching { client.referenceTypeMethods(it) }.getOrDefault(emptyList())
        }
        val methodName = methods.firstOrNull { it.methodId == methodId }?.name ?: "<unknown>"
        val lineNumber = resolveLineNumber(classId, methodId, frame.location.codeIndex)
        DebugStackFrame(
          frameId = frame.frameId,
          threadId = activeTid ?: 0L,
          className = className,
          methodName = methodName,
          sourceFile = sourceFile,
          lineNumber = lineNumber,
          location = frame.location
        )
      }

      val topFrame = frames.firstOrNull()
      val variables = if (topFrame != null) loadVariablesForFrame(topFrame) else emptyList()
      val pausedFile = topFrame?.let { sourceFileResolver(it.className, it.sourceFile) }

      _snapshot.value = DebugSessionSnapshot(
        state = DebugSessionState.PAUSED,
        targetPackage = targetPackage,
        targetPid = targetPid,
        activeThreadId = activeTid,
        pausedFilePath = pausedFile,
        pausedLineNumber = topFrame?.lineNumber?.takeIf { it > 0 },
        threads = threads,
        frames = frames,
        selectedFrameIndex = 0,
        variables = variables,
        statusMessage = topFrame?.let { "Paused at ${it.sourceFile ?: it.className}:${it.lineNumber}" }
          ?: "Paused"
      )
    } catch (err: Throwable) {
      log.error("Failed to refresh paused debugger state", err)
    }
  }

  private fun loadVariablesForFrame(frame: DebugStackFrame): List<DebugVariable> {
    val result = mutableListOf<DebugVariable>()

    // 1. `this` reference (if instance method)
    val thisRef = client.stackFrameThisObject(frame.threadId, frame.frameId)
    if (thisRef != null && thisRef.objectId != 0L) {
      result.add(
        formatJdwpValue(
          name = "this",
          declaredType = frame.className.substringAfterLast('.'),
          value = thisRef,
          depth = 0
        )
      )
    }

    // 2. Local variables active at current codeIndex
    val varTable = client.methodVariableTable(frame.location.classId, frame.location.methodId)
    val activeVars = varTable.filter { v ->
      v.name != "this" &&
        frame.location.codeIndex >= v.codeIndex &&
        frame.location.codeIndex <= (v.codeIndex + v.length)
    }
    if (activeVars.isEmpty()) {
      return result
    }

    val slots = activeVars.map { it.slot to signatureTag(it.signature) }
    val values = runCatching {
      client.stackFrameGetValues(frame.threadId, frame.frameId, slots)
    }.getOrDefault(emptyList())

    activeVars.zip(values).forEach { (varInfo, value) ->
      result.add(
        formatJdwpValue(
          name = varInfo.name,
          declaredType = JdwpConstants.formatSignature(varInfo.signature),
          value = value,
          depth = 0
        )
      )
    }

    return result
  }

  private fun formatJdwpValue(
    name: String,
    declaredType: String,
    value: JdwpValue,
    depth: Int
  ): DebugVariable {
    return when (value) {
      is JdwpValue.Primitive -> DebugVariable(
        name = name,
        typeName = declaredType.ifEmpty { primitiveTypeName(value.tag) },
        value = value.formatted,
        tag = value.tag,
        depth = depth
      )
      is JdwpValue.ObjectRef -> {
        if (value.objectId == 0L) {
          DebugVariable(
            name = name,
            typeName = declaredType.ifEmpty { "Object" },
            value = "null",
            tag = value.tag,
            objectId = 0L,
            isExpandable = false,
            depth = depth
          )
        } else if (value.tag == JdwpConstants.TAG_STRING) {
          val str = runCatching { client.stringValue(value.objectId) }.getOrDefault("<String>")
          DebugVariable(
            name = name,
            typeName = "String",
            value = "\"$str\"",
            tag = value.tag,
            objectId = value.objectId,
            isExpandable = false,
            depth = depth
          )
        } else if (value.tag == JdwpConstants.TAG_ARRAY) {
          val len = runCatching { client.arrayLength(value.objectId) }.getOrDefault(-1)
          val typeLabel = declaredType.ifEmpty { "Array" }
          DebugVariable(
            name = name,
            typeName = typeLabel,
            value = "$typeLabel[$len]",
            tag = value.tag,
            objectId = value.objectId,
            isExpandable = len > 0,
            depth = depth
          )
        } else {
          val runtimeType = runCatching {
            val (_, classId) = client.objectReferenceType(value.objectId)
            val sig = classSignatureCache.computeIfAbsent(classId) {
              client.referenceTypeSignature(it)
            }
            JdwpConstants.signatureToClassName(sig).substringAfterLast('.')
          }.getOrDefault(declaredType.ifEmpty { "Object" })

          DebugVariable(
            name = name,
            typeName = declaredType.ifEmpty { runtimeType },
            value = "$runtimeType@${java.lang.Long.toHexString(value.objectId)}",
            tag = value.tag,
            objectId = value.objectId,
            isExpandable = true,
            depth = depth
          )
        }
      }
    }
  }

  private fun resolveLineLocation(classInfo: JdwpClassInfo, targetLine: Int): JdwpLocation? {
    val methods = methodCache.computeIfAbsent(classInfo.typeId) {
      runCatching { client.referenceTypeMethods(it) }.getOrDefault(emptyList())
    }
    for (method in methods) {
      val lines = lineTableCache.computeIfAbsent(classInfo.typeId to method.methodId) {
        client.methodLineTable(classInfo.typeId, method.methodId)
      }
      val exact = lines.firstOrNull { it.lineNumber == targetLine }
      if (exact != null) {
        return JdwpLocation(
          typeTag = classInfo.refTypeTag,
          classId = classInfo.typeId,
          methodId = method.methodId,
          codeIndex = exact.codeIndex
        )
      }
    }
    return null
  }

  private fun resolveLineNumber(classId: Long, methodId: Long, codeIndex: Long): Int {
    val lines = lineTableCache.computeIfAbsent(classId to methodId) {
      client.methodLineTable(classId, methodId)
    }
    if (lines.isEmpty()) return -1
    var bestLine = lines.first().lineNumber
    for (entry in lines) {
      if (entry.codeIndex <= codeIndex) {
        bestLine = entry.lineNumber
      } else {
        break
      }
    }
    return bestLine
  }

  private fun signatureTag(signature: String): Byte {
    return when (signature.firstOrNull()) {
      'B' -> JdwpConstants.TAG_BYTE
      'C' -> JdwpConstants.TAG_CHAR
      'D' -> JdwpConstants.TAG_DOUBLE
      'F' -> JdwpConstants.TAG_FLOAT
      'I' -> JdwpConstants.TAG_INT
      'J' -> JdwpConstants.TAG_LONG
      'S' -> JdwpConstants.TAG_SHORT
      'Z' -> JdwpConstants.TAG_BOOLEAN
      '[' -> JdwpConstants.TAG_ARRAY
      else -> JdwpConstants.TAG_OBJECT
    }
  }

  private fun primitiveTypeName(tag: Byte): String = when (tag) {
    JdwpConstants.TAG_BYTE -> "byte"
    JdwpConstants.TAG_BOOLEAN -> "boolean"
    JdwpConstants.TAG_CHAR -> "char"
    JdwpConstants.TAG_SHORT -> "short"
    JdwpConstants.TAG_INT -> "int"
    JdwpConstants.TAG_LONG -> "long"
    JdwpConstants.TAG_FLOAT -> "float"
    JdwpConstants.TAG_DOUBLE -> "double"
    else -> "void"
  }

  /**
   * Cleanly clears event requests, detaches via `VirtualMachine.Dispose`, and closes the socket.
   */
  override fun close() {
    clearActiveStepRequest()
    if (client.isConnected) {
      installedBreakpoints.values.forEach { installed ->
        runCatching {
          client.clearEventRequest(JdwpConstants.EVENT_BREAKPOINT, installed.requestId)
        }
      }
      classPrepareRequests.values.filter { it >= 0 }.forEach { reqId ->
        runCatching {
          client.clearEventRequest(JdwpConstants.EVENT_CLASS_PREPARE, reqId)
        }
      }
      runCatching { client.dispose() }
    }
    installedBreakpoints.clear()
    deferredBreakpoints.clear()
    classPrepareRequests.clear()
    client.close()
    scope.cancel()
    _snapshot.value = DebugSessionSnapshot(state = DebugSessionState.DISCONNECTED)
  }

  companion object {
    private const val MAX_FRAMES = 64
    private const val MAX_ARRAY_PREVIEW = 50
  }
}
