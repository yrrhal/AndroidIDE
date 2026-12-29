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

package com.itsaky.androidide.preferences

import android.content.Context
import android.content.DialogInterface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreference as AndroidXSwitchPreference
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputLayout
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.R
import com.itsaky.androidide.activities.PreferencesActivity
import com.itsaky.androidide.editor.schemes.IDEColorSchemeProvider
import com.itsaky.androidide.fragments.IDEPreferencesFragment
import com.itsaky.androidide.preferences.internal.BuildPreferences
import com.itsaky.androidide.preferences.internal.DevOpsPreferences
import com.itsaky.androidide.preferences.internal.EditorPreferences
import com.itsaky.androidide.preferences.internal.GeneralPreferences
import com.itsaky.androidide.preferences.internal.XmlPreferences
import com.itsaky.androidide.resources.R.string
import com.itsaky.androidide.ui.themes.IDETheme
import com.itsaky.androidide.utils.Environment
import com.termux.shared.logger.Logger
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences
import java.io.File
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.S])
class PreferencesBehaviorTest {

  @Before
  fun setUp() {
    GeneralPreferences.uiMode = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    GeneralPreferences.selectedTheme = IDETheme.DEFAULT.name
    GeneralPreferences.selectedLocale = null
    GeneralPreferences.autoOpenProjects = true
    GeneralPreferences.confirmProjectOpen = false
    GeneralPreferences.useSystemShell = false

    EditorPreferences.fontSize = 14f
    EditorPreferences.tabSize = 4
    EditorPreferences.colorScheme = EditorPreferences.DEFAULT_COLOR_SCHEME
    EditorPreferences.drawLeadingWs = false
    EditorPreferences.drawTrailingWs = false
    EditorPreferences.drawInnerWs = false
    EditorPreferences.drawEmptyLineWs = false
    EditorPreferences.drawLineBreak = false

    BuildPreferences.isStacktraceEnabled = false
    BuildPreferences.isInfoEnabled = false
    BuildPreferences.isDebugEnabled = false
    BuildPreferences.isScanEnabled = false
    BuildPreferences.isWarningModeAllEnabled = false
    BuildPreferences.isBuildCacheEnabled = false
    BuildPreferences.isOfflineEnabled = false
    BuildPreferences.isAutoOfflineEnabled = true
    BuildPreferences.gradleInstallationDir = ""
    BuildPreferences.javaHome = ""

    XmlPreferences.maxLineWidth = 80
    XmlPreferences.preservedNewLines = 2
    XmlPreferences.splitAttributesIndentSize = 2
    XmlPreferences.emptyElementsBehavior = "Collapse"

    seedColorSchemes()
  }

  private fun seedColorSchemes() {
    val schemesDir = File(Environment.ANDROIDIDE_UI, "editor/schemes")
    val defaultDir = File(schemesDir, EditorPreferences.DEFAULT_COLOR_SCHEME).apply { mkdirs() }
    File(defaultDir, "scheme.prop")
      .writeText(
        "scheme.name=Default Scheme\nscheme.version=1\nscheme.isDark=false\nscheme.file=scheme.json\n"
      )
    val draculaDir = File(schemesDir, "dracula").apply { mkdirs() }
    File(draculaDir, "scheme.prop")
      .writeText(
        "scheme.name=Dracula\nscheme.version=1\nscheme.isDark=true\nscheme.file=scheme.json\n"
      )
    IDEColorSchemeProvider.init()
  }

