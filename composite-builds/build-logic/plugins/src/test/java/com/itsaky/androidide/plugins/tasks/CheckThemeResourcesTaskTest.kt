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

package com.itsaky.androidide.plugins.tasks

import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CheckThemeResourcesTaskTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun `flags hardcoded white colors in layout`() {
    val resDir = tempFolder.newFolder("res")
    val layoutDir = File(resDir, "layout").apply { mkdirs() }
    File(layoutDir, "layout_bad.xml").writeText(
      """
      <?xml version="1.0" encoding="utf-8"?>
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
        android:layout_width="match_parent"
        android:layout_height="wrap_content">
        <TextView
          android:layout_width="wrap_content"
          android:layout_height="wrap_content"
          android:textColor="@android:color/white" />
      </LinearLayout>
      """.trimIndent()
    )

    val violations = CheckThemeResourcesTask.validateResourceDirectory(resDir)
    assertThat(violations).hasSize(1)
    assertThat(violations.first()).contains("@android:color/white")
  }

  @Test
  fun `flags untinted and white-tinted monochrome vector drawables`() {
    val resDir = tempFolder.newFolder("res")
    val drawableDir = File(resDir, "drawable").apply { mkdirs() }

    File(drawableDir, "ic_untinted.xml").writeText(
      """
      <vector xmlns:android="http://schemas.android.com/apk/res/android"
        android:width="24dp"
        android:height="24dp"
        android:viewportWidth="24"
        android:viewportHeight="24">
        <path android:fillColor="#ffffff" android:pathData="M0,0h24v24h-24z" />
      </vector>
      """.trimIndent()
    )

    File(drawableDir, "ic_white_tint.xml").writeText(
      """
      <vector xmlns:android="http://schemas.android.com/apk/res/android"
        android:width="24dp"
        android:height="24dp"
        android:tint="@color/primaryIconColor"
        android:viewportWidth="24"
        android:viewportHeight="24">
        <path android:fillColor="#ffffff" android:pathData="M0,0h24v24h-24z" />
      </vector>
      """.trimIndent()
    )

    val violations = CheckThemeResourcesTask.validateResourceDirectory(resDir)
    assertThat(violations).hasSize(2)
    assertThat(violations.any { it.contains("ic_untinted.xml") }).isTrue()
    assertThat(violations.any { it.contains("ic_white_tint.xml") }).isTrue()
  }

  @Test
  fun `allows theme-tinted monochrome vectors and multicolor vectors`() {
    val resDir = tempFolder.newFolder("res")
    val drawableDir = File(resDir, "drawable").apply { mkdirs() }

    File(drawableDir, "ic_good.xml").writeText(
      """
      <vector xmlns:android="http://schemas.android.com/apk/res/android"
        android:width="24dp"
        android:height="24dp"
        android:tint="?attr/colorControlNormal"
        android:viewportWidth="24"
        android:viewportHeight="24">
        <path android:fillColor="#ffffff" android:pathData="M0,0h24v24h-24z" />
      </vector>
      """.trimIndent()
    )

    File(drawableDir, "ic_multicolor.xml").writeText(
      """
      <vector xmlns:android="http://schemas.android.com/apk/res/android"
        android:width="24dp"
        android:height="24dp"
        android:viewportWidth="24"
        android:viewportHeight="24">
        <path android:fillColor="#fff44336" android:pathData="M0,0h12v12h-12z" />
        <path android:fillColor="#ffffff" android:pathData="M12,12h12v12h-12z" />
      </vector>
      """.trimIndent()
    )

    val violations = CheckThemeResourcesTask.validateResourceDirectory(resDir)
    assertThat(violations).isEmpty()
  }

  @Test
  fun `flags icon buttons missing contentDescription and allows labeled ones`() {
    val resDir = tempFolder.newFolder("res")
    val layoutDir = File(resDir, "layout").apply { mkdirs() }

    File(layoutDir, "layout_buttons.xml").writeText(
      """
      <?xml version="1.0" encoding="utf-8"?>
      <LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
        android:layout_width="match_parent"
        android:layout_height="wrap_content">
        <com.google.android.material.button.MaterialButton
          android:id="@+id/good_btn"
          style="@style/Widget.Material3.Button.IconButton"
          android:layout_width="wrap_content"
          android:layout_height="wrap_content"
          android:contentDescription="@string/btn_close" />
        <com.google.android.material.button.MaterialButton
          android:id="@+id/bad_btn"
          style="@style/Widget.Material3.Button.IconButton"
          android:layout_width="wrap_content"
          android:layout_height="wrap_content" />
        <com.google.android.material.floatingactionbutton.FloatingActionButton
          android:id="@+id/bad_fab"
          android:layout_width="wrap_content"
          android:layout_height="wrap_content" />
      </LinearLayout>
      """.trimIndent()
    )

    val violations = CheckThemeResourcesTask.validateResourceDirectory(resDir)
    assertThat(violations).hasSize(2)
    assertThat(violations.any { it.contains("bad_btn") }).isTrue()
    assertThat(violations.any { it.contains("bad_fab") }).isTrue()
  }
}
