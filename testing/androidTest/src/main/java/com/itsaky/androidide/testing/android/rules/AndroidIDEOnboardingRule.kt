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

package com.itsaky.androidide.testing.android.rules

import android.Manifest
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.itsaky.androidide.app.configuration.IJdkDistributionProvider
import com.itsaky.androidide.preferences.internal.GeneralPreferences
import com.itsaky.androidide.preferences.internal.StatPreferences
import com.itsaky.androidide.preferences.internal.prefManager
import com.itsaky.androidide.utils.Environment
import java.io.File
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.slf4j.LoggerFactory

/**
 * JUnit [org.junit.rules.TestRule] that configures an offline, deterministic AndroidIDE test
 * environment:
 * - Disables LeakCanary heap dumping so debug builds do not stall instrumentation tests.
 * - Grants runtime and AppOps permissions required by onboarding on API 26 and API 32.
 * - Seeds offline Android SDK and JDK shim markers so `OnboardingActivity.isSetupCompleted()`
 *   passes without network access.
 * - Restores all modified preferences and cleans up created shims after each test method.
 */
class AndroidIDEOnboardingRule(private val completeOnboarding: Boolean = true) :
  AbstractAndroidTestRule() {

  companion object {
    private val log = LoggerFactory.getLogger(AndroidIDEOnboardingRule::class.java)
    private const val KEY_BOTTOM_SHEET_SHOWN = "editor_bottomSheetShown"
    private const val TEST_JDK_DIR_NAME = "openjdk-androidtest"
  }

  private var createdAndroidHome = false
  private var createdBashShim = false
  private var createdJdkDir: File? = null

  private var prevStatConsentShown = false
  private var prevStatOptIn = true
  private var prevAutoOpenProjects = true
  private var prevConfirmProjectOpen = false
  private var prevIsFirstBuild = true
  private var prevLastOpenedProject = GeneralPreferences.NO_OPENED_PROJECT
  private var prevBottomSheetShown = false
  private var prevLeakCanaryDumpHeap: Boolean? = null

  override fun apply(base: Statement, description: Description): Statement {
    return object : Statement() {
      override fun evaluate() {
        setup()
        try {
          base.evaluate()
        } finally {
          tearDown()
        }
      }
    }
  }

  private fun setup() {
    prevLeakCanaryDumpHeap = setLeakCanaryDumpHeap(false)

    prevStatConsentShown = StatPreferences.statConsentDialogShown
    prevStatOptIn = StatPreferences.statOptIn
    prevAutoOpenProjects = GeneralPreferences.autoOpenProjects
    prevConfirmProjectOpen = GeneralPreferences.confirmProjectOpen
    prevIsFirstBuild = GeneralPreferences.isFirstBuild
    prevLastOpenedProject = GeneralPreferences.lastOpenedProject
    prevBottomSheetShown = prefManager.getBoolean(KEY_BOTTOM_SHEET_SHOWN, false)

    StatPreferences.statOptIn = false
    GeneralPreferences.autoOpenProjects = false
    GeneralPreferences.confirmProjectOpen = false
    GeneralPreferences.isFirstBuild = false
    GeneralPreferences.lastOpenedProject = GeneralPreferences.NO_OPENED_PROJECT
    prefManager.putBoolean(KEY_BOTTOM_SHEET_SHOWN, true)

    if (completeOnboarding) {
      grantRequiredPermissions()
      seedOfflineTools()
      StatPreferences.statConsentDialogShown = true
    } else {
      StatPreferences.statConsentDialogShown = false
    }
  }

  private fun tearDown() {
    StatPreferences.statConsentDialogShown = prevStatConsentShown
    StatPreferences.statOptIn = prevStatOptIn
    GeneralPreferences.autoOpenProjects = prevAutoOpenProjects
    GeneralPreferences.confirmProjectOpen = prevConfirmProjectOpen
    GeneralPreferences.isFirstBuild = prevIsFirstBuild
    GeneralPreferences.lastOpenedProject = prevLastOpenedProject
    prefManager.putBoolean(KEY_BOTTOM_SHEET_SHOWN, prevBottomSheetShown)

    createdJdkDir?.let { dir ->
      runCatching { dir.deleteRecursively() }
      createdJdkDir = null
    }

    if (createdBashShim) {
      runCatching { Environment.BASH_SHELL.delete() }
      createdBashShim = false
    }

    if (createdAndroidHome) {
      runCatching { Environment.ANDROID_HOME.deleteRecursively() }
      createdAndroidHome = false
    }

    runCatching { IJdkDistributionProvider.getInstance().loadDistributions() }

    prevLeakCanaryDumpHeap?.let { setLeakCanaryDumpHeap(it) }
    prevLeakCanaryDumpHeap = null
  }

  private fun grantRequiredPermissions() {
    val pkg = context.packageName
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      execShell("appops set --uid $pkg MANAGE_EXTERNAL_STORAGE allow")
      execShell("appops set $pkg MANAGE_EXTERNAL_STORAGE allow")
      execShell("appops set --uid $pkg REQUEST_INSTALL_PACKAGES allow")
    } else {
      execShell("pm grant $pkg ${Manifest.permission.READ_EXTERNAL_STORAGE}")
      execShell("pm grant $pkg ${Manifest.permission.WRITE_EXTERNAL_STORAGE}")
    }
    execShell("appops set $pkg REQUEST_INSTALL_PACKAGES allow")
  }

  private fun seedOfflineTools() {
    if (!Environment.ANDROID_HOME.exists()) {
      createdAndroidHome = Environment.ANDROID_HOME.mkdirs()
    }

    if (!Environment.BASH_SHELL.exists()) {
      Environment.BASH_SHELL.parentFile?.mkdirs()
      Environment.BASH_SHELL.writeText("#!/system/bin/sh\nexec /system/bin/sh \"\$@\"\n")
      Environment.BASH_SHELL.setExecutable(true, false)
      createdBashShim = true
    }

    val jdkDir = File(File(Environment.PREFIX, "opt"), TEST_JDK_DIR_NAME)
    val javaBin = File(jdkDir, "bin/java")
    if (!javaBin.exists()) {
      javaBin.parentFile?.mkdirs()
      javaBin.writeText(
        """
        #!/system/bin/sh
        echo "Property settings:"
        echo "    java.home = ${jdkDir.absolutePath}"
        echo "    java.version = 17.0.9"
        """
          .trimIndent() + "\n"
      )
      javaBin.setExecutable(true, false)
      createdJdkDir = jdkDir
    }

    runCatching { IJdkDistributionProvider.getInstance().loadDistributions() }
      .onFailure { log.warn("Failed to load JDK distributions during test setup", it) }
  }

  private fun execShell(command: String) {
    runCatching {
        val pfd: ParcelFileDescriptor =
          InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
          input.bufferedReader().readText()
        }
      }
      .onFailure { log.warn("Shell command failed: {}", command, it) }
  }

  private fun setLeakCanaryDumpHeap(enabled: Boolean): Boolean? {
    return runCatching {
        val leakCanaryClass = Class.forName("leakcanary.LeakCanary")
        val getConfig = leakCanaryClass.getMethod("getConfig")
        val currentConfig = getConfig.invoke(null) ?: return null
        val configClass = currentConfig.javaClass
        val prevValue = configClass.getMethod("getDumpHeap").invoke(currentConfig) as? Boolean
        val newConfigBuilder = configClass.getMethod("newBuilder").invoke(currentConfig)
        val builderClass = newConfigBuilder.javaClass
        builderClass
          .getMethod("dumpHeap", Boolean::class.javaPrimitiveType)
          .invoke(newConfigBuilder, enabled)
        val updatedConfig = builderClass.getMethod("build").invoke(newConfigBuilder)
        leakCanaryClass.getMethod("setConfig", configClass).invoke(null, updatedConfig)
        prevValue
      }
      .onFailure { log.debug("LeakCanary not present or could not update dumpHeap", it) }
      .getOrNull()
  }
}
