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

package com.itsaky.androidide.actions.build

import android.content.Context
import android.graphics.ColorFilter
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import androidx.core.content.ContextCompat
import com.itsaky.androidide.resources.R.string
import com.itsaky.androidide.actions.ActionData
import com.itsaky.androidide.actions.BaseBuildAction
import com.itsaky.androidide.actions.getContext
import com.itsaky.androidide.actions.markInvisible
import com.itsaky.androidide.actions.openApplicationModuleChooser
import com.itsaky.androidide.activities.editor.BaseEditorActivity
import com.itsaky.androidide.debugger.adb.WirelessAdbManager
import com.itsaky.androidide.debugger.model.DebugPreconditionResult
import com.itsaky.androidide.lookup.Lookup
import com.itsaky.androidide.models.ApkMetadata
import com.itsaky.androidide.projects.android.AndroidModule
import com.itsaky.androidide.projects.builder.BuildService
import com.itsaky.androidide.resources.R
import com.itsaky.androidide.services.debugger.IDebuggerService
import com.itsaky.androidide.tooling.api.messages.result.TaskExecutionResult
import com.itsaky.androidide.tooling.api.models.BasicAndroidVariantMetadata
import com.itsaky.androidide.utils.ApkInstaller
import com.itsaky.androidide.utils.DialogUtils
import com.itsaky.androidide.utils.InstallationResultHandler
import com.itsaky.androidide.utils.flashError
import com.itsaky.androidide.utils.resolveAttr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.File

/**
 * Toolbar build action placed alongside [QuickRunWithCancellationAction] that validates debug
 * preconditions (debuggable build variant + Wireless ADB), assembles and installs the debug APK,
 * and schedules automatic wait-for-debugger launch and JDWP attachment in [BaseEditorActivity].
 */
class DebugAppAction(context: Context, override val order: Int) : BaseBuildAction() {

  companion object {
    private val log = LoggerFactory.getLogger(DebugAppAction::class.java)
  }

  init {
    label = context.getString(R.string.title_debug_app)
    icon = ContextCompat.getDrawable(context, R.drawable.ic_bug)
    enabled = false
  }

  override val id: String = "ide.editor.build.debugApp"
  override var requiresUIThread: Boolean = true

  override fun prepare(data: ActionData) {
    super.prepare(data)
    data.getActivity() ?: run {
      markInvisible()
      return
    }
    visible = true
    enabled = !data.isBuildInProgress()
  }

  override fun createColorFilter(data: ActionData): ColorFilter? {
    return data.getContext()?.let {
      PorterDuffColorFilter(it.resolveAttr(R.attr.colorSuccess), PorterDuff.Mode.SRC_ATOP)
    }
  }

  override suspend fun execAction(data: ActionData): Boolean {
    if (data.isBuildInProgress()) {
      return false
    }

    openApplicationModuleChooser(data) { module ->
      val activity = data.requireActivity()
      val variant = module.getSelectedVariant() ?: run {
        activity.flashError(activity.getString(R.string.err_selected_variant_not_found))
        return@openApplicationModuleChooser
      }

      val debuggerService = Lookup.getDefault().lookup(IDebuggerService.KEY_DEBUGGER_SERVICE)
      val adbManager = debuggerService?.adbManager ?: WirelessAdbManager()

      actionScope.launch(Dispatchers.IO) {
        val precondition = adbManager.checkPreconditions(variant.name)
        withContext(Dispatchers.Main) {
          when (precondition) {
            is DebugPreconditionResult.NotDebuggable -> {
              showPreconditionError(
                activity = activity,
                title = activity.getString(R.string.debugger_err_not_debuggable_title),
                message = activity.getString(R.string.debugger_err_not_debuggable, variant.name),
                showWirelessAdbAction = false
              )
            }

            is DebugPreconditionResult.WirelessAdbNotPaired -> {
              showPreconditionError(
                activity = activity,
                title = activity.getString(R.string.debugger_err_wireless_adb_title),
                message = activity.getString(R.string.debugger_err_wireless_adb_not_paired),
                showWirelessAdbAction = true
              )
            }

            is DebugPreconditionResult.AdbUnavailable -> {
              showPreconditionError(
                activity = activity,
                title = activity.getString(R.string.debugger_err_wireless_adb_title),
                message = activity.getString(R.string.debugger_err_adb_unavailable),
                showWirelessAdbAction = true
              )
            }

            is DebugPreconditionResult.Ready -> {
              val taskName = "${module.path}:${variant.mainArtifact.assembleTaskName}"
              log.info(
                "Running debug build task '{}' for variant '{}' of project '{}'",
                taskName,
                variant.name,
                module.path
              )
              buildAndInstallForDebug(data, variant, taskName)
            }
          }
        }
      }
    }
    return true
  }

