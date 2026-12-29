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
import com.itsaky.androidide.utils.DefaultRecyclable
import com.itsaky.androidide.utils.RecyclableObjectPool
import org.junit.Assert.assertThrows
import org.junit.Test

class TreeSitterObjectPoolProviderTest {

  private class UnregisteredRecyclable : RecyclableObjectPool.Recyclable by DefaultRecyclable()

  @Test
  fun `getPool and requirePool return pools for registered TreeSitter types`() {
    val pointPool = TreeSitterObjectPoolProvider.getPool<TreeSitterPoint>()
    assertThat(pointPool).isNotNull()
    assertThat(TreeSitterObjectPoolProvider.requirePool<TreeSitterPoint>())
      .isSameInstanceAs(pointPool)
    assertThat(TreeSitterObjectPoolProvider.requirePool(TreeSitterPoint::class.java))
      .isSameInstanceAs(pointPool)

    assertThat(TreeSitterObjectPoolProvider.getPool<TreeSitterRange>()).isNotNull()
    assertThat(TreeSitterObjectPoolProvider.getPool<TreeSitterNode>()).isNotNull()
    assertThat(TreeSitterObjectPoolProvider.getPool<TreeSitterQueryMatch>()).isNotNull()
    assertThat(TreeSitterObjectPoolProvider.getPool<TreeSitterInputEdit>()).isNotNull()
  }

  @Test
  fun `getPool returns null and requirePool throws for unregistered recyclable type`() {
    assertThat(TreeSitterObjectPoolProvider.getPool<UnregisteredRecyclable>()).isNull()
    assertThrows(IllegalArgumentException::class.java) {
      TreeSitterObjectPoolProvider.requirePool<UnregisteredRecyclable>()
    }
    assertThrows(IllegalArgumentException::class.java) {
      TreeSitterObjectPoolProvider.requirePool(UnregisteredRecyclable::class.java)
    }
  }

  @Test
  fun `obtainFromPool and returnToPool recycle and reuse TreeSitterPoint instances`() {
    val point = TreeSitterPoint.obtain(row = 7, column = 15)
    assertThat(point.row).isEqualTo(7)
    assertThat(point.column).isEqualTo(15)
    assertThat(point.isRecycled).isFalse()

    point.recycle()
    assertThat(point.row).isEqualTo(0)
    assertThat(point.column).isEqualTo(0)
    assertThat(point.isRecycled).isTrue()

    val reused = obtainFromPool<TreeSitterPoint>()
    assertThat(reused.isRecycled).isFalse()
    reused.returnToPool()
    assertThat(reused.isRecycled).isTrue()
  }

  @Test
  fun `TreeSitterRange obtain and recycle resets bounds and cascades point recycling`() {
    val start = TreeSitterPoint.obtain(1, 2)
    val end = TreeSitterPoint.obtain(3, 4)
    val range = TreeSitterRange.obtain(startByte = 10, endByte = 42, startPoint = start, endPoint = end)

    assertThat(range.startByte).isEqualTo(10)
    assertThat(range.endByte).isEqualTo(42)
    assertThat(range.startPoint).isSameInstanceAs(start)
    assertThat(range.endPoint).isSameInstanceAs(end)

    range.recycle()

    assertThat(range.isRecycled).isTrue()
    assertThat(range.startByte).isEqualTo(0)
    assertThat(range.endByte).isEqualTo(0)
    assertThat(range.startPoint).isNull()
    assertThat(range.endPoint).isNull()
    assertThat(start.isRecycled).isTrue()
    assertThat(end.isRecycled).isTrue()
  }
}
