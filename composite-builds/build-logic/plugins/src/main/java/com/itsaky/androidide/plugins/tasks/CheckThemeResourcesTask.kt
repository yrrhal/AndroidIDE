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

package com.itsaky.androidide.plugins.tasks

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element

/**
 * Verifies Android resources follow Material 3 theming and accessibility standards:
 * - No hardcoded white colors (`@android:color/white`, `#fff`, `#ffffff`, `#ffffffff`,
 *   `@color/primaryIconColor`) in layout XML files.
 * - No monochrome `<vector>` drawables with white or `@color/primaryIconColor` fills/strokes
 *   lacking a theme-aware `android:tint` (or using a hardcoded white/`@color/primaryIconColor`
 *   `android:tint`).
 * - No icon-only buttons (`ImageButton`, `AppCompatImageButton`, `FloatingActionButton`, or
 *   `MaterialButton` using an `IconButton` style) missing `android:contentDescription`.
 */
abstract class CheckThemeResourcesTask : DefaultTask() {

  @get:InputDirectory
  @get:Optional
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val resDir: DirectoryProperty

  @TaskAction
  fun checkResources() {
    val root = resDir.orNull?.asFile ?: return
    if (!root.exists() || !root.isDirectory) {
      return
    }

    val violations = validateResourceDirectory(root)
    if (violations.isNotEmpty()) {
      val message = buildString {
        appendLine("Theme and accessibility resource check failed with ${violations.size} violation(s):")
        violations.forEach { appendLine("  - $it") }
      }
      throw GradleException(message)
    }
  }

  companion object {
    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

    private val HARDCODED_WHITE_COLORS = setOf(
      "#fff",
      "#ffffff",
      "#ffffffff",
      "@android:color/white",
      "@color/primaryiconcolor"
    )

    private val HARDCODED_WHITE_ATTR_REGEX = Regex(
      """=\s*"(@android:color/white|#fff|#ffffff|#ffffffff|@color/primaryIconColor)"""",
      RegexOption.IGNORE_CASE
    )

    private val ICON_ONLY_BUTTON_TAGS = setOf(
      "ImageButton",
      "AppCompatImageButton",
      "FloatingActionButton"
    )

    fun validateResourceDirectory(resDir: File): List<String> {
      val violations = mutableListOf<String>()
      val dirs = resDir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name } ?: return violations

      for (dir in dirs) {
        val xmlFiles = dir.listFiles { file -> file.isFile && file.extension.equals("xml", ignoreCase = true) }
          ?.sortedBy { it.name }
          ?: continue

        when {
          dir.name == "layout" || dir.name.startsWith("layout-") -> {
            for (file in xmlFiles) {
              violations += checkLayoutFile(resDir, file)
            }
          }
          dir.name == "drawable" || dir.name.startsWith("drawable-") -> {
            for (file in xmlFiles) {
              violations += checkDrawableFile(resDir, file)
            }
          }
        }
      }

      return violations
    }

    private fun checkLayoutFile(resDir: File, file: File): List<String> {
      val violations = mutableListOf<String>()
      val relPath = file.relativeTo(resDir).path
      val content = file.readText()

      content.lines().forEachIndexed { index, line ->
        val match = HARDCODED_WHITE_ATTR_REGEX.find(line)
        if (match != null) {
          violations += "$relPath:${index + 1}: Hardcoded white color '${match.groupValues[1]}' in layout; use a Material 3 theme attribute instead."
        }
      }

      val doc = parseXml(file) ?: return violations
      val elements = doc.getElementsByTagName("*")
      for (i in 0 until elements.length) {
        val el = elements.item(i) as? Element ?: continue
        val simpleTag = el.tagName.substringAfterLast('.')
        val style = el.getAttribute("style")
        val isIconButton = simpleTag in ICON_ONLY_BUTTON_TAGS || style.contains("IconButton")
        if (isIconButton && !el.hasAttributeNS(ANDROID_NS, "contentDescription")) {
          val id = el.getAttributeNS(ANDROID_NS, "id").ifEmpty { "(no id)" }
          violations += "$relPath: Icon button <$simpleTag id=\"$id\"> is missing android:contentDescription."
        }
      }

      return violations
    }

    private fun checkDrawableFile(resDir: File, file: File): List<String> {
      val violations = mutableListOf<String>()
      val relPath = file.relativeTo(resDir).path
      val doc = parseXml(file) ?: return violations
      val root = doc.documentElement ?: return violations
      if (root.tagName != "vector") {
        return violations
      }

      val tint = root.getAttributeNS(ANDROID_NS, "tint").trim()
      if (tint.isNotEmpty()) {
        if (tint.lowercase() in HARDCODED_WHITE_COLORS) {
          violations += "$relPath: Vector drawable hardcodes android:tint=\"$tint\"; use a theme attribute such as ?attr/colorControlNormal."
        }
        return violations
      }

      val pathColors = mutableSetOf<String>()
      val paths = doc.getElementsByTagName("path")
      for (i in 0 until paths.length) {
        val path = paths.item(i) as? Element ?: continue
        val fill = path.getAttributeNS(ANDROID_NS, "fillColor").trim()
        if (fill.isNotEmpty()) {
          pathColors += fill.lowercase()
        }
        val stroke = path.getAttributeNS(ANDROID_NS, "strokeColor").trim()
        if (stroke.isNotEmpty()) {
          pathColors += stroke.lowercase()
        }
      }

      if (pathColors.isNotEmpty() && pathColors.all { it in HARDCODED_WHITE_COLORS }) {
        violations += "$relPath: Monochrome white/primaryIconColor vector drawable is missing android:tint=\"?attr/colorControlNormal\"."
      }

      return violations
    }

    private fun parseXml(file: File) = try {
      val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
      }
      factory.newDocumentBuilder().parse(file)
    } catch (_: Exception) {
      null
    }
  }
}