  @Test
  fun `toolbar title tracks nested screens, back navigation, and activity recreation`() {
    val controller = Robolectric.buildActivity(PreferencesActivity::class.java).setup()
    var activity = controller.get()
    flushMainLooper()

    assertThat(activity.supportActionBar?.title?.toString())
      .isEqualTo(activity.getString(R.string.ide_preferences))

    openPreferenceScreen(activity, "idepref_editor")
    assertThat(activity.supportActionBar?.title?.toString())
      .isEqualTo(activity.getString(string.idepref_editor_title))

    openPreferenceScreen(activity, "idepref_xml_formattingOptions")
    assertThat(activity.supportActionBar?.title?.toString())
      .isEqualTo(activity.getString(string.xml_formatting_options))

    controller.recreate()
    activity = controller.get()
    flushMainLooper()
    assertThat(activity.supportActionBar?.title?.toString())
      .isEqualTo(activity.getString(string.xml_formatting_options))

    activity.onBackPressedDispatcher.onBackPressed()
    flushMainLooper()
    assertThat(activity.supportActionBar?.title?.toString())
      .isEqualTo(activity.getString(string.idepref_editor_title))

    activity.onBackPressedDispatcher.onBackPressed()
    flushMainLooper()
    assertThat(activity.supportActionBar?.title?.toString())
      .isEqualTo(activity.getString(R.string.ide_preferences))
  }

  @Test
  fun `developer options are flattened directly under root category`() {
    val devOpts = DeveloperOptionsPreferences()
    assertThat(devOpts.children.map { it.key })
      .containsExactly(
        DevOpsPreferences.KEY_DEVOPTS_DEBUGGING_DUMPLOGS,
        DevOpsPreferences.KEY_DEVOPTS_DEBUGGING_ENABLE_LOGSENDER,
      )
      .inOrder()
    assertThat(devOpts.children.any { it is IPreferenceScreen }).isFalse()

    val activity = Robolectric.buildActivity(PreferencesActivity::class.java).setup().get()
    flushMainLooper()
    val rootFragment = currentFragment(activity)

    val devOptsCategory = rootFragment.findPreference<PreferenceCategory>("idepref_devOpts")
    assertThat(devOptsCategory).isNotNull()
    assertThat(devOptsCategory!!.preferenceCount).isEqualTo(2)
    assertThat(devOptsCategory.getPreference(0).key)
      .isEqualTo(DevOpsPreferences.KEY_DEVOPTS_DEBUGGING_DUMPLOGS)
    assertThat(devOptsCategory.getPreference(1).key)
      .isEqualTo(DevOpsPreferences.KEY_DEVOPTS_DEBUGGING_ENABLE_LOGSENDER)
  }

  @Test
  fun `UseSytemShell is moved from General to Termux with preserved key`() {
    val generalScreen = GeneralPreferencesScreen()
    val generalKeys = collectKeys(generalScreen.children)
    assertThat(generalKeys).doesNotContain("idepref_general_terminal")
    assertThat(generalKeys).doesNotContain(GeneralPreferences.TERMINAL_USE_SYSTEM_SHELL)

    val termuxScreen = TermuxPreferences()
    val termuxKeys = collectKeys(termuxScreen.children)
    assertThat(termuxKeys).contains(GeneralPreferences.TERMINAL_USE_SYSTEM_SHELL)
  }

  @Test
  fun `ConfirmProjectOpen and Termux soft keyboard switches respect parent dependencies`() {
    val activity = Robolectric.buildActivity(PreferencesActivity::class.java).setup().get()
    flushMainLooper()

    openPreferenceScreen(activity, "idepref_general")
    val generalFragment = currentFragment(activity)
    val openLast =
      generalFragment.findPreference<AndroidXSwitchPreference>(GeneralPreferences.OPEN_PROJECTS)!!
    val confirmOpen =
      generalFragment.findPreference<AndroidXSwitchPreference>(
        GeneralPreferences.CONFIRM_PROJECT_OPEN
      )!!

    assertThat(confirmOpen.dependency).isEqualTo(GeneralPreferences.OPEN_PROJECTS)
    assertThat(openLast.isChecked).isTrue()
    assertThat(confirmOpen.isEnabled).isTrue()

    openLast.isChecked = false
    assertThat(confirmOpen.isEnabled).isFalse()

    openLast.isChecked = true
    assertThat(confirmOpen.isEnabled).isTrue()

    activity.onBackPressedDispatcher.onBackPressed()
    flushMainLooper()

    TermuxAppSharedPreferences.build(activity, true).isSoftKeyboardEnabled = true
    openPreferenceScreen(activity, "ide.preferences.terminal")
    val termuxFragment = currentFragment(activity)
    val softKbd =
      termuxFragment.findPreference<AndroidXSwitchPreference>(
        "ide.preferences.terminal.keyboard.softKeyboardEnabled"
      )!!
    val softKbdOnlyIfNoHard =
      termuxFragment.findPreference<AndroidXSwitchPreference>(
        "ide.preferences.terminal.keyboard.softKbdOnlyIfNoHardKbd"
      )!!

    assertThat(softKbdOnlyIfNoHard.dependency)
      .isEqualTo("ide.preferences.terminal.keyboard.softKeyboardEnabled")
    assertThat(softKbd.isChecked).isTrue()
    assertThat(softKbdOnlyIfNoHard.isEnabled).isTrue()

    softKbd.isChecked = false
    assertThat(softKbdOnlyIfNoHard.isEnabled).isFalse()

    softKbd.isChecked = true
    assertThat(softKbdOnlyIfNoHard.isEnabled).isTrue()
  }

