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

package com.itsaky.androidide.inflater

import com.android.aaptcompiler.AaptResourceType
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.inflater.utils.processXmlFile
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProcessXmlStreamTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun `processXmlFile with xml string validates layout resource path metadata from file`() {
    val nonLayoutDir = File(tempFolder.root, "res/values").apply { mkdirs() }
    val valuesFile = File(nonLayoutDir, "strings.xml").apply {
      writeText("<resources />")
    }

    val error = assertThrows(InflateException::class.java) {
      processXmlFile(valuesFile, "<LinearLayout />", AaptResourceType.LAYOUT)
    }
    assertThat(error.message).contains("not a layout file")
  }

  @Test
  fun `processXmlFile with input stream checks workspace initialization after validating layout path`() {
    val layoutDir = File(tempFolder.root, "res/layout").apply { mkdirs() }
    val layoutFile = File(layoutDir, "activity_main.xml").apply {
      writeText("<FrameLayout />")
    }
    val draftStream = "<LinearLayout />".byteInputStream(Charsets.UTF_8)

    val error = assertThrows(InflateException::class.java) {
      processXmlFile(layoutFile, draftStream, AaptResourceType.LAYOUT)
    }
    assertThat(error.message).contains("GradleProject is not initialized")
  }
}
