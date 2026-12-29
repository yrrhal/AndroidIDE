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

import android.graphics.BitmapFactory
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileUtilTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun `writeFile, readFile, readFileAsLineList, and metadata helpers`() {
    val target = File(tempFolder.root, "nested/dir/sample.txt")
    assertThat(FileUtil.isExistFile(target.absolutePath)).isFalse()
    assertThat(FileUtil.isFile(target.absolutePath)).isFalse()
    assertThat(FileUtil.getFileLength(target.absolutePath)).isEqualTo(0L)

    FileUtil.writeFile(target.absolutePath, "hello androidide")

    assertThat(FileUtil.isExistFile(target.absolutePath)).isTrue()
    assertThat(FileUtil.isFile(target.absolutePath)).isTrue()
    assertThat(FileUtil.isDirectory(target.absolutePath)).isFalse()
    assertThat(FileUtil.isDirectory(target.parentFile!!.absolutePath)).isTrue()
    assertThat(FileUtil.getFileLength(target.absolutePath)).isEqualTo("hello androidide".length.toLong())
    assertThat(FileUtil.readFile(target.absolutePath)).isEqualTo("hello androidide")
    assertThat(FileUtil.readFileAsLineList(target.absolutePath)).containsExactly("hello androidide")
  }

  @Test
  fun `copyFile, moveFile, listDir, and recursive deleteFile`() {
    val srcDir = File(tempFolder.root, "src")
    FileUtil.makeDir(srcDir.absolutePath)
    val srcFile = File(srcDir, "a.txt")
    FileUtil.writeFile(srcFile.absolutePath, "payload")

    val copied = File(tempFolder.root, "copy/b.txt")
    FileUtil.copyFile(srcFile.absolutePath, copied.absolutePath)
    assertThat(FileUtil.readFile(copied.absolutePath)).isEqualTo("payload")
    assertThat(FileUtil.isExistFile(srcFile.absolutePath)).isTrue()

    val moved = File(tempFolder.root, "moved/c.txt")
    FileUtil.moveFile(copied.absolutePath, moved.absolutePath)
    assertThat(FileUtil.readFile(moved.absolutePath)).isEqualTo("payload")
    assertThat(FileUtil.isExistFile(copied.absolutePath)).isFalse()

    val listed = ArrayList<String>()
    FileUtil.listDir(srcDir.absolutePath, listed)
    assertThat(listed).containsExactly(srcFile.absolutePath)

    FileUtil.deleteFile(srcDir.absolutePath)
    assertThat(FileUtil.isExistFile(srcDir.absolutePath)).isFalse()
    assertThat(FileUtil.isExistFile(srcFile.absolutePath)).isFalse()
  }

  @Test
  fun `getTargetNonExistFile and createDirByAddSuffix generate unique numbered paths`() {
    val file = File(tempFolder.root, "note.txt")
    assertThat(FileUtil.getTargetNonExistPath(file.absolutePath, false))
      .isEqualTo(file.absolutePath)

    FileUtil.writeFile(file.absolutePath, "v1")
    val next1 = FileUtil.getTargetNonExistFile(file.absolutePath, false)
    assertThat(next1.name).isEqualTo("note(1).txt")

    FileUtil.writeFile(next1.absolutePath, "v2")
    val next2 = FileUtil.getTargetNonExistFile(file.absolutePath, false)
    assertThat(next2.name).isEqualTo("note(2).txt")

    val dir = File(tempFolder.root, "folder")
    dir.mkdirs()
    val created = FileUtil.createDirByAddSuffix(dir.absolutePath)
    assertThat(created.name).isEqualTo("folder(1)")
    assertThat(created.isDirectory).isTrue()
  }

  @Test
  fun `calculateInSampleSize computes power-of-two downsampling factor`() {
    val options = BitmapFactory.Options().apply {
      outWidth = 1000
      outHeight = 800
    }
    assertThat(FileUtil.calculateInSampleSize(options, 1000, 800)).isEqualTo(1)
    assertThat(FileUtil.calculateInSampleSize(options, 300, 250)).isEqualTo(2)
    assertThat(FileUtil.calculateInSampleSize(options, 250, 200)).isEqualTo(4)
    assertThat(FileUtil.calculateInSampleSize(options, 100, 100)).isEqualTo(8)
  }
}