  @Test
  fun `general dialog preferences show live summaries on load and confirmation`() {
    val activity = Robolectric.buildActivity(PreferencesActivity::class.java).setup().get()
    flushMainLooper()

    openPreferenceScreen(activity, "idepref_general")
    val fragment = currentFragment(activity)

    // 1. UiMode
    val uiModePref = fragment.findPreference<Preference>(GeneralPreferences.UI_MODE)!!
    assertThat(uiModePref.summary?.toString()).isEqualTo(activity.getString(R.string.uiMode_system))
    uiModePref.performClick()
    val uiModeDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    uiModeDialog.listView.performItemClick(uiModeDialog.listView.getChildAt(1), 1, 1L)
    uiModeDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    flushMainLooper()
    assertThat(uiModePref.summary?.toString()).isEqualTo(activity.getString(R.string.uiMode_dark))

    // 2. ThemeSelector
    val themePref = fragment.findPreference<Preference>(GeneralPreferences.SELECTED_THEME)!!
    assertThat(themePref.summary?.toString()).isEqualTo(activity.getString(IDETheme.DEFAULT.title))
    themePref.performClick()
    val themeDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    val targetThemeIndex = IDETheme.entries.indexOfFirst { it != IDETheme.DEFAULT }
    val targetTheme = IDETheme.entries[targetThemeIndex]
    themeDialog.listView.performItemClick(null, targetThemeIndex, targetThemeIndex.toLong())
    themeDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    flushMainLooper()
    assertThat(themePref.summary?.toString()).isEqualTo(activity.getString(targetTheme.title))

    // 3. LocaleSelector
    val localePref = fragment.findPreference<Preference>(GeneralPreferences.SELECTED_LOCALE)!!
    assertThat(localePref.summary?.toString())
      .isEqualTo(activity.getString(R.string.locale_system_default))
    localePref.performClick()
    val localeDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    localeDialog.listView.performItemClick(null, 1, 1L)
    localeDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    flushMainLooper()
    assertThat(localePref.summary?.toString())
      .isNotEqualTo(activity.getString(R.string.locale_system_default))
    assertThat(localePref.summary?.toString()).isNotEmpty()
  }

