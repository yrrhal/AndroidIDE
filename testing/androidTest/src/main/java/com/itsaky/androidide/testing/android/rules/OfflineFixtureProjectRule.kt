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

import com.itsaky.androidide.preferences.internal.GeneralPreferences
import java.io.File
import java.util.UUID
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * JUnit [org.junit.rules.TestRule] that seeds a minimal offline Android project fixture on disk
 * before each test and cleans up the project directory and recent-project preferences afterward.
 */
class OfflineFixtureProjectRule(private val projectNamePrefix: String = "e2e-fixture") :
  AbstractAndroidTestRule() {

  lateinit var projectDir: File
    private set

  lateinit var mainActivityFile: File
    private set

  private var prevLastOpenedProject: String = GeneralPreferences.NO_OPENED_PROJECT
  private var prevRecentProjectsJson: String? = null

  override fun apply(base: Statement, description: Description): Statement {
    return object : Statement() {
      override fun evaluate() {
        createFixtureProject()
        try {
          base.evaluate()
        } finally {
          cleanUpFixtureProject()
        }
      }
    }
  }

  private fun createFixtureProject() {
    prevLastOpenedProject = GeneralPreferences.lastOpenedProject
    prevRecentProjectsJson = GeneralPreferences.recentProjectsJson

    val fixturesRoot = File(context.filesDir, "e2e-fixtures").apply { mkdirs() }
    val uniqueId = UUID.randomUUID().toString().replace("-", "").take(12)
    projectDir = File(fixturesRoot, "$projectNamePrefix-$uniqueId").apply { mkdirs() }

    File(projectDir, "settings.gradle")
      .writeText(
        """
        rootProject.name = "${projectDir.name}"
        include ':app'
        """
          .trimIndent() + "\n"
      )

    File(projectDir, "build.gradle")
      .writeText(
        """
        // Minimal offline fixture root build file
        """
          .trimIndent() + "\n"
      )

    val appDir = File(projectDir, "app").apply { mkdirs() }
    File(appDir, "build.gradle")
      .writeText(
        """
        plugins {
            id 'com.android.application'
        }
        """
          .trimIndent() + "\n"
      )

    val manifestDir = File(appDir, "src/main").apply { mkdirs() }
    File(manifestDir, "AndroidManifest.xml")
      .writeText(
        """
        <?xml version="1.0" encoding="utf-8"?>
        <manifest xmlns:android="http://schemas.android.com/apk/res/android"
          package="com.example.fixture">
          <application android:label="FixtureApp" />
        </manifest>
        """
          .trimIndent() + "\n"
      )

    val javaDir = File(appDir, "src/main/java/com/example/fixture").apply { mkdirs() }
    mainActivityFile =
      File(javaDir, "MainActivity.java").apply {
        writeText(
          """
          package com.example.fixture;

          public class MainActivity {
            public String greeting() {
              return "Hello AndroidIDE";
            }
          }
          """
            .trimIndent() + "\n"
        )
      }
  }

  private fun cleanUpFixtureProject() {
    GeneralPreferences.lastOpenedProject = prevLastOpenedProject
    GeneralPreferences.recentProjectsJson = prevRecentProjectsJson

    if (::projectDir.isInitialized) {
      runCatching { projectDir.deleteRecursively() }
    }
  }
}
