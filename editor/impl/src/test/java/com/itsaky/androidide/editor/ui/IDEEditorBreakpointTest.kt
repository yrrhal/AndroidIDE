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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = BaseApplication::class)
class IDEEditorBreakpointTest {

  @Test
  fun `toggles breakpoints, updates verification states, and tracks paused line`() {
    val editor = IDEEditor(RuntimeEnvironment.getApplication())
    editor.setText("line 1\nline 2\nline 3\nline 4\n")

    // First toggle adds unverified breakpoint
    assertThat(editor.toggleBreakpoint(1)).isTrue()
    assertThat(editor.getBreakpoints()).containsExactly(1, BreakpointState.UNVERIFIED)

    // Marking verified updates state
    editor.setBreakpointState(1, BreakpointState.VERIFIED)
    assertThat(editor.getBreakpoints()).containsExactly(1, BreakpointState.VERIFIED)

    // Second toggle removes breakpoint
    assertThat(editor.toggleBreakpoint(1)).isFalse()
    assertThat(editor.getBreakpoints()).isEmpty()

    // Paused line tracking
    editor.setPausedLine(2)
    assertThat(editor.getPausedLine()).isEqualTo(2)
    editor.clearPausedLine()
    assertThat(editor.getPausedLine()).isNull()

    editor.release()
  }
}
