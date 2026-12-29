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

package com.itsaky.androidide.actions

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.actions.internal.DefaultActionsRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ActionsCoreTest {

  @Test
  fun `ActionData stores, retrieves, casts, and clears typed instances`() {
    val data = ActionData()
    assertThat(data.get(String::class.java)).isNull()

    data.put(String::class.java, "hello")
    data.put(Int::class.javaObjectType, 42)
    assertThat(data.get(String::class.java)).isEqualTo("hello")
    assertThat(data.get(Int::class.javaObjectType)).isEqualTo(42)

    data.clear()
    assertThat(data.get(String::class.java)).isNull()
    assertThat(data.get(Int::class.javaObjectType)).isNull()
  }

  @Test
  fun `DefaultActionsRegistry registers, finds, unregisters, and clears actions`() {
    val registry = DefaultActionsRegistry()
    val location = ActionItem.Location.EDITOR_TOOLBAR

    val action =
      mockk<ActionItem>(relaxed = true) {
        every { id } returns "test.action.format"
        every { itemId } returns 9001
        every { this@mockk.location } returns location
      }

    assertThat(registry.registerAction(action)).isTrue()
    assertThat(registry.findAction(location, "test.action.format")).isSameInstanceAs(action)
    assertThat(registry.findAction(location, 9001)).isSameInstanceAs(action)
    assertThat(registry.getActions(location)).containsKey("test.action.format")

    assertThat(registry.unregisterAction(action)).isTrue()
    verify(exactly = 1) { action.destroy() }
    assertThat(registry.findAction(location, "test.action.format")).isNull()
    assertThat(registry.unregisterAction("nonexistent")).isFalse()

    registry.registerAction(action)
    registry.clearActions(location)
    verify(exactly = 2) { action.destroy() }
    assertThat(registry.getActions(location)).isEmpty()
  }
}
