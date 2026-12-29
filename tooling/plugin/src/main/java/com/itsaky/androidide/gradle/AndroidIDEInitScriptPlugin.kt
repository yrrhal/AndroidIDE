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

import com.itsaky.androidide.buildinfo.BuildInfo
import com.itsaky.androidide.tooling.api.LogSenderConfig.PROPERTY_MAVEN_LOCAL_REPOSITORY
import com.itsaky.androidide.tooling.api.LogSenderConfig._PROPERTY_IS_TEST_ENV
import com.itsaky.androidide.tooling.api.LogSenderConfig._PROPERTY_MAVEN_LOCAL_REPOSITORY
import java.io.File
import java.io.FileNotFoundException
import java.net.URI
import org.gradle.StartParameter
import org.gradle.api.Plugin
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.dsl.RepositoryHandler
import org.gradle.api.initialization.Settings
import org.gradle.api.invocation.Gradle
import org.gradle.api.logging.Logging

/**
 * Plugin for the AndroidIDE's Gradle Init Script.
 *
 * @author Akash Yadav
 */
class AndroidIDEInitScriptPlugin : Plugin<Gradle> {

  companion object {

    private val logger = Logging.getLogger(AndroidIDEInitScriptPlugin::class.java)
    private const val IDE_GROUP_REGEX = "com\\.itsaky\\.androidide(\\..*)?"
  }

  private data class RepositoryConfig(
    val isTestEnv: Boolean,
    val testMavenLocalRepos: String,
    val prodMavenLocalRepos: String,
    val isOffline: Boolean,
  )

  override fun apply(target: Gradle) {
    target.settingsEvaluated { settings -> settings.addDependencyRepositories() }

    target.rootProject { rootProject ->
      rootProject.buildscript.apply {
        dependencies.apply {
          val gradlePluginDep = rootProject.ideDependency(LIB_GROUP_TOOLING, "plugin")
          if (gradlePluginDep is ExternalModuleDependency) {
            // SNAPSHOT versions of gradle-plugin do not change
            gradlePluginDep.isChanging = false
          }

          add("classpath", gradlePluginDep)
        }

        repositories.addDependencyRepositories(rootProject.gradle.startParameter)
      }
    }

    target.projectsLoaded { gradle ->
      gradle.rootProject.subprojects { sub ->
        if (!sub.buildFile.exists()) {
          // For subproject ':nested:module',
          // ':nested' represented as a 'Project', but it may or may not have a buildscript file
          // if the project doesn't have a buildscript, then the plugins should not be applied
          return@subprojects
        }

        sub.afterEvaluate {
          logger.info("Trying to apply plugin '${BuildInfo.PACKAGE_NAME}' to project '${sub.path}'")
          sub.pluginManager.apply(BuildInfo.PACKAGE_NAME)
        }
      }
    }
  }

  private fun Settings.addDependencyRepositories() {
    val config = getRepositoryConfig(startParameter)
    addDependencyRepositories(config)
  }

  @Suppress("UnstableApiUsage")
  private fun Settings.addDependencyRepositories(config: RepositoryConfig) {
    dependencyResolutionManagement.run { repositories.configureRepositories(config) }

    pluginManagement.apply { repositories.configureRepositories(config) }
  }

  private fun RepositoryHandler.addDependencyRepositories(startParams: StartParameter) {
    val config = getRepositoryConfig(startParams)
    configureRepositories(config)
  }

  private fun getRepositoryConfig(startParameter: StartParameter): RepositoryConfig {
    return startParameter.run {
      val isTestEnv =
        projectProperties.containsKey(_PROPERTY_IS_TEST_ENV) &&
          projectProperties[_PROPERTY_IS_TEST_ENV].toString().toBoolean()
      val testMavenLocalRepos = projectProperties.getOrDefault(_PROPERTY_MAVEN_LOCAL_REPOSITORY, "")
      val prodMavenLocalRepos = projectProperties.getOrDefault(PROPERTY_MAVEN_LOCAL_REPOSITORY, "")

      RepositoryConfig(
        isTestEnv = isTestEnv,
        testMavenLocalRepos = testMavenLocalRepos,
        prodMavenLocalRepos = prodMavenLocalRepos,
        isOffline = isOffline,
      )
    }
  }

  private fun hasAllBundledArtifacts(repoDirs: List<File>, version: String): Boolean {
    if (repoDirs.isEmpty()) {
      return false
    }

    val groupPath = BuildInfo.MVN_GROUP_ID.replace('.', '/')
    val requiredPoms =
      listOf(
        "$groupPath/tooling/plugin/$version/plugin-$version.pom",
        "$groupPath/tooling/plugin-config/$version/plugin-config-$version.pom",
        "$groupPath/utilities/build-info/$version/build-info-$version.pom",
        "$groupPath/logging/logsender/$version/logsender-$version.pom",
      )

    return requiredPoms.all { relPath -> repoDirs.any { dir -> File(dir, relPath).isFile } }
  }

  private fun RepositoryHandler.configureRepositories(config: RepositoryConfig) {
    val localRepoDirs = mutableListOf<File>()
    val prependedRepos = mutableListOf<org.gradle.api.artifacts.repositories.ArtifactRepository>()

    if (config.prodMavenLocalRepos.isNotBlank()) {
      logger.info("Using bundled local maven repository for IDE dependency resolution...")

      for (mavenLocalRepo in config.prodMavenLocalRepos.split(File.pathSeparator)) {
        if (mavenLocalRepo.isBlank()) {
          continue
        }

        val repo = File(mavenLocalRepo)
        if (!repo.exists() || !repo.isDirectory) {
          logger.warn("Bundled Maven local repository '{}' not found", mavenLocalRepo)
          continue
        }

        logger.info("Bundled local repository path: {}", mavenLocalRepo)
        localRepoDirs.add(repo)
        val addedRepo = maven { repository ->
          repository.url = repo.toURI()
          repository.content { descriptor -> descriptor.includeGroupByRegex(IDE_GROUP_REGEX) }
        }
        prependedRepos.add(addedRepo)
      }
    }

    if (config.isTestEnv) {
      logger.info("Using local maven repository for classpath resolution...")

      for (mavenLocalRepo in config.testMavenLocalRepos.split(':')) {
        if (mavenLocalRepo.isBlank()) {
          prependedRepos.add(mavenLocal())
        } else {
          logger.info("Local repository path: $mavenLocalRepo")

          val repo = File(mavenLocalRepo)
          if (!repo.exists() || !repo.isDirectory) {
            throw FileNotFoundException("Maven local repository '$mavenLocalRepo' not found")
          }

          localRepoDirs.add(repo)
          val addedRepo = maven { repository -> repository.url = repo.toURI() }
          prependedRepos.add(addedRepo)
        }
      }
    }

    // Move local repositories to the front so they are always consulted before remote repositories.
    for (repo in prependedRepos.asReversed()) {
      remove(repo)
      addFirst(repo)
    }

    val allBundledPresent = hasAllBundledArtifacts(localRepoDirs, depVersion(config.isTestEnv))

    if (!config.isOffline && !allBundledPresent) {
      if (!config.isTestEnv) {
        // For AndroidIDE CI builds
        maven { repository -> repository.url = URI.create(BuildInfo.SNAPSHOTS_REPOSITORY) }
      }

      maven { repository -> repository.setUrl(BuildInfo.PUBLIC_REPOSITORY) }
    }

    // for AGP API dependency
    google()

    mavenCentral()
    gradlePluginPortal()
  }
}