  @Test
  fun `editor dialog preferences show live summaries on load, confirm, and reset`() {
    val activity = Robolectric.buildActivity(PreferencesActivity::class.java).setup().get()
    flushMainLooper()

    openPreferenceScreen(activity, "idepref_editor")
    val fragment = currentFragment(activity)

    // 4. TextSize (load, confirm, and reset)
    val textSizePref = fragment.findPreference<Preference>(EditorPreferences.FONT_SIZE)!!
    assertThat(textSizePref.summary?.toString()).isEqualTo("14sp")
    textSizePref.performClick()
    val textSizeDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    textSizeDialog.findViewById<Slider>(R.id.slider)!!.value = 20f
    textSizeDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    flushMainLooper()
    assertThat(textSizePref.summary?.toString()).isEqualTo("20sp")

    textSizePref.performClick()
    val resetDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    resetDialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick()
    flushMainLooper()
    assertThat(textSizePref.summary?.toString()).isEqualTo("14sp")

    // 5. TabSize
    val tabSizePref = fragment.findPreference<Preference>(EditorPreferences.TAB_SIZE)!!
    assertThat(tabSizePref.summary?.toString()).isEqualTo("4")
    tabSizePref.performClick()
    val tabDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    tabDialog.listView.performItemClick(null, 3, 3L) // "8"
    tabDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    flushMainLooper()
    assertThat(tabSizePref.summary?.toString()).isEqualTo("8")

    // 6. ColorSchemePreference
    val schemePref = fragment.findPreference<Preference>(EditorPreferences.COLOR_SCHEME)!!
    assertThat(schemePref.summary?.toString()).isEqualTo("Default Scheme")
    schemePref.performClick()
    val schemeDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    val draculaIdx =
      (0 until schemeDialog.listView.adapter.count).first { idx ->
        schemeDialog.listView.adapter.getItem(idx).toString() == "Dracula"
      }
    schemeDialog.listView.performItemClick(null, draculaIdx, draculaIdx.toLong())
    schemeDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    flushMainLooper()
    assertThat(schemePref.summary?.toString()).isEqualTo("Dracula")

    // 7. NonPrintablePaintingFlags (empty fallback + active selections)
    val flagsPref = fragment.findPreference<Preference>(EditorPreferences.PRINTABLE_CHARS)!!
    assertThat(flagsPref.summary?.toString())
      .isEqualTo(activity.getString(string.idepref_summary_none))
    flagsPref.performClick()
    val flagsDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    flagsDialog.listView.performItemClick(null, 0, 0L) // Leading
    flagsDialog.listView.performItemClick(null, 1, 1L) // Trailing
    flagsDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    flushMainLooper()
    assertThat(flagsPref.summary?.toString()).isEqualTo("Leading, Trailing")
  }

  @Test
  fun `build and run preferences show live summaries, empty fallbacks, and preserve custom JDK summary`() {
    val activity = Robolectric.buildActivity(PreferencesActivity::class.java).setup().get()
    flushMainLooper()

    openPreferenceScreen(activity, "idepref_build_n_run")
    val fragment = currentFragment(activity)

    // 8. GradleCommands (empty fallback + active flags)
    val gradleCmdsPref = fragment.findPreference<Preference>(BuildPreferences.GRADLE_COMMANDS)!!
    assertThat(gradleCmdsPref.summary?.toString())
      .isEqualTo(activity.getString(string.idepref_summary_none))
    gradleCmdsPref.performClick()
    val cmdsDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    cmdsDialog.listView.performItemClick(null, 0, 0L) // --stacktrace
    cmdsDialog.listView.performItemClick(null, 6, 6L) // --offline
    cmdsDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    flushMainLooper()
    assertThat(gradleCmdsPref.summary?.toString()).isEqualTo("--stacktrace, --offline")

    // 9. GradleDistrubution (empty fallback + custom path + cleared back to fallback)
    val gradleDistPref =
      fragment.findPreference<Preference>(BuildPreferences.CUSTOM_GRADLE_INSTALLATION)!!
    assertThat(gradleDistPref.summary?.toString())
      .isEqualTo(activity.getString(string.idepref_summary_not_set))
    gradleDistPref.performClick()
    val distDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    distDialog
      .findViewById<TextInputLayout>(com.itsaky.androidide.preferences.R.id.name)!!
      .editText!!
      .setText("/opt/gradle-8.8")
    distDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    flushMainLooper()
    assertThat(gradleDistPref.summary?.toString()).isEqualTo("/opt/gradle-8.8")

    gradleDistPref.performClick()
    val clearDistDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    clearDistDialog
      .findViewById<TextInputLayout>(com.itsaky.androidide.preferences.R.id.name)!!
      .editText!!
      .setText("   ")
    clearDistDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    flushMainLooper()
    assertThat(gradleDistPref.summary?.toString())
      .isEqualTo(activity.getString(string.idepref_summary_not_set))

    // 10. GradleJDKVersionPreference preserves custom formatted summary
    val jdkPref = fragment.findPreference<Preference>(BuildPreferences.PREF_JAVA_HOME)!!
    assertThat(jdkPref.summary?.toString())
      .isEqualTo(activity.getString(R.string.idepref_jdkVersion_summary, "<unknown>"))

    // 11. AutoOfflineMode defaults to enabled and persists changes
    val autoOfflinePref =
      fragment.findPreference<AndroidXSwitchPreference>(BuildPreferences.AUTO_OFFLINE_MODE)!!
    assertThat(autoOfflinePref.isChecked).isTrue()
    autoOfflinePref.callChangeListener(false)
    assertThat(BuildPreferences.isAutoOfflineEnabled).isFalse()
    autoOfflinePref.callChangeListener(true)
    assertThat(BuildPreferences.isAutoOfflineEnabled).isTrue()
  }

