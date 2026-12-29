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

package com.itsaky.androidide.actions.text

import android.content.Context
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.actions.ActionData
import com.itsaky.androidide.activities.editor.EditorHandlerActivity
import com.itsaky.androidide.editor.ui.IDEEditor
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class TextActionsTest {

  @Test
  fun `UndoAction prepares enabled state from editor and executes undo`() = runBlocking {
    val context = RuntimeEnvironment.getApplication()
    val action = UndoAction(context, order = 0)

    val emptyData = ActionData()
    action.prepare(emptyData)
    assertThat(action.visible).isFalse()
    assertThat(action.enabled).isFalse()

    val activity = mockk<EditorHandlerActivity>(relaxed = true)
    val editor = mockk<IDEEditor>(relaxed = true)
    every { editor.file } returns File("Main.java")
    every { editor.canUndo() } returns true

    val data =
      ActionData().apply {
        put(Context::class.java, activity)
        put(IDEEditor::class.java, editor)
      }

    action.prepare(data)
    assertThat(action.visible).isTrue()
    assertThat(action.enabled).isTrue()

    val result = action.execAction(data)
    assertThat(result).isEqualTo(true)
    verify { editor.undo() }
    verify { activity.invalidateOptionsMenu() }
  }

  @Test
  fun `RedoAction prepares enabled state from editor and executes redo`() = runBlocking {
    val context = RuntimeEnvironment.getApplication()
    val action = RedoAction(context, order = 1)

    val activity = mockk<EditorHandlerActivity>(relaxed = true)
    val editor = mockk<IDEEditor>(relaxed = true)
    every { editor.file } returns File("Main.java")
    every { editor.canRedo() } returns false

    val data =
      ActionData().apply {
        put(Context::class.java, activity)
        put(IDEEditor::class.java, editor)
      }

    action.prepare(data)
    assertThat(action.visible).isTrue()
    assertThat(action.enabled).isFalse()

    every { editor.canRedo() } returns true
    action.prepare(data)
    assertThat(action.enabled).isTrue()

    val result = action.execAction(data)
    assertThat(result).isTrue()
    verify { editor.redo() }
    verify { activity.invalidateOptionsMenu() }
  }
}
