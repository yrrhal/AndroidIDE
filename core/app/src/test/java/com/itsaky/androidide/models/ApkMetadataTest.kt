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

package com.itsaky.androidide.models

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.io.File

@RunWith(JUnit4::class)
class ApkMetadataTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private fun writeMetadata(dir: File, json: String): File {
    return File(dir, "output-metadata.json").apply {
      writeText(json)
    }
  }

  private fun createApk(dir: File, name: String): File {
    return File(dir, name).apply {
      writeText("fake-apk")
    }
  }

  @Test
  fun `findApkFile selects highest-priority matching ABI from supportedAbis using identifier`() {
    val dir = tempFolder.newFolder("abi-identifier")
    createApk(dir, "app-armeabi-v7a-debug.apk")
    val arm64Apk = createApk(dir, "app-arm64-v8a-debug.apk")
    createApk(dir, "app-universal-debug.apk")

    val metadataFile = writeMetadata(
      dir,
      """
      {
        "version": 3,
        "artifactType": { "type": "APK", "kind": "Directory" },
        "applicationId": "com.example.app",
        "variantName": "debug",
        "elements": [
          {
            "type": "ONE_OF_MANY",
            "filters": [{ "filterType": "ABI", "identifier": "armeabi-v7a" }],
            "outputFile": "app-armeabi-v7a-debug.apk"
          },
          {
            "type": "ONE_OF_MANY",
            "filters": [{ "filterType": "ABI", "identifier": "arm64-v8a" }],
            "outputFile": "app-arm64-v8a-debug.apk"
          },
          {
            "type": "UNIVERSAL",
            "filters": [],
            "outputFile": "app-universal-debug.apk"
          }
        ],
        "elementType": "File"
      }
      """.trimIndent()
    )

    val found = ApkMetadata.findApkFile(metadataFile, arrayOf("arm64-v8a", "armeabi-v7a"))
    assertThat(found).isEqualTo(arm64Apk)
  }

  @Test
  fun `findApkFile supports AGP value key in ABI filters`() {
    val dir = tempFolder.newFolder("abi-value")
    createApk(dir, "app-x86-debug.apk")
    val x8664Apk = createApk(dir, "app-x86_64-debug.apk")

    val metadataFile = writeMetadata(
      dir,
      """
      {
        "version": 3,
        "artifactType": { "type": "APK", "kind": "Directory" },
        "applicationId": "com.example.app",
        "variantName": "debug",
        "elements": [
          {
            "type": "ONE_OF_MANY",
            "filters": [{ "filterType": "ABI", "value": "x86" }],
            "outputFile": "app-x86-debug.apk"
          },
          {
            "type": "ONE_OF_MANY",
            "filters": [{ "filterType": "ABI", "value": "x86_64" }],
            "outputFile": "app-x86_64-debug.apk"
          }
        ],
        "elementType": "File"
      }
      """.trimIndent()
    )

    val found = ApkMetadata.findApkFile(metadataFile, arrayOf("x86_64", "x86"))
    assertThat(found).isEqualTo(x8664Apk)
  }

  @Test
  fun `findApkFile falls back to universal APK when no ABI split matches`() {
    val dir = tempFolder.newFolder("abi-fallback")
    createApk(dir, "app-x86-debug.apk")
    val universalApk = createApk(dir, "app-universal-debug.apk")

    val metadataFile = writeMetadata(
      dir,
      """
      {
        "version": 3,
        "artifactType": { "type": "APK", "kind": "Directory" },
        "applicationId": "com.example.app",
        "variantName": "debug",
        "elements": [
          {
            "type": "ONE_OF_MANY",
            "filters": [{ "filterType": "ABI", "identifier": "x86" }],
            "outputFile": "app-x86-debug.apk"
          },
          {
            "type": "UNIVERSAL",
            "filters": [],
            "outputFile": "app-universal-debug.apk"
          }
        ],
        "elementType": "File"
      }
      """.trimIndent()
    )

    val found = ApkMetadata.findApkFile(metadataFile, arrayOf("arm64-v8a", "armeabi-v7a"))
    assertThat(found).isEqualTo(universalApk)
  }

  @Test
  fun `findApkFile returns null when only mismatched ABI splits exist`() {
    val dir = tempFolder.newFolder("abi-mismatch")
    createApk(dir, "app-x86-debug.apk")
    createApk(dir, "app-x86_64-debug.apk")

    val metadataFile = writeMetadata(
      dir,
      """
      {
        "version": 3,
        "artifactType": { "type": "APK", "kind": "Directory" },
        "applicationId": "com.example.app",
        "variantName": "debug",
        "elements": [
          {
            "type": "ONE_OF_MANY",
            "filters": [{ "filterType": "ABI", "identifier": "x86" }],
            "outputFile": "app-x86-debug.apk"
          },
          {
            "type": "ONE_OF_MANY",
            "filters": [{ "filterType": "ABI", "identifier": "x86_64" }],
            "outputFile": "app-x86_64-debug.apk"
          }
        ],
        "elementType": "File"
      }
      """.trimIndent()
    )

    val found = ApkMetadata.findApkFile(metadataFile, arrayOf("arm64-v8a", "armeabi-v7a"))
    assertThat(found).isNull()
  }

  @Test
  fun `findApkFile returns null safely on malformed JSON`() {
    val dir = tempFolder.newFolder("malformed-json")
    val metadataFile = writeMetadata(dir, "{ not valid json !!!")

    val found = ApkMetadata.findApkFile(metadataFile, arrayOf("arm64-v8a"))
    assertThat(found).isNull()
  }

  @Test
  fun `findApkFile returns null safely when metadata file is missing or unreadable`() {
    val missingFile = File(tempFolder.root, "does-not-exist/output-metadata.json")
    assertThat(ApkMetadata.findApkFile(missingFile, arrayOf("arm64-v8a"))).isNull()

    val directoryInsteadOfFile = tempFolder.newFolder("not-a-file")
    assertThat(ApkMetadata.findApkFile(directoryInsteadOfFile, arrayOf("arm64-v8a"))).isNull()
  }
}
