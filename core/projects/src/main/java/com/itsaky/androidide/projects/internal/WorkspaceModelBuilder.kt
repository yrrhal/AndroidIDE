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

package com.itsaky.androidide.projects.internal

import com.itsaky.androidide.projects.GradleProject
import com.itsaky.androidide.projects.android.AndroidModule
import com.itsaky.androidide.projects.java.JavaModule
import com.itsaky.androidide.tooling.api.IProject
import com.itsaky.androidide.tooling.api.ProjectType
import com.itsaky.androidide.tooling.api.models.AndroidProjectSnapshot
import com.itsaky.androidide.tooling.api.models.JavaProjectSnapshot
import com.itsaky.androidide.tooling.api.models.ProjectSnapshot
import com.itsaky.androidide.tooling.api.models.params.ProjectSnapshotsParams
import org.slf4j.LoggerFactory
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Transforms project models from tooling API to the projects API.
 *
 * @author Akash Yadav
 */
internal object WorkspaceModelBuilder {

  private val log = LoggerFactory.getLogger(WorkspaceModelBuilder::class.java)

  internal const val DEFAULT_SNAPSHOT_BATCH_SIZE = 8

  fun build(
    projectDir: File,
    project: IProject,
    batchSize: Int = DEFAULT_SNAPSHOT_BATCH_SIZE
  ): WorkspaceImpl? {
    try {
      require(batchSize > 0) { "batchSize must be positive, got $batchSize" }

      val allProjects = project.getProjects().get()
      val allPaths = ArrayList<String>(allProjects.size + 1).apply {
        add("")
        allProjects.forEach { add(it.projectPath) }
      }

      var rootProject: GradleProject? = null
      val subProjects = ArrayList<GradleProject>(allProjects.size)

      var isFirstEntry = true
      for (chunk in allPaths.chunked(batchSize)) {
        val result = project.getProjectSnapshots(ProjectSnapshotsParams(chunk)).get()
        check(result.snapshots.size == chunk.size) {
          "Snapshot batch size mismatch: requested ${chunk.size}, received ${result.snapshots.size}"
        }

        for (index in chunk.indices) {
          val path = chunk[index]
          val snapshot = result.snapshots[index]
          if (isFirstEntry) {
            isFirstEntry = false
            checkNotNull(snapshot) {
              "Cannot find root project"
            }

            rootProject = when (snapshot.type) {
              ProjectType.Gradle -> transform(snapshot)
              ProjectType.Android -> transform(snapshot as AndroidProjectSnapshot)
              else -> throw IllegalStateException(
                "Root project must be either an Android project or a Gradle project"
              )
            }
          } else {
            checkNotNull(snapshot) {
              "Selection failed for project '$path' but it is included in all projects."
            }
            subProjects.add(transformModule(snapshot))
          }
        }
      }

      return WorkspaceImpl(
        projectDir,
        checkNotNull(rootProject) { "Cannot find root project" },
        CopyOnWriteArrayList(subProjects),
        project.getProjectSyncIssues().get()
      )
    } catch (error: Throwable) {
      log.error("Unable to transform project", error)
      return null
    }
  }

  private fun transformModule(snapshot: ProjectSnapshot): GradleProject {
    return when (snapshot.type) {
      ProjectType.Gradle,
      ProjectType.Unknown -> transform(snapshot)

      ProjectType.Android -> transform(snapshot as AndroidProjectSnapshot)
      ProjectType.Java -> transform(snapshot as JavaProjectSnapshot)
    }
  }

  private fun transform(snapshot: ProjectSnapshot): GradleProject {
    val metadata = snapshot.metadata
    return GradleProject(
      name = metadata.name ?: IProject.PROJECT_UNKNOWN,
      description = metadata.description ?: "",
      path = metadata.projectPath,
      projectDir = metadata.projectDir,
      buildDir = metadata.buildDir,
      buildScript = metadata.buildScript,

      // The list will never change, we could make these thread-safe with
      // CopyOnWriteArrayList
      tasks = CopyOnWriteArrayList(snapshot.tasks.orEmpty()),
    )
  }

  private fun transform(snapshot: AndroidProjectSnapshot): AndroidModule {
    val metadata = snapshot.androidMetadata
    val libraryMap = snapshot.libraryMap
    val variants = snapshot.variants
    val configuredVariant = snapshot.configuredVariant
    return AndroidModule(
      name = metadata.name ?: IProject.PROJECT_UNKNOWN,
      description = metadata.description ?: "",
      path = metadata.projectPath,
      projectDir = metadata.projectDir,
      buildDir = metadata.buildDir,
      buildScript = metadata.buildScript,
      tasks = snapshot.tasks,
      resourcePrefix = metadata.resourcePrefix,
      namespace = metadata.namespace,
      androidTestNamespace = metadata.androidTestNamespace,
      testFixtureNamespace = metadata.testFixtureNamespace,
      projectType = metadata.androidType,
      mainSourceSet = snapshot.mainSourceSet,
      flags = metadata.flags,
      compilerSettings = metadata.javaCompileOptions,
      viewBindingOptions = metadata.viewBindingOptions,
      bootClassPaths = snapshot.bootClasspaths,
      libraries = libraryMap.keys,
      libraryMap = libraryMap,
      lintCheckJars = snapshot.lintCheckJars,
      variants = variants,
      configuredVariant = variants.find { it.name == configuredVariant },
      classesJar = metadata.classesJar
    )
  }

  private fun transform(snapshot: JavaProjectSnapshot): JavaModule {
    val metadata = snapshot.javaMetadata
    return JavaModule(
      name = metadata.name ?: IProject.PROJECT_UNKNOWN,
      description = metadata.description ?: "",
      path = metadata.projectPath,
      projectDir = metadata.projectDir,
      buildDir = metadata.buildDir,
      buildScript = metadata.buildScript,
      tasks = snapshot.tasks,
      contentRoots = snapshot.contentRoots,
      dependencies = snapshot.dependencies,
      compilerSettings = metadata.compilerSettings,
      classesJar = metadata.classesJar
    )
  }
}
