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
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element

/**
 * Verifies localization integrity across `crowdin.yml`, `LocaleProvider.java`, and Android string
 * resource files without any external network calls.
 */
abstract class VerifyLocalizationTask : DefaultTask() {

  @get:Internal abstract val repoRootDir: DirectoryProperty

  @get:InputFile abstract val crowdinConfigFile: RegularFileProperty

  @get:InputFile abstract val localeProviderFile: RegularFileProperty

  @get:InputDirectory abstract val resourcesDir: DirectoryProperty

  /**
   * Minimum translation completeness percentage (0.0 to 100.0) keyed by either
   * `<locale>/<fileName>` (e.g. `fr-rFR/strings.xml`) or `<locale>`.
   */
  @get:Input abstract val completenessThresholds: MapProperty<String, Double>

  /**
   * Default minimum translation completeness percentage applied when no specific threshold is
   * configured. Must be > 0 to fail on 0% translated files.
   */
  @get:Input abstract val defaultMinCompleteness: Property<Double>

  companion object {
    private val CROWDIN_SOURCE_REGEX =
      Regex("""^\s*(?:-\s*)?source\s*:\s*["']?([^"'#]+?)["']?\s*(?:#.*)?$""")

    private val PUT_LOCALE_REGEX =
      Regex("""putLocale\s*\(\s*\w+\s*,\s*\w+\s*,\s*"([^"]+)"\s*,\s*(?:"([^"]+)"|null)\s*\)""")

    private val FORMAT_SPECIFIER_REGEX =
      Regex("""%(?:(\d+)\$)?([-#+ 0,(<]*)(\d+)?(?:\.(\d+))?([tT]?[a-zA-Z%])""")
  }

  @TaskAction
  fun verify() {
    val rootDir = repoRootDir.get().asFile
    val errors = mutableListOf<String>()

    verifyCrowdinPaths(rootDir, errors)
    val locales = parseSupportedLocales(errors)
    if (locales.isNotEmpty()) {
      verifyTranslations(rootDir, locales, errors)
    }

    if (errors.isNotEmpty()) {
      val message = buildString {
        appendLine("Localization verification failed with ${errors.size} error(s):")
        errors.forEachIndexed { idx, err -> appendLine("  ${idx + 1}. $err") }
      }
      throw GradleException(message)
    }

    logger.lifecycle("Localization verification passed for ${locales.size} non-English locale(s).")
  }

  private fun verifyCrowdinPaths(rootDir: File, errors: MutableList<String>) {
    val crowdinFile = crowdinConfigFile.get().asFile
    if (!crowdinFile.isFile) {
      errors += "Missing Crowdin configuration file: ${crowdinFile.relativeToOrSelf(rootDir)}"
      return
    }

    val sources =
      crowdinFile.readLines().mapNotNull { line ->
        CROWDIN_SOURCE_REGEX.matchEntire(line)?.groupValues?.get(1)?.trim()
      }

    if (sources.isEmpty()) {
      errors += "${crowdinFile.relativeToOrSelf(rootDir)} defines no 'source' path entries."
      return
    }

    val rootPath = rootDir.toPath().toAbsolutePath().normalize()
    for (rawSource in sources) {
      val normalizedGlob = rawSource.removePrefix("/")
      val matchedFiles =
        resolveGlob(rootPath, normalizedGlob).filter {
          it.toString().endsWith(".xml", ignoreCase = true)
        }

      if (matchedFiles.isEmpty()) {
        errors +=
          "${crowdinFile.relativeToOrSelf(rootDir)}: source glob '$rawSource' matched 0 existing XML files."
      } else {
        logger.lifecycle(
          "Crowdin source '{}' matched {} XML file(s).",
          rawSource,
          matchedFiles.size,
        )
      }
    }
  }

  private fun resolveGlob(rootPath: Path, glob: String): List<Path> {
    val segments = glob.split('/')
    val staticPrefixSegments =
      segments.takeWhile { seg ->
        !seg.contains('*') && !seg.contains('?') && !seg.contains('[') && !seg.contains('{')
      }

    val searchRoot =
      if (staticPrefixSegments.isEmpty()) {
        rootPath
      } else {
        rootPath.resolve(staticPrefixSegments.joinToString("/"))
      }

    if (!Files.exists(searchRoot)) {
      return emptyList()
    }

    if (Files.isRegularFile(searchRoot) && staticPrefixSegments.size == segments.size) {
      return listOf(searchRoot)
    }

    val matcher = FileSystems.getDefault().getPathMatcher("glob:$glob")
    val matches = mutableListOf<Path>()
    Files.walk(searchRoot).use { stream ->
      stream
        .filter { Files.isRegularFile(it) }
        .forEach { file ->
          val rel = rootPath.relativize(file)
          if (matcher.matches(rel)) {
            matches.add(file)
          }
        }
    }
    return matches
  }

  private fun parseSupportedLocales(errors: MutableList<String>): List<String> {
    val providerFile = localeProviderFile.get().asFile
    if (!providerFile.isFile) {
      errors += "Missing LocaleProvider file: ${providerFile.path}"
      return emptyList()
    }

    val content = providerFile.readText()
    val locales = mutableListOf<String>()
    for (match in PUT_LOCALE_REGEX.findAll(content)) {
      val lang = match.groupValues[1]
      val region = match.groupValues[2].ifEmpty { null }
      if (lang == "en" && region == null) {
        continue
      }
      val qualifier = if (region == null) lang else "$lang-r$region"
      locales += qualifier
    }

    if (locales.isEmpty()) {
      errors += "No non-English locales found in ${providerFile.path}"
    }
    return locales
  }

