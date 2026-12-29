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

package com.itsaky.androidide.activities

import android.content.Intent
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.github.appintro.AppIntro2
import com.github.appintro.AppIntroPageTransformerType
import com.itsaky.androidide.R
import com.itsaky.androidide.R.string
import com.itsaky.androidide.app.configuration.IDEBuildConfigProvider
import com.itsaky.androidide.fragments.onboarding.OnboardingInfoFragment
import com.itsaky.androidide.ui.themes.IThemeManager
import com.termux.shared.android.PackageUtils
import com.termux.shared.markdown.MarkdownUtils
import com.termux.shared.termux.TermuxConstants

class OnboardingActivity : AppIntro2() {

  override fun onCreate(savedInstanceState: Bundle?) {
    IThemeManager.getInstance().applyTheme(this)

    super.onCreate(savedInstanceState)

    val incompatibilitySlide = checkHardIncompatibility()
    if (incompatibilitySlide == null) {
      startActivity(Intent(this, MainActivity::class.java))
      finish()
      return
    }

    setSwipeLock(true)
    setTransformer(AppIntroPageTransformerType.Fade)
    setProgressIndicator()
    showStatusBar(true)
    isIndicatorEnabled = false
    isWizardMode = true

    addSlide(incompatibilitySlide)
  }

  override fun onDonePressed(currentFragment: Fragment?) {
    finishAffinity()
  }

  private fun checkHardIncompatibility(): OnboardingInfoFragment? {
    if (!PackageUtils.isCurrentUserThePrimaryUser(this)) {
      val errorMessage =
        getString(
          string.bootstrap_error_not_primary_user_message,
          MarkdownUtils.getMarkdownCodeForString(TermuxConstants.TERMUX_PREFIX_DIR_PATH, false),
        )
      return OnboardingInfoFragment.newInstance(
        getString(string.title_unsupported_user),
        errorMessage,
        R.drawable.ic_alert,
        ContextCompat.getColor(this, R.color.color_error),
      )
    }

    if (isInstalledOnSdCard()) {
      val errorMessage =
        getString(
          string.bootstrap_error_installed_on_portable_sd,
          MarkdownUtils.getMarkdownCodeForString(TermuxConstants.TERMUX_PREFIX_DIR_PATH, false),
        )
      return OnboardingInfoFragment.newInstance(
        getString(string.title_install_location_error),
        errorMessage,
        R.drawable.ic_alert,
        ContextCompat.getColor(this, R.color.color_error),
      )
    }

    val configProvider = IDEBuildConfigProvider.getInstance()
    if (!configProvider.supportsCpuAbi()) {
      return OnboardingInfoFragment.newInstance(
        getString(string.title_unsupported_device),
        getString(
          string.msg_unsupported_device,
          configProvider.cpuArch.abi,
          configProvider.deviceArch.abi,
        ),
        R.drawable.ic_alert,
        ContextCompat.getColor(this, R.color.color_error),
      )
    }

    return null
  }

  private fun isInstalledOnSdCard(): Boolean {
    // noinspection SdCardPath
    return PackageUtils.isAppInstalledOnExternalStorage(this) &&
      TermuxConstants.TERMUX_FILES_DIR_PATH !=
        filesDir.absolutePath.replace("^/data/user/0/".toRegex(), "/data/data/")
  }
}
