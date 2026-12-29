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

import com.itsaky.androidide.build.config.BuildConfig

plugins {
  id("com.android.library")
  id("kotlin-android")
  alias(libs.plugins.ksp)
}

android {
  namespace = "${BuildConfig.packageName}.lsp.kotlin"

  packaging {
    resources {
      excludes +=
        setOf(
          "META-INF/versions/9/previous-compilation-data.bin",
          "META-INF/native-image/**",
          "META-INF/LICENSE*",
          "META-INF/NOTICE*",
        )
    }
  }
}

ksp { arg("eventBusIndex", "${BuildConfig.packageName}.events.LspKotlinEventsIndex") }

dependencies {
  ksp(projects.annotation.processorsKsp)

  implementation(libs.androidx.annotation)
  implementation(libs.androidx.core.ktx)
  implementation(libs.common.editor)
  implementation(libs.common.kotlin)
  implementation(libs.common.kotlin.compiler.embeddable)
  implementation(libs.common.kotlin.coroutines.android)
  implementation(libs.common.ktfmt) {
    exclude(group = "com.google.googlejavaformat", module = "google-java-format")
    exclude(group = "com.google.guava", module = "guava")
    exclude(group = "net.java.dev.jna", module = "jna")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-compiler-embeddable")
  }
  implementation(libs.composite.googleJavaFormat)
  implementation(libs.google.guava)

  implementation(projects.core.actions)
  implementation(projects.core.common)
  implementation(projects.core.lspApi)
  implementation(projects.core.projects)
  implementation(projects.core.resources)
  implementation(projects.editor.api)

  testImplementation(libs.tests.junit)
  testImplementation(libs.tests.google.truth)
  testImplementation(libs.tests.mockito.kotlin)
  testImplementation(projects.testing.commonTest)
  testImplementation(projects.testing.unitTest)
}
