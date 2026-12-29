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

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import com.itsaky.androidide.debugger.model.AdbEndpoint
import com.itsaky.androidide.debugger.model.DebugPreconditionResult
import com.itsaky.androidide.debugger.model.DebuggableProcess
import org.slf4j.LoggerFactory
import java.io.File
import java.net.ServerSocket

/**
 * Manages Wireless ADB pairing, loopback connection (Android 11+ / API 30+), mDNS discovery of
 * `_adb-tls-pairing._tcp.` and `_adb-tls-connect._tcp.`, debuggable process discovery,
 * JDWP socket port forwarding, and pre-launch precondition validation.
 */
class WirelessAdbManager(
  private val primaryTransport: AdbTransport = ProcessAdbTransport(),
  private val fallbackTransport: AdbTransport = AdbServerSocketTransport()
) {

  private val log = LoggerFactory.getLogger(WirelessAdbManager::class.java)

  @Volatile
  var lastConnectedSerial: String? = null
    private set

  @Volatile
  var isPaired: Boolean = false
    private set

  private var nsdManager: NsdManager? = null
  private val activeDiscoveryListeners = mutableListOf<NsdManager.DiscoveryListener>()

  private fun activeTransport(): AdbTransport? {
    return when {
      primaryTransport.isAvailable() -> primaryTransport
      fallbackTransport.isAvailable() -> fallbackTransport
      else -> null
    }
  }

  fun isAdbAvailable(): Boolean = activeTransport() != null

  /**
   * Pairs with Android 11+ Wireless Debugging on [host]:[port] using [pairingCode].
   */
  fun pair(host: String, port: Int, pairingCode: String): AdbCommandResult {
    val transport = activeTransport()
      ?: return AdbCommandResult(
        false,
        error = "ADB is unavailable. Install android-tools in Terminal or start a local ADB server."
      )
    val result = transport.pair(host.ifBlank { DEFAULT_LOOPBACK_HOST }, port, pairingCode.trim())
    if (result.success) {
      isPaired = true
    }
    return result
  }

  /**
   * Connects to Wireless Debugging on [host]:[port] over local loopback.
   */
  fun connect(host: String, port: Int): AdbCommandResult {
    val transport = activeTransport()
      ?: return AdbCommandResult(
        false,
        error = "ADB is unavailable. Install android-tools in Terminal or start a local ADB server."
      )
    val targetHost = host.ifBlank { DEFAULT_LOOPBACK_HOST }
    val result = transport.connect(targetHost, port)
    if (result.success) {
      isPaired = true
      lastConnectedSerial = "$targetHost:$port"
    }
    return result
  }

  fun listConnectedDevices(): List<String> {
    val transport = activeTransport() ?: return emptyList()
    val devices = transport.listConnectedDevices()
    if (devices.isNotEmpty()) {
      isPaired = true
      if (lastConnectedSerial == null || lastConnectedSerial !in devices) {
        lastConnectedSerial = devices.first()
      }
    }
    return devices
  }

  fun listDebuggableProcesses(serial: String? = lastConnectedSerial): List<DebuggableProcess> {
    val transport = activeTransport() ?: return emptyList()
    val resolvedSerial = serial ?: listConnectedDevices().firstOrNull()
    return transport.listDebuggableProcesses(resolvedSerial)
  }

  /**
   * Allocates a free local TCP port on `127.0.0.1` and forwards it to `jdwp:[pid]`.
   *
   * @return The forwarded local TCP port, or `null` if forwarding failed.
   */
  fun forwardJdwpForPid(pid: Int, serial: String? = lastConnectedSerial): Result<Int> {
    val transport = activeTransport()
      ?: return Result.failure(IllegalStateException("ADB transport is unavailable"))
    val resolvedSerial = serial ?: listConnectedDevices().firstOrNull()
      ?: return Result.failure(IllegalStateException("No wireless ADB device connected"))

    val localPort = allocateFreeLoopbackPort()
    val res = transport.forwardJdwp(localPort, pid, resolvedSerial)
    return if (res.success) {
      Result.success(localPort)
    } else {
      Result.failure(IllegalStateException("Failed to forward JDWP for PID $pid: ${res.error.ifBlank { res.output }}"))
    }
  }

  fun removeForward(localPort: Int, serial: String? = lastConnectedSerial) {
    val transport = activeTransport() ?: return
    runCatching {
      transport.removeForward(localPort, serial ?: lastConnectedSerial)
    }
  }

  fun launchWaitForDebugger(
    packageName: String,
    launcherActivity: String? = null,
    serial: String? = lastConnectedSerial
  ): AdbCommandResult {
    val transport = activeTransport()
      ?: return AdbCommandResult(false, error = "ADB transport is unavailable")
    val resolvedSerial = serial ?: listConnectedDevices().firstOrNull()
      ?: return AdbCommandResult(false, error = "No wireless ADB device connected")
    return transport.launchWaitForDebugger(packageName, launcherActivity, resolvedSerial)
  }

  /**
   * Validates preconditions before building/launching a debug session:
   * 1. Selected build variant must be debuggable (non-release).
   * 2. If [apkFile] is provided, checks `ApplicationInfo.FLAG_DEBUGGABLE` on the APK.
   * 3. ADB transport must be available and Wireless Debugging must be paired/connected.
   */
  fun checkPreconditions(
    variantName: String,
    apkFile: File? = null,
    context: Context? = null
  ): DebugPreconditionResult {
    if (!isVariantNameDebuggable(variantName)) {
      return DebugPreconditionResult.NotDebuggable(
        variantName = variantName,
        message = "The selected build variant '$variantName' is not debuggable. Switch to a debug variant in the Build Variants sidebar before debugging."
      )
    }

    if (apkFile != null && context != null && !isApkDebuggable(context, apkFile)) {
      return DebugPreconditionResult.NotDebuggable(
        variantName = variantName,
        message = "The built APK '${apkFile.name}' does not have android:debuggable=\"true\". Ensure your build type enables debugging."
      )
    }

    if (!isAdbAvailable()) {
      return DebugPreconditionResult.AdbUnavailable(
        message = "ADB is unavailable. Install android-tools in Terminal or start a local ADB server on port 5037."
      )
    }

    val devices = listConnectedDevices()
    if (devices.isEmpty()) {
      return DebugPreconditionResult.WirelessAdbNotPaired(
        message = "Wireless ADB is not paired or connected. Enable Developer Options > Wireless debugging on Android 11+ and pair this device in the Debugger tab."
      )
    }

    return DebugPreconditionResult.Ready
  }

  /**
   * Starts Android 11+ mDNS discovery for `_adb-tls-pairing._tcp.` and `_adb-tls-connect._tcp.`.
   */
  fun startMdnsDiscovery(
    context: Context,
    onPairingServiceFound: (AdbEndpoint) -> Unit,
    onConnectServiceFound: (AdbEndpoint) -> Unit
  ) {
    stopMdnsDiscovery()
    val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
    nsdManager = manager

    discoverServiceType(manager, SERVICE_TYPE_PAIRING, onPairingServiceFound)
    discoverServiceType(manager, SERVICE_TYPE_CONNECT, onConnectServiceFound)
  }

  fun stopMdnsDiscovery() {
    val manager = nsdManager ?: return
    activeDiscoveryListeners.forEach { listener ->
      runCatching { manager.stopServiceDiscovery(listener) }
    }
    activeDiscoveryListeners.clear()
  }

  @Suppress("DEPRECATION")
  private fun discoverServiceType(
    manager: NsdManager,
    serviceType: String,
    onFound: (AdbEndpoint) -> Unit
  ) {
    val listener = object : NsdManager.DiscoveryListener {
      override fun onStartDiscoveryFailed(type: String?, errorCode: Int) {
        log.debug("mDNS start discovery failed for {}: {}", type, errorCode)
      }

      override fun onStopDiscoveryFailed(type: String?, errorCode: Int) {}
      override fun onDiscoveryStarted(type: String?) {}
      override fun onDiscoveryStopped(type: String?) {}
      override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}

      override fun onServiceFound(serviceInfo: NsdServiceInfo) {
        try {
          manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {}
            override fun onServiceResolved(info: NsdServiceInfo) {
              val host = info.host?.hostAddress ?: DEFAULT_LOOPBACK_HOST
              val port = info.port
              if (port > 0) {
                onFound(AdbEndpoint(host = host, port = port, serviceName = info.serviceName))
              }
            }
          })
        } catch (err: Throwable) {
          log.debug("Failed to resolve mDNS service {}", serviceInfo.serviceName, err)
        }
      }
    }

    runCatching {
      manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
      activeDiscoveryListeners.add(listener)
    }
  }

  companion object {
    const val DEFAULT_LOOPBACK_HOST = "127.0.0.1"
    const val SERVICE_TYPE_PAIRING = "_adb-tls-pairing._tcp."
    const val SERVICE_TYPE_CONNECT = "_adb-tls-connect._tcp."

    fun allocateFreeLoopbackPort(): Int {
      return ServerSocket(0).use { it.localPort }
    }

    /**
     * Heuristic check on Gradle build variant name before assembling.
     * Release/benchmark variants are non-debuggable by default.
     */
    fun isVariantNameDebuggable(variantName: String): Boolean {
      val trimmed = variantName.trim()
      if (trimmed.isEmpty()) return false
      if (trimmed.endsWith("release", ignoreCase = true) ||
        trimmed.equals("release", ignoreCase = true) ||
        trimmed.endsWith("benchmark", ignoreCase = true)
      ) {
        return false
      }
      return true
    }

    @Suppress("DEPRECATION")
    fun isApkDebuggable(context: Context, apkFile: File): Boolean {
      if (!apkFile.exists()) return false
      val pm = context.packageManager
      val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(0))
      } else {
        pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
      }
      val flags = pkgInfo?.applicationInfo?.flags ?: return false
      return (flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    @Suppress("DEPRECATION")
    fun isInstalledPackageDebuggable(context: Context, packageName: String): Boolean {
      return try {
        val pm = context.packageManager
        val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
        } else {
          pm.getApplicationInfo(packageName, 0)
        }
        (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
      } catch (_: Throwable) {
        false
      }
    }
  }
}
