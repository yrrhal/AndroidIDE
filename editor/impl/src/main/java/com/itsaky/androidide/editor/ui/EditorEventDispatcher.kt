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

import com.itsaky.androidide.eventbus.events.editor.DocumentChangeEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentCloseEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentOpenEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentSaveEvent
import com.itsaky.androidide.eventbus.events.editor.DocumentSelectedEvent
import com.itsaky.androidide.projects.FileManager.onDocumentClose
import com.itsaky.androidide.projects.FileManager.onDocumentContentChange
import com.itsaky.androidide.projects.FileManager.onDocumentOpen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.greenrobot.eventbus.EventBus
import org.slf4j.LoggerFactory

/**
 * Dispatches events for the editor.
 *
 * @author Akash Yadav
 */
class EditorEventDispatcher(
  @Volatile
  var editor: IDEEditor? = null
) {

  private val eventChannel = Channel<DocumentEvent>(
    capacity = Channel.UNLIMITED,
    onUndeliveredElement = { event ->
      if (event is DocumentCloseEvent) {
        dispatchClose(event)
      }
    }
  )

  @Volatile
  private var eventDispatcherJob: Job? = null

  companion object {

    private val log = LoggerFactory.getLogger(EditorEventDispatcher::class.java)
  }

  fun init(scope: CoroutineScope) {
    eventDispatcherJob = scope.launch(Dispatchers.Default) {
      try {
        for (event in eventChannel) {
          dispatchEvent(event)
        }
      } finally {
        withContext(NonCancellable) {
          drainCloseEvents()
        }
      }
    }.also {
      it.invokeOnCompletion { error ->
        drainCloseEvents()
        if (error != null && error !is CancellationException) {
          log.error("Failed to dispatch editor events", error)
        }
      }
    }
  }

  fun dispatch(event: DocumentEvent) {
    val result = eventChannel.trySend(event)
    if (result.isFailure && !result.isClosed) {
      log.warn("Failed to dispatch event: {}", event, result.exceptionOrNull())
    }
  }

  private fun dispatchEvent(event: DocumentEvent) {
    if (event !is DocumentCloseEvent && editor?.isReleased != false) {
      return
    }

    when (event) {
      is DocumentOpenEvent -> dispatchOpen(event)
      is DocumentChangeEvent -> dispatchChange(event)
      is DocumentSaveEvent -> dispatchSave(event)
      is DocumentCloseEvent -> dispatchClose(event)
      is DocumentSelectedEvent -> dispatchSelected(event)
      else -> throw IllegalArgumentException("Unknown document event: $event")
    }
  }

  private fun drainCloseEvents() {
    while (true) {
      val event = eventChannel.tryReceive().getOrNull() ?: break
      if (event is DocumentCloseEvent) {
        dispatchClose(event)
      }
    }
  }

  private fun dispatchOpen(event: DocumentOpenEvent) {
    onDocumentOpen(event)
    post(event)
  }

  private fun dispatchChange(event: DocumentChangeEvent) {
    onDocumentContentChange(event)
    post(event)
  }

  private fun dispatchSave(event: DocumentSaveEvent) {
    post(event)
  }

  private fun dispatchClose(event: DocumentCloseEvent) {
    onDocumentClose(event)
    post(event)
  }

  private fun dispatchSelected(event: DocumentSelectedEvent) {
    post(event)
  }

  private fun post(event: DocumentEvent) {
    EventBus.getDefault().post(event)
  }

  fun destroy() {
    editor = null
    eventChannel.close()
    val job = eventDispatcherJob
    if (job == null || job.isCompleted) {
      drainCloseEvents()
    } else {
      job.cancel(CancellationException("Cancellation requested"))
    }
  }
}