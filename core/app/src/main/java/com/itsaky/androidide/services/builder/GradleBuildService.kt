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
package com.itsaky.androidide.services.builder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.text.TextUtils
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.blankj.utilcode.util.ResourceUtils
import com.blankj.utilcode.util.ZipUtils
import com.itsaky.androidide.BuildConfig
import com.itsaky.androidide.R.*
import com.itsaky.androidide.app.BaseApplication
import com.itsaky.androidide.lookup.Lookup
import com.itsaky.androidide.managers.ToolsManager
import com.itsaky.androidide.preferences.internal.BuildPreferences
import com.itsaky.androidide.preferences.internal.DevOpsPreferences
import com.itsaky.androidide.projects.builder.BuildService
import com.itsaky.androidide.projects.internal.ProjectManagerImpl
import com.itsaky.androidide.resources.R
import com.itsaky.androidide.services.ToolingServerNotStartedException
import com.itsaky.androidide.services.builder.ToolingServerRunner.OnServerStartListener
import com.itsaky.androidide.tasks.ifCancelledOrInterrupted
import com.itsaky.androidide.tasks.runOnUiThread
import com.itsaky.androidide.tooling.api.ForwardingToolingApiClient
import com.itsaky.androidide.tooling.api.IProject
import com.itsaky.androidide.tooling.api.IToolingApiClient
import com.itsaky.androidide.tooling.api.IToolingApiServer
import com.itsaky.androidide.tooling.api.LogSenderConfig.PROPERTY_LOGSENDER_ENABLED
import com.itsaky.androidide.tooling.api.messages.InitializeProjectParams
import com.itsaky.androidide.tooling.api.messages.LogMessageParams
import com.itsaky.androidide.tooling.api.messages.TaskExecutionMessage
import com.itsaky.androidide.tooling.api.messages.result.BuildCancellationRequestResult
import com.itsaky.androidide.tooling.api.messages.result.BuildInfo
import com.itsaky.androidide.tooling.api.messages.result.BuildResult
import com.itsaky.androidide.tooling.api.messages.result.GradleWrapperCheckResult
import com.itsaky.androidide.tooling.api.messages.result.InitializeResult
import com.itsaky.androidide.tooling.api.messages.result.TaskExecutionResult
import com.itsaky.androidide.tooling.api.models.ToolingServerMetadata
import com.itsaky.androidide.tooling.events.ProgressEvent
import com.itsaky.androidide.utils.ConnectionInfo
import com.itsaky.androidide.utils.Environment
import com.itsaky.androidide.utils.getConnectionInfo
import com.termux.shared.termux.shell.command.environment.TermuxShellEnvironment
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Objects
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

/**
 * A foreground service that handles interaction with the Gradle Tooling API.
 *
 * @author Akash Yadav
 */
