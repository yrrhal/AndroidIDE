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

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.view.LayoutInflater
import android.widget.ArrayAdapter
import android.widget.ScrollView
import androidx.core.view.isVisible
import com.blankj.utilcode.util.SizeUtils
import com.itsaky.androidide.activities.TerminalActivity
import com.itsaky.androidide.app.configuration.CpuArch
import com.itsaky.androidide.app.configuration.IDEBuildConfigProvider
import com.itsaky.androidide.app.configuration.IJdkDistributionProvider
import com.itsaky.androidide.databinding.LayoutOnboardngSetupConfigBinding
import com.itsaky.androidide.fragments.onboarding.JdkVersion
import com.itsaky.androidide.fragments.onboarding.SdkVersion
import com.itsaky.androidide.models.IdeSetupArgument
import com.itsaky.androidide.resources.R.string
import java.io.File

/**
 * Helper for checking toolchain availability and launching just-in-time `idesetup` via
 * [TerminalActivity].
 */
object ToolchainSetupHelper {

  @JvmStatic
  fun isToolchainInstalled(
    jdkProvider: IJdkDistributionProvider = IJdkDistributionProvider.getInstance(),
    androidHome: File? = Environment.ANDROID_HOME,
  ): Boolean {
    return jdkProvider.installedDistributions.isNotEmpty() && androidHome?.exists() == true
  }

  @JvmStatic
  fun buildDefaultIdeSetupArguments(
    cpuArch: CpuArch = IDEBuildConfigProvider.getInstance().cpuArch,
    installDir: String = Environment.HOME.absolutePath,
  ): Array<String> {
    return buildIdeSetupArguments(
      sdkVersion = SdkVersion.latestSupported(cpuArch),
      jdkVersion = JdkVersion.JDK_17,
      installGit = true,
      installOpenssh = true,
      installDir = installDir,
    )
  }

  @JvmStatic
  fun buildIdeSetupArguments(
    sdkVersion: SdkVersion,
    jdkVersion: JdkVersion,
    installGit: Boolean,
    installOpenssh: Boolean,
    installDir: String = Environment.HOME.absolutePath,
  ): Array<String> {
    val args = mutableListOf<String>()
    args.setArgument(IdeSetupArgument.INSTALL_DIR, installDir)
    args.setArgument(IdeSetupArgument.SDK_VERSION, sdkVersion.version)
    args.setArgument(IdeSetupArgument.JDK_VERSION, jdkVersion.version)
    args.setArgument(IdeSetupArgument.ASSUME_YES)
    if (installGit) {
      args.setArgument(IdeSetupArgument.WITH_GIT)
    }
    if (installOpenssh) {
      args.setArgument(IdeSetupArgument.WITH_OPENSSH)
    }
    return args.toTypedArray()
  }

  @JvmStatic
  fun createIdeSetupIntent(
    context: Context,
    autoInstall: Boolean = true,
    args: Array<String>? = if (autoInstall) buildDefaultIdeSetupArguments() else null,
  ): Intent {
    return Intent(context, TerminalActivity::class.java).apply {
      if (autoInstall && !args.isNullOrEmpty()) {
        putExtra(TerminalActivity.EXTRA_ONBOARDING_RUN_IDESETUP, true)
        putExtra(TerminalActivity.EXTRA_ONBOARDING_RUN_IDESETUP_ARGS, args)
      }
    }
  }

  @JvmStatic
  fun createOneTapInstallIntentOrNotifyOffline(context: Context): Intent? {
    if (!getConnectionInfo(context).isConnected) {
      flashError(string.msg_no_internet)
      return null
    }
    return createIdeSetupIntent(context, autoInstall = true)
  }

  @SuppressLint("PrivateResource")
  @JvmStatic
  fun showCustomizeSetupDialog(context: Context, onLaunchSetup: (Intent) -> Unit) {
    val binding = LayoutOnboardngSetupConfigBinding.inflate(LayoutInflater.from(context))
    binding.apply {
      connectionInfoContainer.isVisible = false

      autoInstallSwitch.setOnCheckedChangeListener { button, isChecked ->
        button.setText(if (isChecked) string.action_auto_install else string.action_manual_install)
        sdkVersionLayout.isEnabled = isChecked
        jdkVersionLayout.isEnabled = isChecked
        installGit.isEnabled = isChecked
        installOpenssh.isEnabled = isChecked
      }

      val sdkVersions = SdkVersion.supportedVersions().map { it.displayName }
      if (sdkVersions.isNotEmpty()) {
        sdkVersion.setText(sdkVersions[0], false)
      }
      sdkVersion.setAdapter(
        ArrayAdapter(
          context,
          com.google.android.material.R.layout.m3_auto_complete_simple_item,
          sdkVersions,
        )
      )

      val jdkVersions = JdkVersion.entries.map { it.displayName }
      jdkVersion.setText(jdkVersions[0], false)
      jdkVersion.setAdapter(
        ArrayAdapter(
          context,
          com.google.android.material.R.layout.m3_auto_complete_simple_item,
          jdkVersions,
        )
      )
    }

    val padding = SizeUtils.dp2px(20f)
    val container =
      ScrollView(context).apply {
        setPadding(padding, padding / 2, padding, 0)
        addView(binding.root)
      }

    val builder = DialogUtils.newMaterialDialogBuilder(context)
    builder.setTitle(string.title_install_tools)
    builder.setView(container)
    builder.setNegativeButton(android.R.string.cancel, null)
    builder.setPositiveButton(string.action_install_tools) { dialog, _ ->
      val isAutoInstall = binding.autoInstallSwitch.isChecked
      if (isAutoInstall && !getConnectionInfo(context).isConnected) {
        flashError(string.msg_no_internet)
        return@setPositiveButton
      }

      val intent =
        if (isAutoInstall) {
          val selectedSdk = SdkVersion.fromDisplayName(binding.sdkVersion.text)
          val selectedJdk = JdkVersion.fromDisplayName(binding.jdkVersion.text)
          val args =
            buildIdeSetupArguments(
              sdkVersion = selectedSdk,
              jdkVersion = selectedJdk,
              installGit = binding.installGit.isChecked,
              installOpenssh = binding.installOpenssh.isChecked,
            )
          createIdeSetupIntent(context, autoInstall = true, args = args)
        } else {
          createIdeSetupIntent(context, autoInstall = false)
        }

      dialog.dismiss()
      onLaunchSetup(intent)
    }
    builder.show()
  }

  private fun MutableList<String>.setArgument(argument: IdeSetupArgument, value: Any? = null) {
    val strVal = value?.toString() ?: ""
    if (argument.requiresValue && strVal.isBlank()) {
      throw IllegalArgumentException("${argument.name} requires a value")
    }

    add(argument.argumentName)
    add(strVal)
  }
}