  @Test
  fun `clear gradle cache dialog warns when offline or offline mode is active`() {
    val activity = Robolectric.buildActivity(PreferencesActivity::class.java).setup().get()
    flushMainLooper()

    val connectivityManager =
      activity.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val shadowCm = shadowOf(connectivityManager)
    val validatedCaps = ShadowNetworkCapabilities.newInstance()
    shadowOf(validatedCaps).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

    openPreferenceScreen(activity, "idepref_build_n_run")
    val fragment = currentFragment(activity)
    val clearCachePref = fragment.findPreference<Preference>(BuildPreferences.GRADLE_CLEAR_CACHE)!!

    // Online + offline mode disabled -> standard message without offline warning
    shadowCm.setNetworkCapabilities(connectivityManager.activeNetwork, validatedCaps)
    BuildPreferences.isOfflineEnabled = false
    clearCachePref.performClick()
    val onlineDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    val onlineMessage = onlineDialog.findViewById<TextView>(android.R.id.message)!!.text.toString()
    assertThat(onlineMessage).contains(activity.getString(string.msg_clear_cache))
    assertThat(onlineMessage)
      .doesNotContain(activity.getString(string.msg_clear_cache_offline_warning))
    onlineDialog.dismiss()

    // Online + manual offline mode enabled -> includes offline warning
    BuildPreferences.isOfflineEnabled = true
    clearCachePref.performClick()
    val manualOfflineDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    val manualOfflineMessage =
      manualOfflineDialog.findViewById<TextView>(android.R.id.message)!!.text.toString()
    assertThat(manualOfflineMessage)
      .contains(activity.getString(string.msg_clear_cache_offline_warning))
    manualOfflineDialog.dismiss()

    // Offline (no active network) + manual offline mode disabled -> includes offline warning
    BuildPreferences.isOfflineEnabled = false
    shadowCm.setActiveNetworkInfo(null)
    shadowCm.setDefaultNetworkActive(false)
    shadowCm.setNetworkCapabilities(
      connectivityManager.activeNetwork,
      ShadowNetworkCapabilities.newInstance(),
    )
    clearCachePref.performClick()
    val disconnectedDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    val disconnectedMessage =
      disconnectedDialog.findViewById<TextView>(android.R.id.message)!!.text.toString()
    assertThat(disconnectedMessage)
      .contains(activity.getString(string.msg_clear_cache_offline_warning))
    disconnectedDialog.dismiss()
  }

