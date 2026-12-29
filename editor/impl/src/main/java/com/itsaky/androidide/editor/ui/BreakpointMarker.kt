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

import java.io.File

/**
 * Visual state of a line breakpoint marker in [IDEEditor].
 */
enum class BreakpointState {
  /** Breakpoint is enabled and verified by an active JDWP session. */
  VERIFIED,

  /** Breakpoint is enabled but not yet verified by an active JDWP session. */
  UNVERIFIED,

  /** Breakpoint exists on the line but is currently disabled. */
  DISABLED
}

/**
 * Callback invoked when the user toggles a breakpoint in the [IDEEditor] gutter.
 */
fun interface OnBreakpointToggleListener {

  /**
   * Called when the user taps the line gutter to toggle a breakpoint.
   *
   * @param file The file currently opened in the editor.
   * @param line 0-based line index where the breakpoint was toggled.
   */
  fun onBreakpointToggle(file: File, line: Int)
}
