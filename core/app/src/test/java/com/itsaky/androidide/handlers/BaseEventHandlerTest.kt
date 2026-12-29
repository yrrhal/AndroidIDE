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

package com.itsaky.androidide.handlers

import android.content.Context
import androidx.lifecycle.LifecycleOwner
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.activities.editor.EditorHandlerActivity
import com.itsaky.androidide.eventbus.events.Event
import com.itsaky.androidide.eventbus.events.editor.OnDestroyEvent
import io.mockk.mockk
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class BaseEventHandlerTest {

  private class TestEvent : Event()

  private class TestEventHandler : BaseEventHandler() {
    fun isEditor(event: Event): Boolean = checkIsEditorActivity(event)

    fun logIgnored(event: Event) = logCannotHandle(event)
  }

  @Test
  fun `BaseEventHandler detects EditorHandlerActivity context on events`() {
    val handler = TestEventHandler()

    val appEvent =
      TestEvent().apply { put(Context::class.java, RuntimeEnvironment.getApplication()) }
    assertThat(handler.isEditor(appEvent)).isFalse()
    handler.logIgnored(appEvent)

    val editorActivity = mockk<EditorHandlerActivity>(relaxed = true)
    val editorEvent = TestEvent().apply { put(Context::class.java, editorActivity) }
    assertThat(handler.isEditor(editorEvent)).isTrue()
  }

  @Test
  fun `EditorActivityLifecyclerObserver posts OnDestroyEvent on lifecycle destroy`() {
    val received = mutableListOf<OnDestroyEvent>()
    val subscriber =
      object {
        @Subscribe(threadMode = ThreadMode.POSTING)
        fun onDestroy(event: OnDestroyEvent) {
          received.add(event)
        }
      }

    EventBus.getDefault().register(subscriber)
    try {
      val observer = EditorActivityLifecyclerObserver()
      observer.onDestroy(mockk<LifecycleOwner>(relaxed = true))
      assertThat(received).hasSize(1)
    } finally {
      EventBus.getDefault().unregister(subscriber)
    }
  }
}
