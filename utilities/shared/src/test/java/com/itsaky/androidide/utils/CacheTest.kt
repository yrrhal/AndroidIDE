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
import java.nio.file.Paths
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertThrows
import org.junit.Test

class CacheTest {

  @Test
  fun `enforces maxEntries bound and evicts least recently used entry`() {
    val baseTime = Instant.ofEpochSecond(1_000)
    val now = AtomicReference(baseTime.plusSeconds(10))
    val cache = Cache<String, Int>(3, { baseTime }, { now.get() })
    val file = Paths.get("/tmp/Test.java")

    cache.load(file, "a", 1)
    cache.load(file, "b", 2)
    cache.load(file, "c", 3)
    assertThat(cache.size()).isEqualTo(3)

    // Access "a" so "b" becomes least-recently-used.
    assertThat(cache.get(file, "a")).isEqualTo(1)

    // Loading "d" must evict "b".
    cache.load(file, "d", 4)
    assertThat(cache.size()).isEqualTo(3)
    assertThat(cache.has(file, "b")).isFalse()
    assertThat(cache.has(file, "a")).isTrue()
    assertThat(cache.has(file, "c")).isTrue()
    assertThat(cache.has(file, "d")).isTrue()
  }

  @Test
  fun `evicts all cached keys for a file when its modification timestamp advances`() {
    val fileA = Paths.get("/tmp/A.java")
    val fileB = Paths.get("/tmp/B.java")
    val timestamps =
      mutableMapOf(fileA to Instant.ofEpochSecond(1_000), fileB to Instant.ofEpochSecond(1_000))
    val now = AtomicReference(Instant.ofEpochSecond(1_010))
    val cache = Cache<String, Boolean>(16, { path -> timestamps[path]!! }, { now.get() })

    cache.load(fileA, "k1", true)
    cache.load(fileA, "k2", false)
    cache.load(fileA, "k3", true)
    cache.load(fileB, "k1", true)
    assertThat(cache.size()).isEqualTo(4)

    // Advance fileA's lastModified timestamp beyond entry creation time.
    timestamps[fileA] = Instant.ofEpochSecond(1_020)

    // Checking any single key on fileA must evict all stale keys for fileA, leaving fileB intact.
    assertThat(cache.needs(fileA, "k1")).isTrue()
    assertThat(cache.size()).isEqualTo(1)
    assertThat(cache.has(fileA, "k1")).isFalse()
    assertThat(cache.has(fileA, "k2")).isFalse()
    assertThat(cache.has(fileA, "k3")).isFalse()
    assertThat(cache.has(fileB, "k1")).isTrue()
  }

  @Test
  fun `supports clear and trimToSize`() {
    val baseTime = Instant.ofEpochSecond(1_000)
    val now = AtomicReference(baseTime.plusSeconds(10))
    val cache = Cache<String, Int>(10, { baseTime }, { now.get() })
    val file = Paths.get("/tmp/Trim.java")

    cache.load(file, "k1", 1)
    cache.load(file, "k2", 2)
    cache.load(file, "k3", 3)
    cache.load(file, "k4", 4)
    assertThat(cache.size()).isEqualTo(4)

    // Touch k1 so order from oldest to newest is k2, k3, k4, k1.
    assertThat(cache.get(file, "k1")).isEqualTo(1)

    cache.trimToSize(2)
    assertThat(cache.size()).isEqualTo(2)
    assertThat(cache.has(file, "k2")).isFalse()
    assertThat(cache.has(file, "k3")).isFalse()
    assertThat(cache.has(file, "k4")).isTrue()
    assertThat(cache.has(file, "k1")).isTrue()

    cache.clear()
    assertThat(cache.size()).isEqualTo(0)
    assertThat(cache.has(file, "k4")).isFalse()
    assertThat(cache.has(file, "k1")).isFalse()
  }

  @Test
  fun `rejects invalid maxEntries and negative trimToSize`() {
    assertThrows(IllegalArgumentException::class.java) { Cache<String, String>(0) }
    assertThrows(IllegalArgumentException::class.java) { Cache<String, String>(-5) }

    val cache = Cache<String, String>(4)
    assertThrows(IllegalArgumentException::class.java) { cache.trimToSize(-1) }
  }

  @Test
  fun `getOrLoad is safe under concurrent clears and loads`() {
    val baseTime = Instant.ofEpochSecond(1_000)
    val now = AtomicReference(baseTime.plusSeconds(10))
    val cache = Cache<Int, String>(32, { baseTime }, { now.get() })
    val file = Paths.get("/tmp/Concurrent.java")
    val executor = Executors.newFixedThreadPool(4)
    val start = CountDownLatch(1)
    val done = CountDownLatch(4)
    val errors = mutableListOf<Throwable>()

    try {
      repeat(4) { worker ->
        executor.execute {
          try {
            start.await(5, TimeUnit.SECONDS)
            for (i in 0 until 200) {
              val value = cache.getOrLoad(file, i % 50) { "v-${i % 50}" }
              assertThat(value).isEqualTo("v-${i % 50}")
              if (worker == 0 && i % 25 == 0) {
                cache.clear()
              }
              if (worker == 1 && i % 20 == 0) {
                cache.trimToSize(10)
              }
            }
          } catch (t: Throwable) {
            synchronized(errors) { errors.add(t) }
          } finally {
            done.countDown()
          }
        }
      }

      start.countDown()
      assertThat(done.await(15, TimeUnit.SECONDS)).isTrue()
      assertThat(errors).isEmpty()
      assertThat(cache.size()).isAtMost(32)
    } finally {
      executor.shutdownNow()
    }
  }
}
