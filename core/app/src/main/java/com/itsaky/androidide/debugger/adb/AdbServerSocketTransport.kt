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

package com.itsaky.androidide.debugger.adb

import com.itsaky.androidide.debugger.model.DebuggableProcess
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * ADB transport that communicates directly with a local ADB server over TCP loopback
 * (`127.0.0.1:5037`) using the standard ADB smart-socket framing (`4-hex-len` + payload).
 */
class AdbServerSocketTransport(
  private val host: String = "127.0.0.1",
  private val port: Int = 5037,
  private val timeoutMs: Int = 3_000
) : AdbTransport {

  override fun isAvailable(): Boolean {
    return try {
      Socket().use { sock ->
        sock.connect(InetSocketAddress(host, port), 500)
        true
      }
    } catch (_: Throwable) {
      false
    }
  }

  override fun pair(host: String, port: Int, pairingCode: String): AdbCommandResult {
    return executeHostCommand("host:pair:$pairingCode:$host:$port")
  }

  override fun connect(host: String, port: Int): AdbCommandResult {
    return executeHostCommand("host:connect:$host:$port")
  }

  override fun listConnectedDevices(): List<String> {
    val result = executeHostCommand("host:devices")
    if (!result.success) return emptyList()
    return parseDevicesOutput(result.output)
  }

  override fun listDebuggableProcesses(serial: String?): List<DebuggableProcess> {
    val targetSerial = serial ?: listConnectedDevices().firstOrNull() ?: return emptyList()
    val jdwpPids = queryJdwpPids(targetSerial)
    val psOutput = executeShellCommand(targetSerial, "ps -A -o PID,NAME")
      .takeIf { it.success && it.output.isNotBlank() }?.output
      ?: executeShellCommand(targetSerial, "ps").output
    return parseDebuggableProcesses(jdwpPids, psOutput)
  }

  override fun forwardJdwp(localPort: Int, pid: Int, serial: String?): AdbCommandResult {
    val prefix = if (serial != null) "host-serial:$serial" else "host"
    return executeHostCommand("$prefix:forward:tcp:$localPort;jdwp:$pid")
  }

  override fun removeForward(localPort: Int, serial: String?): AdbCommandResult {
    val prefix = if (serial != null) "host-serial:$serial" else "host"
    return executeHostCommand("$prefix:killforward:tcp:$localPort")
  }

  override fun launchWaitForDebugger(
    packageName: String,
    launcherActivity: String?,
    serial: String?
  ): AdbCommandResult {
    val targetSerial = serial ?: listConnectedDevices().firstOrNull()
      ?: return AdbCommandResult(false, error = "No connected ADB device")

    executeShellCommand(targetSerial, "am set-debug-app -w $packageName")
    val launchCmd = if (!launcherActivity.isNullOrBlank()) {
      "am start -D -n $packageName/$launcherActivity"
    } else {
      "monkey -p $packageName -c android.intent.category.LAUNCHER 1"
    }
    return executeShellCommand(targetSerial, launchCmd)
  }

  private fun queryJdwpPids(serial: String): Set<Int> {
    return try {
      Socket().use { sock ->
        sock.soTimeout = timeoutMs
        sock.connect(InetSocketAddress(host, port), timeoutMs)
        val out = sock.getOutputStream()
        val inp = sock.getInputStream()

        writeAdbRequest(out, "host:transport:$serial")
        if (!readStatusOk(inp).first) return emptySet()

        writeAdbRequest(out, "jdwp")
        if (!readStatusOk(inp).first) return emptySet()

        // `jdwp` streams PIDs and may keep socket open briefly; read available output with short timeout
        sock.soTimeout = 400
        val raw = readRemainingQuietly(inp)
        raw.lineSequence()
          .map { it.trim() }
          .mapNotNull { it.toIntOrNull() }
          .toSet()
      }
    } catch (_: Throwable) {
      emptySet()
    }
  }

  private fun executeShellCommand(serial: String, command: String): AdbCommandResult {
    return try {
      Socket().use { sock ->
        sock.soTimeout = timeoutMs
        sock.connect(InetSocketAddress(host, port), timeoutMs)
        val out = sock.getOutputStream()
        val inp = sock.getInputStream()

        writeAdbRequest(out, "host:transport:$serial")
        val (tOk, tErr) = readStatusOk(inp)
        if (!tOk) {
          return AdbCommandResult(false, error = tErr)
        }

        writeAdbRequest(out, "shell:$command")
        val (sOk, sErr) = readStatusOk(inp)
        if (!sOk) {
          return AdbCommandResult(false, error = sErr)
        }

        val output = readRemainingQuietly(inp)
        AdbCommandResult(true, output = output)
      }
    } catch (err: Throwable) {
      AdbCommandResult(false, error = err.message ?: "ADB shell command failed")
    }
  }

  internal fun executeHostCommand(command: String): AdbCommandResult {
    return try {
      Socket().use { sock ->
        sock.soTimeout = timeoutMs
        sock.connect(InetSocketAddress(host, port), timeoutMs)
        val out = sock.getOutputStream()
        val inp = sock.getInputStream()

        writeAdbRequest(out, command)
        val (ok, errMsg) = readStatusOk(inp)
        if (!ok) {
          return AdbCommandResult(false, error = errMsg)
        }

        val payload = readLengthPrefixedPayload(inp)
        AdbCommandResult(true, output = payload)
      }
    } catch (err: Throwable) {
      AdbCommandResult(false, error = err.message ?: "ADB command failed")
    }
  }

  private fun writeAdbRequest(out: OutputStream, command: String) {
    val bytes = command.toByteArray(Charsets.UTF_8)
    val header = "%04x".format(bytes.size).toByteArray(Charsets.US_ASCII)
    out.write(header)
    out.write(bytes)
    out.flush()
  }

  private fun readStatusOk(inp: InputStream): Pair<Boolean, String> {
    val statusBytes = ByteArray(4)
    if (!readExact(inp, statusBytes)) {
      return false to "Unexpected EOF reading ADB status"
    }
    val status = String(statusBytes, Charsets.US_ASCII)
    return if (status == "OKAY") {
      true to ""
    } else {
      val reason = readLengthPrefixedPayload(inp)
      false to reason.ifEmpty { "ADB error: $status" }
    }
  }

  private fun readLengthPrefixedPayload(inp: InputStream): String {
    val lenBytes = ByteArray(4)
    if (!readExact(inp, lenBytes)) {
      return ""
    }
    val len = String(lenBytes, Charsets.US_ASCII).toIntOrNull(16) ?: return ""
    if (len <= 0) return ""
    val buf = ByteArray(len)
    if (!readExact(inp, buf)) {
      return ""
    }
    return String(buf, Charsets.UTF_8)
  }

  private fun readExact(inp: InputStream, buf: ByteArray): Boolean {
    var offset = 0
    while (offset < buf.size) {
      val n = try {
        inp.read(buf, offset, buf.size - offset)
      } catch (_: Throwable) {
        return false
      }
      if (n < 0) return false
      offset += n
    }
    return true
  }

  private fun readRemainingQuietly(inp: InputStream): String {
    val baos = ByteArrayOutputStream()
    val chunk = ByteArray(1024)
    while (true) {
      val n = try {
        inp.read(chunk)
      } catch (_: Throwable) {
        break
      }
      if (n <= 0) break
      baos.write(chunk, 0, n)
    }
    return baos.toString(Charsets.UTF_8.name())
  }

  companion object {
    fun parseDevicesOutput(output: String): List<String> {
      return output.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("List of devices") && !it.startsWith("*") }
        .mapNotNull { line ->
          val parts = line.split(Regex("\\s+"))
          if (parts.size >= 2 && parts[1] == "device") parts[0] else null
        }
        .toList()
    }

    fun parseDebuggableProcesses(jdwpPids: Set<Int>, psOutput: String): List<DebuggableProcess> {
      if (jdwpPids.isEmpty()) return emptyList()
      val pidToName = LinkedHashMap<Int, String>()
      psOutput.lineSequence().forEach { rawLine ->
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("PID") || line.startsWith("USER")) {
          return@forEach
        }
        val parts = line.split(Regex("\\s+"))
        if (parts.size >= 2) {
          val pid = parts[0].toIntOrNull() ?: parts[1].toIntOrNull()
          val name = parts.last()
          if (pid != null && name.isNotBlank()) {
            pidToName[pid] = name
          }
        }
      }
      return jdwpPids.sorted().mapNotNull { pid ->
        val procName = pidToName[pid] ?: return@mapNotNull null
        val pkgName = procName.substringBefore(':')
        DebuggableProcess(pid = pid, packageName = pkgName, processName = procName)
      }
    }
  }
}
