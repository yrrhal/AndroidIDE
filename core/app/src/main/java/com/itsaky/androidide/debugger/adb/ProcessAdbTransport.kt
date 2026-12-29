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
import com.itsaky.androidide.utils.Environment
import org.slf4j.LoggerFactory
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * ADB transport backed by the local `adb` CLI executable (e.g. Termux `android-tools` in
 * `$PREFIX/bin/adb` or `PATH`), supporting Android 11+ TLS/SPAKE2 wireless pairing and JDWP
 * forwarding.
 */
class ProcessAdbTransport(
  private val adbBinaryProvider: () -> File? = { locateAdbBinary() },
  private val timeoutSeconds: Long = 10L
) : AdbTransport {

  private val log = LoggerFactory.getLogger(ProcessAdbTransport::class.java)

  override fun isAvailable(): Boolean = adbBinaryProvider() != null

  override fun pair(host: String, port: Int, pairingCode: String): AdbCommandResult {
    return runAdb(listOf("pair", "$host:$port", pairingCode))
  }

  override fun connect(host: String, port: Int): AdbCommandResult {
    val res = runAdb(listOf("connect", "$host:$port"))
    val connected = res.success &&
      (res.output.contains("connected to", ignoreCase = true) ||
        res.output.contains("already connected", ignoreCase = true))
    return if (connected) res else res.copy(
      success = false,
      error = res.error.ifBlank { res.output.ifBlank { "Failed to connect to $host:$port" } }
    )
  }

  override fun listConnectedDevices(): List<String> {
    val res = runAdb(listOf("devices"))
    if (!res.success) return emptyList()
    return AdbServerSocketTransport.parseDevicesOutput(res.output)
  }

  override fun listDebuggableProcesses(serial: String?): List<DebuggableProcess> {
    val prefix = serialArgs(serial)
    // `adb jdwp` does not exit on its own, so run with short timeout and capture printed PIDs
    val jdwpResult = runAdb(prefix + listOf("jdwp"), customTimeoutMs = 600L)
    val pids = jdwpResult.output.lineSequence()
      .map { it.trim() }
      .mapNotNull { it.toIntOrNull() }
      .toSet()

    if (pids.isEmpty()) return emptyList()

    val psRes = runAdb(prefix + listOf("shell", "ps", "-A", "-o", "PID,NAME"))
    val psOutput = if (psRes.success && psRes.output.isNotBlank()) {
      psRes.output
    } else {
      runAdb(prefix + listOf("shell", "ps")).output
    }
    return AdbServerSocketTransport.parseDebuggableProcesses(pids, psOutput)
  }

  override fun forwardJdwp(localPort: Int, pid: Int, serial: String?): AdbCommandResult {
    return runAdb(serialArgs(serial) + listOf("forward", "tcp:$localPort", "jdwp:$pid"))
  }

  override fun removeForward(localPort: Int, serial: String?): AdbCommandResult {
    return runAdb(serialArgs(serial) + listOf("forward", "--remove", "tcp:$localPort"))
  }

  override fun launchWaitForDebugger(
    packageName: String,
    launcherActivity: String?,
    serial: String?
  ): AdbCommandResult {
    val prefix = serialArgs(serial)
    runAdb(prefix + listOf("shell", "am", "set-debug-app", "-w", packageName))
    val args = if (!launcherActivity.isNullOrBlank()) {
      prefix + listOf("shell", "am", "start", "-D", "-n", "$packageName/$launcherActivity")
    } else {
      prefix + listOf("shell", "monkey", "-p", packageName, "-c", "android.intent.category.LAUNCHER", "1")
    }
    return runAdb(args)
  }

  private fun serialArgs(serial: String?): List<String> {
    return if (!serial.isNullOrBlank()) listOf("-s", serial) else emptyList()
  }

  private fun runAdb(args: List<String>, customTimeoutMs: Long? = null): AdbCommandResult {
    val adb = adbBinaryProvider()
      ?: return AdbCommandResult(false, error = "ADB binary not found")

    return try {
      val cmd = mutableListOf(adb.absolutePath).apply { addAll(args) }
      val pb = ProcessBuilder(cmd)
      pb.redirectErrorStream(false)
      val proc = pb.start()
      val timeout = customTimeoutMs ?: (timeoutSeconds * 1000L)
      val finished = proc.waitFor(timeout, TimeUnit.MILLISECONDS)
      if (!finished) {
        proc.destroyForcibly()
      }
      val stdout = runCatching { proc.inputStream.bufferedReader().readText() }.getOrDefault("")
      val stderr = runCatching { proc.errorStream.bufferedReader().readText() }.getOrDefault("")
      val ok = if (customTimeoutMs != null) stdout.isNotBlank() || (finished && proc.exitValue() == 0) else (finished && proc.exitValue() == 0)
      AdbCommandResult(success = ok, output = stdout.trim(), error = stderr.trim())
    } catch (err: Throwable) {
      log.warn("Failed to run adb {}", args, err)
      AdbCommandResult(false, error = err.message ?: "Failed to execute adb")
    }
  }

  companion object {
    fun locateAdbBinary(): File? {
      val candidates = mutableListOf<File>()
      runCatching {
        Environment.BIN_DIR?.let { candidates.add(File(it, "adb")) }
      }
      val pathEnv = System.getenv("PATH") ?: ""
      pathEnv.split(File.pathSeparator).filter { it.isNotBlank() }.forEach { dir ->
        candidates.add(File(dir, "adb"))
      }
      return candidates.firstOrNull { it.exists() && it.isFile && it.canExecute() }
    }
  }
}
