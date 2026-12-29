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

package com.itsaky.androidide.tooling.events

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.tooling.events.internal.DefaultFinishEvent
import com.itsaky.androidide.tooling.events.internal.DefaultOperationDescriptor
import com.itsaky.androidide.tooling.events.internal.DefaultOperationResult
import com.itsaky.androidide.tooling.events.internal.DefaultStartEvent
import com.itsaky.androidide.tooling.events.task.TaskFailureResult
import com.itsaky.androidide.tooling.events.task.TaskFinishEvent
import com.itsaky.androidide.tooling.events.task.TaskOperationDescriptor
import com.itsaky.androidide.tooling.events.task.TaskSkippedResult
import com.itsaky.androidide.tooling.events.task.TaskStartEvent
import com.itsaky.androidide.tooling.events.task.TaskSuccessResult
import com.itsaky.androidide.tooling.model.PluginIdentifier
import org.junit.Test

class ToolingEventsContractTest {

  @Test
  fun `DefaultOperationDescriptor implements value equality and hashCode`() {
    val a = DefaultOperationDescriptor("compile", "Compile Java")
    val b = DefaultOperationDescriptor("compile", "Compile Java")
    val c = DefaultOperationDescriptor("test", "Run Tests")

    assertThat(a).isEqualTo(b)
    assertThat(a.hashCode()).isEqualTo(b.hashCode())
    assertThat(a).isNotEqualTo(c)
  }

  @Test
  fun `TaskOperationDescriptor and TaskStartEvent and TaskFinishEvent preserve metadata`() {
    val dep = DefaultOperationDescriptor(":core:compile", "Compile :core")
    val plugin = PluginIdentifier("com.android.application")
    val desc1 =
      TaskOperationDescriptor(
        dependencies = setOf(dep),
        originPlugin = plugin,
        taskPath = ":app:assembleDebug",
        name = ":app:assembleDebug",
        displayName = "Task :app:assembleDebug",
      )
    val desc2 =
      TaskOperationDescriptor(
        dependencies = setOf(dep),
        originPlugin = plugin,
        taskPath = ":app:assembleDebug",
        name = ":app:assembleDebug",
        displayName = "Task :app:assembleDebug",
      )

    assertThat(desc1).isEqualTo(desc2)
    assertThat(desc1.hashCode()).isEqualTo(desc2.hashCode())
    assertThat(desc1.taskPath).isEqualTo(":app:assembleDebug")

    val start = TaskStartEvent("Starting :app:assembleDebug", 1000L, desc1)
    assertThat(start.eventTime).isEqualTo(1000L)
    assertThat(start.descriptor).isEqualTo(desc1)

    val success =
      TaskSuccessResult(
        isUpToDate = false,
        isFromCache = true,
        startTime = 1000L,
        endTime = 2500L,
        isIncremental = true,
        executionReasons = listOf("Input changed"),
      )
    val finish = TaskFinishEvent("Finished :app:assembleDebug", 2500L, desc1, success)
    assertThat(finish.result).isSameInstanceAs(success)
    assertThat(success.isFromCache).isTrue()
    assertThat(success.isUpToDate).isFalse()
    assertThat(success.isIncremental).isTrue()
    assertThat(success.executionReasons).containsExactly("Input changed")
  }

  @Test
  fun `TaskFailureResult, TaskSkippedResult, StatusEvent, and default events preserve timing`() {
    val failure = TaskFailureResult(10L, 50L)
    assertThat(failure.startTime).isEqualTo(10L)
    assertThat(failure.endTime).isEqualTo(50L)

    val skipped = TaskSkippedResult("NO-SOURCE", 50L, 55L)
    assertThat(skipped.skipMessage).isEqualTo("NO-SOURCE")
    assertThat(skipped.endTime).isEqualTo(55L)

    val descriptor = DefaultOperationDescriptor("download", "Download dependency")
    val status = StatusEvent(512L, 1024L, "bytes", "Downloading", 200L, descriptor)
    assertThat(status.progress).isEqualTo(512L)
    assertThat(status.total).isEqualTo(1024L)
    assertThat(status.unit).isEqualTo("bytes")

    val defaultStart = DefaultStartEvent("Start", 1L, descriptor)
    val defaultResult = DefaultOperationResult(1L, 5L)
    val defaultFinish = DefaultFinishEvent("Finish", 5L, descriptor, defaultResult)
    assertThat(defaultStart.descriptor).isEqualTo(descriptor)
    assertThat(defaultFinish.result.startTime).isEqualTo(1L)
    assertThat(defaultFinish.result.endTime).isEqualTo(5L)
  }
}
