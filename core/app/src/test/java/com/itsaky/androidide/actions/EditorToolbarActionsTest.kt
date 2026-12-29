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

import android.app.Application
import android.os.Build
import android.view.MenuItem
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.actions.etc.DisconnectLogSendersAction
import com.itsaky.androidide.actions.etc.ReloadColorSchemesAction
import com.itsaky.androidide.actions.file.SaveFileAction
import com.itsaky.androidide.actions.text.UndoAction
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class EditorToolbarActionsTest {

  @Test
  fun `maintenance toolbar actions always stay in overflow`() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val data = ActionData()

    val reloadColorSchemes = ReloadColorSchemesAction(context, 0)
    val disconnectLogSenders = DisconnectLogSendersAction(context, 1)

    assertThat(reloadColorSchemes.getShowAsActionFlags(data))
      .isEqualTo(MenuItem.SHOW_AS_ACTION_NEVER)
    assertThat(disconnectLogSenders.getShowAsActionFlags(data))
      .isEqualTo(MenuItem.SHOW_AS_ACTION_NEVER)
  }

  @Test
  fun `core toolbar actions retain icon and default showAsAction behavior`() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val data = ActionData()

    val undo = UndoAction(context, 0)
    val save = SaveFileAction(context, 1)

    assertThat(undo.icon).isNotNull()
    assertThat(undo.getShowAsActionFlags(data)).isEqualTo(-1)
    assertThat(save.icon).isNotNull()
    assertThat(save.getShowAsActionFlags(data)).isEqualTo(-1)
  }
}
