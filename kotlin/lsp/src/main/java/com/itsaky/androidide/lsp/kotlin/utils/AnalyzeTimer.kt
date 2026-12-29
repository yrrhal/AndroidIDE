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

import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Debounced timer for triggering periodic Kotlin file analysis after edits.
 */
class AnalyzeTimer(
  private val delayMs: Long = DEFAULT_DELAY_MS,
  private val onAnalyze: () -> Unit
) {

  private var timer: Timer? = null
  private val started = AtomicBoolean(false)

  val isStarted: Boolean
    get() = started.get()

  @Synchronized
  fun start() {
    cancel()
    val newTimer = Timer("KotlinAnalyzeTimer", true)
    newTimer.schedule(
      object : TimerTask() {
        override fun run() {
          started.set(false)
          onAnalyze()
        }
      },
      delayMs
    )
    timer = newTimer
    started.set(true)
  }

  @Synchronized
  fun restart() {
    start()
  }

  @Synchronized
  fun cancel() {
    timer?.cancel()
    timer = null
    started.set(false)
  }

  companion object {
    const val DEFAULT_DELAY_MS = 1000L
  }
}
