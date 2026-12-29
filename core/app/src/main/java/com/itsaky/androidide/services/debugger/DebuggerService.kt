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

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import androidx.core.app.NotificationManagerCompat
import com.itsaky.androidide.BuildConfig
import com.itsaky.androidide.app.BaseApplication
import com.itsaky.androidide.debugger.BreakpointManager
import com.itsaky.androidide.debugger.adb.AdbCommandResult
import com.itsaky.androidide.debugger.adb.WirelessAdbManager
import com.itsaky.androidide.debugger.jdwp.JdwpClient
import com.itsaky.androidide.debugger.jdwp.JdwpDebugSession
import com.itsaky.androidide.debugger.model.Breakpoint
import com.itsaky.androidide.debugger.model.DebugSessionSnapshot
import com.itsaky.androidide.debugger.model.DebugSessionState
import com.itsaky.androidide.debugger.model.DebugVariable
import com.itsaky.androidide.debugger.model.DebuggableProcess
import com.itsaky.androidide.lookup.Lookup
import com.itsaky.androidide.projects.IProjectManager
import com.itsaky.androidide.projects.android.AndroidModule
import com.itsaky.androidide.resources.R
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.File

/**
 * Foreground service owning the Wireless ADB connection, JDWP port forwarding, breakpoint sync,
 * and active JDWP/JDI session lifecycle while the debugged app runs in the foreground.
 *
 * Modeled after [com.itsaky.androidide.services.builder.GradleBuildService] and
 * [com.itsaky.androidide.services.log.LogReceiverService].
 */
class DebuggerService : Service(), IDebuggerService {

  inner class DebuggerServiceBinder : Binder() {
    val service: DebuggerService
      get() = this@DebuggerService
  }

  private val binder = DebuggerServiceBinder()
  private val serviceScope = CoroutineScope(
    SupervisorJob() + Dispatchers.IO + CoroutineName("DebuggerService")
  )

  override val adbManager = WirelessAdbManager()
  override val breakpointManager = BreakpointManager()

  private val _sessionSnapshot = MutableStateFlow(DebugSessionSnapshot())
  override val sessionSnapshot: StateFlow<DebugSessionSnapshot> = _sessionSnapshot.asStateFlow()

  private var activeSession: JdwpDebugSession? = null
  private var snapshotCollectorJob: Job? = null
  private var forwardedLocalPort: Int? = null
  private var isForegroundActive = false
  private var notificationManager: NotificationManager? = null

  override val isSessionActive: Boolean
    get() = activeSession?.isActive == true

  companion object {
    private val log = LoggerFactory.getLogger(DebuggerService::class.java)
    private const val NOTIFICATION_ID = 17572
    private const val LAUNCH_POLL_ATTEMPTS = 25
    private const val LAUNCH_POLL_DELAY_MS = 300L
  }

  override fun onCreate() {
    super.onCreate()
    notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    createNotificationChannel()
    Lookup.getDefault().update(IDebuggerService.KEY_DEBUGGER_SERVICE, this)
    log.info("DebuggerService created and registered in Lookup")
  }

