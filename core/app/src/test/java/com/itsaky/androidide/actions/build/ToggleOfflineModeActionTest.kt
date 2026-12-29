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

package com.itsaky.androidide.actions.build

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.actions.ActionData
import com.itsaky.androidide.activities.editor.EditorHandlerActivity
import com.itsaky.androidide.preferences.internal.BuildPreferences
import com.itsaky.androidide.preferences.internal.BuildPreferences.OfflineMode
import com.itsaky.androidide.resources.R
import com.itsaky.androidide.utils.flashInfo
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class ToggleOfflineModeActionTest {

  private var offlineEnabled = false
  private var autoOfflineEnabled = true

  @Before
  fun setUp() {
    offlineEnabled = false
    autoOfflineEnabled = true

    mockkObject(BuildPreferences)
    every { BuildPreferences.isOfflineEnabled } answers { offlineEnabled }
    every { BuildPreferences.isOfflineEnabled = any() } answers { offlineEnabled = firstArg() }
    every { BuildPreferences.isAutoOfflineEnabled } answers { autoOfflineEnabled }
    every { BuildPreferences.isAutoOfflineEnabled = any() } answers { autoOfflineEnabled = firstArg() }

    mockkStatic(Color::class)
    every { Color.parseColor(any()) } returns 0
    mockkStatic(ContextCompat::class)
    every { ContextCompat.getDrawable(any(), any()) } returns mockk<Drawable>(relaxed = true)
    mockkStatic("com.itsaky.androidide.utils.FlashbarActivityUtilsKt")
  }

  @After
  fun tearDown() {
    unmockkAll()
  }

  @Test
  fun `tapping action cycles auto, forced offline, and forced online modes and invalidates menu`() {
    val activity = mockk<EditorHandlerActivity>(relaxed = true)
    every { activity.getString(R.string.title_offline_mode_auto) } returns "Offline mode: Auto"
    every { activity.getString(R.string.title_offline_mode_forced_offline) } returns
      "Offline mode: Forced offline"
    every { activity.getString(R.string.title_offline_mode_forced_online) } returns
      "Offline mode: Forced online"
    every { activity.flashInfo(any<Int>()) } returns Unit

    val action = ToggleOfflineModeAction(activity, 0)
    val data = ActionData().apply { put(Context::class.java, activity) }

    action.prepare(data)
    assertThat(action.visible).isTrue()
    assertThat(action.enabled).isTrue()
    assertThat(action.label).isEqualTo("Offline mode: Auto")
    assertThat(BuildPreferences.offlineMode).isEqualTo(OfflineMode.AUTO)

    // Auto -> Forced offline
    runBlocking { action.execAction(data) }
    assertThat(BuildPreferences.offlineMode).isEqualTo(OfflineMode.OFFLINE)
    assertThat(BuildPreferences.isOfflineEnabled).isTrue()
    assertThat(action.label).isEqualTo("Offline mode: Forced offline")

    // Forced offline -> Forced online
    runBlocking { action.execAction(data) }
    assertThat(BuildPreferences.offlineMode).isEqualTo(OfflineMode.ONLINE)
    assertThat(BuildPreferences.isOfflineEnabled).isFalse()
    assertThat(BuildPreferences.isAutoOfflineEnabled).isFalse()
    assertThat(action.label).isEqualTo("Offline mode: Forced online")

    // Forced online -> Auto
    runBlocking { action.execAction(data) }
    assertThat(BuildPreferences.offlineMode).isEqualTo(OfflineMode.AUTO)
    assertThat(BuildPreferences.isOfflineEnabled).isFalse()
    assertThat(BuildPreferences.isAutoOfflineEnabled).isTrue()
    assertThat(action.label).isEqualTo("Offline mode: Auto")

    verify(exactly = 3) { activity.invalidateOptionsMenu() }
  }
}
