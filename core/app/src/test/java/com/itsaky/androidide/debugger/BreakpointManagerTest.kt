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

package com.itsaky.androidide.debugger

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.debugger.model.Breakpoint
import com.itsaky.androidide.editor.ui.BreakpointState
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BreakpointManagerTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun `toggles, persists per project, resolves class names, and syncs with active session`() {
    val projectDir = tempFolder.newFolder("sample-app")
    val javaFile = File(projectDir, "app/src/main/java/com/example/MainActivity.java").apply {
      parentFile!!.mkdirs()
      writeText("package com.example;\npublic class MainActivity {\n  void run() {}\n}\n")
    }
    val ktFile = File(projectDir, "app/src/main/java/com/example/Helper.kt").apply {
      parentFile!!.mkdirs()
      writeText("package com.example\nclass Helper {\n  fun compute() = 42\n}\n")
    }

    val addedToSession = mutableListOf<Breakpoint>()
    val removedFromSession = mutableListOf<Pair<String, Int>>()

    val manager = BreakpointManager()
    manager.loadForProject(projectDir)
    manager.activeSessionSync = object : BreakpointManager.ActiveSessionSync {
      override fun onBreakpointAdded(breakpoint: Breakpoint) {
        addedToSession.add(breakpoint)
      }

      override fun onBreakpointRemoved(filePath: String, lineNumber: Int) {
        removedFromSession.add(filePath to lineNumber)
      }
    }

    val addedJava = manager.toggleBreakpoint(javaFile, 3)
    assertThat(addedJava).isNotNull()
    assertThat(addedJava!!.className).isEqualTo("com.example.MainActivity")
    assertThat(addedToSession).hasSize(1)

    val addedKt = manager.toggleBreakpoint(ktFile, 3)
    assertThat(addedKt).isNotNull()
    assertThat(addedKt!!.className).isEqualTo("com.example.Helper")
    assertThat(addedToSession).hasSize(2)

    // Verify marker state updates
    manager.setBreakpointVerified(javaFile.absolutePath, 3, true)
    assertThat(manager.getEditorBreakpointMap(javaFile)).containsEntry(2, BreakpointState.VERIFIED)
    assertThat(manager.getEditorBreakpointMap(ktFile)).containsEntry(2, BreakpointState.UNVERIFIED)

    // Second tap removes breakpoint and syncs removal
    val removed = manager.toggleBreakpoint(ktFile, 3)
    assertThat(removed).isNull()
    assertThat(removedFromSession).hasSize(1)
    assertThat(manager.getBreakpointsForFile(ktFile)).isEmpty()

    // Reload into fresh BreakpointManager to verify per-project JSON persistence
    val reloaded = BreakpointManager()
    reloaded.loadForProject(projectDir)
    val persisted = reloaded.getBreakpointsForFile(javaFile)
    assertThat(persisted).hasSize(1)
    assertThat(persisted.first().lineNumber).isEqualTo(3)
    assertThat(persisted.first().className).isEqualTo("com.example.MainActivity")
    assertThat(persisted.first().verified).isFalse()
  }
}
