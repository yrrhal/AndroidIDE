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
import com.itsaky.androidide.eventbus.events.editor.ChangeType
import com.itsaky.androidide.eventbus.events.editor.DocumentChangeEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentCloseEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentOpenEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentSaveEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentSelectedEvent
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.projects.FileManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class EditorEventDispatcherTest {

  private lateinit var subscriber: TestEventSubscriber
  private val trackedFiles = mutableListOf<Path>()

  @Before
  fun setUp() {
    subscriber = TestEventSubscriber()
    EventBus.getDefault().register(subscriber)
  }

  @After
  fun tearDown() {
    if (EventBus.getDefault().isRegistered(subscriber)) {
      EventBus.getDefault().unregister(subscriber)
    }
    trackedFiles.forEach { file ->
      FileManager.onDocumentClose(DocumentCloseEvent(file))
    }
    trackedFiles.clear()
  }

  @Test
  fun `close event reaches FileManager and EventBus when destroy and scope cancel run immediately`() {
    repeat(100) { index ->
      val file = testPath("ImmediateClose_$index.java")
      val released = AtomicBoolean(false)
      val editor = mockk<IDEEditor>(relaxed = true)
      every { editor.isReleased } answers { released.get() }

      val closeLatch = subscriber.expectClose(file)
      val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
      val dispatcher = EditorEventDispatcher(editor)
      dispatcher.init(scope)

      FileManager.onDocumentOpen(DocumentOpenEvent(file, "class Test {}", 1))
      assertThat(FileManager.isActive(file)).isTrue()

      // Simulate CodeEditorView.close() -> IDEEditor.release() on the same thread
      dispatcher.dispatch(DocumentCloseEvent(file))
      released.set(true)
      dispatcher.editor = null
      dispatcher.destroy()
      scope.cancel("Editor is releasing resources.")

      assertThat(closeLatch.await(5, TimeUnit.SECONDS)).isTrue()
      awaitScopeChildren(scope)

      assertThat(FileManager.isActive(file)).isFalse()
      val closeEvents = subscriber.events.filterIsInstance<DocumentCloseEvent>()
        .filter { it.closedFile == file }
      assertThat(closeEvents).hasSize(1)
    }
  }

  @Test
  fun `close event runs after in-flight open event finishes when destroyed immediately`() {
    val file = testPath("InFlightOpenThenClose.java")
    val released = AtomicBoolean(false)
    val editor = mockk<IDEEditor>(relaxed = true)
    every { editor.isReleased } answers { released.get() }

    val openEntered = CountDownLatch(1)
    val allowOpenToFinish = CountDownLatch(1)
    val closeLatch = subscriber.expectClose(file)
    subscriber.onOpenHook = { event ->
      if (event.openedFile == file) {
        openEntered.countDown()
        allowOpenToFinish.await(5, TimeUnit.SECONDS)
      }
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val dispatcher = EditorEventDispatcher(editor)
    dispatcher.init(scope)

    dispatcher.dispatch(DocumentOpenEvent(file, "class InFlight {}", 1))
    assertThat(openEntered.await(5, TimeUnit.SECONDS)).isTrue()

    // Queue close and immediately tear down while open is still in-flight
    dispatcher.dispatch(DocumentCloseEvent(file))
    released.set(true)
    dispatcher.editor = null
    dispatcher.destroy()
    scope.cancel("Editor is releasing resources.")

    // Close must not have been delivered while open is still executing
    assertThat(closeLatch.count).isEqualTo(1)

    allowOpenToFinish.countDown()
    assertThat(closeLatch.await(5, TimeUnit.SECONDS)).isTrue()
    awaitScopeChildren(scope)

    assertThat(FileManager.isActive(file)).isFalse()
    val fileEvents = subscriber.events.filter { it.file == file }
    assertThat(fileEvents).hasSize(2)
    assertThat(fileEvents[0]).isInstanceOf(DocumentOpenEvent::class.java)
    assertThat(fileEvents[1]).isInstanceOf(DocumentCloseEvent::class.java)
  }

  @Test
  fun `close event is drained when init was never called before destroy`() {
    val file = testPath("NeverInitialized.java")
    val editor = mockk<IDEEditor>(relaxed = true)
    every { editor.isReleased } returns false

    val closeLatch = subscriber.expectClose(file)
    FileManager.onDocumentOpen(DocumentOpenEvent(file, "class Test {}", 1))
    assertThat(FileManager.isActive(file)).isTrue()

    val dispatcher = EditorEventDispatcher(editor)
    dispatcher.dispatch(DocumentCloseEvent(file))
    dispatcher.destroy()

    assertThat(closeLatch.await(5, TimeUnit.SECONDS)).isTrue()
    assertThat(FileManager.isActive(file)).isFalse()
    assertThat(
      subscriber.events.filterIsInstance<DocumentCloseEvent>().filter { it.closedFile == file }
    ).hasSize(1)
  }

  @Test
  fun `close event is drained when scope is cancelled before coroutine starts`() {
    val file = testPath("CancelledBeforeStart.java")
    val editor = mockk<IDEEditor>(relaxed = true)
    every { editor.isReleased } returns false

    val closeLatch = subscriber.expectClose(file)
    FileManager.onDocumentOpen(DocumentOpenEvent(file, "class Test {}", 1))
    assertThat(FileManager.isActive(file)).isTrue()

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    scope.cancel("Cancelled before init")

    val dispatcher = EditorEventDispatcher(editor)
    dispatcher.dispatch(DocumentCloseEvent(file))
    dispatcher.init(scope)

    assertThat(closeLatch.await(5, TimeUnit.SECONDS)).isTrue()
    assertThat(FileManager.isActive(file)).isFalse()
    assertThat(
      subscriber.events.filterIsInstance<DocumentCloseEvent>().filter { it.closedFile == file }
    ).hasSize(1)
  }

  @Test
  fun `non-close events are dropped after editor is released`() {
    val file = testPath("ReleasedEditor.java")
    val editor = mockk<IDEEditor>(relaxed = true)
    every { editor.isReleased } returns true

    val closeLatch = subscriber.expectClose(file)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val dispatcher = EditorEventDispatcher(editor)
    dispatcher.init(scope)

    dispatcher.dispatch(DocumentOpenEvent(file, "class Released {}", 1))
    dispatcher.dispatch(
      DocumentChangeEvent(
        changedFile = file,
        changedText = "x",
        newText = "class Released { int x; }",
        version = 2,
        changeType = ChangeType.INSERT,
        changeDelta = 1,
        changeRange = Range.NONE
      )
    )
    dispatcher.dispatch(DocumentSaveEvent(file))
    dispatcher.dispatch(DocumentSelectedEvent(file))
    dispatcher.dispatch(DocumentCloseEvent(file))

    assertThat(closeLatch.await(5, TimeUnit.SECONDS)).isTrue()

    dispatcher.destroy()
    scope.cancel()
    awaitScopeChildren(scope)

    assertThat(FileManager.isActive(file)).isFalse()
    assertThat(subscriber.events).containsExactly(DocumentCloseEvent(file))
  }

  @Test
  fun `non-close events are discarded while draining close events on destroy`() {
    val file = testPath("DrainOnlyClose.java")
    val editor = mockk<IDEEditor>(relaxed = true)
    every { editor.isReleased } returns false

    val closeLatch = subscriber.expectClose(file)
    val dispatcher = EditorEventDispatcher(editor)

    dispatcher.dispatch(DocumentOpenEvent(file, "class Test {}", 1))
    dispatcher.dispatch(DocumentSaveEvent(file))
    dispatcher.dispatch(DocumentSelectedEvent(file))
    dispatcher.dispatch(DocumentCloseEvent(file))
    dispatcher.destroy()

    assertThat(closeLatch.await(5, TimeUnit.SECONDS)).isTrue()
    assertThat(FileManager.isActive(file)).isFalse()
    assertThat(subscriber.events).containsExactly(DocumentCloseEvent(file))
  }

  @Test
  fun `dispatch after destroy is ignored without throwing`() {
    val file = testPath("DispatchAfterDestroy.java")
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val dispatcher = EditorEventDispatcher()
    dispatcher.init(scope)
    dispatcher.destroy()
    awaitScopeChildren(scope)

    dispatcher.dispatch(DocumentSaveEvent(file))
    dispatcher.dispatch(DocumentCloseEvent(file))

    assertThat(subscriber.events).isEmpty()
    scope.cancel()
  }

  @Test
  fun `destroying idle dispatcher completes job cleanly and duplicate destroy is idempotent`() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val dispatcher = EditorEventDispatcher()
    dispatcher.init(scope)

    val jobs = scope.coroutineContext.job.children.toList()
    assertThat(jobs).hasSize(1)

    dispatcher.destroy()
    dispatcher.destroy()

    awaitScopeChildren(scope)

    assertThat(jobs.single().isCompleted).isTrue()
    assertThat(jobs.single().isActive).isFalse()
    assertThat(subscriber.events).isEmpty()
    scope.cancel()
  }

  @Test
  fun `create init and destroy 100 dispatchers does not exhaust Dispatchers IO`() {
    val scopes = mutableListOf<CoroutineScope>()
    val dispatchers = mutableListOf<EditorEventDispatcher>()

    repeat(100) {
      val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
      val dispatcher = EditorEventDispatcher()
      dispatcher.init(scope)
      scopes.add(scope)
      dispatchers.add(dispatcher)
    }

    // Allow consumer coroutines to start and suspend waiting for events.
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
  fun `dispatches document events in FIFO order while active`() {
    val file = testPath("FifoOrder.kt")
    val editor = mockk<IDEEditor>(relaxed = true)
    every { editor.isReleased } returns false

    val closeLatch = subscriber.expectClose(file)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val dispatcher = EditorEventDispatcher(editor)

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

      assertThat(closeLatch.await(5, TimeUnit.SECONDS)).isTrue()
      val received = subscriber.events.filter { it.file == file }
      assertThat(received).containsExactly(
        openEvent,
        changeEvent,
        saveEvent,
        selectedEvent,
        closeEvent
      ).inOrder()
      assertThat(FileManager.isActive(file)).isFalse()
    } finally {
      dispatcher.destroy()
      scope.cancel()
      awaitScopeChildren(scope)
    }
  }

  private fun testPath(fileName: String): Path {
    return Paths.get("/tmp/androidide-test/$fileName").also { trackedFiles.add(it) }
  }

  private fun awaitScopeChildren(scope: CoroutineScope) = runBlocking {
    withTimeout(5_000) {
      scope.coroutineContext.job.children.forEach { it.join() }
    }
  }

  class TestEventSubscriber {

    val events = CopyOnWriteArrayList<DocumentEvent>()

    @Volatile
    private var expectedCloseFile: Path? = null

    @Volatile
    private var closeLatch: CountDownLatch? = null

    @Volatile
    var onOpenHook: ((DocumentOpenEvent) -> Unit)? = null

    fun expectClose(file: Path): CountDownLatch {
      expectedCloseFile = file
      return CountDownLatch(1).also { closeLatch = it }
    }

    @Subscribe(threadMode = ThreadMode.POSTING)
    fun onDocumentEvent(event: DocumentEvent) {
      if (event is DocumentOpenEvent) {
        onOpenHook?.invoke(event)
      }
      events.add(event)
      if (event is DocumentCloseEvent && event.closedFile == expectedCloseFile) {
        closeLatch?.countDown()
      }
    }
  }
}
