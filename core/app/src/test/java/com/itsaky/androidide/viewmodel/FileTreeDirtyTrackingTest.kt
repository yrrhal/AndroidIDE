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

package com.itsaky.androidide.viewmodel

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FileTreeDirtyTrackingTest {

  @Test
  fun `initial state requires refresh and becomes clean after markClean`() {
    val vm = FileTreeViewModel()
    assertThat(vm.isTreeDirty).isTrue()
    assertThat(vm.shouldRefresh("/projects/app", hasMountedTree = false)).isTrue()
    assertThat(vm.shouldRefresh("/projects/app", hasMountedTree = true)).isTrue()

    vm.markClean("/projects/app")
    assertThat(vm.isTreeDirty).isFalse()
    assertThat(vm.lastListedProjectDir).isEqualTo("/projects/app")
    assertThat(vm.shouldRefresh("/projects/app", hasMountedTree = true)).isFalse()
  }

  @Test
  fun `shouldRefresh returns true when project directory changes or tree is unmounted`() {
    val vm = FileTreeViewModel()
    vm.markClean("/projects/app1")

    assertThat(vm.shouldRefresh("/projects/app1", hasMountedTree = true)).isFalse()
    assertThat(vm.shouldRefresh("/projects/app2", hasMountedTree = true)).isTrue()
    assertThat(vm.shouldRefresh("/projects/app1", hasMountedTree = false)).isTrue()
  }

  @Test
  fun `markDirty triggers refresh until markClean is called again`() {
    val vm = FileTreeViewModel()
    vm.markClean("/projects/app")
    assertThat(vm.shouldRefresh("/projects/app", hasMountedTree = true)).isFalse()

    vm.markDirty()
    assertThat(vm.isTreeDirty).isTrue()
    assertThat(vm.shouldRefresh("/projects/app", hasMountedTree = true)).isTrue()

    vm.markClean("/projects/app")
    assertThat(vm.shouldRefresh("/projects/app", hasMountedTree = true)).isFalse()
  }
}
