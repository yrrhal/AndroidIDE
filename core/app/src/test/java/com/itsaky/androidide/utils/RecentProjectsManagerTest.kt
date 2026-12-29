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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecentProjectsManagerTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private class InMemoryStorage(var json: String? = null) : RecentProjectsManager.Storage {
    override fun readJson(): String? = json
    override fun writeJson(json: String) {
      this.json = json
    }
  }

  @Test
  fun `recordProject persists projects ordered by most recent timestamp and deduplicates`() {
    val storage = InMemoryStorage()
    val manager = RecentProjectsManager(storage = storage, maxEntries = 15)

    val projectA = tempFolder.newFolder("AppA")
    val projectB = tempFolder.newFolder("AppB")

    manager.recordProject(projectA, timestamp = 100L)
    manager.recordProject(projectB, timestamp = 200L)
    manager.recordProject(projectA, timestamp = 300L)

    val recents = manager.getRecentProjects()
    assertThat(recents).hasSize(2)
    assertThat(recents[0].name).isEqualTo("AppA")
    assertThat(recents[0].path).isEqualTo(RecentProjectsManager.normalizePath(projectA))
    assertThat(recents[0].lastOpenedAt).isEqualTo(300L)
    assertThat(recents[1].name).isEqualTo("AppB")
    assertThat(recents[1].path).isEqualTo(RecentProjectsManager.normalizePath(projectB))
    assertThat(recents[1].lastOpenedAt).isEqualTo(200L)
  }

  @Test
  fun `recordProject enforces bounded max size`() {
    val storage = InMemoryStorage()
    val manager = RecentProjectsManager(storage = storage, maxEntries = 3)

    val dirs = (1..5).map { tempFolder.newFolder("Project$it") }
    dirs.forEachIndexed { index, dir ->
      manager.recordProject(dir, timestamp = (index + 1) * 100L)
    }

    val recents = manager.getRecentProjects()
    assertThat(recents).hasSize(3)
    assertThat(recents.map { it.name }).containsExactly("Project5", "Project4", "Project3").inOrder()
  }

  @Test
  fun `removeProject removes entry from history without deleting files on disk`() {
    val storage = InMemoryStorage()
    val manager = RecentProjectsManager(storage = storage, maxEntries = 15)

    val projectDir = tempFolder.newFolder("KeepOnDisk")
    val markerFile = File(projectDir, "build.gradle").apply { writeText("// test") }

    manager.recordProject(projectDir, timestamp = 100L)
    assertThat(manager.getRecentProjects()).hasSize(1)

    val remaining = manager.removeProject(projectDir.absolutePath)
    assertThat(remaining).isEmpty()
    assertThat(manager.getRecentProjects()).isEmpty()
    assertThat(projectDir.exists()).isTrue()
    assertThat(markerFile.exists()).isTrue()
  }

  @Test
  fun `getRecentProjects handles corrupted json gracefully`() {
    val storage = InMemoryStorage(json = "{not-valid-json")
    val manager = RecentProjectsManager(storage = storage)

    assertThat(manager.getRecentProjects()).isEmpty()
  }

  @Test
  fun `formatReadablePath strips external storage prefix`() {
    val formatted = RecentProjectsManager.formatReadablePath(
      path = "/storage/emulated/0/AndroidIDEProjects/MyApp",
      externalStoragePath = "/storage/emulated/0"
    )
    assertThat(formatted).isEqualTo("AndroidIDEProjects/MyApp")

    val outside = RecentProjectsManager.formatReadablePath(
      path = "/data/local/tmp/OtherApp",
      externalStoragePath = "/storage/emulated/0"
    )
    assertThat(outside).isEqualTo("/data/local/tmp/OtherApp")
  }
}
