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

package com.itsaky.androidide.utils

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.nio.file.Paths
import java.time.Instant

class ClassTrieVersionTest {

  @Test
  fun `classTrie increments version on append remove clear and node removeChild`() {
    val trie = ClassTrie()
    assertThat(trie.version).isEqualTo(0L)

    val nodeA = trie.append("com.example.Alpha")
    assertThat(trie.version).isEqualTo(1L)

    val nodeB = trie.append("com.example.Beta")
    assertThat(trie.version).isEqualTo(2L)

    // Removing a non-existent class does not increment version
    trie.remove("com.example.DoesNotExist")
    assertThat(trie.version).isEqualTo(2L)

    // Removing an existing class via trie.remove increments version
    trie.remove("com.example.Alpha")
    assertThat(trie.version).isEqualTo(3L)
    assertThat(trie.contains("com.example.Alpha")).isFalse()

    // Removing an existing class via parent.removeChild increments version
    assertThat(nodeB.parent).isNotNull()
    nodeB.parent!!.removeChild(nodeB)
    assertThat(trie.version).isEqualTo(4L)
    assertThat(trie.contains("com.example.Beta")).isFalse()

    // Removing an already removed child via removeChild does not increment version
    nodeB.parent!!.removeChild(nodeB)
    assertThat(trie.version).isEqualTo(4L)

    // Clearing increments version
    trie.append("com.example.Gamma")
    assertThat(trie.version).isEqualTo(5L)
    trie.clear()
    assertThat(trie.version).isEqualTo(6L)
    assertThat(trie.allClassNames()).isEmpty()
    assertThat(nodeA.isClass).isTrue()
  }

  @Test
  fun `sourceClassTrie increments version on parent removeChild and clear`() {
    val trie = SourceClassTrie()
    assertThat(trie.version).isEqualTo(0L)

    val rootPkg = trie.root as SourceClassTrie.SourcePackageNode
    val comPkg = rootPkg.createChild(Paths.get("com"), "com", "com")
    val examplePkg = comPkg.createChild(Paths.get("com/example"), "example", "com.example")
    val srcNode = SourceClassTrie.SourceNode(
      file = Paths.get("com/example/MyClass.java"),
      packageName = "com.example",
      modified = Instant.EPOCH,
      parent = examplePkg,
      name = "MyClass"
    ).apply { isClass = true }
    examplePkg.children["MyClass"] = srcNode

    // ProjectManagerImpl deletes/renames via it.parent?.removeChild(it)
    srcNode.parent!!.removeChild(srcNode)
    assertThat(trie.version).isEqualTo(1L)
    assertThat(trie.allSources()).isEmpty()

    trie.clear()
    assertThat(trie.version).isEqualTo(2L)
  }
}
