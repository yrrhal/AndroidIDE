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
import com.itsaky.androidide.debugger.adb.AdbCommandResult
import com.itsaky.androidide.debugger.adb.AdbServerSocketTransport
import com.itsaky.androidide.debugger.adb.AdbTransport
import com.itsaky.androidide.debugger.adb.WirelessAdbManager
import com.itsaky.androidide.debugger.model.DebugPreconditionResult
import com.itsaky.androidide.debugger.model.DebuggableProcess
import org.junit.Test
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean

class WirelessAdbManagerTest {

  @Test
  fun `precondition checks fail clearly on release variants and unpaired wireless ADB`() {
    val fakeTransport = FakeAdbTransport(available = true, devices = emptyList())
    val manager = WirelessAdbManager(primaryTransport = fakeTransport, fallbackTransport = fakeTransport)

    val releaseResult = manager.checkPreconditions("release")
    assertThat(releaseResult).isInstanceOf(DebugPreconditionResult.NotDebuggable::class.java)

    val flavorReleaseResult = manager.checkPreconditions("freeRelease")
    assertThat(flavorReleaseResult).isInstanceOf(DebugPreconditionResult.NotDebuggable::class.java)

    val unpairedResult = manager.checkPreconditions("debug")
    assertThat(unpairedResult).isInstanceOf(DebugPreconditionResult.WirelessAdbNotPaired::class.java)

    val unavailableTransport = FakeAdbTransport(available = false, devices = emptyList())
    val unavailableManager = WirelessAdbManager(unavailableTransport, unavailableTransport)
    assertThat(unavailableManager.checkPreconditions("debug"))
      .isInstanceOf(DebugPreconditionResult.AdbUnavailable::class.java)

    val connectedTransport = FakeAdbTransport(available = true, devices = listOf("127.0.0.1:41234"))
    val readyManager = WirelessAdbManager(connectedTransport, connectedTransport)
    assertThat(readyManager.checkPreconditions("debug")).isEqualTo(DebugPreconditionResult.Ready)
  }

  @Test
  fun `parses adb devices and debuggable jdwp processes accurately`() {
    val devices = AdbServerSocketTransport.parseDevicesOutput(
      """
      List of devices attached
      127.0.0.1:37215	device
      emulator-5554	offline
      """.trimIndent()
    )
    assertThat(devices).containsExactly("127.0.0.1:37215")

    val ps = """
      PID NAME
      1201 com.example.myapp
      1202 com.example.myapp:remote
      9999 com.android.systemui
    """.trimIndent()
    val procs = AdbServerSocketTransport.parseDebuggableProcesses(setOf(1201, 1202), ps)
    assertThat(procs).containsExactly(
      DebuggableProcess(1201, "com.example.myapp", "com.example.myapp"),
      DebuggableProcess(1202, "com.example.myapp", "com.example.myapp:remote")
    )
  }

  @Test
  fun `adb smart socket transport speaks 4-hex-len protocol over loopback`() {
    val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    val running = AtomicBoolean(true)
    val thread = Thread {
      while (running.get() && !server.isClosed) {
        try {
          val sock = server.accept()
          sock.use {
            val inp = it.getInputStream()
            val out = it.getOutputStream()
            val cmd = readAdbCmd(inp) ?: return@use
            when {
              cmd == "host:devices" -> writeOkay(out, "127.0.0.1:41555\tdevice\n")
              cmd.startsWith("host:pair:") -> writeOkay(out, "Successfully paired")
              cmd.startsWith("host:connect:") -> writeOkay(out, "connected to 127.0.0.1:41555")
              cmd.contains(":forward:") -> writeOkay(out, "")
              cmd.contains(":killforward:") -> writeOkay(out, "")
              else -> {
                out.write("FAIL0007unknown".toByteArray(Charsets.US_ASCII))
                out.flush()
              }
            }
          }
        } catch (_: Throwable) {
        }
      }
    }.apply {
      isDaemon = true
      start()
    }

    try {
      val transport = AdbServerSocketTransport(host = "127.0.0.1", port = server.localPort)
      assertThat(transport.isAvailable()).isTrue()
      assertThat(transport.pair("127.0.0.1", 37111, "123456").success).isTrue()
      assertThat(transport.connect("127.0.0.1", 41555).success).isTrue()
      assertThat(transport.listConnectedDevices()).containsExactly("127.0.0.1:41555")
      assertThat(transport.forwardJdwp(18700, 1201, "127.0.0.1:41555").success).isTrue()
      assertThat(transport.removeForward(18700, "127.0.0.1:41555").success).isTrue()
    } finally {
      running.set(false)
      server.close()
      thread.join(500)
    }
  }

  private fun readAdbCmd(inp: InputStream): String? {
    val lenBuf = ByteArray(4)
    if (inp.read(lenBuf) != 4) return null
    val len = String(lenBuf, Charsets.US_ASCII).toIntOrNull(16) ?: return null
    val data = ByteArray(len)
    var read = 0
    while (read < len) {
      val n = inp.read(data, read, len - read)
      if (n < 0) return null
      read += n
    }
    return String(data, Charsets.UTF_8)
  }

  private fun writeOkay(out: OutputStream, payload: String) {
    out.write("OKAY".toByteArray(Charsets.US_ASCII))
    if (payload.isNotEmpty()) {
      val bytes = payload.toByteArray(Charsets.UTF_8)
      out.write("%04x".format(bytes.size).toByteArray(Charsets.US_ASCII))
      out.write(bytes)
    }
    out.flush()
  }

  private class FakeAdbTransport(
    private val available: Boolean,
    private val devices: List<String>
  ) : AdbTransport {
    override fun isAvailable(): Boolean = available
    override fun pair(host: String, port: Int, pairingCode: String) = AdbCommandResult(true)
    override fun connect(host: String, port: Int) = AdbCommandResult(true)
    override fun listConnectedDevices(): List<String> = devices
    override fun listDebuggableProcesses(serial: String?): List<DebuggableProcess> = emptyList()
    override fun forwardJdwp(localPort: Int, pid: Int, serial: String?) = AdbCommandResult(true)
    override fun removeForward(localPort: Int, serial: String?) = AdbCommandResult(true)
    override fun launchWaitForDebugger(packageName: String, launcherActivity: String?, serial: String?) =
      AdbCommandResult(true)
  }
}
