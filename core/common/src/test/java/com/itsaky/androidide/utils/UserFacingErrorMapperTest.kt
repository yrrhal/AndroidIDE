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
import android.content.ActivityNotFoundException
import android.content.Context
import android.os.Build
import android.view.InflateException
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.resources.R.string
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParserException
import java.io.FileNotFoundException
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.net.MalformedURLException
import java.net.UnknownHostException
import java.nio.file.FileAlreadyExistsException
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class UserFacingErrorMapperTest {

  private lateinit var context: Context

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
  }

  @Test
  fun `unwrapCause unwraps nested wrapper exceptions`() {
    val root = IOException("raw disk I/O error")
    val wrapped = CompletionException(
      ExecutionException(
        InvocationTargetException(
          RuntimeException(root)
        )
      )
    )

    assertThat(UserFacingErrorMapper.unwrapCause(wrapped)).isSameInstanceAs(root)
  }

  @Test
  fun `unwrapCause handles null and cyclic causes safely`() {
    assertThat(UserFacingErrorMapper.unwrapCause(null)).isNull()

    val a = RuntimeException("cycle a")
    val b = RuntimeException("cycle b", a)
    a.initCause(b)

    val unwrapped = UserFacingErrorMapper.unwrapCause(a)
    assertThat(unwrapped).isNotNull()
  }

  @Test
  fun `maps git authentication error without leaking raw message`() {
    val raw = "https://github.com/org/private.git: not authorized (HTTP 401)"
    val error = UserFacingErrorMapper.map(
      context,
      RuntimeException(raw),
      ErrorContext.GIT_CLONE
    )

    assertThat(error.title).isEqualTo(context.getString(string.git_clone_failed))
    assertThat(error.summary).isEqualTo(context.getString(string.err_git_auth_summary))
    assertThat(error.recoveryHint).isEqualTo(context.getString(string.err_git_auth_hint))
    assertPrimaryTextDoesNotContainRaw(error, raw)
    assertThat(error.technicalDetails).contains(raw)
  }

  @Test
  fun `maps git transport error from wrapped UnknownHostException`() {
    val raw = "github.com: No address associated with hostname"
    val error = UserFacingErrorMapper.map(
      context,
      CompletionException(UnknownHostException(raw)),
      ErrorContext.GIT_CLONE
    )

    assertThat(error.title).isEqualTo(context.getString(string.git_clone_failed))
    assertThat(error.summary).isEqualTo(context.getString(string.err_git_transport_summary))
    assertThat(error.recoveryHint).isEqualTo(context.getString(string.err_git_transport_hint))
    assertPrimaryTextDoesNotContainRaw(error, raw)
    assertThat(error.technicalDetails).contains("UnknownHostException")
  }

  @Test
  fun `maps git invalid remote error`() {
    val raw = "invalid remote url: htp://bad"
    val error = UserFacingErrorMapper.map(
      context,
      MalformedURLException(raw),
      ErrorContext.GIT_CLONE
    )

    assertThat(error.summary).isEqualTo(context.getString(string.err_git_invalid_remote_summary))
    assertThat(error.recoveryHint).isEqualTo(context.getString(string.err_git_invalid_remote_hint))
    assertPrimaryTextDoesNotContainRaw(error, raw)
  }

  @Test
  fun `maps git destination already exists error`() {
    val raw = "Destination path '/storage/projects/demo' already exists and is not an empty directory"
    val error = UserFacingErrorMapper.map(
      context,
      IllegalStateException(raw),
      ErrorContext.GIT_CLONE
    )

    assertThat(error.summary).isEqualTo(context.getString(string.err_git_dest_exists_summary))
    assertThat(error.recoveryHint).isEqualTo(context.getString(string.err_git_dest_exists_hint))
    assertPrimaryTextDoesNotContainRaw(error, raw)
  }

  @Test
  fun `maps file IO and permission errors`() {
    val permRaw = "EACCES (Permission denied) on /data/user/0/secret"
    val permError = UserFacingErrorMapper.map(
      context,
      SecurityException(permRaw),
      ErrorContext.FILE_OPERATION
    )
    assertThat(permError.title).isEqualTo(context.getString(string.msg_file_creation_failed))
    assertThat(permError.summary).isEqualTo(context.getString(string.err_permission_denied_summary))
    assertPrimaryTextDoesNotContainRaw(permError, permRaw)

    val existsRaw = "/tmp/Main.java already exists"
    val existsError = UserFacingErrorMapper.map(
      context,
      FileAlreadyExistsException(existsRaw),
      ErrorContext.FILE_OPERATION
    )
    assertThat(existsError.summary).isEqualTo(context.getString(string.err_file_already_exists_summary))
    assertPrimaryTextDoesNotContainRaw(existsError, existsRaw)

    val missingRaw = "/tmp/missing.txt (No such file or directory)"
    val missingError = UserFacingErrorMapper.map(
      context,
      FileNotFoundException(missingRaw),
      ErrorContext.FILE_OPERATION
    )
    assertThat(missingError.summary).isEqualTo(context.getString(string.err_file_not_found_summary))
    assertPrimaryTextDoesNotContainRaw(missingError, missingRaw)

    val ioRaw = "ENOSPC: No space left on device"
    val ioError = UserFacingErrorMapper.map(
      context,
      IOException(ioRaw),
      ErrorContext.FILE_OPERATION
    )
    assertThat(ioError.summary).isEqualTo(context.getString(string.err_io_summary))
    assertPrimaryTextDoesNotContainRaw(ioError, ioRaw)
  }

  @Test
  fun `maps ActivityNotFoundException for external app and directory picker`() {
    val raw = "No Activity found to handle Intent { act=android.intent.action.VIEW }"
    val openAppError = UserFacingErrorMapper.map(
      context,
      ActivityNotFoundException(raw),
      ErrorContext.OPEN_EXTERNAL_APP
    )
    assertThat(openAppError.title).isEqualTo(context.getString(string.err_title_app_unavailable))
    assertThat(openAppError.summary).isEqualTo(context.getString(string.msg_app_unavailable_for_intent))
    assertThat(openAppError.summary.lowercase()).doesNotContain("intent")
    assertPrimaryTextDoesNotContainRaw(openAppError, raw)

    val pickerError = UserFacingErrorMapper.map(
      context,
      ActivityNotFoundException(raw),
      ErrorContext.DIRECTORY_PICKER
    )
    assertThat(pickerError.title).isEqualTo(context.getString(string.err_title_dir_picker))
    assertThat(pickerError.summary).isEqualTo(context.getString(string.msg_dir_picker_failed))
    assertPrimaryTextDoesNotContainRaw(pickerError, raw)
  }

  @Test
  fun `maps template recipe failure`() {
    val raw = "Recipe failed: NullPointerException in buildGradle()"
    val error = UserFacingErrorMapper.map(
      context,
      IllegalStateException(raw),
      ErrorContext.TEMPLATE_CREATION
    )

    assertThat(error.title).isEqualTo(context.getString(string.project_creation_failed))
    assertThat(error.summary).isEqualTo(context.getString(string.err_template_creation_summary))
    assertThat(error.recoveryHint).isEqualTo(context.getString(string.err_template_creation_hint))
    assertPrimaryTextDoesNotContainRaw(error, raw)
  }

  @Test
  fun `maps layout inflation and XML generation failures`() {
    val inflateRaw = "Binary XML file line #17: Error inflating class com.custom.BrokenView"
    val inflateError = UserFacingErrorMapper.map(
      context,
      InflateException(inflateRaw),
      ErrorContext.LAYOUT_INFLATION
    )
    assertThat(inflateError.title).isEqualTo(context.getString(string.err_title_layout_inflation))
    assertThat(inflateError.summary).isEqualTo(context.getString(string.err_layout_inflation_summary))
    assertPrimaryTextDoesNotContainRaw(inflateError, inflateRaw)
    assertThat(inflateError.technicalDetails).contains(inflateRaw)

    val xmlParserError = UserFacingErrorMapper.map(
      context,
      XmlPullParserException("unexpected EOF at line 4")
    )
    assertThat(xmlParserError.summary).isEqualTo(context.getString(string.err_layout_inflation_summary))

    val genRaw = "Invalid view hierarchy. More than one root views found."
    val genError = UserFacingErrorMapper.map(
      context,
      CompletionException(IllegalStateException(genRaw)),
      ErrorContext.XML_GENERATION
    )
    assertThat(genError.title).isEqualTo(context.getString(string.msg_generate_xml_failed))
    assertThat(genError.summary).isEqualTo(context.getString(string.err_xml_generation_summary))
    assertPrimaryTextDoesNotContainRaw(genError, genRaw)
  }

  @Test
  fun `maps unknown and null errors to safe generic fallback`() {
    val raw = "internal invariant #42 violated"
    val unknownError = UserFacingErrorMapper.map(context, IllegalArgumentException(raw))
    assertThat(unknownError.title).isEqualTo(context.getString(string.err_title_generic))
    assertThat(unknownError.summary).isEqualTo(context.getString(string.err_generic_summary))
    assertThat(unknownError.recoveryHint).isEqualTo(context.getString(string.err_generic_hint))
    assertPrimaryTextDoesNotContainRaw(unknownError, raw)
    assertThat(unknownError.technicalDetails).contains(raw)

    val nullError = UserFacingErrorMapper.map(context, null)
    assertThat(nullError.title).isEqualTo(context.getString(string.err_title_generic))
    assertThat(nullError.summary).isEqualTo(context.getString(string.err_generic_summary))
    assertThat(nullError.technicalDetails).isNull()
  }

  private fun assertPrimaryTextDoesNotContainRaw(error: UserFacingError, raw: String) {
    assertThat(error.title).doesNotContain(raw)
    assertThat(error.summary).doesNotContain(raw)
    assertThat(error.recoveryHint ?: "").doesNotContain(raw)
    assertThat(error.formatMessage()).doesNotContain(raw)
    assertThat(error.formatCompactMessage()).doesNotContain(raw)
  }
}
