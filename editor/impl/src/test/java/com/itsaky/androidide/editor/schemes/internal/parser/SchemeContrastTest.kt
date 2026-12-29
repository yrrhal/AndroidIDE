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

package com.itsaky.androidide.editor.schemes.internal.parser

import android.graphics.Color
import androidx.annotation.ColorInt
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.editor.schemes.IDEColorScheme
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Locale
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Verifies that all bundled editor color schemes and shared semantic status color resources
 * meet WCAG 2.2 Level AA contrast minimums (4.5:1 for normal text under SC 1.4.3 and 3.0:1 for
 * non-text UI indicators under SC 1.4.11).
 */
@RunWith(RobolectricTestRunner::class)
class SchemeContrastTest {

  companion object {
    const val MIN_TEXT_CONTRAST = 4.5
    const val MIN_NON_TEXT_CONTRAST = 3.0

    private val STATUS_COLOR_NAMES = listOf(
      "color_success",
      "color_warning",
      "color_error",
      "diagnostic_error",
      "diagnostic_warning"
    )
  }

  @Test
  fun `bundled editor schemes meet WCAG 2_2 AA text contrast`() {
    val schemesDir = resolveRepoFile("editor/impl/src/main/assets/editor/schemes")
    val schemeDirs = schemesDir.listFiles { file ->
      file.isDirectory && File(file, "scheme.prop").isFile
    }?.sortedBy { it.name }.orEmpty()

    assertThat(schemeDirs).isNotEmpty()

    val violations = mutableListOf<String>()
    for (dir in schemeDirs) {
      val props = Properties().apply {
        File(dir, "scheme.prop").reader().use { load(it) }
      }
      val name = props.getProperty("scheme.name") ?: dir.name
      val schemeFileName = requireNotNull(props.getProperty("scheme.file")) {
        "Missing scheme.file in ${dir.name}/scheme.prop"
      }
      val isDark = props.getProperty("scheme.isDark", "false").toBoolean()
      val scheme = SchemeParser { ref -> File(dir, ref) }
        .parse(File(dir, schemeFileName), name, isDark)

      violations += auditEditorScheme(dir.name, scheme)
    }

    if (violations.isNotEmpty()) {
      fail(
        "Found ${violations.size} WCAG 2.2 contrast violation(s) in bundled editor schemes:\n" +
          violations.joinToString("\n")
      )
    }
  }

  @Test
  fun `shared status color resources meet WCAG 2_2 AA text and non-text contrast`() {
    val resDir = resolveRepoFile("core/resources/src/main/res")
    val lightColors = parseXmlColors(File(resDir, "values/colors.xml"))
    val nightOverrides = parseXmlColors(File(resDir, "values-night/colors.xml"))
    val darkColors = lightColors + nightOverrides

    val sunnyGlowColors = parseXmlColors(File(resDir, "values/theme_sunny_glow.xml"))
    val blueWaveColors = parseXmlColors(File(resDir, "values/theme_blue_wave.xml"))
    val themeColors = sunnyGlowColors + blueWaveColors

    val lightSurfaces = mapOf(
      "sunny_glow_light_surface" to resolveColor("_sunny_glow_light_colorSurface", themeColors),
      "blue_wave_light_surface" to resolveColor("_blue_wave_light_colorSurface", themeColors),
      "white" to Color.WHITE
    )
    val darkSurfaces = mapOf(
      "sunny_glow_dark_surface" to resolveColor("_sunny_glow_dark_colorSurface", themeColors),
      "blue_wave_dark_surface" to resolveColor("_blue_wave_dark_colorSurface", themeColors)
    )

    val violations = mutableListOf<String>()
    for (colorName in STATUS_COLOR_NAMES) {
      val lightFg = resolveColor(colorName, lightColors)
      for ((surfaceName, surfaceColor) in lightSurfaces) {
        checkContrast(
          label = "values/colors.xml:$colorName on $surfaceName (text)",
          fg = lightFg,
          bg = surfaceColor,
          minRatio = MIN_TEXT_CONTRAST,
          violations = violations
        )
        checkContrast(
          label = "values/colors.xml:$colorName on $surfaceName (non-text)",
          fg = lightFg,
          bg = surfaceColor,
          minRatio = MIN_NON_TEXT_CONTRAST,
          violations = violations
        )
      }

      val darkFg = resolveColor(colorName, darkColors)
      for ((surfaceName, surfaceColor) in darkSurfaces) {
        checkContrast(
          label = "values-night/colors.xml:$colorName on $surfaceName (text)",
          fg = darkFg,
          bg = surfaceColor,
          minRatio = MIN_TEXT_CONTRAST,
          violations = violations
        )
        checkContrast(
          label = "values-night/colors.xml:$colorName on $surfaceName (non-text)",
          fg = darkFg,
          bg = surfaceColor,
          minRatio = MIN_NON_TEXT_CONTRAST,
          violations = violations
        )
      }
    }

    val stylesXml = File(resDir, "values/styles.xml").readText()
    assertThat(stylesXml).contains("""<item name="colorSuccess">@color/color_success</item>""")

    if (violations.isNotEmpty()) {
      fail(
        "Found ${violations.size} WCAG 2.2 contrast violation(s) in status color resources:\n" +
          violations.joinToString("\n")
      )
    }
  }

