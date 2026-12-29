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

package com.itsaky.androidide.services.debugger

import com.itsaky.androidide.debugger.BreakpointManager
import com.itsaky.androidide.debugger.adb.AdbCommandResult
import com.itsaky.androidide.debugger.adb.WirelessAdbManager
import com.itsaky.androidide.debugger.model.DebugSessionSnapshot
import com.itsaky.androidide.debugger.model.DebugVariable
import com.itsaky.androidide.debugger.model.DebuggableProcess
import com.itsaky.androidide.lookup.Lookup
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Contract for AndroidIDE's foreground debugger service owning Wireless ADB, JDWP forwarding,
 * breakpoint synchronization, and active JDWP/JDI session lifecycle.
 */
interface IDebuggerService {

  val adbManager: WirelessAdbManager
  val breakpointManager: BreakpointManager
  val sessionSnapshot: StateFlow<DebugSessionSnapshot>
  val isSessionActive: Boolean

  fun setProjectDir(projectDir: File)

  suspend fun pairWirelessAdb(host: String, port: Int, pairingCode: String): AdbCommandResult
  suspend fun connectWirelessAdb(host: String, port: Int): AdbCommandResult
  suspend fun listDebuggableProcesses(): List<DebuggableProcess>

  /**
   * Launches [packageName] with wait-for-debugger support over Wireless ADB, polls for its JDWP
   * PID, forwards the JDWP socket, and attaches a session.
   */
  suspend fun launchAndAttach(packageName: String, launcherActivity: String? = null): Result<Unit>

  /**
   * Attaches to an already-running debuggable [process] without rebuilding or reinstalling.
   */
  suspend fun attachToProcess(process: DebuggableProcess): Result<Unit>

  fun resume()
  fun pause()
  fun stepOver()
  fun stepInto()
  fun stepOut()
  fun selectThread(threadId: Long)
  fun selectFrame(frameIndex: Int)
  suspend fun expandVariable(variable: DebugVariable): List<DebugVariable>
  fun stopSession()

  companion object {
    @JvmField
    val KEY_DEBUGGER_SERVICE = Lookup.Key<IDebuggerService>()
  }
}
