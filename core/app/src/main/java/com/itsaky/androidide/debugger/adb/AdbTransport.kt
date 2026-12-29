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

/**
 * Result of an ADB transport operation.
 */
data class AdbCommandResult(
  val success: Boolean,
  val output: String = "",
  val error: String = ""
)

/**
 * Abstraction over local Wireless ADB operations (pairing, connecting, discovering debuggable
 * processes, JDWP port forwarding, and wait-for-debugger app launches).
 */
interface AdbTransport {

  /**
   * Returns `true` if this transport is available on the device (e.g. ADB server reachable or
   * `adb` executable present).
   */
  fun isAvailable(): Boolean

  /**
   * Pairs with Android 11+ Wireless Debugging at [host]:[port] using the 6-digit [pairingCode].
   */
  fun pair(host: String, port: Int, pairingCode: String): AdbCommandResult

  /**
   * Connects to Wireless Debugging at [host]:[port].
   */
  fun connect(host: String, port: Int): AdbCommandResult

  /**
   * Lists connected ADB device serials in `device` (online) state.
   */
  fun listConnectedDevices(): List<String>

  /**
   * Lists currently running debuggable processes on [serial] (or the sole connected device).
   */
  fun listDebuggableProcesses(serial: String? = null): List<DebuggableProcess>

  /**
   * Forwards local loopback `tcp:[localPort]` to `jdwp:[pid]` on [serial].
   */
  fun forwardJdwp(localPort: Int, pid: Int, serial: String? = null): AdbCommandResult

  /**
   * Removes an existing local TCP port forward `tcp:[localPort]`.
   */
  fun removeForward(localPort: Int, serial: String? = null): AdbCommandResult

  /**
   * Launches [packageName] in debug mode (`am start -D` / `am set-debug-app -w`) so ART waits for
   * the debugger to attach.
   */
  fun launchWaitForDebugger(
    packageName: String,
    launcherActivity: String? = null,
    serial: String? = null
  ): AdbCommandResult
}