class GradleBuildService :
  Service(), BuildService, IToolingApiClient, ToolingServerRunner.Observer {

  private var mBinder: GradleServiceBinder? = null
  @Volatile private var isToolingServerStarted = false
  private val _isBuildInProgress = AtomicBoolean(false)
  override val isBuildInProgress: Boolean
    get() = _isBuildInProgress.get()

  private val buildStateLock = Any()
  private var activeBuildFuture: CompletableFuture<*>? = null

  internal var toolingServerRunnerFactory:
    (OnServerStartListener?, ToolingServerRunner.Observer) -> ToolingServerRunner =
    { listener, observer ->
      ToolingServerRunner(listener, observer)
    }
  internal var envProvider: () -> Map<String, String> = {
    TermuxShellEnvironment().getEnvironment(this, false)
  }
  internal var connectionInfoProvider: () -> ConnectionInfo = {
    runCatching { getConnectionInfo(this) }.getOrDefault(ConnectionInfo.UNKNOWN)
  }

  @Volatile
  var lastBuildUsedOffline: Boolean = false
    private set

  @Volatile
  var lastBuildAutoOffline: Boolean = false
    private set

  private val buildPrepared = AtomicBoolean(false)
  private val pendingAutoOfflineNotice = AtomicBoolean(false)

  /**
   * We do not provide direct access to GradleBuildService instance to the Tooling API launcher as
   * it may cause memory leaks. Instead, we create another client object which forwards all calls to
   * us. So, when the service is destroyed, we release the reference to the service from this
   * client.
   */
  private var _toolingApiClient: ForwardingToolingApiClient? = null
  private var toolingServerRunner: ToolingServerRunner? = null
  private var outputReaderJob: Job? = null
  private var notificationManager: NotificationManager? = null
  private var server: IToolingApiServer? = null
  private var eventListener: EventListener? = null

  private val buildServiceScope =
    CoroutineScope(Dispatchers.Default + CoroutineName("GradleBuildService"))

  private val isGradleWrapperAvailable: Boolean
    get() {
      val projectManager = ProjectManagerImpl.getInstance()
      val projectDir = projectManager.projectDirPath
      if (TextUtils.isEmpty(projectDir)) {
        return false
      }

      val projectRoot = Objects.requireNonNull(projectManager.projectDir)
      if (!projectRoot.exists()) {
        return false
      }

      val gradlew = File(projectRoot, "gradlew")
      val gradleWrapperJar = File(projectRoot, "gradle/wrapper/gradle-wrapper.jar")
      val gradleWrapperProps = File(projectRoot, "gradle/wrapper/gradle-wrapper.properties")
      return gradlew.exists() && gradleWrapperJar.exists() && gradleWrapperProps.exists()
    }

  companion object {

    private val log = LoggerFactory.getLogger(GradleBuildService::class.java)
    private val NOTIFICATION_ID = R.string.app_name
    private val SERVER_System_err = LoggerFactory.getLogger("ToolingApiErrorStream")
  }

  override fun onCreate() {
    notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    showNotification(getString(R.string.build_status_idle), false)
    Lookup.getDefault().update(BuildService.KEY_BUILD_SERVICE, this)
  }

  override fun isToolingServerStarted(): Boolean {
    return synchronized(buildStateLock) { isToolingServerStarted && server != null }
  }

  private fun showNotification(
    message: String,
    @Suppress("SameParameterValue") isProgress: Boolean,
  ) {
    log.info("Showing notification to user...")
    createNotificationChannels()
    val foregroundServiceType =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
      } else {
        0
      }
    ServiceCompat.startForeground(
      this,
      NOTIFICATION_ID,
      buildNotification(message, isProgress),
      foregroundServiceType,
    )
  }

  private fun createNotificationChannels() {
    val buildNotificationChannel =
      NotificationChannel(
        BaseApplication.NOTIFICATION_GRADLE_BUILD_SERVICE,
        getString(string.title_gradle_service_notification_channel),
        NotificationManager.IMPORTANCE_LOW,
      )
    NotificationManagerCompat.from(this).createNotificationChannel(buildNotificationChannel)
  }

  private fun buildNotification(message: String, isProgress: Boolean): Notification {
    val ticker = getString(R.string.title_gradle_service_notification_ticker)
    val title = getString(R.string.title_gradle_service_notification)
    val launch = packageManager.getLaunchIntentForPackage(BuildConfig.APPLICATION_ID)
    val intent =
      PendingIntent.getActivity(
        this,
        0,
        launch,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val builder =
      Notification.Builder(this, BaseApplication.NOTIFICATION_GRADLE_BUILD_SERVICE)
        .setSmallIcon(R.drawable.ic_launcher_notification)
        .setTicker(ticker)
        .setWhen(System.currentTimeMillis())
        .setContentTitle(title)
        .setContentText(message)
        .setContentIntent(intent)

    // Checking whether to add a ProgressBar to the notification
    if (isProgress) {
      // Add ProgressBar to Notification
      builder.setProgress(100, 0, true)
    }
    return builder.build()
  }

  override fun onStartCommand(intent: Intent, flags: Int, startId: Int): Int {
    // No point in restarting the service if it really gets killed.
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    mBinder?.release()
    mBinder = null

    log.info("Service is being destroyed. Dismissing the shown notification...")
    notificationManager!!.cancel(NOTIFICATION_ID)

    val lookup = Lookup.getDefault()
    lookup.unregister(BuildService.KEY_BUILD_SERVICE)
    lookup.unregister(BuildService.KEY_PROJECT_PROXY)

    val activeServer: IToolingApiServer?
    val runner: ToolingServerRunner?
    val readerJob: Job?
    val inFlightFuture: CompletableFuture<*>?
    synchronized(buildStateLock) {
      activeServer = server
      server = null
      runner = toolingServerRunner
      toolingServerRunner = null
      readerJob = outputReaderJob
      outputReaderJob = null
      inFlightFuture = activeBuildFuture
      activeBuildFuture = null
      _isBuildInProgress.set(false)
      isToolingServerStarted = false
    }

    inFlightFuture?.completeExceptionally(
      ToolingServerNotStartedException("GradleBuildService is being destroyed")
    )

    activeServer?.also { server ->
      try {
        log.info("Shutting down Tooling API server...")
        // send the shutdown request but do not wait for the server to respond
        // the service should not block the onDestroy call in order to avoid timeouts
        // the tooling server must release resources and exit automatically
        server.shutdown().get(1, TimeUnit.SECONDS)
      } catch (e: Throwable) {
        log.error("Failed to shutdown Tooling API server", e)
      }
    }

    log.debug("Cancelling tooling server runner...")
    runner?.release()

    _toolingApiClient?.client = null
    _toolingApiClient = null

    log.debug("Cancelling tooling server output reader job...")
    readerJob?.cancel()
  }

  override fun onBind(intent: Intent): IBinder? {
    if (mBinder == null) {
      mBinder = GradleServiceBinder(this)
    }
    return mBinder
  }

  override fun onListenerStarted(
    server: IToolingApiServer,
    projectProxy: IProject,
    errorStream: InputStream,
  ) {
    startServerOutputReader(errorStream)
    synchronized(buildStateLock) {
      this.server = server
      isToolingServerStarted = true
    }
    Lookup.getDefault().update(BuildService.KEY_PROJECT_PROXY, projectProxy)
  }

  override fun onServerExited(exitCode: Int) {
    log.warn("Tooling API process terminated with exit code: {}", exitCode)
    val inFlightFuture: CompletableFuture<*>?
    val readerJob: Job?
    synchronized(buildStateLock) {
      isToolingServerStarted = false
      server = null
      toolingServerRunner = null
      _isBuildInProgress.set(false)
      readerJob = outputReaderJob
      outputReaderJob = null
      inFlightFuture = activeBuildFuture
      activeBuildFuture = null
    }
    readerJob?.cancel()
    Lookup.getDefault().unregister(BuildService.KEY_PROJECT_PROXY)
    inFlightFuture?.completeExceptionally(
      ToolingServerNotStartedException("Tooling API server exited with code $exitCode")
    )
    stopForeground(STOP_FOREGROUND_REMOVE)
  }

  override fun getClient(): IToolingApiClient {
    if (_toolingApiClient == null) {
      _toolingApiClient = ForwardingToolingApiClient(this)
    }
    return _toolingApiClient!!
  }

  override fun logMessage(params: LogMessageParams) {
    val logger = LoggerFactory.getLogger(params.tag)
    when (params.level) {
      'D' -> logger.debug(params.message)
      'W' -> logger.warn(params.message)
      'E' -> logger.error(params.message)
      'I' -> logger.info(params.message)
      else -> logger.trace(params.message)
    }
  }

  override fun logOutput(line: String) {
    eventListener?.onOutput(line)
  }

  override fun prepareBuild(buildInfo: BuildInfo) {
    buildPrepared.set(true)
    updateNotification(getString(R.string.build_status_in_progress), true)
    eventListener?.prepareBuild(buildInfo)
    if (pendingAutoOfflineNotice.getAndSet(false)) {
      notifyAutoOfflineNotice(getString(R.string.msg_auto_offline_enabled))
    }
  }

  override fun onBuildSuccessful(result: BuildResult) {
    updateNotification(getString(R.string.build_status_sucess), false)
    eventListener?.onBuildSuccessful(result.tasks)
  }

  override fun onBuildFailed(result: BuildResult) {
    updateNotification(getString(R.string.build_status_failed), false)
    eventListener?.onBuildFailed(result.tasks)
  }

  override fun onProgressEvent(event: ProgressEvent) {
    eventListener?.onProgressEvent(event)
  }

  override fun getBuildArguments(): CompletableFuture<List<String>> {
    val extraArgs = ArrayList<String>()
    extraArgs.add("--init-script")
    extraArgs.add(Environment.INIT_SCRIPT.absolutePath)

    // Override AAPT2 binary
    // The one downloaded from Maven is not built for Android
    extraArgs.add("-Pandroid.aapt2FromMavenOverride=" + Environment.AAPT2.absolutePath)
    extraArgs.add("-P${PROPERTY_LOGSENDER_ENABLED}=${DevOpsPreferences.logsenderEnabled}")
    if (BuildPreferences.isStacktraceEnabled) {
      extraArgs.add("--stacktrace")
    }
    if (BuildPreferences.isInfoEnabled) {
      extraArgs.add("--info")
    }
    if (BuildPreferences.isDebugEnabled) {
      extraArgs.add("--debug")
    }
    if (BuildPreferences.isScanEnabled) {
      extraArgs.add("--scan")
    }
    if (BuildPreferences.isWarningModeAllEnabled) {
      extraArgs.add("--warning-mode")
      extraArgs.add("all")
    }
    if (BuildPreferences.isBuildCacheEnabled) {
      extraArgs.add("--build-cache")
    }
    val manualOffline = BuildPreferences.isOfflineEnabled
    val autoOffline =
      !manualOffline &&
        BuildPreferences.isAutoOfflineEnabled &&
        !connectionInfoProvider().isConnected
    val useOffline = manualOffline || autoOffline
    lastBuildUsedOffline = useOffline
    lastBuildAutoOffline = autoOffline
    if (useOffline) {
      extraArgs.add("--offline")
    }
    if (autoOffline) {
      val notice = getString(R.string.msg_auto_offline_enabled)
      log.info(notice)
      if (!isBuildInProgress || buildPrepared.get()) {
        pendingAutoOfflineNotice.set(false)
        notifyAutoOfflineNotice(notice)
      } else {
        pendingAutoOfflineNotice.set(true)
      }
    } else {
      pendingAutoOfflineNotice.set(false)
    }
    return CompletableFuture.completedFuture(extraArgs)
  }

  private fun notifyAutoOfflineNotice(notice: String) {
    eventListener?.onOutput(notice)
    eventListener?.onAutoOfflineModeActivated(notice)
  }

  override fun checkGradleWrapperAvailability(): CompletableFuture<GradleWrapperCheckResult> {
    return if (isGradleWrapperAvailable)
      CompletableFuture.completedFuture(GradleWrapperCheckResult(true))
    else installWrapper()
  }

  internal fun setServerListener(listener: OnServerStartListener?) {
    if (toolingServerRunner != null) {
      toolingServerRunner!!.setListener(listener)
    }
  }

  private fun installWrapper(): CompletableFuture<GradleWrapperCheckResult> {
    eventListener?.also { eventListener ->
      eventListener.onOutput("-------------------- NOTE --------------------")
      eventListener.onOutput(getString(R.string.msg_installing_gradlew))
      eventListener.onOutput("----------------------------------------------")
    }
    return CompletableFuture.supplyAsync { doInstallWrapper() }
  }

  private fun doInstallWrapper(): GradleWrapperCheckResult {
    val extracted = File(Environment.TMP_DIR, "gradle-wrapper.zip")
    if (
      !ResourceUtils.copyFileFromAssets(
        ToolsManager.getCommonAsset("gradle-wrapper.zip"),
        extracted.absolutePath,
      )
    ) {
      log.error("Unable to extract gradle-plugin.zip from IDE resources.")
      return GradleWrapperCheckResult(false)
    }
    try {
      val projectDir = ProjectManagerImpl.getInstance().projectDir
      val files = ZipUtils.unzipFile(extracted, projectDir)
      if (files != null && files.isNotEmpty()) {
        return GradleWrapperCheckResult(true)
      }
    } catch (e: IOException) {
      log.error("An error occurred while extracting Gradle wrapper", e)
    }
    return GradleWrapperCheckResult(false)
  }

  private fun updateNotification(message: String, isProgress: Boolean) {
    runOnUiThread { doUpdateNotification(message, isProgress) }
  }

  private fun doUpdateNotification(message: String, isProgress: Boolean) {
    (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(
      NOTIFICATION_ID,
      buildNotification(message, isProgress),
    )
  }

  override fun metadata(): CompletableFuture<ToolingServerMetadata> {
    checkServerStarted()
    return server!!.metadata()
  }

  override fun initializeProject(
    params: InitializeProjectParams
  ): CompletableFuture<InitializeResult> {
    Objects.requireNonNull(params)
    return performBuildTasks { activeServer -> activeServer.initialize(params) }
  }

  override fun executeTasks(vararg tasks: String): CompletableFuture<TaskExecutionResult> {
    val message = TaskExecutionMessage(listOf(*tasks))
    return performBuildTasks { activeServer -> activeServer.executeTasks(message) }
  }

  override fun cancelCurrentBuild(): CompletableFuture<BuildCancellationRequestResult> {
    checkServerStarted()
    return server!!.cancelCurrentBuild()
  }

  private fun <T> performBuildTasks(
    action: (IToolingApiServer) -> CompletableFuture<T>
  ): CompletableFuture<T> {
    val activeServer =
      try {
        onPrepareBuildRequest()
      } catch (e: Throwable) {
        return CompletableFuture<T>().apply { completeExceptionally(e) }
      }

    val resultFuture = CompletableFuture<T>()
    synchronized(buildStateLock) {
      if (!isToolingServerStarted() || server !== activeServer) {
        _isBuildInProgress.set(false)
        resultFuture.completeExceptionally(ToolingServerNotStartedException())
        return resultFuture
      }
      activeBuildFuture = resultFuture
    }

    val remoteFuture =
      try {
        action(activeServer)
      } catch (e: Throwable) {
        finishBuild(resultFuture)
        resultFuture.completeExceptionally(e)
        return resultFuture
      }

    remoteFuture
      .handle { result, throwable -> markBuildAsFinished(resultFuture, result, throwable) }
      .whenComplete { result, throwable ->
        if (throwable != null) {
          resultFuture.completeExceptionally(throwable)
        } else {
          resultFuture.complete(result)
        }
      }

    resultFuture.whenComplete { _, _ -> finishBuild(resultFuture) }

    return resultFuture
  }

  private fun onPrepareBuildRequest(): IToolingApiServer {
    val activeServer =
      synchronized(buildStateLock) {
        checkServerStarted()
        if (isBuildInProgress) {
          logBuildInProgress()
          throw BuildInProgressException()
        }
        val currentServer = server ?: throw ToolingServerNotStartedException()
        _isBuildInProgress.set(true)
        buildPrepared.set(false)
        pendingAutoOfflineNotice.set(false)
        currentServer
      }

    try {
      ensureTmpdir()
    } catch (e: Throwable) {
      synchronized(buildStateLock) {
        if (activeBuildFuture == null) {
          _isBuildInProgress.set(false)
        }
      }
      throw e
    }

    return activeServer
  }

  @Throws(ToolingServerNotStartedException::class)
  private fun checkServerStarted() {
    if (!isToolingServerStarted()) {
      throw ToolingServerNotStartedException()
    }
  }

  private fun ensureTmpdir() {
    Environment.mkdirIfNotExits(Environment.TMP_DIR)
  }

  private fun logBuildInProgress() {
    log.warn("A build is already in progress!")
  }

  private fun finishBuild(buildFuture: CompletableFuture<*>) {
    synchronized(buildStateLock) {
      if (activeBuildFuture === buildFuture) {
        activeBuildFuture = null
        _isBuildInProgress.set(false)
      }
    }
  }

  private fun <T> markBuildAsFinished(
    buildFuture: CompletableFuture<T>,
    result: T,
    throwable: Throwable?,
  ): T {
    finishBuild(buildFuture)
    if (throwable != null) {
      throw if (throwable is CompletionException) throwable else CompletionException(throwable)
    }
    return result
  }

  internal fun startToolingServer(listener: OnServerStartListener?) {
    val runner = synchronized(buildStateLock) { toolingServerRunner }
    if (runner?.isStarted != true) {
      val envs = envProvider()
      val newRunner = toolingServerRunnerFactory(listener, this)
      synchronized(buildStateLock) { toolingServerRunner = newRunner }
      newRunner.startAsync(envs)
      return
    }

    val currentPid = runner.pid
    if (runner.isStarted && currentPid != null && listener != null) {
      listener.onServerStarted(currentPid)
    } else {
      setServerListener(listener)
    }
  }

  fun setEventListener(eventListener: EventListener?): GradleBuildService {
    if (eventListener == null) {
      this.eventListener = null
      return this
    }
    this.eventListener = wrap(eventListener)
    return this
  }

  private fun wrap(listener: EventListener?): EventListener? {
    return if (listener == null) {
      null
    } else
      object : EventListener {
        override fun prepareBuild(buildInfo: BuildInfo) {
          runOnUiThread { listener.prepareBuild(buildInfo) }
        }

        override fun onBuildSuccessful(tasks: List<String?>) {
          runOnUiThread { listener.onBuildSuccessful(tasks) }
        }

        override fun onProgressEvent(event: ProgressEvent) {
          runOnUiThread { listener.onProgressEvent(event) }
        }

        override fun onBuildFailed(tasks: List<String?>) {
          runOnUiThread { listener.onBuildFailed(tasks) }
        }

        override fun onOutput(line: String?) {
          runOnUiThread { listener.onOutput(line) }
        }

        override fun onAutoOfflineModeActivated(message: String) {
          runOnUiThread { listener.onAutoOfflineModeActivated(message) }
        }
      }
  }

  private fun startServerOutputReader(input: InputStream) {
    if (outputReaderJob?.isActive == true) {
      return
    }

    outputReaderJob =
      buildServiceScope.launch(Dispatchers.IO + CoroutineName("ToolingServerErrorReader")) {
        val reader = input.bufferedReader()
        try {
          reader.forEachLine { line -> SERVER_System_err.error(line) }
        } catch (e: Throwable) {
          e.ifCancelledOrInterrupted(suppress = true) {
            // will be suppressed
            return@launch
          }

          // log the error and fail silently
          log.error("Failed to read tooling server output", e)
        }
      }
  }

  /** Handles events received from a Gradle build. */
  interface EventListener {

    /**
     * Called just before a build is started.
     *
     * @param buildInfo The information about the build to be executed.
     * @see IToolingApiClient.prepareBuild
     */
    fun prepareBuild(buildInfo: BuildInfo)

    /**
     * Called when a build is successful.
     *
     * @param tasks The tasks that were run.
     * @see IToolingApiClient.onBuildSuccessful
     */
    fun onBuildSuccessful(tasks: List<String?>)

    /**
     * Called when a progress event is received from the Tooling API server.
     *
     * @param event The event model describing the event.
     */
    fun onProgressEvent(event: ProgressEvent)

    /**
     * Called when a build fails.
     *
     * @param tasks The tasks that were run.
     * @see IToolingApiClient.onBuildFailed
     */
    fun onBuildFailed(tasks: List<String?>)

    /**
     * Called when the output line is received.
     *
     * @param line The line of the build output.
     */
    fun onOutput(line: String?)

    /**
     * Called when automatic offline mode injects `--offline` for a build or sync.
     *
     * @param message A human-readable notice explaining why offline mode was activated.
     */
    fun onAutoOfflineModeActivated(message: String) {}
  }
}
