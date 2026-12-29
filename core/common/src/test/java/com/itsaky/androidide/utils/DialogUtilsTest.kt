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

import android.app.Application
import android.os.Build
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.common.R
import com.itsaky.androidide.tasks.executeWithProgress
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class DialogUtilsTest {

  private lateinit var activity: AppCompatActivity

  @Before
  fun setUp() {
    activity = Robolectric.buildActivity(AppCompatActivity::class.java).create().get()
    activity.setTheme(com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)
  }

  @Test
  fun `newProgressDialog sets LinearProgressIndicator to indeterminate mode`() {
    val dialog = DialogUtils.newProgressDialog(
      context = activity,
      title = "Loading",
      message = "Please wait",
      cancelable = false
    ).show()

    try {
      assertThat(dialog.isShowing).isTrue()
      val progress = dialog.findViewById<LinearProgressIndicator>(R.id.progress)
      val message = dialog.findViewById<TextView>(R.id.message)
      assertThat(progress).isNotNull()
      assertThat(progress!!.isIndeterminate).isTrue()
      assertThat(message).isNotNull()
      assertThat(message!!.visibility).isEqualTo(View.VISIBLE)
      assertThat(message.text.toString()).isEqualTo("Please wait")
    } finally {
      dialog.dismiss()
    }
  }

  @Test
  fun `newProgressDialog hides message view when message is null`() {
    val dialog = DialogUtils.newProgressDialog(
      context = activity,
      title = "Please wait",
      cancelable = false
    ).show()

    try {
      val progress = dialog.findViewById<LinearProgressIndicator>(R.id.progress)
      val message = dialog.findViewById<TextView>(R.id.message)
      assertThat(progress).isNotNull()
      assertThat(progress!!.isIndeterminate).isTrue()
      assertThat(message).isNotNull()
      assertThat(message!!.visibility).isEqualTo(View.GONE)
    } finally {
      dialog.dismiss()
    }
  }

  @Test
  fun `executeWithProgress shows AlertDialog and returns block result`() {
    var capturedDialog: AlertDialog? = null
    val result = activity.executeWithProgress(cancellable = false) { dialog ->
      capturedDialog = dialog
      assertThat(dialog.isShowing).isTrue()
      val progress = dialog.findViewById<LinearProgressIndicator>(R.id.progress)
      assertThat(progress).isNotNull()
      assertThat(progress!!.isIndeterminate).isTrue()
      dialog.dismiss()
      "completed"
    }

    assertThat(result).isEqualTo("completed")
    assertThat(capturedDialog).isNotNull()
    assertThat(capturedDialog!!.isShowing).isFalse()
  }
}
