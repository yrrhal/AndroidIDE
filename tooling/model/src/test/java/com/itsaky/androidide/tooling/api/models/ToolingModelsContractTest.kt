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

package com.itsaky.androidide.tooling.api.models

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.tooling.api.ProjectType
import com.itsaky.androidide.tooling.api.models.BuildVariantInfo.Companion.withSelection
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import org.junit.Assert.assertThrows
import org.junit.Test

class ToolingModelsContractTest {

  @Test
  fun `BuildVariantInfo withSelection validates variant and maps selected variants`() {
    val info = BuildVariantInfo(":app", listOf("debug", "release"), "debug")
    val updated = info.withSelection("release")

    assertThat(updated.projectPath).isEqualTo(":app")
    assertThat(updated.selectedVariant).isEqualTo("release")
    assertThat(updated.buildVariants).containsExactly("debug", "release").inOrder()

    assertThrows(IllegalArgumentException::class.java) { info.withSelection("staging") }

    val mapped =
      mapOf(":app" to updated, ":lib" to BuildVariantInfo(":lib", listOf("debug"), "debug"))
        .mapToSelectedVariants()
    assertThat(mapped).containsExactly(":app", "release", ":lib", "debug")
  }

  @Test
  fun `BasicProjectMetadata and JavaModuleExternalDependency round-trip Java serialization`() {
    val metadata =
      BasicProjectMetadata(
        name = "app",
        projectPath = ":app",
        projectDir = File("/tmp/project/app"),
        buildDir = File("/tmp/project/app/build"),
      )

    val restoredMeta = serializeRoundTrip(metadata)
    assertThat(restoredMeta.name).isEqualTo("app")
    assertThat(restoredMeta.projectPath).isEqualTo(":app")
    assertThat(restoredMeta.projectDir).isEqualTo(File("/tmp/project/app"))
    assertThat(restoredMeta.buildDir).isEqualTo(File("/tmp/project/app/build"))

    val artifact = GradleArtifact("com.example", "demo", "1.2.3")
    val dep =
      JavaModuleExternalDependency(
        jar = File("/tmp/demo-1.2.3.jar"),
        sources = File("/tmp/demo-1.2.3-sources.jar"),
        javadoc = null,
        gradleArtifact = artifact,
        scope = "COMPILE",
        exported = true,
      )

    val restoredDep = serializeRoundTrip(dep)
    assertThat(restoredDep.jarFile).isEqualTo(File("/tmp/demo-1.2.3.jar"))
    assertThat(restoredDep.sources).isEqualTo(File("/tmp/demo-1.2.3-sources.jar"))
    assertThat(restoredDep.scope).isEqualTo("COMPILE")
    assertThat(restoredDep.exported).isTrue()
    assertThat(restoredDep.gradleArtifact?.group).isEqualTo("com.example")
    assertThat(restoredDep.gradleArtifact?.name).isEqualTo("demo")
    assertThat(restoredDep.gradleArtifact?.version).isEqualTo("1.2.3")
  }

  @Test
  fun `GradleTask and ProjectType expose expected defaults`() {
    val task =
      GradleTask(
        name = "assembleDebug",
        description = "Assembles debug builds",
        group = "build",
        path = ":app:assembleDebug",
        displayName = "task ':app:assembleDebug'",
        isPublic = null,
        projectPath = ":app",
      )

    assertThat(task.name).isEqualTo("assembleDebug")
    assertThat(task.path).isEqualTo(":app:assembleDebug")
    assertThat(task.isPublic).isFalse()
    assertThat(ProjectType.values().toList())
      .containsAtLeast(ProjectType.Gradle, ProjectType.Android, ProjectType.Java)
  }

  @Suppress("UNCHECKED_CAST")
  private fun <T> serializeRoundTrip(value: T): T {
    val out = ByteArrayOutputStream()
    ObjectOutputStream(out).use { it.writeObject(value) }
    return ObjectInputStream(ByteArrayInputStream(out.toByteArray())).use { it.readObject() as T }
  }
}
