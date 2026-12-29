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

package org.greenrobot.eventbus

import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test

class EventBusDispatchTest {

  private lateinit var bus: EventBus

  open class BaseEvent(val payload: String)

  class ChildEvent(payload: String) : BaseEvent(payload)

  class PrioritySubscriber(
    private val order: MutableList<String>,
    private val bus: EventBus,
    private val cancelOnHigh: Boolean = false,
  ) {
    @Subscribe(threadMode = ThreadMode.POSTING, priority = 10)
    fun onHigh(event: BaseEvent) {
      order.add("high:${event.payload}")
      if (cancelOnHigh) {
        bus.cancelEventDelivery(event)
      }
    }

    @Subscribe(threadMode = ThreadMode.POSTING, priority = 1)
    fun onLow(event: BaseEvent) {
      order.add("low:${event.payload}")
    }
  }

  class StickySubscriber {
    val received = mutableListOf<String>()

    @Subscribe(threadMode = ThreadMode.POSTING, sticky = true)
    fun onSticky(event: BaseEvent) {
      received.add(event.payload)
    }
  }

  class NoSubscriberListener {
    val missed = mutableListOf<Any>()

    @Subscribe(threadMode = ThreadMode.POSTING)
    fun onNoSubscriber(event: NoSubscriberEvent) {
      missed.add(event.originalEvent)
    }
  }

  @Before
  fun setUp() {
    EventBus.clearCaches()
    bus = EventBus.builder().logNoSubscriberMessages(false).build()
  }

  @After
  fun tearDown() {
    EventBus.clearCaches()
  }

  @Test
  fun `register, post, priority ordering, and unregister work deterministically`() {
    val order = mutableListOf<String>()
    val subscriber = PrioritySubscriber(order, bus)

    assertThat(bus.isRegistered(subscriber)).isFalse()
    bus.register(subscriber)
    assertThat(bus.isRegistered(subscriber)).isTrue()

    bus.post(ChildEvent("hello"))
    assertThat(order).containsExactly("high:hello", "low:hello").inOrder()

    bus.unregister(subscriber)
    assertThat(bus.isRegistered(subscriber)).isFalse()

    bus.post(ChildEvent("after-unregister"))
    assertThat(order).hasSize(2)
  }

  @Test
  fun `cancelEventDelivery prevents lower priority subscribers from receiving event`() {
    val order = mutableListOf<String>()
    val subscriber = PrioritySubscriber(order, bus, cancelOnHigh = true)
    bus.register(subscriber)

    bus.post(BaseEvent("stop"))
    assertThat(order).containsExactly("high:stop")
  }

  @Test
  fun `sticky event is delivered to late subscriber and can be removed`() {
    val sticky = BaseEvent("persisted")
    bus.postSticky(sticky)
    assertThat(bus.getStickyEvent(BaseEvent::class.java)).isSameInstanceAs(sticky)

    val subscriber = StickySubscriber()
    bus.register(subscriber)
    assertThat(subscriber.received).containsExactly("persisted")

    assertThat(bus.removeStickyEvent(BaseEvent::class.java)).isSameInstanceAs(sticky)
    assertThat(bus.getStickyEvent(BaseEvent::class.java)).isNull()
  }

  @Test
  fun `posting event with no subscribers emits NoSubscriberEvent`() {
    val listener = NoSubscriberListener()
    bus.register(listener)

    val unhandled = "unhandled-string-event"
    bus.post(unhandled)
    assertThat(listener.missed).containsExactly(unhandled)
  }

  @Test
  fun `PendingPostQueue preserves FIFO ordering and returns null when empty`() {
    val queue = PendingPostQueue()
    assertThat(queue.poll()).isNull()

    val sub =
      Subscription(
        Any(),
        SubscriberMethod(
          Any::class.java.getMethod("toString"),
          Any::class.java,
          ThreadMode.POSTING,
          0,
          false,
        ),
      )
    val first = PendingPost.obtainPendingPost(sub, "first")
    val second = PendingPost.obtainPendingPost(sub, "second")

    queue.enqueue(first)
    queue.enqueue(second)

    val polled1 = queue.poll()
    val polled2 = queue.poll()
    assertThat(polled1?.event).isEqualTo("first")
    assertThat(polled2?.event).isEqualTo("second")
    assertThat(queue.poll()).isNull()

    PendingPost.releasePendingPost(polled1)
    PendingPost.releasePendingPost(polled2)
  }
}
