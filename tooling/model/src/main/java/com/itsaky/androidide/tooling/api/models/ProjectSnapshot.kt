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

import com.itsaky.androidide.builder.model.DefaultLibrary
import com.itsaky.androidide.builder.model.DefaultSourceSetContainer
import com.itsaky.androidide.tooling.api.ProjectType
import java.io.File
import java.io.Serializable

/**
 * Stateless snapshot of a Gradle project/module transferred over the Tooling API JSON-RPC pipe.
 *
 * @property type The type of the project.
 * @property metadata The project metadata (polymorphic: [ProjectMetadata], [AndroidProjectMetadata], or [JavaProjectMetadata]).
 * @property tasks The Gradle tasks of the project.
 */
open class ProjectSnapshot(
  val type: ProjectType,
  val metadata: ProjectMetadata,
  val tasks: List<GradleTask>
) : Serializable {

  protected val gsonType: String = javaClass.name
  protected val serialVersionUID = 1L
}

/**
 * Snapshot for a plain Gradle project.
 */
class GradleProjectSnapshot(
  metadata: ProjectMetadata,
  tasks: List<GradleTask>,
  type: ProjectType = ProjectType.Gradle
) : ProjectSnapshot(type, metadata, tasks)

/**
 * Snapshot for an Android module containing all fields required to construct an Android workspace model.
 */
class AndroidProjectSnapshot(
  metadata: AndroidProjectMetadata,
  tasks: List<GradleTask>,
  val configuredVariant: String,
  val variants: List<BasicAndroidVariantMetadata>,
  val libraryMap: Map<String, DefaultLibrary>,
  val mainSourceSet: DefaultSourceSetContainer?,
  val bootClasspaths: List<File>,
  val lintCheckJars: List<File>
) : ProjectSnapshot(ProjectType.Android, metadata, tasks) {

  val androidMetadata: AndroidProjectMetadata
    get() = metadata as AndroidProjectMetadata
}

/**
 * Snapshot for a Java module containing all fields required to construct a Java workspace model.
 */
class JavaProjectSnapshot(
  metadata: JavaProjectMetadata,
  tasks: List<GradleTask>,
  val contentRoots: List<JavaContentRoot>,
  val dependencies: List<JavaModuleDependency>
) : ProjectSnapshot(ProjectType.Java, metadata, tasks) {

  val javaMetadata: JavaProjectMetadata
    get() = metadata as JavaProjectMetadata
}
