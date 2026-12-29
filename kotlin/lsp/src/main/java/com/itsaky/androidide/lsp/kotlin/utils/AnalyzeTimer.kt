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

package com.itsaky.androidide.lsp.kotlin.utils

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Debounced timer for triggering periodic Kotlin file analysis after edits. */
class AnalyzeTimer(
  private val scope: CoroutineScope,
  private val delayMs: Long = DEFAULT_DELAY_MS,
  private val onAnalyze: () -> Unit,
) {

  private var job: Job? = null
  private val started = AtomicBoolean(false)

  val isStarted: Boolean
    get() = started.get()

  @Synchronized
  fun start() {
    cancel()
    if (!scope.isActive) {
      return
    }
    var launchedJob: Job? = null
    launchedJob =
      scope.launch(start = CoroutineStart.LAZY) {
        delay(delayMs)
        val shouldRun =
          synchronized(this@AnalyzeTimer) {
            if (job === launchedJob && isActive) {
              job = null
              started.set(false)
              true
            } else {
              false
            }
          }
        if (shouldRun) {
          onAnalyze()
        }
      }
    launchedJob.invokeOnCompletion {
      synchronized(this@AnalyzeTimer) {
        if (job === launchedJob) {
          job = null
          started.set(false)
        }
      }
    }
    job = launchedJob
    started.set(true)
    launchedJob.start()
  }

  @Synchronized
  fun restart() {
    start()
  }

  @Synchronized
  fun cancel() {
    job?.cancel()
    job = null
    started.set(false)
  }

  companion object {
    const val DEFAULT_DELAY_MS = 1000L
  }
}
