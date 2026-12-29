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
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.io.IOException

class SaveResultTest {

  @Test
  fun `default and two-arg constructors remain backward-compatible`() {
    val defaultResult = SaveResult()
    assertThat(defaultResult.gradleSaved).isFalse()
    assertThat(defaultResult.xmlSaved).isFalse()
    assertThat(defaultResult.hasFailures()).isFalse()
    assertThat(defaultResult.isAllSaved()).isTrue()
    assertThat(defaultResult.failedFiles).isEmpty()

    val customResult = SaveResult(true, true)
    assertThat(customResult.gradleSaved).isTrue()
    assertThat(customResult.xmlSaved).isTrue()
    assertThat(customResult.hasFailures()).isFalse()
    assertThat(customResult.isAllSaved()).isTrue()
  }

  @Test
  fun `addFailedFile records failures and flips hasFailures and isAllSaved`() {
    val result = SaveResult()
    val failedFile = File("/project/app/src/main/java/Main.java")
    val ioError = IOException("No space left on device")

    result.addFailedFile(failedFile, ioError)

    assertThat(result.hasFailures()).isTrue()
    assertThat(result.isAllSaved()).isFalse()
    assertThat(result.failedFiles).hasSize(1)
    assertThat(result.failedFiles[0].file).isEqualTo(failedFile)
    assertThat(result.failedFiles[0].error).isSameInstanceAs(ioError)
  }

  @Test
  fun `failedFiles list is unmodifiable`() {
    val result = SaveResult()
    result.addFailedFile(File("a.java"), IOException("disk full"))

    assertThrows(UnsupportedOperationException::class.java) {
      result.failedFiles.clear()
    }
  }
}
