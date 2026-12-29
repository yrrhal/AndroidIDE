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
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.R.string
import com.itsaky.androidide.activities.editor.BaseEditorActivity
import com.itsaky.androidide.databinding.ActivityEditorBinding
import com.itsaky.androidide.databinding.ContentEditorBinding
import com.itsaky.androidide.ui.EditorBottomSheet
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class ApkInstallationSessionCallbackTest {

  private lateinit var activity: BaseEditorActivity
  private lateinit var packageManager: PackageManager
  private lateinit var packageInstaller: PackageInstaller
  private lateinit var binding: ActivityEditorBinding
  private lateinit var contentBinding: ContentEditorBinding
  private lateinit var bottomSheet: EditorBottomSheet

  @Before
  fun setUp() {
    activity = mockk(relaxed = true)
    packageManager = mockk(relaxed = true)
    packageInstaller = mockk(relaxed = true)
    binding = mockk(relaxed = true)
    contentBinding = mockk(relaxed = true)
    bottomSheet = mockk(relaxed = true)

    every { activity.packageManager } returns packageManager
    every { packageManager.packageInstaller } returns packageInstaller
    every { activity._binding } returns binding
    setField(binding, "content", contentBinding)
    setField(contentBinding, "bottomSheet", bottomSheet)
    every { activity.getString(string.msg_installing_apk) } returns "Installing APK..."
    every { packageInstaller.mySessions } returns emptyList()
  }

  private fun setField(target: Any, name: String, value: Any?) {
    var clazz: Class<*>? = target.javaClass
    while (clazz != null) {
      try {
        val field = clazz.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
        return
      } catch (_: NoSuchFieldException) {
        clazz = clazz.superclass
      }
    }
    throw NoSuchFieldException("Field '$name' not found on ${target.javaClass.name}")
  }

  @Test
  fun `destroy unregisters session callback, abandons active session, and resets bottom sheet`() {
    val sessionInfo = mockk<PackageInstaller.SessionInfo>()
    every { sessionInfo.sessionId } returns 42
    every { packageInstaller.mySessions } returns listOf(sessionInfo)

    val callback = ApkInstallationSessionCallback(activity)
    every { activity.installationCallback } returns callback

    callback.onCreated(42)
    verify { bottomSheet.setActionText("Installing APK...") }
    verify { bottomSheet.setActionProgress(0) }
    verify { bottomSheet.showChild(EditorBottomSheet.CHILD_ACTION) }

    callback.destroy()

    verify(exactly = 1) { bottomSheet.showChild(EditorBottomSheet.CHILD_HEADER) }
    verify(exactly = 2) { bottomSheet.setActionProgress(0) }
    verify(exactly = 1) { packageInstaller.unregisterSessionCallback(callback) }
    verify(exactly = 1) { packageInstaller.abandonSession(42) }
    verify(exactly = 1) { activity.installationCallback = null }

    // Calling destroy() a second time is a safe no-op
    callback.destroy()
    verify(exactly = 1) { packageInstaller.unregisterSessionCallback(callback) }
    verify(exactly = 1) { packageInstaller.abandonSession(42) }
  }

  @Test
  fun `onFinished ignores non-matching sessionId and cleans up matching sessionId`() {
    val callback = ApkInstallationSessionCallback(activity)
    every { activity.installationCallback } returns callback

    callback.onCreated(7)
    callback.onProgressChanged(99, 0.5f)
    verify(exactly = 0) { bottomSheet.setActionProgress(50) }

    callback.onProgressChanged(7, 0.5f)
    verify(exactly = 1) { bottomSheet.setActionProgress(50) }

    // Unrelated session finishing must be ignored
    callback.onFinished(99, false)
    verify(exactly = 0) { packageInstaller.unregisterSessionCallback(callback) }

    // Matching session finishing cleans up and resets UI
    callback.onFinished(7, false)
    verify(exactly = 1) { bottomSheet.showChild(EditorBottomSheet.CHILD_HEADER) }
    verify(exactly = 1) { packageInstaller.unregisterSessionCallback(callback) }
    verify(exactly = 1) { activity.installationCallback = null }
  }

  @Test
  fun `onFinished still unregisters callback and destroys when binding is null`() {
    every { activity._binding } returns null
    val callback = ApkInstallationSessionCallback(activity)
    every { activity.installationCallback } returns callback

    callback.onCreated(15)
    callback.onFinished(15, true)

    verify(exactly = 1) { packageInstaller.unregisterSessionCallback(callback) }
    verify(exactly = 1) { activity.installationCallback = null }
  }

  @Test
  fun `destroy swallows exceptions from unregisterSessionCallback and abandonSession`() {
    val sessionInfo = mockk<PackageInstaller.SessionInfo>()
    every { sessionInfo.sessionId } returns 55
    every { packageInstaller.mySessions } returns listOf(sessionInfo)
    every { packageInstaller.unregisterSessionCallback(any()) } throws
      IllegalStateException("already unregistered")
    every { packageInstaller.abandonSession(55) } throws SecurityException("already finalized")

    val callback = ApkInstallationSessionCallback(activity)
    callback.onCreated(55)

    // Should not throw
    callback.destroy()

    assertThat(true).isTrue()
    verify(exactly = 1) { bottomSheet.showChild(EditorBottomSheet.CHILD_HEADER) }
  }
}