  private fun verifyTranslations(
    rootDir: File,
    locales: List<String>,
    errors: MutableList<String>,
  ) {
    val resDir = resourcesDir.get().asFile
    val baseValuesDir = File(resDir, "values")
    val baseFiles =
      baseValuesDir
        .listFiles { file -> file.isFile && file.name.endsWith("strings.xml") }
        ?.sortedBy { it.name }
        .orEmpty()

    if (baseFiles.isEmpty()) {
      errors += "No base *strings.xml files found in ${baseValuesDir.relativeToOrSelf(rootDir)}"
      return
    }

    val thresholds = completenessThresholds.getOrElse(emptyMap())
    val defaultThreshold = defaultMinCompleteness.getOrElse(1.0)

    val baseStringsByFile =
      baseFiles.associateWith { file ->
        parseStringsXml(file, rootDir, errors).filterValues { it.translatable }
      }

    for (locale in locales) {
      val localeDir = File(resDir, "values-$locale")
      if (!localeDir.isDirectory) {
        errors += "Missing locale resource directory: ${localeDir.relativeToOrSelf(rootDir)}"
        continue
      }

      for ((baseFile, baseEntries) in baseStringsByFile) {
        val localeFile = File(localeDir, baseFile.name)
        val relPath = localeFile.relativeToOrSelf(rootDir).path
        if (!localeFile.isFile) {
          errors += "Missing localized string file: $relPath"
          continue
        }

        val localeEntries = parseStringsXml(localeFile, rootDir, errors)
        val missingKeys = mutableListOf<String>()
        var translatedCount = 0

        for ((key, baseEntry) in baseEntries) {
          val locEntry = localeEntries[key]
          if (locEntry == null) {
            missingKeys += key
            continue
          }

          if (locEntry.value.trim() != baseEntry.value.trim()) {
            translatedCount++
          }

          if (baseEntry.formatted && locEntry.formatted) {
            val baseSpecs = extractFormatSpecifiers(baseEntry.value)
            val locSpecs = extractFormatSpecifiers(locEntry.value)
            if (baseSpecs != locSpecs) {
              errors +=
                "$relPath: format specifier mismatch for string '$key' " +
                  "(expected ${formatSpecSummary(baseSpecs)}, found ${formatSpecSummary(locSpecs)})"
            }
          }
        }

        if (missingKeys.isNotEmpty()) {
          errors +=
            "$relPath: missing ${missingKeys.size} key(s): ${missingKeys.joinToString(", ")}"
        }

        val total = baseEntries.size
        val pct = if (total == 0) 100.0 else (translatedCount * 100.0) / total
        val threshold =
          thresholds["$locale/${baseFile.name}"] ?: thresholds[locale] ?: defaultThreshold

        logger.lifecycle(
          String.format(
            Locale.ROOT,
            "  %-28s %3d/%-3d (%5.1f%%, min %.1f%%)",
            "$locale/${baseFile.name}",
            translatedCount,
            total,
            pct,
            threshold,
          )
        )

        if (total > 0 && translatedCount == 0) {
          errors += "$relPath: 0% translated (0/$total strings differ from English base)."
        } else if (pct + 1e-6 < threshold) {
          errors +=
            String.format(
              Locale.ROOT,
              "%s: translation completeness %.1f%% (%d/%d) is below minimum threshold %.1f%%.",
              relPath,
              pct,
              translatedCount,
              total,
              threshold,
            )
        }
      }
    }
  }

  private data class StringEntry(
    val value: String,
    val translatable: Boolean,
    val formatted: Boolean,
  )

  private fun parseStringsXml(
    file: File,
    rootDir: File,
    errors: MutableList<String>,
  ): Map<String, StringEntry> {
    val result = linkedMapOf<String, StringEntry>()
    try {
      val factory =
        DocumentBuilderFactory.newInstance().apply {
          setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
          isXIncludeAware = false
          isExpandEntityReferences = false
        }
      val doc = factory.newDocumentBuilder().parse(file)
      val nodes = doc.getElementsByTagName("string")
      for (i in 0 until nodes.length) {
        val elem = nodes.item(i) as? Element ?: continue
        val name = elem.getAttribute("name")
        if (name.isBlank()) continue
        val translatable = elem.getAttribute("translatable") != "false"
        val formatted = elem.getAttribute("formatted") != "false"
        result[name] =
          StringEntry(
            value = elem.textContent.orEmpty(),
            translatable = translatable,
            formatted = formatted,
          )
      }
    } catch (e: Exception) {
      errors += "${file.relativeToOrSelf(rootDir)}: failed to parse XML: ${e.message}"
    }
    return result
  }

  private fun extractFormatSpecifiers(text: String): Map<Pair<Int, String>, Int> {
    val counts = linkedMapOf<Pair<Int, String>, Int>()
    var implicitIndex = 1
    for (match in FORMAT_SPECIFIER_REGEX.findAll(text)) {
      val conversion = match.groupValues[5]
      if (conversion == "%" || conversion == "n") {
        continue
      }
      val explicitPos = match.groupValues[1].toIntOrNull()
      val index = explicitPos ?: implicitIndex++
      val key = index to conversion
      counts[key] = (counts[key] ?: 0) + 1
    }
    return counts
  }

  private fun formatSpecSummary(specs: Map<Pair<Int, String>, Int>): String {
    if (specs.isEmpty()) return "[]"
    return specs.entries.sortedWith(compareBy({ it.key.first }, { it.key.second })).joinToString(
      prefix = "[",
      postfix = "]",
    ) { (k, count) ->
      val token = "%${k.first}\$${k.second}"
      if (count > 1) "$token x$count" else token
    }
  }
}
