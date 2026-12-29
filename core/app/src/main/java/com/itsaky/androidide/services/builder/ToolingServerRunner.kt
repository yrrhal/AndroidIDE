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

import ch.qos.logback.core.CoreConstants
import com.itsaky.androidide.shell.executeProcessAsync
import com.itsaky.androidide.tasks.cancelIfActive
import com.itsaky.androidide.tasks.ifCancelledOrInterrupted
import com.itsaky.androidide.tooling.api.IProject
import com.itsaky.androidide.tooling.api.IToolingApiClient
import com.itsaky.androidide.tooling.api.IToolingApiServer
import com.itsaky.androidide.tooling.api.util.ToolingApiLauncher
import com.itsaky.androidide.utils.Environment
import com.termux.shared.reflection.ReflectionUtils
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

/**
 * Runner thread for the Tooling API.
 *
 * @author Akash Yadav
 */
internal class ToolingServerRunner(
  private var listener: OnServerStartListener?,
  private var observer: Observer?,
  private val pidProvider: (Process) -> Int? = ::resolvePid,
  private val processStarter: (Map<String, String>) -> Process = ::startToolingProcess,
) {

  @Volatile internal var pid: Int? = null
  @Volatile private var process: Process? = null
  private var _job: Job? = null
  private var _isStarted = AtomicBoolean(false)
  private val terminationNotified = AtomicBoolean(false)

  var isStarted: Boolean
    get() = _isStarted.get()
    private set(value) {
      _isStarted.set(value)
    }

  private val runnerScope = CoroutineScope(Dispatchers.IO + CoroutineName("ToolingServerRunner"))

  companion object {

    private val log = LoggerFactory.getLogger(ToolingServerRunner::class.java)

    private fun startToolingProcess(envs: Map<String, String>): Process {
      val command =
        listOf(
          Environment.JAVA.absolutePath, // The 'java' binary executable
          // Allow reflective access to private members of classes in the following
          // packages:
          // - java.lang
          // - java.io
          // - java.util
          //
          // If any of the model classes in 'tooling-api-model' module send/receive
          // objects from the JDK, their package name must be declared here with
          // '--add-opens' to prevent InaccessibleObjectException.
          // For example, some of the model classes has members of type java.io.File.
          // When sending/receiving these type of objects using LSP4J, members of
          // these objects are reflectively accessed by Gson. If we do no specify
          // '--add-opens' for 'java.io' (for java.io.File) package, JVM will throw an
          // InaccessibleObjectException.
          "--add-opens",
          "java.base/java.lang=ALL-UNNAMED",
          "--add-opens",
          "java.base/java.util=ALL-UNNAMED",
          "--add-opens",
          "java.base/java.io=ALL-UNNAMED", // The JAR file to run
          "-D${CoreConstants.STATUS_LISTENER_CLASS_KEY}=com.itsaky.androidide.tooling.impl.util.LogbackStatusListener",
          "-jar",
          Environment.TOOLING_API_JAR.absolutePath,
        )

      return executeProcessAsync {
        this.command = command

        // input and output is used for communication to the tooling server
        // error stream is used to read the server logs
        this.redirectErrorStream = false
        this.workingDirectory = null // HOME
        this.environment = envs
      }
    }

    private fun resolvePid(process: Process): Int? {
      val reflectedPid =
        runCatching {
            ReflectionUtils.getDeclaredField(process::class.java, "pid")?.get(process) as? Int
          }
          .getOrNull()
      if (reflectedPid != null) {
        return reflectedPid
      }
      return runCatching {
          (Process::class.java.getMethod("pid").invoke(process) as? Long)?.toInt()
        }
        .getOrNull()
    }
  }

  fun setListener(listener: OnServerStartListener?) {
    this.listener = listener
  }

  private fun notifyServerExited(exitCode: Int) {
    if (terminationNotified.compareAndSet(false, true)) {
      observer?.onServerExited(exitCode)
    }
  }

  fun startAsync(envs: Map<String, String>) =
    runnerScope
      .launch {
        var localProcess: Process? = null
        var started = false
        try {
          log.info("Starting tooling API server...")
          localProcess = processStarter(envs)
          this@ToolingServerRunner.process = localProcess

          val resolvedPid =
            pidProvider(localProcess) ?: throw IllegalStateException("Unable to get process ID")
          pid = resolvedPid

          val inputStream = localProcess.inputStream
          val outputStream = localProcess.outputStream
          val errorStream = localProcess.errorStream

          val currentObserver =
            observer ?: throw IllegalStateException("Observer has been released")
          val launcher =
            ToolingApiLauncher.newClientLauncher(
              currentObserver.getClient(),
              inputStream,
              outputStream,
            )

          val future = launcher.startListening()
          currentObserver.onListenerStarted(
            server = launcher.remoteProxy as IToolingApiServer,
            projectProxy = launcher.remoteProxy as IProject,
            errorStream = errorStream,
          )

          isStarted = true
          started = true

          listener?.onServerStarted(resolvedPid)

          // we don't need the listener anymore
          // also, this might be a reference to the activity
          // release to prevent memory leak
          listener = null

          // Wait(block) until the listener terminates
          val serverJob =
            launch(Dispatchers.IO) {
              try {
                future.get()
              } catch (err: Throwable) {
                var handledCancellation = false
                err.ifCancelledOrInterrupted {
                  log.info("ToolingServerThread has been cancelled or interrupted.")
                  handledCancellation = true
                }
                if (!handledCancellation) {
                  log.error("Tooling server listener terminated with error", err)
                }
              }
            }

          val processJob =
            launch(Dispatchers.IO) {
              try {
                val exitCode = localProcess?.waitFor() ?: -1
                log.info("Tooling API process exited with code : {}", exitCode)
                localProcess = null
                this@ToolingServerRunner.process = null
                isStarted = false
                pid = null
                listener = null
                future.cancel(true)
                serverJob.cancel(
                  CancellationException("Tooling API process exited with code $exitCode")
                )
                notifyServerExited(exitCode)
              } finally {
                val remaining = localProcess
                if (remaining != null) {
                  log.info("Destroying Tooling API process...")
                  remaining.destroyForcibly()
                  localProcess = null
                  this@ToolingServerRunner.process = null
                }
                isStarted = false
                pid = null
                listener = null
              }
            }

          processJob.join()
          joinAll(serverJob, processJob)
        } catch (e: Throwable) {
          val currentListener = listener
          isStarted = false
          pid = null
          listener = null
          localProcess?.destroyForcibly()
          this@ToolingServerRunner.process = null
          if (e !is CancellationException) {
            if (!started) {
              log.error("Unable to start tooling API server", e)
              if (terminationNotified.compareAndSet(false, true)) {
                currentListener?.onServerStartFailed(e)
                observer?.onServerStartFailed(e)
              }
            } else {
              log.error("Tooling API server error", e)
            }
          }
        }
      }
      .also { _job = it }

  fun release() {
    this.listener = null
    this.observer = null
    this.isStarted = false
    this.pid = null
    this.process?.destroyForcibly()
    this.process = null
    this._job?.cancel(CancellationException("Cancellation was requested"))
    this.runnerScope.cancelIfActive("Cancellation was requested")
  }

  interface Observer {

    fun onListenerStarted(
      server: IToolingApiServer,
      projectProxy: IProject,
      errorStream: InputStream,
    )

    fun onServerExited(exitCode: Int)

    fun onServerStartFailed(error: Throwable)

    fun getClient(): IToolingApiClient
  }

  /** Callback to listen for Tooling API server start event. */
  fun interface OnServerStartListener {

    /** Called when the tooling API server has been successfully started. */
    fun onServerStarted(pid: Int)

    /** Called when the tooling API server fails to start. */
    fun onServerStartFailed(error: Throwable) {}
  }
}
