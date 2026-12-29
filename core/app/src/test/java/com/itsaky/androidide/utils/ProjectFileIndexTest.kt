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

class ProjectFileIndexTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private fun createFile(root: File, relativePath: String): File {
    val file = File(root, relativePath)
    file.parentFile?.mkdirs()
    file.writeText("// $relativePath")
    return file
  }

  @Test
  fun `scanProjectFiles excludes generated and vcs directories`() {
    val projectDir = tempFolder.newFolder("proj")
    createFile(projectDir, "app/src/main/java/com/example/MainActivity.kt")
    createFile(projectDir, "build.gradle.kts")
    createFile(projectDir, ".git/HEAD")
    createFile(projectDir, ".gradle/caches/foo.bin")
    createFile(projectDir, "build/outputs/app.apk")
    createFile(projectDir, "app/build/intermediates/R.java")

    val indexed = ProjectFileIndex.scanProjectFiles(projectDir)
    val paths = indexed.map { it.relativePath }

    assertThat(paths).containsExactly(
      "build.gradle.kts",
      "app/src/main/java/com/example/MainActivity.kt",
    )
  }

  @Test
  fun `scanProjectFiles caps depth and file count`() {
    val projectDir = tempFolder.newFolder("capped")
    createFile(projectDir, "a.kt")
    createFile(projectDir, "d1/b.kt")
    createFile(projectDir, "d1/d2/c.kt")
    createFile(projectDir, "d1/d2/d3/deep.kt")

    val depthLimited = ProjectFileIndex.scanProjectFiles(projectDir, maxDepth = 1)
    assertThat(depthLimited.map { it.relativePath }).containsExactly("a.kt", "d1/b.kt")

    val countLimited = ProjectFileIndex.scanProjectFiles(projectDir, maxFiles = 2)
    assertThat(countLimited).hasSize(2)
  }

  @Test
  fun `filterAndRank ranks opened and recent files first when query is empty`() {
    val projectDir = tempFolder.newFolder("rank_empty")
    createFile(projectDir, "alpha.kt")
    val middle = createFile(projectDir, "middle.kt")
    val zebra = createFile(projectDir, "zebra.kt")
    val closedRecent = createFile(projectDir, "recent_closed.kt")

    val indexed = ProjectFileIndex.scanProjectFiles(projectDir)
    val ranked = ProjectFileIndex.filterAndRank(
      files = indexed,
      query = "",
      openedFiles = setOf(zebra.absolutePath, middle.absolutePath),
      recentFiles = listOf(zebra.absolutePath, closedRecent.absolutePath, middle.absolutePath),
    )

    assertThat(ranked.map { it.name }).containsExactly(
      "zebra.kt",
      "middle.kt",
      "recent_closed.kt",
      "alpha.kt",
    ).inOrder()
  }

  @Test
  fun `filterAndRank supports case-insensitive substring and fuzzy path matching`() {
    val projectDir = tempFolder.newFolder("match")
    createFile(projectDir, "app/src/main/java/com/example/MainActivity.kt")
    createFile(projectDir, "app/src/main/res/layout/activity_main.xml")
    createFile(projectDir, "app/build.gradle.kts")
    createFile(projectDir, "README.md")

    val indexed = ProjectFileIndex.scanProjectFiles(projectDir)

    val substringMatches = ProjectFileIndex.filterAndRank(indexed, "mainact")
    assertThat(substringMatches.map { it.name })
      .containsExactly("MainActivity.kt", "activity_main.xml")
      .inOrder()

    val pathSubstring = ProjectFileIndex.filterAndRank(indexed, "layout/activity")
    assertThat(pathSubstring.map { it.name }).containsExactly("activity_main.xml")

    val fuzzyMatches = ProjectFileIndex.filterAndRank(indexed, "amk")
    assertThat(fuzzyMatches.map { it.name }).contains("MainActivity.kt")
  }

  @Test
  fun `filterAndRank breaks score ties in favor of opened and recent files`() {
    val projectDir = tempFolder.newFolder("ties")
    val first = createFile(projectDir, "a_module/MainActivity.kt")
    val second = createFile(projectDir, "z_module/MainActivity.kt")

    val indexed = ProjectFileIndex.scanProjectFiles(projectDir)
    val ranked = ProjectFileIndex.filterAndRank(
      files = indexed,
      query = "MainActivity.kt",
      openedFiles = setOf(second.absolutePath),
      recentFiles = listOf(second.absolutePath),
    )

    assertThat(ranked.map { it.file }).containsExactly(second, first).inOrder()
  }

  @Test
  fun `findEntryFile follows strict priority order and ignores excluded folders`() {
    val dir1 = tempFolder.newFolder("entry_kt")
    createFile(dir1, "README.md")
    createFile(dir1, "build.gradle")
    createFile(dir1, "build.gradle.kts")
    createFile(dir1, "app/src/main/AndroidManifest.xml")
    createFile(dir1, "app/src/main/java/MainActivity.java")
    val mainKt = createFile(dir1, "app/src/main/java/MainActivity.kt")
    createFile(dir1, "build/generated/MainActivity.kt")
    assertThat(ProjectFileIndex.findEntryFile(dir1)).isEqualTo(mainKt)

    val dir2 = tempFolder.newFolder("entry_java")
    createFile(dir2, "README.md")
    val mainJava = createFile(dir2, "app/src/main/java/MainActivity.java")
    assertThat(ProjectFileIndex.findEntryFile(dir2)).isEqualTo(mainJava)

    val dir3 = tempFolder.newFolder("entry_manifest")
    createFile(dir3, "build.gradle.kts")
    val manifest = createFile(dir3, "app/src/main/AndroidManifest.xml")
    assertThat(ProjectFileIndex.findEntryFile(dir3)).isEqualTo(manifest)

    val dir4 = tempFolder.newFolder("entry_gradle_kts")
    createFile(dir4, "build.gradle")
    val gradleKts = createFile(dir4, "build.gradle.kts")
    assertThat(ProjectFileIndex.findEntryFile(dir4)).isEqualTo(gradleKts)

    val dir5 = tempFolder.newFolder("entry_gradle")
    createFile(dir5, "README.md")
    val gradle = createFile(dir5, "build.gradle")
    assertThat(ProjectFileIndex.findEntryFile(dir5)).isEqualTo(gradle)

    val dir6 = tempFolder.newFolder("entry_readme")
    val readme = createFile(dir6, "README.md")
    assertThat(ProjectFileIndex.findEntryFile(dir6)).isEqualTo(readme)

    val dir7 = tempFolder.newFolder("entry_none")
    createFile(dir7, "notes.txt")
    createFile(dir7, "build/MainActivity.kt")
    assertThat(ProjectFileIndex.findEntryFile(dir7)).isNull()
  }

  @Test
  fun `projectFileCache caches scans and refreshes after invalidate`() {
    val projectDir = tempFolder.newFolder("cache_test")
    createFile(projectDir, "One.kt")

    val cache = ProjectFileCache()
    assertThat(cache.isValidFor(projectDir)).isFalse()

    val firstScan = cache.getOrScan(projectDir)
    assertThat(firstScan.map { it.name }).containsExactly("One.kt")
    assertThat(cache.isValidFor(projectDir)).isTrue()

    createFile(projectDir, "Two.kt")
    // Cached result is returned until invalidated
    assertThat(cache.getOrScan(projectDir).map { it.name }).containsExactly("One.kt")

    cache.invalidate()
    assertThat(cache.isValidFor(projectDir)).isFalse()
    assertThat(cache.getOrScan(projectDir).map { it.name }).containsExactly("One.kt", "Two.kt")
  }
}
