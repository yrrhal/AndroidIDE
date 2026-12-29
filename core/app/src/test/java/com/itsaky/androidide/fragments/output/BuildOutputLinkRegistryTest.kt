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

package com.itsaky.androidide.fragments.output

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

class BuildOutputLinkRegistryTest {

  private val projectRoot = File("/workspace/sample-app")

  @Test
  fun `records and resolves clickable link range on editor line`() {
    val registry = BuildOutputLinkRegistry()
    val line = "e: file:///workspace/sample-app/app/src/main/java/MainActivity.kt:42:13 Unresolved reference: foo"

    val recorded = registry.recordLine(editorLine = 7, lineText = line, projectRoot = projectRoot)
    assertThat(recorded).isNotNull()

    // Before linkStart -> null
    assertThat(registry.findLinkAt(7, recorded!!.startColumn - 1)).isNull()
    // At linkStart -> matches
    assertThat(registry.findLinkAt(7, recorded.startColumn)).isEqualTo(recorded)
    // Inside link -> matches
    assertThat(registry.findLinkAt(7, recorded.startColumn + 5)).isEqualTo(recorded)
    // At exclusive end -> null
    assertThat(registry.findLinkAt(7, recorded.endColumn)).isNull()
    // Different line -> null
    assertThat(registry.findLinkAt(6, recorded.startColumn)).isNull()

    assertThat(recorded.file.path).isEqualTo("/workspace/sample-app/app/src/main/java/MainActivity.kt")
    assertThat(recorded.targetLine).isEqualTo(41)
    assertThat(recorded.targetColumn).isEqualTo(12)
  }

  @Test
  fun `applies column offset and clears recorded links`() {
    val registry = BuildOutputLinkRegistry()
    val line = "app/src/main/java/Main.java:10: error: cannot find symbol"

    val recorded = registry.recordLine(editorLine = 2, lineText = line, projectRoot = projectRoot, columnOffset = 4)
    assertThat(recorded).isNotNull()
    assertThat(recorded!!.startColumn).isEqualTo(4)
    assertThat(registry.findLinkAt(2, 3)).isNull()
    assertThat(registry.findLinkAt(2, 4)).isEqualTo(recorded)

    registry.clear()
    assertThat(registry.findLinkAt(2, 4)).isNull()
    assertThat(registry.getLinksForLine(2)).isEmpty()
  }
}