  @Test
  fun `contrast guard rejects low contrast text and non-text pairs`() {
    val lightSurface = Color.parseColor("#fffbff")

    val textViolations = mutableListOf<String>()
    checkContrast(
      label = "low-contrast-warning-text",
      fg = Color.parseColor("#ffab00"),
      bg = lightSurface,
      minRatio = MIN_TEXT_CONTRAST,
      violations = textViolations
    )
    assertThat(textViolations).hasSize(1)

    val nonTextViolations = mutableListOf<String>()
    checkContrast(
      label = "low-contrast-warning-chip",
      fg = Color.parseColor("#ff9800"),
      bg = lightSurface,
      minRatio = MIN_NON_TEXT_CONTRAST,
      violations = nonTextViolations
    )
    assertThat(nonTextViolations).hasSize(1)

    val darkDebugBadgeViolations = mutableListOf<String>()
    checkContrast(
      label = "low-contrast-debug-badge",
      fg = Color.parseColor("#ffffff"),
      bg = Color.parseColor("#9e9d24"),
      minRatio = MIN_TEXT_CONTRAST,
      violations = darkDebugBadgeViolations
    )
    assertThat(darkDebugBadgeViolations).hasSize(1)
  }

  private fun auditEditorScheme(schemeId: String, scheme: IDEColorScheme): List<String> {
    val violations = mutableListOf<String>()
    val bg = scheme.getColor(EditorColorScheme.WHOLE_BACKGROUND)
    val lineCurrent = scheme.getColor(EditorColorScheme.CURRENT_LINE)

    val editorTextPairs = listOf(
      Triple("editor:text.normal on bg", EditorColorScheme.TEXT_NORMAL, EditorColorScheme.WHOLE_BACKGROUND),
      Triple("editor:text.normal on line.current", EditorColorScheme.TEXT_NORMAL, EditorColorScheme.CURRENT_LINE),
      Triple("editor:line.num on line.num.bg", EditorColorScheme.LINE_NUMBER, EditorColorScheme.LINE_NUMBER_BACKGROUND),
      Triple("editor:line.num.current on line.num.bg", EditorColorScheme.LINE_NUMBER_CURRENT, EditorColorScheme.LINE_NUMBER_BACKGROUND),
      Triple("editor:line.num.panel.text on line.num.panel", EditorColorScheme.LINE_NUMBER_PANEL_TEXT, EditorColorScheme.LINE_NUMBER_PANEL),
      Triple(
        "editor:highlighted.delimiters.fg on highlighted.delimiters.bg",
        EditorColorScheme.HIGHLIGHTED_DELIMITERS_FOREGROUND,
        EditorColorScheme.HIGHLIGHTED_DELIMITERS_BACKGROUND
      )
    )

    for ((label, fgId, bgId) in editorTextPairs) {
      checkContrast(
        label = "$schemeId/$label",
        fg = scheme.getColor(fgId),
        bg = scheme.getColor(bgId),
        minRatio = MIN_TEXT_CONTRAST,
        violations = violations
      )
    }

    for ((langKey, langScheme) in scheme.languages.toSortedMap()) {
      for ((styleKey, styleDef) in langScheme.getStyles().toSortedMap()) {
        val fgColor = scheme.getColor(styleDef.fg)
        if (styleDef.bg != 0) {
          val styleBgColor = scheme.getColor(styleDef.bg)
          checkContrast(
            label = "$schemeId/$langKey/$styleKey (fg on style bg)",
            fg = fgColor,
            bg = styleBgColor,
            minRatio = MIN_TEXT_CONTRAST,
            violations = violations
          )
        } else {
          checkContrast(
            label = "$schemeId/$langKey/$styleKey on bg",
            fg = fgColor,
            bg = bg,
            minRatio = MIN_TEXT_CONTRAST,
            violations = violations
          )
          checkContrast(
            label = "$schemeId/$langKey/$styleKey on line.current",
            fg = fgColor,
            bg = lineCurrent,
            minRatio = MIN_TEXT_CONTRAST,
            violations = violations
          )
        }
      }
    }

    return violations
  }