  @Test
  fun `xml and termux dialog preferences show live summaries on load and confirmation`() {
    val activity = Robolectric.buildActivity(PreferencesActivity::class.java).setup().get()
    flushMainLooper()

    openPreferenceScreen(activity, "idepref_editor")
    openPreferenceScreen(activity, "idepref_xml_formattingOptions")
    val xmlFragment = currentFragment(activity)

    // 11. MaxLineWidth
    val maxLineWidthPref = xmlFragment.findPreference<Preference>(XmlPreferences.MAX_LINE_WIDTH)!!
    assertThat(maxLineWidthPref.summary?.toString()).isEqualTo("80")
    maxLineWidthPref.performClick()
    val maxLineDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    maxLineDialog
      .findViewById<TextInputLayout>(com.itsaky.androidide.preferences.R.id.name)!!
      .editText!!
      .setText("120")
    maxLineDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    flushMainLooper()
    assertThat(maxLineWidthPref.summary?.toString()).isEqualTo("120")

    // 12. PreservedNewLines
    val preservedPref = xmlFragment.findPreference<Preference>(XmlPreferences.PRESERVED_NEW_LINES)!!
    assertThat(preservedPref.summary?.toString()).isEqualTo("2")
    preservedPref.performClick()
    val preservedDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    preservedDialog
      .findViewById<TextInputLayout>(com.itsaky.androidide.preferences.R.id.name)!!
      .editText!!
      .setText("4")
    preservedDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    flushMainLooper()
    assertThat(preservedPref.summary?.toString()).isEqualTo("4")

    // 13. SplitAttributesIndentSize
    val indentPref =
      xmlFragment.findPreference<Preference>(XmlPreferences.SPLIT_ATTRIBUTES_INDENT_SIZE)!!
    assertThat(indentPref.summary?.toString()).isEqualTo("2")
    indentPref.performClick()
    val indentDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    indentDialog
      .findViewById<TextInputLayout>(com.itsaky.androidide.preferences.R.id.name)!!
      .editText!!
      .setText("6")
    indentDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    flushMainLooper()
    assertThat(indentPref.summary?.toString()).isEqualTo("6")

    // 14. EmptyElementsBehavior
    val emptyElementsPref =
      xmlFragment.findPreference<Preference>(XmlPreferences.EMPTY_ELEMENTS_BEHAVIOR)!!
    assertThat(emptyElementsPref.summary?.toString()).isEqualTo("Collapse")
    emptyElementsPref.performClick()
    val emptyElementsDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    emptyElementsDialog.listView.performItemClick(null, 0, 0L) // Expand
    emptyElementsDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    flushMainLooper()
    assertThat(emptyElementsPref.summary?.toString()).isEqualTo("Expand")

    // Navigate back to root and open Termux
    activity.onBackPressedDispatcher.onBackPressed()
    flushMainLooper()
    activity.onBackPressedDispatcher.onBackPressed()
    flushMainLooper()

    TermuxAppSharedPreferences.build(activity, false)
      ?.setLogLevel(activity, Logger.LOG_LEVEL_NORMAL)
    openPreferenceScreen(activity, "ide.preferences.terminal")
    val termuxFragment = currentFragment(activity)

    // 15. TermuxDebuggingLogLevelPreference preserves custom log level summary
    val logLevelPref =
      termuxFragment.findPreference<Preference>("ide.preferences.terminal.debugging.logLevel")!!
    assertThat(logLevelPref.summary?.toString())
      .isEqualTo(Logger.getLogLevelLabel(activity, Logger.LOG_LEVEL_NORMAL, true))
    logLevelPref.performClick()
    val logLevelDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    val logLevels = Logger.getLogLevelsArray()
    val verboseIdx = logLevels.indexOf(Logger.LOG_LEVEL_VERBOSE)
    logLevelDialog.listView.performItemClick(null, verboseIdx, verboseIdx.toLong())
    logLevelDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    flushMainLooper()
    assertThat(logLevelPref.summary?.toString())
      .isEqualTo(Logger.getLogLevelLabel(activity, Logger.LOG_LEVEL_VERBOSE, true))
  }

  private fun openPreferenceScreen(activity: PreferencesActivity, key: String) {
    val fragment = currentFragment(activity)
    val pref = fragment.findPreference<Preference>(key)
    assertThat(pref).isNotNull()
    pref!!.performClick()
    flushMainLooper()
  }

  private fun currentFragment(activity: PreferencesActivity): IDEPreferencesFragment {
    val fragment = activity.supportFragmentManager.findFragmentById(R.id.fragmentContainer)
    assertThat(fragment).isInstanceOf(IDEPreferencesFragment::class.java)
    return fragment as IDEPreferencesFragment
  }

  private fun collectKeys(preferences: List<IPreference>): List<String> {
    val keys = mutableListOf<String>()
    for (pref in preferences) {
      keys.add(pref.key)
      if (pref is IPreferenceGroup) {
        keys.addAll(collectKeys(pref.children))
      }
    }
    return keys
  }

  private fun flushMainLooper() {
    shadowOf(Looper.getMainLooper()).idle()
  }
}