  override fun onBind(intent: Intent?): IBinder = binder

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    super.onDestroy()
    stopSession()
    adbManager.stopMdnsDiscovery()
    serviceScope.cancel()
    Lookup.getDefault().unregister(IDebuggerService.KEY_DEBUGGER_SERVICE)
    log.info("DebuggerService destroyed")
  }

  override fun setProjectDir(projectDir: File) {
    breakpointManager.loadForProject(projectDir)
  }

  override suspend fun pairWirelessAdb(
    host: String,
    port: Int,
    pairingCode: String
  ): AdbCommandResult = withContext(Dispatchers.IO) {
    adbManager.pair(host, port, pairingCode)
  }

  override suspend fun connectWirelessAdb(host: String, port: Int): AdbCommandResult =
    withContext(Dispatchers.IO) {
      adbManager.connect(host, port)
    }

  override suspend fun listDebuggableProcesses(): List<DebuggableProcess> =
    withContext(Dispatchers.IO) {
      adbManager.listDebuggableProcesses()
    }

  override suspend fun launchAndAttach(
    packageName: String,
    launcherActivity: String?
  ): Result<Unit> = withContext(Dispatchers.IO) {
    if (!WirelessAdbManager.isInstalledPackageDebuggable(this@DebuggerService, packageName)) {
      val msg = "Package '$packageName' is not debuggable. Build and install a debug variant first."
      _sessionSnapshot.value = DebugSessionSnapshot(
        state = DebugSessionState.ERROR,
        errorMessage = msg
      )
      return@withContext Result.failure(IllegalStateException(msg))
    }

    stopSession()
    _sessionSnapshot.value = DebugSessionSnapshot(
      state = DebugSessionState.CONNECTING,
      targetPackage = packageName,
      statusMessage = "Launching $packageName in debug mode…"
    )
    promoteToForeground("Debugging $packageName (launching…)")

    val launchResult = adbManager.launchWaitForDebugger(packageName, launcherActivity)
    if (!launchResult.success) {
      val msg = "Failed to launch '$packageName' in debug mode: ${launchResult.error.ifBlank { launchResult.output }}"
      demoteForeground()
      _sessionSnapshot.value = DebugSessionSnapshot(
        state = DebugSessionState.ERROR,
        errorMessage = msg
      )
      return@withContext Result.failure(IllegalStateException(msg))
    }

    // Poll ADB JDWP process list until the launched process appears
    var targetProcess: DebuggableProcess? = null
    repeat(LAUNCH_POLL_ATTEMPTS) {
      val processes = adbManager.listDebuggableProcesses()
      targetProcess = processes.firstOrNull { it.packageName == packageName }
      if (targetProcess != null) {
        return@repeat
      }
      delay(LAUNCH_POLL_DELAY_MS)
    }

    val found = targetProcess ?: run {
      val msg = "Timed out waiting for debuggable process '$packageName' over Wireless ADB."
      demoteForeground()
      _sessionSnapshot.value = DebugSessionSnapshot(
        state = DebugSessionState.ERROR,
        errorMessage = msg
      )
      return@withContext Result.failure(IllegalStateException(msg))
    }

    attachInternal(found, resumeOnAttach = true)
  }

  override suspend fun attachToProcess(process: DebuggableProcess): Result<Unit> =
    withContext(Dispatchers.IO) {
      stopSession()
      _sessionSnapshot.value = DebugSessionSnapshot(
        state = DebugSessionState.CONNECTING,
        targetPackage = process.packageName,
        targetPid = process.pid,
        statusMessage = "Attaching to ${process.packageName} (PID ${process.pid})…"
      )
      promoteToForeground("Debugging ${process.packageName} (PID ${process.pid})")
      attachInternal(process, resumeOnAttach = false)
    }

  private fun attachInternal(process: DebuggableProcess, resumeOnAttach: Boolean): Result<Unit> {
    val forwardResult = adbManager.forwardJdwpForPid(process.pid)
    val localPort = forwardResult.getOrElse { err ->
      demoteForeground()
      _sessionSnapshot.value = DebugSessionSnapshot(
        state = DebugSessionState.ERROR,
        errorMessage = err.message ?: "Failed to forward JDWP socket"
      )
      return Result.failure(err)
    }
    forwardedLocalPort = localPort

    return try {
      val client = JdwpClient(host = WirelessAdbManager.DEFAULT_LOOPBACK_HOST, port = localPort)
      val session = JdwpDebugSession(
        client = client,
        targetPackage = process.packageName,
        targetPid = process.pid,
        sourceFileResolver = ::resolveSourceFilePath,
        onBreakpointVerificationChanged = { filePath, lineNumber, verified ->
          breakpointManager.setBreakpointVerified(filePath, lineNumber, verified)
        }
      )

      activeSession = session
      breakpointManager.activeSessionSync = object : BreakpointManager.ActiveSessionSync {
        override fun onBreakpointAdded(breakpoint: Breakpoint) {
          serviceScope.launch { session.installBreakpoint(breakpoint) }
        }

        override fun onBreakpointRemoved(filePath: String, lineNumber: Int) {
          serviceScope.launch { session.removeBreakpoint(filePath, lineNumber) }
        }
      }

      session.start(
        initialBreakpoints = breakpointManager.getAllBreakpoints(),
        resumeOnAttach = resumeOnAttach
      )

      snapshotCollectorJob?.cancel()
      snapshotCollectorJob = serviceScope.launch {
        session.snapshot.collect { snap ->
          _sessionSnapshot.value = snap
          if (snap.state == DebugSessionState.PAUSED) {
            updateNotification("Paused: ${snap.statusMessage ?: process.packageName}")
          } else if (snap.state == DebugSessionState.RUNNING) {
            updateNotification("Debugging ${process.packageName} (PID ${process.pid})")
          } else if (snap.state == DebugSessionState.DISCONNECTED) {
            cleanupForwardAndForeground()
          }
        }
      }

      Result.success(Unit)
    } catch (err: Throwable) {
      log.error("Failed to attach JDWP session to {}:{}", process.packageName, process.pid, err)
      stopSession()
      _sessionSnapshot.value = DebugSessionSnapshot(
        state = DebugSessionState.ERROR,
        errorMessage = err.message ?: "Failed to attach JDWP session"
      )
      Result.failure(err)
    }
  }

  override fun resume() {
    serviceScope.launch { activeSession?.resume() }
  }

  override fun pause() {
    serviceScope.launch { activeSession?.pause() }
  }

  override fun stepOver() {
    serviceScope.launch { activeSession?.stepOver() }
  }

  override fun stepInto() {
    serviceScope.launch { activeSession?.stepInto() }
  }

  override fun stepOut() {
    serviceScope.launch { activeSession?.stepOut() }
  }

  override fun selectThread(threadId: Long) {
    serviceScope.launch { activeSession?.selectThread(threadId) }
  }

  override fun selectFrame(frameIndex: Int) {
    serviceScope.launch { activeSession?.selectFrame(frameIndex) }
  }

  override suspend fun expandVariable(variable: DebugVariable): List<DebugVariable> =
    withContext(Dispatchers.IO) {
      activeSession?.expandVariable(variable) ?: emptyList()
    }

  override fun stopSession() {
    breakpointManager.activeSessionSync = null
    snapshotCollectorJob?.cancel()
    snapshotCollectorJob = null
    val session = activeSession
    activeSession = null
    runCatching { session?.close() }
    breakpointManager.clearVerificationStates()
    cleanupForwardAndForeground()
    _sessionSnapshot.value = DebugSessionSnapshot(state = DebugSessionState.DISCONNECTED)
  }

  private fun cleanupForwardAndForeground() {
    val port = forwardedLocalPort
    forwardedLocalPort = null
    if (port != null) {
      adbManager.removeForward(port)
    }
    demoteForeground()
  }

  private fun resolveSourceFilePath(className: String, sourceFile: String?): String? {
    val workspace = IProjectManager.getInstance().getWorkspace() ?: return null
    val packagePath = className.substringBeforeLast('.', "").replace('.', File.separatorChar)
    val simpleName = className.substringAfterLast('.').substringBefore('$')
    val candidateNames = buildList {
      if (!sourceFile.isNullOrBlank()) add(sourceFile)
      add("$simpleName.kt")
      add("$simpleName.java")
    }

    for (subProject in workspace.getSubProjects()) {
      val sourceDirs = when (subProject) {
        is AndroidModule -> subProject.getSourceDirectories()
        else -> emptySet()
      }
      for (srcDir in sourceDirs) {
        for (fileName in candidateNames) {
          val candidate = if (packagePath.isNotEmpty()) {
            File(File(srcDir, packagePath), fileName)
          } else {
            File(srcDir, fileName)
          }
          if (candidate.exists() && candidate.isFile) {
            return candidate.canonicalPath
          }
        }
      }
    }
    return null
  }

  private fun promoteToForeground(message: String) {
    try {
      startForeground(NOTIFICATION_ID, buildNotification(message))
      isForegroundActive = true
    } catch (err: Throwable) {
      log.warn("Failed to promote DebuggerService to foreground", err)
    }
  }

  private fun demoteForeground() {
    if (!isForegroundActive) return
    isForegroundActive = false
    runCatching {
      stopForeground(STOP_FOREGROUND_REMOVE)
    }
  }

  private fun updateNotification(message: String) {
    if (!isForegroundActive) return
    runCatching {
      notificationManager?.notify(NOTIFICATION_ID, buildNotification(message))
    }
  }

  private fun createNotificationChannel() {
    val channel = NotificationChannel(
      BaseApplication.NOTIFICATION_DEBUGGER_SERVICE,
      getString(R.string.title_debugger_service_notification_channel),
      NotificationManager.IMPORTANCE_LOW
    )
    NotificationManagerCompat.from(this).createNotificationChannel(channel)
  }

  private fun buildNotification(message: String): Notification {
    val launch = packageManager.getLaunchIntentForPackage(BuildConfig.APPLICATION_ID)
    val pendingIntent = if (launch != null) {
      PendingIntent.getActivity(
        this,
        0,
        launch,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      )
    } else {
      null
    }

    return Notification.Builder(this, BaseApplication.NOTIFICATION_DEBUGGER_SERVICE)
      .setSmallIcon(R.drawable.ic_bug)
      .setTicker(getString(R.string.title_debugger_service_notification_ticker))
      .setContentTitle(getString(R.string.title_debugger_service_notification))
      .setContentText(message)
      .setOngoing(true)
      .apply {
        if (pendingIntent != null) {
          setContentIntent(pendingIntent)
        }
      }
      .build()
  }
}
