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

package com.itsaky.androidide.editor.ui

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.app.BaseApplication
import com.itsaky.androidide.eventbus.events.editor.ChangeType
import com.itsaky.androidide.eventbus.events.editor.DocumentChangeEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentCloseEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentOpenEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentSaveEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentSelectedEvent
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.projects.FileManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.file.Paths
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = BaseApplication::class)
class EditorEventDispatcherTest {

  @Test
  fun `test create init and destroy 100 dispatchers does not exhaust Dispatchers IO`() {
    val scopes = mutableListOf<CoroutineScope>()
    val dispatchers = mutableListOf<EditorEventDispatcher>()

    repeat(100) {
      val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
      val dispatcher = EditorEventDispatcher()
      dispatcher.init(scope)
      scopes.add(scope)
      dispatchers.add(dispatcher)
    }

    // Allow consumer coroutines to start and suspend/block waiting for events.
    Thread.sleep(250)

    for (i in dispatchers.indices) {
      dispatchers[i].destroy()
      scopes[i].cancel()
    }

    // If destroy() leaked Dispatchers.IO threads (64-thread pool), this will time out.
    val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val latch = CountDownLatch(1)
    val ioJob = ioScope.launch {
      latch.countDown()
    }
    try {
      assertThat(latch.await(2, TimeUnit.SECONDS)).isTrue()
    } finally {
      ioJob.cancel()
      ioScope.cancel()
    }
  }

  @Test
  fun `test dispatches document events in FIFO order while active`() {
    val editor = IDEEditor(RuntimeEnvironment.getApplication())
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val dispatcher = EditorEventDispatcher(editor)
    val file = Paths.get("/tmp/EditorEventDispatcherTest_fifo.kt")

    val received = CopyOnWriteArrayList<DocumentEvent>()
    val latch = CountDownLatch(5)
    val subscriber = object {
      @Subscribe(threadMode = ThreadMode.POSTING)
      fun onDocumentEvent(event: DocumentEvent) {
        if (event.file == file) {
          received.add(event)
          latch.countDown()
        }
      }
    }

    EventBus.getDefault().register(subscriber)
    try {
      dispatcher.init(scope)

      val openEvent = DocumentOpenEvent(file, "initial", 1)
      val changeEvent = DocumentChangeEvent(
        changedFile = file,
        changedText = "updated",
        newText = "updated",
        version = 2,
        changeType = ChangeType.NEW_TEXT,
        changeDelta = 0,
        changeRange = Range.NONE
      )
      val saveEvent = DocumentSaveEvent(file)
      val selectedEvent = DocumentSelectedEvent(file)
      val closeEvent = DocumentCloseEvent(file)

      dispatcher.dispatch(openEvent)
      dispatcher.dispatch(changeEvent)
      dispatcher.dispatch(saveEvent)
      dispatcher.dispatch(selectedEvent)
      dispatcher.dispatch(closeEvent)

      assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue()
      assertThat(received).containsExactly(
        openEvent,
        changeEvent,
        saveEvent,
        selectedEvent,
        closeEvent
      ).inOrder()
      assertThat(FileManager.isActive(file)).isFalse()
    } finally {
      EventBus.getDefault().unregister(subscriber)
      dispatcher.destroy()
      scope.cancel()
      editor.release()
    }
  }

  @Test
  fun `test dispatch after destroy does not throw`() {
    val editor = IDEEditor(RuntimeEnvironment.getApplication())
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val dispatcher = EditorEventDispatcher(editor)
    val file = Paths.get("/tmp/EditorEventDispatcherTest_after_destroy.kt")

    try {
      dispatcher.init(scope)
      dispatcher.destroy()

      // Must not throw when editor is cleared by destroy().
      dispatcher.dispatch(DocumentSaveEvent(file))

      // Simulate a concurrent dispatch that passed the editor?.isReleased check
      // right before destroy() cancelled the channel: trySend on a closed channel must not throw.
      dispatcher.editor = editor
      dispatcher.dispatch(DocumentSelectedEvent(file))
    } finally {
      scope.cancel()
      editor.release()
    }
  }

  @Test
  fun `test destroy is idempotent before and after init`() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val dispatcherBeforeInit = EditorEventDispatcher()
    dispatcherBeforeInit.destroy()
    dispatcherBeforeInit.destroy()

    val dispatcherAfterInit = EditorEventDispatcher()
    try {
      dispatcherAfterInit.init(scope)
      dispatcherAfterInit.destroy()
      dispatcherAfterInit.destroy()
    } finally {
      scope.cancel()
    }
  }
}
