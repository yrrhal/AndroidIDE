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

@file:Suppress("UnstableApiUsage")

import com.itsaky.androidide.build.config.BuildConfig
import com.itsaky.androidide.build.config.CI
import com.itsaky.androidide.build.config.FDroidConfig
import com.itsaky.androidide.build.config.publishingVersion
import com.itsaky.androidide.plugins.AndroidIDEPlugin
import com.itsaky.androidide.plugins.conf.configureAndroidModule
import com.itsaky.androidide.plugins.conf.configureJavaModule
import com.itsaky.androidide.plugins.conf.configureMavenPublish
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
  id("build-logic.root-project")
  alias(libs.plugins.spotless)
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.android.library) apply false
  alias(libs.plugins.kotlin.android) apply false
  alias(libs.plugins.kotlin.jvm) apply false
  alias(libs.plugins.maven.publish) apply false
  alias(libs.plugins.gradle.publish) apply false
  alias(libs.plugins.protobuf) apply false
  alias(libs.plugins.benchmark) apply false
}

FDroidConfig.load(project)

fun resolveSpotlessRatchetRef(): String? {
  if (!CI.isGitRepo || FDroidConfig.isFDroidBuild) {
    return null
  }

  val explicitRef =
    providers.gradleProperty("spotless.ratchetFrom").orNull?.takeIf { it.isNotBlank() }
  if (explicitRef != null) {
    return explicitRef
  }

  val candidates = buildList {
    System.getenv("GITHUB_BASE_REF")?.takeIf { it.isNotBlank() }?.let { add("origin/$it") }
    add("origin/dev")
    add("dev")
    add("origin/main")
    add("HEAD")
  }

  for (ref in candidates) {
    val exitCode =
      ProcessBuilder("git", "rev-parse", "--verify", "--quiet", ref)
        .directory(rootDir)
        .redirectErrorStream(true)
        .start()
        .waitFor()
    if (exitCode == 0) {
      return ref
    }
  }

  return null
}

val spotlessExcludes =
  arrayOf(
    "**/build/**",
    "composite-builds/build-deps/**",
    "composite-builds/external/**",
    ".gradle/**",
    ".idea/**",
  )

spotless {
  val ratchetRef = resolveSpotlessRatchetRef()
  if (ratchetRef != null) {
    ratchetFrom(ratchetRef)
  } else {
    isEnforceCheck = false
  }

  java {
    target("**/*.java")
    targetExclude(*spotlessExcludes)
    googleJavaFormat("1.22.0")
  }

  kotlin {
    target("**/*.kt")
    targetExclude(*spotlessExcludes)
    ktfmt("0.49").googleStyle()
  }

  kotlinGradle {
    target("**/*.kts")
    targetExclude(*spotlessExcludes)
    ktfmt("0.49").googleStyle()
  }

  format("xml") {
    target("**/*.xml")
    targetExclude(*spotlessExcludes)
    indentWithSpaces(2)
    trimTrailingWhitespace()
    endWithNewline()
  }
}

buildscript {
  dependencies {
    classpath(libs.kotlin.gradle.plugin)
    classpath(libs.nav.safe.args.gradle.plugin)
  }
}

// Root project has 'com.itsaky.androidide' as the group ID
project.group = BuildConfig.packageName

subprojects {
  if (project != rootProject) {
    var group = project.parent!!.group
    if (project.parent != rootProject) {
      group = "${group}.${project.parent!!.name}"
    }
    project.group = group
  }

  // Always load the F-Droid config
  FDroidConfig.load(project)

  afterEvaluate { apply { plugin(AndroidIDEPlugin::class.java) } }

  project.version = rootProject.version

  plugins.withId("com.android.application") {
    configureAndroidModule(
      libs.androidx.libDesugaring,
      libs.tests.junit.asProvider(),
      libs.tests.google.truth,
    )
  }
  plugins.withId("com.android.library") {
    configureAndroidModule(
      libs.androidx.libDesugaring,
      libs.tests.junit.asProvider(),
      libs.tests.google.truth,
    )
  }
  plugins.withId("java-library") {
    configureJavaModule(libs.tests.junit.asProvider(), libs.tests.google.truth)
  }
  plugins.withId("com.vanniktech.maven.publish.base") { configureMavenPublish() }

  plugins.withId("com.gradle.plugin-publish") {
    configure<GradlePluginDevelopmentExtension> { version = project.publishingVersion }
  }

  tasks.withType<KotlinCompile>().configureEach {
    kotlinOptions {
      jvmTarget = BuildConfig.javaVersion.toString()
      freeCompilerArgs += "-Xstring-concat=inline"
    }
  }
}

tasks.named<Delete>("clean") { delete(rootProject.layout.buildDirectory) }

tasks.register("runTestsInCI") {
  dependsOn(gradle.includedBuild("build-logic").task(":desugaring:test"))
}
