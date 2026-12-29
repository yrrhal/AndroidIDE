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

package com.itsaky.androidide.accessibility

import android.app.Application
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.R
import com.itsaky.androidide.app.configuration.CpuArch
import com.itsaky.androidide.fragments.onboarding.IdeSetupConfigurationFragment
import com.itsaky.androidide.fragments.sheets.ProgressSheet
import com.itsaky.androidide.ui.EditorBottomSheet
import com.itsaky.androidide.utils.ConnectionInfo
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class StatusLiveRegionsTest {

  private fun createThemedActivity(): AppCompatActivity {
    val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
    controller.get().setTheme(com.itsaky.androidide.resources.R.style.Theme_AndroidIDE)
    return controller.setup().get()
  }

  @Test
  fun `all six shared status layouts define expected accessibilityLiveRegion attributes`() {
    val activity = createThemedActivity()
    val inflater = LayoutInflater.from(activity)

    // 1. flash_bar_view.xml
    val flashBarRoot =
      inflater.inflate(com.itsaky.androidide.flashbar.R.layout.flash_bar_view, null)
    val fbTextContainer =
      flashBarRoot.findViewById<LinearLayout>(com.itsaky.androidide.flashbar.R.id.fbTextContainer)
    assertThat(fbTextContainer.accessibilityLiveRegion)
      .isEqualTo(View.ACCESSIBILITY_LIVE_REGION_POLITE)

    // 2. layout_editor_build_status.xml
    val buildStatusRoot = inflater.inflate(R.layout.layout_editor_build_status, null)
    val statusText = buildStatusRoot.findViewById<TextView>(R.id.statusText)
    assertThat(statusText.accessibilityLiveRegion)
      .isEqualTo(View.ACCESSIBILITY_LIVE_REGION_POLITE)

    // 3. layout_editor_bottom_action.xml
    val bottomActionRoot = inflater.inflate(R.layout.layout_editor_bottom_action, null)
    val actionText = bottomActionRoot.findViewById<TextView>(R.id.action_text)
    assertThat(actionText.accessibilityLiveRegion)
      .isEqualTo(View.ACCESSIBILITY_LIVE_REGION_POLITE)

    // 4. layout_progress_sheet.xml
    val progressSheetRoot = inflater.inflate(R.layout.layout_progress_sheet, null)
    val message = progressSheetRoot.findViewById<TextView>(R.id.message)
    val subMessage = progressSheetRoot.findViewById<TextView>(R.id.subMessage)
    assertThat(message.accessibilityLiveRegion)
      .isEqualTo(View.ACCESSIBILITY_LIVE_REGION_POLITE)
    assertThat(subMessage.accessibilityLiveRegion)
      .isEqualTo(View.ACCESSIBILITY_LIVE_REGION_POLITE)

    // 5. layout_chip_error.xml
    val errorChip = inflater.inflate(R.layout.layout_chip_error, null)
    assertThat(errorChip.accessibilityLiveRegion)
      .isEqualTo(View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE)

    // 6. layout_chip_warning.xml
    val warningChip = inflater.inflate(R.layout.layout_chip_warning, null)
    assertThat(warningChip.accessibilityLiveRegion)
      .isEqualTo(View.ACCESSIBILITY_LIVE_REGION_POLITE)
  }

  @Test
  fun `EditorBottomSheet setStatus throttles rapid task updates and bypasses throttle for terminal results`() {
    val activity = createThemedActivity()
    val bottomSheet = EditorBottomSheet(activity)
    bottomSheet.binding.pager.adapter = null
    activity.setContentView(bottomSheet)

    var nowMs = 1000L
    bottomSheet.statusClock = { nowMs }

    val observedTexts = mutableListOf<String>()
    bottomSheet.binding.buildStatus.statusText.addTextChangedListener(
      object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
          observedTexts.add(s?.toString() ?: "")
        }
      }
    )

    // Leading update applies immediately
    bottomSheet.setStatus("Configure project :app", Gravity.CENTER)
    assertThat(bottomSheet.binding.buildStatus.statusText.text.toString())
      .isEqualTo("Configure project :app")

    // Rapid task updates within throttle window do not immediately flood statusText
    nowMs = 1100L
    bottomSheet.setStatus(":app:preBuild", Gravity.CENTER)
    nowMs = 1200L
    bottomSheet.setStatus(":app:compileDebugJavaWithJavac", Gravity.CENTER)
    nowMs = 1300L
    bottomSheet.setStatus(":app:mergeDebugResources", Gravity.CENTER)

    assertThat(bottomSheet.binding.buildStatus.statusText.text.toString())
      .isEqualTo("Configure project :app")
    assertThat(observedTexts).containsExactly("Configure project :app")

    // Advancing looper past throttle window applies only the latest coalesced task
    nowMs = 2000L
    shadowOf(activity.mainLooper).idleFor(EditorBottomSheet.STATUS_UPDATE_THROTTLE_MS, TimeUnit.MILLISECONDS)
    assertThat(bottomSheet.binding.buildStatus.statusText.text.toString())
      .isEqualTo(":app:mergeDebugResources")
    assertThat(observedTexts).containsExactly("Configure project :app", ":app:mergeDebugResources")

    // Another rapid non-terminal update followed immediately by BUILD SUCCESSFUL
    nowMs = 2100L
    bottomSheet.setStatus(":app:assembleDebug", Gravity.CENTER)
    assertThat(bottomSheet.binding.buildStatus.statusText.text.toString())
      .isEqualTo(":app:mergeDebugResources")

    nowMs = 2150L
    bottomSheet.setStatus("BUILD SUCCESSFUL in 2s", Gravity.CENTER)
    assertThat(bottomSheet.binding.buildStatus.statusText.text.toString())
      .isEqualTo("BUILD SUCCESSFUL in 2s")

    // Advancing looper must not overwrite terminal status with stale pending task
    nowMs = 3500L
    shadowOf(activity.mainLooper).idleFor(EditorBottomSheet.STATUS_UPDATE_THROTTLE_MS, TimeUnit.MILLISECONDS)
    assertThat(bottomSheet.binding.buildStatus.statusText.text.toString())
      .isEqualTo("BUILD SUCCESSFUL in 2s")

    // BUILD FAILED also bypasses throttle immediately
    nowMs = 3550L
    bottomSheet.setStatus("BUILD FAILED in 1s", Gravity.CENTER)
    assertThat(bottomSheet.binding.buildStatus.statusText.text.toString())
      .isEqualTo("BUILD FAILED in 1s")
  }

  @Test
  fun `ProgressSheet skips redundant setText calls when text is unchanged`() {
    val activity = createThemedActivity()
    val sheet = ProgressSheet().apply {
      setMessage("Loading")
      setSubMessageEnabled(true)
      setSubMessage("Step 1")
    }

    sheet.show(activity.supportFragmentManager, "progress_sheet_test")
    shadowOf(activity.mainLooper).idle()

    val root = requireNotNull(sheet.view)
    val messageView = root.findViewById<TextView>(R.id.message)
    val subMessageView = root.findViewById<TextView>(R.id.subMessage)

    var messageUpdates = 0
    var subMessageUpdates = 0
    messageView.addTextChangedListener(
      object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
          messageUpdates++
        }
      }
    )
    subMessageView.addTextChangedListener(
      object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
          subMessageUpdates++
        }
      }
    )

    // Identical text must not trigger setText
    sheet.setMessage("Loading")
    sheet.setSubMessage("Step 1")
    assertThat(messageUpdates).isEqualTo(0)
    assertThat(subMessageUpdates).isEqualTo(0)

    // Distinct text triggers setText exactly once
    sheet.setMessage("Building")
    sheet.setSubMessage("Step 2")
    assertThat(messageUpdates).isEqualTo(1)
    assertThat(subMessageUpdates).isEqualTo(1)
    assertThat(messageView.text.toString()).isEqualTo("Building")
    assertThat(subMessageView.text.toString()).isEqualTo("Step 2")

    // Repeating new text again does not trigger setText
    sheet.setMessage("Building")
    sheet.setSubMessage("Step 2")
    assertThat(messageUpdates).isEqualTo(1)
    assertThat(subMessageUpdates).isEqualTo(1)
  }

  @Test
  fun `IdeSetupConfigurationFragment updateConnectionStatus only toggles chips whose state changed`() {
    val activity = createThemedActivity()
    shadowOf(activity.application)
      .grantPermissions("${activity.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
    val container = FrameLayout(activity).apply { id = View.generateViewId() }
    activity.setContentView(container)

    val fragment = IdeSetupConfigurationFragment.newInstance(activity).apply {
      cpuArchProvider = { CpuArch.AARCH64 }
    }
    activity.supportFragmentManager
      .beginTransaction()
      .add(container.id, fragment)
      .commitNow()
    shadowOf(activity.mainLooper).idle()

    val root = requireNotNull(fragment.view)
    val noConnection = root.findViewById<MaterialButton>(R.id.no_connection)
    val cellular = root.findViewById<MaterialButton>(R.id.cellular_connection)
    val metered = root.findViewById<MaterialButton>(R.id.metered_connection)
    val bgRestricted = root.findViewById<MaterialButton>(R.id.background_data_restricted)

    // Start in cellular + background restricted state
    val cellularRestricted =
      ConnectionInfo(
        isConnected = true,
        isMeteredConnection = true,
        isCellularTransport = true,
        isBackgroundDataRestricted = true
      )
    fragment.updateConnectionStatus(cellularRestricted)
    shadowOf(activity.mainLooper).idle()

    assertThat(noConnection.isVisible).isFalse()
    assertThat(cellular.isVisible).isTrue()
    assertThat(metered.isVisible).isFalse()
    assertThat(bgRestricted.isVisible).isTrue()

    val accessibilityManager =
      activity.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
    shadowOf(accessibilityManager).setEnabled(true)

    var cellularTextChanges = 0
    cellular.addTextChangedListener(
      object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
          cellularTextChanges++
        }
      }
    )

    var cellularAccessibilityEvents = 0
    cellular.accessibilityDelegate =
      object : View.AccessibilityDelegate() {
        override fun sendAccessibilityEventUnchecked(
          host: View,
          event: android.view.accessibility.AccessibilityEvent
        ) {
          cellularAccessibilityEvents++
          super.sendAccessibilityEventUnchecked(host, event)
        }
      }

    val originalVisibility = cellular.visibility
    // Re-applying identical connection state must keep chip visible without toggling or re-setting text
    fragment.updateConnectionStatus(cellularRestricted)
    shadowOf(activity.mainLooper).idle()

    assertThat(cellular.visibility).isEqualTo(originalVisibility)
    assertThat(cellularTextChanges).isEqualTo(0)
    assertThat(cellularAccessibilityEvents).isEqualTo(0)

    // Transition to metered Wi-Fi (cellular turns off, metered turns on, bgRestricted stays on)
    val meteredWifi =
      ConnectionInfo(
        isConnected = true,
        isMeteredConnection = true,
        isCellularTransport = false,
        isBackgroundDataRestricted = true
      )
    fragment.updateConnectionStatus(meteredWifi)
    shadowOf(activity.mainLooper).idle()

    assertThat(noConnection.isVisible).isFalse()
    assertThat(cellular.isVisible).isFalse()
    assertThat(metered.isVisible).isTrue()
    assertThat(bgRestricted.isVisible).isTrue()

    // Transition to disconnected (only noConnection visible)
    fragment.updateConnectionStatus(ConnectionInfo.UNKNOWN)
    shadowOf(activity.mainLooper).idle()

    assertThat(noConnection.isVisible).isTrue()
    assertThat(noConnection.text.toString()).contains(activity.getString(R.string.action_open_settings))
    assertThat(cellular.isVisible).isFalse()
    assertThat(metered.isVisible).isFalse()
    assertThat(bgRestricted.isVisible).isFalse()

    // Re-applying disconnected state must not redundantly reset noConnection text
    var noConnectionTextChanges = 0
    noConnection.addTextChangedListener(
      object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
          noConnectionTextChanges++
        }
      }
    )
    fragment.updateConnectionStatus(ConnectionInfo.UNKNOWN)
    shadowOf(activity.mainLooper).idle()
    assertThat(noConnection.isVisible).isTrue()
    assertThat(noConnectionTextChanges).isEqualTo(0)
  }
}
