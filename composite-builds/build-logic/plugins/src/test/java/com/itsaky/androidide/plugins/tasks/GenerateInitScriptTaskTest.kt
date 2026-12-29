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

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.build.config.VersionUtils
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GenerateInitScriptTaskTest {

  @get:Rule val tempFolder = TemporaryFolder()

  @Test
  fun `generate writes Maven Central Portal repository URLs without retired Sonatype OSSRH`() {
    val projectDir = tempFolder.newFolder("project")
    val outputDir = tempFolder.newFolder("out")
    val project = ProjectBuilder.builder().withProjectDir(projectDir).build()
    val task =
      project.tasks.register("generateInitScript", GenerateInitScriptTask::class.java) {
        this.downloadVersion.set("1.0.0-SNAPSHOT")
        this.mavenGroupId.set("com.itsaky.androidide")
        this.outputDir.set(outputDir)
      }

    task.get().generate()

    val initScript = outputDir.resolve("data/common/androidide.init.gradle")
    assertThat(initScript.exists()).isTrue()

    val content = initScript.readText()
    assertThat(content).contains(VersionUtils.CENTRAL_PORTAL_SNAPSHOTS_REPO)
    assertThat(content).contains(VersionUtils.MAVEN_CENTRAL_REPO)
    assertThat(content).doesNotContain("s01.oss.sonatype.org")
    assertThat(content).contains("com.itsaky.androidide:gradle-plugin:1.0.0-SNAPSHOT")
  }
}
