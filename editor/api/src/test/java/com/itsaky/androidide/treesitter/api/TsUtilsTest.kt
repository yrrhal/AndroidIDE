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

package com.itsaky.androidide.treesitter.api

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.treesitter.TSNode
import com.itsaky.androidide.treesitter.TSQuery
import com.itsaky.androidide.treesitter.TSQueryCursor
import com.itsaky.androidide.treesitter.TSQueryMatch
import com.itsaky.androidide.treesitter.TSTree
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Test

class TsUtilsTest {

  @Test
  fun `safeExecQueryCursor returns null when tree is null or inaccessible`() {
    val cursor = mockk<TSQueryCursor>(relaxed = true)
    val query = mockk<TSQuery>(relaxed = true)
    var actionCalled = false

    val nullTreeResult = cursor.safeExecQueryCursor(query = query, tree = null) {
      actionCalled = true
      "unexpected"
    }
    assertThat(nullTreeResult).isNull()
    assertThat(actionCalled).isFalse()

    val closedTree = mockk<TSTree>()
    every { closedTree.canAccess() } returns false
    val closedTreeResult = cursor.safeExecQueryCursor(query = query, tree = closedTree) {
      actionCalled = true
      "unexpected"
    }
    assertThat(closedTreeResult).isNull()
    assertThat(actionCalled).isFalse()
    verify(exactly = 0) { cursor.exec(any(), any()) }
  }

  @Test
  fun `safeExecQueryCursor returns null when query or node is inaccessible or edited`() {
    val cursor = mockk<TSQueryCursor>(relaxed = true)
    val query = mockk<TSQuery>()
    val node = mockk<TSNode>()

    every { query.canAccess() } returns false
    assertThat(cursor.safeExecQueryCursor(query = query, node = node) { "x" }).isNull()

    every { query.canAccess() } returns true
    every { node.canAccess() } returns true
    every { node.hasChanges() } returns true
    assertThat(cursor.safeExecQueryCursor(query = query, node = node) { "x" }).isNull()
    verify(exactly = 0) { cursor.exec(any(), any()) }
  }

  @Test
  fun `safeExecQueryCursor iterates matches and returns first non-Unit result`() {
    val cursor = mockk<TSQueryCursor>(relaxed = true)
    val query = mockk<TSQuery>()
    val node = mockk<TSNode>()
    val match1 = mockk<TSQueryMatch>()
    val match2 = mockk<TSQueryMatch>()

    every { cursor.canAccess() } returns true
    every { query.canAccess() } returns true
    every { node.canAccess() } returns true
    every { node.hasChanges() } returns false
    every { cursor.nextMatch() } returnsMany listOf(match1, match2, null)

    val seen = mutableListOf<TSQueryMatch>()
    val result = cursor.safeExecQueryCursor(query = query, node = node) { match ->
      seen.add(match)
      if (match === match2) "found" else null
    }

    assertThat(result).isEqualTo("found")
    assertThat(seen).containsExactly(match1, match2).inOrder()
    verify(exactly = 1) { cursor.exec(query, node) }
  }

  @Test
  fun `safeExecQueryCursor stops and invokes onClosedOrEdited when node becomes edited during iteration`() {
    val cursor = mockk<TSQueryCursor>(relaxed = true)
    val query = mockk<TSQuery>()
    val node = mockk<TSNode>()
    val match1 = mockk<TSQueryMatch>()

    var edited = false
    every { cursor.canAccess() } returns true
    every { query.canAccess() } returns true
    every { node.canAccess() } returns true
    every { node.hasChanges() } answers { edited }
    every { cursor.nextMatch() } returnsMany listOf(match1, null)

    var closedOrEditedCalls = 0
    val result = cursor.safeExecQueryCursor(
      query = query,
      node = node,
      onClosedOrEdited = { closedOrEditedCalls++ }
    ) {
      edited = true
      Unit
    }

    assertThat(result).isNull()
    assertThat(closedOrEditedCalls).isEqualTo(1)
  }

  @Test
  fun `safeExecQueryCursor respects whileTrue predicate and tree rootNode delegation`() {
    val cursor = mockk<TSQueryCursor>(relaxed = true)
    val query = mockk<TSQuery>()
    val tree = mockk<TSTree>()
    val rootNode = mockk<TSNode>()
    val match1 = mockk<TSQueryMatch>()
    val match2 = mockk<TSQueryMatch>()

    every { tree.canAccess() } returns true
    every { tree.rootNode } returns rootNode
    every { cursor.canAccess() } returns true
    every { query.canAccess() } returns true
    every { rootNode.canAccess() } returns true
    every { rootNode.hasChanges() } returns false
    every { cursor.nextMatch() } returnsMany listOf(match1, match2, null)

    var count = 0
    cursor.safeExecQueryCursor(
      query = query,
      tree = tree,
      whileTrue = { count < 1 }
    ) {
      count++
    }

    assertThat(count).isEqualTo(1)
    verify(exactly = 1) { cursor.exec(query, rootNode) }
  }
}
