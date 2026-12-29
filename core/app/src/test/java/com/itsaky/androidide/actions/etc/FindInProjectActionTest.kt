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

package com.itsaky.androidide.actions.etc

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.actions.ActionData
import com.itsaky.androidide.activities.editor.EditorHandlerActivity
import com.itsaky.androidide.projects.IProjectManager
import com.itsaky.androidide.projects.internal.ProjectManagerImpl
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FindInProjectActionTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun `test find and replace actions are enabled before gradle sync when projectDir exists`() {
    val projectDir = tempFolder.newFolder("unsynced-project")
    val manager = ProjectManagerImpl.getInstance()
    manager.openProject(projectDir)

    assertThat(manager.getWorkspace()).isNull()
    assertThat(IProjectManager.getInstance().projectDir).isEqualTo(projectDir.canonicalFile)

    val activity = mockk<EditorHandlerActivity>(relaxed = true)
    val data = ActionData().apply {
      put(Context::class.java, activity)
    }

    val findAction = FindInProjectAction()
    findAction.prepare(data)
    assertThat(findAction.visible).isTrue()
    assertThat(findAction.enabled).isTrue()

    val replaceAction = ReplaceInProjectAction()
    replaceAction.prepare(data)
    assertThat(replaceAction.visible).isTrue()
    assertThat(replaceAction.enabled).isTrue()
  }

  @Test
  fun `test FindActionMenu exposes both FindInProjectAction and ReplaceInProjectAction`() {
    mockkStatic(ContextCompat::class)
    try {
      val context = mockk<Context>(relaxed = true)
      every { context.getString(any()) } returns "label"
      every { ContextCompat.getDrawable(any(), any()) } returns mockk<Drawable>(relaxed = true)

      val menu = FindActionMenu(context, 0)
      val childIds = menu.children.map { it.id }

      assertThat(childIds).contains("ide.editor.find.inFile")
      assertThat(childIds).contains("ide.editor.find.inProject")
      assertThat(childIds).contains("ide.editor.replace.inProject")
    } finally {
      unmockkStatic(ContextCompat::class)
    }
  }
}
