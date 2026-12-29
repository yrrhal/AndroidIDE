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

package com.itsaky.androidide.resources.localization;

import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Automated localization audit verifying key parity, format specifier parity, clickable marker
 * parity, English-copy regression limits, logsender translations, and Fastlane store metadata
 * across all locales registered in {@link LocaleProvider#SUPPORTED_LOCALES}.
 */
public class LocalizationAuditTest {

  private static final Pattern PRINTF_SPECIFIER_PATTERN =
      Pattern.compile("%(?:[0-9]+\\$)?[-#+ 0,(]*[0-9]*(?:\\.[0-9]+)?[a-zA-Z%]");

  /**
   * Short technical terms and proper product names that are intentionally kept in English across
   * locales.
   */
  private static final Set<String> ALLOWLISTED_TECHNICAL_TERMS =
      Set.of(
          "ADB",
          "AndroidIDE",
          "Gradle",
          "JDK",
          "XML",
          "Java",
          "Git",
          "GitHub",
          "OpenSSH",
          "Material",
          "You");

  /**
   * Multi-word string keys whose value is a proper brand name intentionally kept in English across
   * locales.
   */
  private static final Set<String> ALLOWLISTED_MULTI_WORD_KEYS = Set.of("theme_material_you");

  /**
   * Locale-specific multi-word keys whose native translation is spelled identically to English
   * (true cognates such as Spanish "Error: %1$s").
   */
  private static final Map<String, Set<String>> ALLOWLISTED_LOCALE_KEYS =
      Map.of("es-rES", Set.of("debugger_status_error"));

  private static final int FASTLANE_SHORT_DESCRIPTION_MAX_CHARS = 80;

  @Test
  public void testLocaleProviderMatchesResourceDirectories() {
    File repoRoot = findRepoRoot();
    File resDir = new File(repoRoot, "core/resources/src/main/res");
    Set<String> expectedLocaleKeys = getNonEnglishLocaleKeys();

    Set<String> actualLocaleKeys = new TreeSet<>();
    File[] children = resDir.listFiles();
    assertTrue("Resource directory must exist: " + resDir, children != null);

    for (File child : children) {
      if (child.isDirectory()
          && child.getName().startsWith("values-")
          && !child.getName().equals("values-night")
          && new File(child, "strings.xml").isFile()) {
        actualLocaleKeys.add(child.getName().substring("values-".length()));
      }
    }

    List<String> violations = new ArrayList<>();
    for (String expected : expectedLocaleKeys) {
      if (!actualLocaleKeys.contains(expected)) {
        violations.add(
            "Locale '"
                + expected
                + "' is in LocaleProvider.SUPPORTED_LOCALES but missing "
                + "core/resources/src/main/res/values-"
                + expected
                + "/strings.xml");
      }
    }
    for (String actual : actualLocaleKeys) {
      if (!expectedLocaleKeys.contains(actual)) {
        violations.add(
            "Directory values-"
                + actual
                + " has strings.xml but is not registered in LocaleProvider.SUPPORTED_LOCALES");
      }
    }

    assertNoViolations("LocaleProvider / resource directory sync audit", violations);
  }

  @Test
  public void testCoreResourcesKeyParityPlaceholdersMarkersAndEnglishCopies() throws Exception {
    File repoRoot = findRepoRoot();
    File resDir = new File(repoRoot, "core/resources/src/main/res");
    auditStringsDirectory(resDir, true);
  }

  @Test
  public void testLogSenderLocalizationCoverage() throws Exception {
    File repoRoot = findRepoRoot();
    File resDir = new File(repoRoot, "logging/logsender/src/main/res");
    auditStringsDirectory(resDir, false);
  }

  @Test
  public void testFastlaneMetadataLocalizationCoverage() throws IOException {
    File repoRoot = findRepoRoot();
    File fastlaneAndroidDir = new File(repoRoot, "fastlane/metadata/android");
    File enDir = new File(fastlaneAndroidDir, "en-US");
    String enShort = readTrimmed(new File(enDir, "short_description.txt"));
    String enFull = readTrimmed(new File(enDir, "full_description.txt"));

    List<String> violations = new ArrayList<>();
    for (String localeKey : getNonEnglishLocaleKeys()) {
      Locale locale = LocaleProvider.SUPPORTED_LOCALES.get(localeKey);
      String bcp47 = locale.toLanguageTag();
      File localeDir = new File(fastlaneAndroidDir, bcp47);

      if (!localeDir.isDirectory()) {
        violations.add(
            "Missing fastlane metadata directory for " + localeKey + ": " + localeDir.getPath());
        continue;
      }

      File titleFile = new File(localeDir, "title.txt");
      File shortFile = new File(localeDir, "short_description.txt");
      File fullFile = new File(localeDir, "full_description.txt");

      if (!titleFile.isFile() || readTrimmed(titleFile).isEmpty()) {
        violations.add("Missing or empty " + bcp47 + "/title.txt");
      }
      if (!shortFile.isFile() || readTrimmed(shortFile).isEmpty()) {
        violations.add("Missing or empty " + bcp47 + "/short_description.txt");
      } else {
        String shortText = readTrimmed(shortFile);
        if (shortText.equals(enShort)) {
          violations.add(bcp47 + "/short_description.txt is an untranslated English copy");
        }
        if (shortText.length() > FASTLANE_SHORT_DESCRIPTION_MAX_CHARS) {
          violations.add(
              bcp47
                  + "/short_description.txt exceeds "
                  + FASTLANE_SHORT_DESCRIPTION_MAX_CHARS
                  + " characters ("
                  + shortText.length()
                  + ")");
        }
      }
      if (!fullFile.isFile() || readTrimmed(fullFile).isEmpty()) {
        violations.add("Missing or empty " + bcp47 + "/full_description.txt");
      } else if (readTrimmed(fullFile).equals(enFull)) {
        violations.add(bcp47 + "/full_description.txt is an untranslated English copy");
      }
    }

    assertNoViolations("Fastlane store metadata localization audit", violations);
  }

  private void auditStringsDirectory(File resDir, boolean checkAtMarkers) throws Exception {
    File enFile = new File(resDir, "values/strings.xml");
    Map<String, String> enStrings = parseTranslatableStrings(enFile);
    assertTrue("English strings.xml must contain translatable keys", !enStrings.isEmpty());

    List<String> violations = new ArrayList<>();
    for (String localeKey : getNonEnglishLocaleKeys()) {
      File localeFile = new File(resDir, "values-" + localeKey + "/strings.xml");
      if (!localeFile.isFile()) {
        violations.add("Missing locale file: " + localeFile.getPath());
        continue;
      }

      Map<String, String> locStrings = parseAllStrings(localeFile);
      Set<String> localeAllowlist =
          ALLOWLISTED_LOCALE_KEYS.getOrDefault(localeKey, Collections.emptySet());

      for (Map.Entry<String, String> entry : enStrings.entrySet()) {
        String key = entry.getKey();
        String enVal = entry.getValue();

        if (!locStrings.containsKey(key)) {
          violations.add(localeKey + ": missing key '" + key + "'");
          continue;
        }

        String locVal = locStrings.get(key);
        if (locVal.trim().isEmpty()) {
          violations.add(localeKey + ": empty translation for key '" + key + "'");
          continue;
        }

        List<String> enPlaceholders = extractPlaceholders(enVal);
        List<String> locPlaceholders = extractPlaceholders(locVal);
        if (!enPlaceholders.equals(locPlaceholders)) {
          violations.add(
              localeKey
                  + ": placeholder mismatch for '"
                  + key
                  + "' (expected "
                  + enPlaceholders
                  + ", found "
                  + locPlaceholders
                  + ")");
        }

        if (checkAtMarkers) {
          int enMarkers = countOccurrences(enVal, "@@");
          int locMarkers = countOccurrences(locVal, "@@");
          if (enMarkers != locMarkers) {
            violations.add(
                localeKey
                    + ": '@@' marker count mismatch for '"
                    + key
                    + "' (expected "
                    + enMarkers
                    + ", found "
                    + locMarkers
                    + ")");
          }
        }

        if (locVal.equals(enVal)
            && isMultiWord(enVal)
            && !ALLOWLISTED_MULTI_WORD_KEYS.contains(key)
            && !localeAllowlist.contains(key)
            && !isAllAllowlistedTerms(enVal)) {
          violations.add(
              localeKey + ": unallowlisted multi-word English copy for '" + key + "': " + enVal);
        }
      }
    }

    assertNoViolations("Strings localization audit for " + resDir.getPath(), violations);
  }

  private static Set<String> getNonEnglishLocaleKeys() {
    Set<String> keys = new TreeSet<>();
    for (String key : LocaleProvider.SUPPORTED_LOCALES.keySet()) {
      if (!"en".equals(key)) {
        keys.add(key);
      }
    }
    return keys;
  }

  private static File findRepoRoot() {
    File current = new File(System.getProperty("user.dir")).getAbsoluteFile();
    while (current != null) {
      if (new File(current, "settings.gradle.kts").isFile()
          && new File(current, "core/resources/src/main/res/values/strings.xml").isFile()) {
        return current;
      }
      current = current.getParentFile();
    }
    throw new IllegalStateException(
        "Unable to locate repository root from " + System.getProperty("user.dir"));
  }

  private static Map<String, String> parseTranslatableStrings(File xmlFile) throws Exception {
    return parseStrings(xmlFile, true);
  }

  private static Map<String, String> parseAllStrings(File xmlFile) throws Exception {
    return parseStrings(xmlFile, false);
  }

  private static Map<String, String> parseStrings(File xmlFile, boolean skipNonTranslatable)
      throws Exception {
    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
    Document document = factory.newDocumentBuilder().parse(xmlFile);
    NodeList nodes = document.getElementsByTagName("string");
    Map<String, String> result = new LinkedHashMap<>();
    for (int i = 0; i < nodes.getLength(); i++) {
      Element element = (Element) nodes.item(i);
      if (skipNonTranslatable && "false".equals(element.getAttribute("translatable"))) {
        continue;
      }
      String name = element.getAttribute("name");
      result.put(name, element.getTextContent());
    }
    return result;
  }

  private static List<String> extractPlaceholders(String value) {
    List<String> placeholders = new ArrayList<>();
    Matcher matcher = PRINTF_SPECIFIER_PATTERN.matcher(value);
    while (matcher.find()) {
      String match = matcher.group();
      if (!"%%".equals(match)) {
        placeholders.add(match);
      }
    }
    Collections.sort(placeholders);
    return placeholders;
  }

  private static int countOccurrences(String text, String sub) {
    int count = 0;
    int idx = 0;
    while ((idx = text.indexOf(sub, idx)) != -1) {
      count++;
      idx += sub.length();
    }
    return count;
  }

  private static boolean isMultiWord(String text) {
    return text.trim().split("\\s+").length >= 2;
  }

  private static boolean isAllAllowlistedTerms(String text) {
    for (String token : text.trim().split("\\s+")) {
      String cleaned = token.replaceAll("^[^A-Za-z0-9]+|[^A-Za-z0-9]+$", "");
      if (!cleaned.isEmpty() && !ALLOWLISTED_TECHNICAL_TERMS.contains(cleaned)) {
        return false;
      }
    }
    return true;
  }

  private static String readTrimmed(File file) throws IOException {
    return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
  }

  private static void assertNoViolations(String title, List<String> violations) {
    if (!violations.isEmpty()) {
      StringBuilder sb = new StringBuilder();
      sb.append(title).append(" failed with ").append(violations.size()).append(" violation(s):\n");
      int limit = Math.min(violations.size(), 50);
      for (int i = 0; i < limit; i++) {
        sb.append("  - ").append(violations.get(i)).append('\n');
      }
      if (violations.size() > limit) {
        sb.append("  ... and ").append(violations.size() - limit).append(" more\n");
      }
      throw new AssertionError(sb.toString());
    }
  }
}