  private fun checkContrast(
    label: String,
    @ColorInt fg: Int,
    @ColorInt bg: Int,
    minRatio: Double,
    violations: MutableList<String>
  ) {
    val ratio = contrastRatio(fg, bg)
    if (ratio < minRatio) {
      violations += String.format(
        Locale.US,
        "%s: fg=%s on bg=%s has contrast %.2f:1 (minimum %.1f:1)",
        label,
        formatHex(fg),
        formatHex(bg),
        ratio,
        minRatio
      )
    }
  }

  private fun parseXmlColors(xmlFile: File): Map<String, String> {
    assertThat(xmlFile.isFile).isTrue()
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile)
    val nodes = doc.getElementsByTagName("color")
    val colors = mutableMapOf<String, String>()
    for (i in 0 until nodes.length) {
      val item = nodes.item(i)
      val name = item.attributes?.getNamedItem("name")?.nodeValue ?: continue
      val value = item.textContent?.trim() ?: continue
      colors[name] = value
    }
    return colors
  }

  @ColorInt
  private fun resolveColor(name: String, colors: Map<String, String>, depth: Int = 0): Int {
    require(depth < 10) { "Cyclic color reference while resolving '$name'" }
    val raw = requireNotNull(colors[name]) { "Color '$name' not found in resources" }
    return if (raw.startsWith("@color/")) {
      resolveColor(raw.removePrefix("@color/"), colors, depth + 1)
    } else {
      Color.parseColor(raw)
    }
  }

  private fun resolveRepoFile(repoRelativePath: String): File {
    val candidates = listOf(
      File(repoRelativePath),
      File("../..", repoRelativePath)
    )
    return candidates.firstOrNull { it.exists() }
      ?: error("Could not locate '$repoRelativePath' from working directory '${File(".").absolutePath}'")
  }

  private fun formatHex(@ColorInt color: Int): String {
    return String.format(Locale.US, "#%06x", color and 0x00FFFFFF)
  }

  internal fun relativeLuminance(@ColorInt color: Int): Double {
    val r = linearizeChannel(Color.red(color) / 255.0)
    val g = linearizeChannel(Color.green(color) / 255.0)
    val b = linearizeChannel(Color.blue(color) / 255.0)
    return 0.2126 * r + 0.7152 * g + 0.0722 * b
  }

  private fun linearizeChannel(channel: Double): Double {
    return if (channel <= 0.04045) {
      channel / 12.92
    } else {
      ((channel + 0.055) / 1.055).pow(2.4)
    }
  }

  internal fun contrastRatio(@ColorInt foreground: Int, @ColorInt background: Int): Double {
    val l1 = relativeLuminance(foreground)
    val l2 = relativeLuminance(background)
    val lighter = max(l1, l2)
    val darker = min(l1, l2)
    return (lighter + 0.05) / (darker + 0.05)
  }
}
