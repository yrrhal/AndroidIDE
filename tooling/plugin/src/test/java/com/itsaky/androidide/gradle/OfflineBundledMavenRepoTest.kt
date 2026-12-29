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

package com.itsaky.androidide.gradle

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.buildinfo.BuildInfo
import com.itsaky.androidide.tooling.api.LogSenderConfig.PROPERTY_LOGSENDER_ENABLED
import com.itsaky.androidide.tooling.api.LogSenderConfig.PROPERTY_MAVEN_LOCAL_REPOSITORY
import com.itsaky.androidide.utils.FileProvider
import java.io.File
import java.nio.file.Path
import java.nio.file.Paths
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class OfflineBundledMavenRepoTest {

  @Test
  fun `offline build with empty gradle home resolves bundled plugins and logsender from local maven repo`(
    @TempDir tempDir: Path
  ) {
    val extractedRepo = createBundledLocalMavenRepo(tempDir.resolve("maven-repo").toFile())
    val gradleUserHome = tempDir.resolve("empty-gradle-home").toFile().apply { mkdirs() }
    val initScript = writeProductionInitScript(tempDir.resolve("androidide.init.gradle").toFile())
    val projectDir = createOfflineAndroidProject(tempDir.resolve("offline-project").toFile())

    val result =
      GradleRunner.create()
        .withProjectDir(projectDir)
        .withGradleVersion(BuildInfo.AGP_VERSION_GRADLE_LATEST)
        .withArguments(
          ":app:verifyOfflineResolution",
          "--offline",
          "--gradle-user-home",
          gradleUserHome.absolutePath,
          "--init-script",
          initScript.absolutePath,
          "-P$PROPERTY_MAVEN_LOCAL_REPOSITORY=${extractedRepo.absolutePath}",
          "-P$PROPERTY_LOGSENDER_ENABLED=true",
          "--stacktrace",
        )
        .build()

    assertThat(result.output)
      .contains(
        "Adding LogSender dependency (version '${BuildInfo.VERSION_NAME_PUBLISHING}') to variant 'debug' of project ':app'"
      )
    assertThat(result.output).contains("DEBUG_RUNTIME_CLASSPATH_HAS_LOGSENDER=true")
    assertThat(result.output).contains("RELEASE_RUNTIME_CLASSPATH_HAS_LOGSENDER=false")
    assertThat(result.output).contains("HAS_SONATYPE_REPO=false")
  }

  @Test
  fun `offline build with logsender disabled succeeds and skips logsender dependency`(
    @TempDir tempDir: Path
  ) {
    val extractedRepo = createBundledLocalMavenRepo(tempDir.resolve("maven-repo").toFile())
    val gradleUserHome = tempDir.resolve("empty-gradle-home").toFile().apply { mkdirs() }
    val initScript = writeProductionInitScript(tempDir.resolve("androidide.init.gradle").toFile())
    val projectDir = createOfflineAndroidProject(tempDir.resolve("offline-project").toFile())

    val result =
      GradleRunner.create()
        .withProjectDir(projectDir)
        .withGradleVersion(BuildInfo.AGP_VERSION_GRADLE_LATEST)
        .withArguments(
          ":app:verifyOfflineResolution",
          "--offline",
          "--gradle-user-home",
          gradleUserHome.absolutePath,
          "--init-script",
          initScript.absolutePath,
          "-P$PROPERTY_MAVEN_LOCAL_REPOSITORY=${extractedRepo.absolutePath}",
          "-P$PROPERTY_LOGSENDER_ENABLED=false",
          "--stacktrace",
        )
        .build()

    assertThat(result.output).contains("LogSender is disabled")
    assertThat(result.output).contains("DEBUG_RUNTIME_CLASSPATH_HAS_LOGSENDER=false")
    assertThat(result.output).contains("RELEASE_RUNTIME_CLASSPATH_HAS_LOGSENDER=false")
    assertThat(result.output).contains("HAS_SONATYPE_REPO=false")
  }

  private fun agpOnlyPluginClasspath(): List<File> {
    val repoRoot = FileProvider.projectRoot().toFile().canonicalPath
    val agpClasspathProp = System.getProperty("androidide.test.agpClasspath")
    assertThat(agpClasspathProp).isNotNull()
    // Use only AGP's classpath (excluding any AndroidIDE project outputs) so init.gradle
    // must resolve com.itsaky.androidide.tooling:plugin (and its transitive deps) purely from
    // the bundled local Maven repository.
    return agpClasspathProp!!
      .split(File.pathSeparator)
      .filter { it.isNotBlank() }
      .map { File(it) }
      .filter { file -> file.exists() && !file.canonicalPath.startsWith(repoRoot) }
  }

  private fun createBundledLocalMavenRepo(targetDir: File): File {
    val reposFile = Paths.get("build/maven-local/repos.txt").toFile()
    assertThat(reposFile.isFile).isTrue()

    val bundledModules =
      setOf(
        "tooling/plugin/build/maven-local",
        "tooling/plugin-config/build/maven-local",
        "utilities/build-info/build/maven-local",
        "logging/logsender/build/maven-local",
      )

    val sourceDirs =
      reposFile
        .readText()
        .split(File.pathSeparator)
        .map { File(it) }
        .filter { dir ->
          val normalized = dir.invariantSeparatorsPath
          bundledModules.any { normalized.endsWith(it) }
        }

    assertThat(sourceDirs).hasSize(4)
    targetDir.mkdirs()

    for (srcDir in sourceDirs) {
      srcDir
        .walkTopDown()
        .filter { it.isFile && it.name != "repos.txt" }
        .forEach { file ->
          val dest = File(targetDir, file.relativeTo(srcDir).path)
          dest.parentFile.mkdirs()
          file.copyTo(dest, overwrite = true)
        }
    }
    return targetDir
  }

  private fun writeProductionInitScript(outFile: File): File {
    val groupId = BuildInfo.MVN_GROUP_ID
    val groupPath = groupId.replace('.', '/')
    val version = BuildInfo.VERSION_NAME_PUBLISHING

    outFile.writeText(
      """
      initscript {
          def localRepoPath = gradle.startParameter.projectProperties['$PROPERTY_MAVEN_LOCAL_REPOSITORY']
          def localRepoDir = localRepoPath ? new File(localRepoPath) : null
          def hasLocalRepo = localRepoDir != null && localRepoDir.isDirectory()
          def isOffline = gradle.startParameter.isOffline()
          def hasAllBundledArtifacts = hasLocalRepo && [
              '$groupPath/tooling/plugin/$version/plugin-$version.pom',
              '$groupPath/tooling/plugin-config/$version/plugin-config-$version.pom',
              '$groupPath/utilities/build-info/$version/build-info-$version.pom',
              '$groupPath/logging/logsender/$version/logsender-$version.pom'
          ].every { new File(localRepoDir, it).isFile() }

          repositories {
              if (hasLocalRepo) {
                  maven {
                      url localRepoDir.toURI()
                  }
              }

              if (!isOffline && !hasAllBundledArtifacts) {
                  maven {
                      url "${BuildInfo.SNAPSHOTS_REPOSITORY}"
                  }

                  maven {
                      url "${BuildInfo.PUBLIC_REPOSITORY}"
                  }
              }

              if (!isOffline) {
                  mavenCentral()
                  google()
              }
          }

          dependencies {
              classpath('$groupId.tooling:plugin:$version') {
                  setChanging(false)
              }
          }
      }

      apply plugin: com.itsaky.androidide.gradle.AndroidIDEInitScriptPlugin
      """
        .trimIndent()
    )
    return outFile
  }

  private fun createOfflineAndroidProject(projectDir: File): File {
    projectDir.mkdirs()
    val appDir = File(projectDir, "app").apply { mkdirs() }
    val mainDir = File(appDir, "src/main").apply { mkdirs() }

    File(projectDir, "settings.gradle.kts")
      .writeText(
        """
        dependencyResolutionManagement {
            repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
        }
        rootProject.name = "Offline Sample"
        include(":app")
        """
          .trimIndent()
      )

    val agpFilesExpression =
      agpOnlyPluginClasspath().joinToString(separator = ",\n            ") { file ->
        "\"${file.invariantSeparatorsPath}\""
      }

    File(projectDir, "build.gradle.kts")
      .writeText(
        """
        buildscript {
            dependencies {
                classpath(files(
                    $agpFilesExpression
                ))
            }
        }
        """
          .trimIndent()
      )

    File(mainDir, "AndroidManifest.xml")
      .writeText(
        """
        <?xml version="1.0" encoding="utf-8"?>
        <manifest />
        """
          .trimIndent()
      )

    File(appDir, "build.gradle.kts")
      .writeText(
        """
        import org.gradle.api.artifacts.repositories.MavenArtifactRepository

        plugins {
            id("com.android.application")
        }

        android {
            namespace = "com.example.offlinesample"
            compileSdk = 33
            defaultConfig {
                applicationId = "com.example.offlinesample"
                minSdk = 21
                targetSdk = 33
                versionCode = 1
                versionName = "1.0"
            }
        }

        tasks.register("verifyOfflineResolution") {
            doLast {
                val debugFiles = configurations.getByName("debugRuntimeClasspath").resolve()
                val releaseFiles = configurations.getByName("releaseRuntimeClasspath").resolve()
                val debugHasLogSender = debugFiles.any { it.name.startsWith("logsender-") }
                val releaseHasLogSender = releaseFiles.any { it.name.startsWith("logsender-") }
                val hasSonatype = rootProject.buildscript.repositories
                    .filterIsInstance<MavenArtifactRepository>()
                    .any { it.url.toString().contains("sonatype.org") }

                println("DEBUG_RUNTIME_CLASSPATH_HAS_LOGSENDER=${'$'}debugHasLogSender")
                println("RELEASE_RUNTIME_CLASSPATH_HAS_LOGSENDER=${'$'}releaseHasLogSender")
                println("HAS_SONATYPE_REPO=${'$'}hasSonatype")
            }
        }
        """
          .trimIndent()
      )

    return projectDir
  }
}
