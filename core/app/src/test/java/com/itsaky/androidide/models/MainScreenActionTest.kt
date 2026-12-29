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

package com.itsaky.androidide.models

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MainScreenActionTest {

  @Test
  fun `primary returns only the three core project actions`() {
    val primaryIds = MainScreenAction.primary().map { it.id }

    assertThat(primaryIds).containsExactly(
      MainScreenAction.ACTION_CREATE_PROJECT,
      MainScreenAction.ACTION_OPEN_PROJECT,
      MainScreenAction.ACTION_CLONE_REPO
    ).inOrder()

    assertThat(primaryIds).doesNotContain(MainScreenAction.ACTION_DONATE)
    assertThat(primaryIds).doesNotContain(MainScreenAction.ACTION_DOCS)
    assertThat(primaryIds).doesNotContain(MainScreenAction.ACTION_OPEN_TERMINAL)
    assertThat(primaryIds).doesNotContain(MainScreenAction.ACTION_PREFERENCES)
  }
}