  private fun buildAndInstallForDebug(
    data: ActionData,
    variant: BasicAndroidVariantMetadata,
    taskName: String
  ) {
    val buildService = this.buildService ?: run {
      log.error("Cannot execute debug task '{}'. BuildService not found.", taskName)
      return
    }

    if (!buildService.isToolingServerStarted()) {
      flashError(string.msg_tooling_server_unavailable)
      return
    }

    val activity = data.getActivity() ?: return

    actionScope.launch(Dispatchers.Default) {
      activity.saveAllResult()

      val result = withContext(Dispatchers.IO) {
        buildService.executeTasks(taskName).get()
      }

      if (result?.isSuccessful != true) {
        log.error("Debug build task failed: '{}'", taskName)
        return@launch
      }

      handleBuildResult(activity, result, variant)
    }.invokeOnCompletion { error ->
      if (error != null) {
        log.error("Failed to execute debug task '{}'", taskName, error)
      }
    }
  }

  private fun handleBuildResult(
    activity: BaseEditorActivity,
    result: TaskExecutionResult?,
    variant: BasicAndroidVariantMetadata
  ) {
    if (result == null || !result.isSuccessful) {
      return
    }

    val outputListingFile = variant.mainArtifact.assembleTaskOutputListingFile ?: run {
      log.error("No output listing file provided with project model")
      return
    }

    val apkFile = ApkMetadata.findApkFile(outputListingFile)
    if (apkFile == null || !apkFile.exists()) {
      log.error("Debug APK file not found from listing: {}", outputListingFile)
      return
    }

    if (!WirelessAdbManager.isApkDebuggable(activity, apkFile)) {
      activity.runOnUiThread {
        showPreconditionError(
          activity = activity,
          title = activity.getString(R.string.debugger_err_not_debuggable_title),
          message = activity.getString(R.string.debugger_err_not_debuggable, variant.name),
          showWirelessAdbAction = false
        )
      }
      return
    }

    val applicationId = variant.mainArtifact.applicationId
    activity.runOnUiThread {
      activity.pendingDebugLaunchPackage = applicationId
      ApkInstaller.installApk(
        activity,
        InstallationResultHandler.createEditorActivitySender(activity),
        apkFile,
        activity.installationSessionCallback()
      )
    }
  }

  private fun showPreconditionError(
    activity: BaseEditorActivity,
    title: String,
    message: String,
    showWirelessAdbAction: Boolean
  ) {
    val builder = DialogUtils.newMaterialDialogBuilder(activity)
      .setTitle(title)
      .setMessage(message)
      .setNegativeButton(android.R.string.ok, null)

    if (showWirelessAdbAction) {
      builder.setPositiveButton(R.string.debugger_btn_open_wireless_adb) { _, _ ->
        activity.content.bottomSheet.showDebuggerTab()
        activity.content.bottomSheet.pagerAdapter.getDebuggerFragment()?.showWirelessAdbDialog()
      }
    }

    builder.show()
  }

  private fun ActionData.isBuildInProgress(): Boolean {
    val context = getActivity()
    val buildService = Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)
    return context?.editorViewModel?.let { it.isInitializing || it.isBuildInProgress } == true ||
      buildService?.isBuildInProgress == true
  }
}
