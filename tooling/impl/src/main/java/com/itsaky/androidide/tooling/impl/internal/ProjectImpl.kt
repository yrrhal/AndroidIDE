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

package com.itsaky.androidide.tooling.impl.internal

import com.itsaky.androidide.builder.model.DefaultProjectSyncIssues
import com.itsaky.androidide.tooling.api.IAndroidProject
import com.itsaky.androidide.tooling.api.IGradleProject
import com.itsaky.androidide.tooling.api.IJavaProject
import com.itsaky.androidide.tooling.api.IProject
import com.itsaky.androidide.tooling.api.ProjectType
import com.itsaky.androidide.tooling.api.models.AndroidProjectMetadata
import com.itsaky.androidide.tooling.api.models.AndroidProjectSnapshot
import com.itsaky.androidide.tooling.api.models.BasicProjectMetadata
import com.itsaky.androidide.tooling.api.models.GradleProjectSnapshot
import com.itsaky.androidide.tooling.api.models.JavaProjectMetadata
import com.itsaky.androidide.tooling.api.models.JavaProjectSnapshot
import com.itsaky.androidide.tooling.api.models.ProjectSnapshot
import com.itsaky.androidide.tooling.api.models.params.ProjectSnapshotsParams
import com.itsaky.androidide.tooling.api.models.params.StringParameter
import com.itsaky.androidide.tooling.api.models.result.ProjectSnapshotsResult
import com.itsaky.androidide.tooling.api.models.result.SelectProjectResult
import com.itsaky.androidide.tooling.impl.internal.forwarding.ForwardingProject
import java.io.Serializable
import java.util.concurrent.CompletableFuture

/**
 * @author Akash Yadav
 */
internal class ProjectImpl(
  var rootProject: IGradleProject? = null,
  var rootProjectPath: String? = null,
  var projects: List<IGradleProject> = emptyList(),
  var projectSyncIssues: DefaultProjectSyncIssues = DefaultProjectSyncIssues(emptyList())
) : IProject, Serializable {

  private val serialVersionUID = 1L

  @Transient
  private var _lock: Any? = null
  private val lock: Any
    get() = _lock ?: Any().also { _lock = it }

  @Transient
  private var _selectedProject: ForwardingProject? = null
  private val selectedProject: ForwardingProject
    get() = _selectedProject ?: ForwardingProject().also { _selectedProject = it }

  @Transient
  @Volatile
  private var _projectIndex: Map<String, IGradleProject>? = null

  init {
    require((rootProject == null) == (rootProjectPath == null)) {
      "rootProject, rootProjectPath: both must be specified or null"
    }
    this._selectedProject = ForwardingProject()
  }

  fun setFrom(other: ProjectImpl) {
    synchronized(lock) {
      this.rootProject = other.rootProject
      this.rootProjectPath = other.rootProjectPath
      this.projects = other.projects
      this.projectSyncIssues = other.projectSyncIssues
      this._projectIndex = buildProjectIndex(other.projects)
      this.selectedProject.project = null
    }
  }

  private fun getProjectIndex(): Map<String, IGradleProject> {
    _projectIndex?.let { return it }
    return synchronized(lock) {
      _projectIndex ?: buildProjectIndex(projects).also { _projectIndex = it }
    }
  }

  private fun buildProjectIndex(projectList: List<IGradleProject>): Map<String, IGradleProject> {
    val index = HashMap<String, IGradleProject>(projectList.size)
    for (project in projectList) {
      val path = if (project is GradleProjectImpl) {
        project.projectPath
      } else {
        project.getMetadata().get().projectPath
      }
      index.putIfAbsent(path, project)
    }
    return index
  }

  internal fun getProject(path: String): IGradleProject? {
    return if (path.isBlank()) rootProject else getProjectIndex()[path]
  }

  override fun getProjects(): CompletableFuture<List<BasicProjectMetadata>> {
    return CompletableFuture.supplyAsync {
      projects.map { it.getMetadata().get() }
    }
  }

  override fun getProjectSyncIssues(): CompletableFuture<DefaultProjectSyncIssues> {
    return CompletableFuture.completedFuture(
      this.projectSyncIssues ?: DefaultProjectSyncIssues(emptyList())
    )
  }

  override fun getProjectSnapshots(
    param: ProjectSnapshotsParams
  ): CompletableFuture<ProjectSnapshotsResult> {
    if (param.projectPaths.isEmpty()) {
      return CompletableFuture.completedFuture(ProjectSnapshotsResult(emptyList()))
    }

    return CompletableFuture.supplyAsync {
      val snapshots = param.projectPaths.map { path ->
        getProject(path)?.let(::buildSnapshot)
      }
      ProjectSnapshotsResult(snapshots)
    }
  }

  private fun buildSnapshot(project: IGradleProject): ProjectSnapshot {
    return when (project) {
      is IAndroidProject -> {
        val metadataFuture = project.getMetadata()
        val tasksFuture = project.getTasks()
        val configuredVariantFuture = project.getConfiguredVariant()
        val variantsFuture = project.getVariants()
        val libraryMapFuture = project.getLibraryMap()
        val mainSourceSetFuture = project.getMainSourceSet()
        val bootClasspathsFuture = project.getBootClasspaths()
        val lintCheckJarsFuture = project.getLintCheckJars()

        AndroidProjectSnapshot(
          metadata = metadataFuture.get() as AndroidProjectMetadata,
          tasks = tasksFuture.get() ?: emptyList(),
          configuredVariant = configuredVariantFuture.get(),
          variants = variantsFuture.get() ?: emptyList(),
          libraryMap = libraryMapFuture.get() ?: emptyMap(),
          mainSourceSet = mainSourceSetFuture.get(),
          bootClasspaths = bootClasspathsFuture.get()?.toList() ?: emptyList(),
          lintCheckJars = lintCheckJarsFuture.get() ?: emptyList()
        )
      }

      is IJavaProject -> {
        val metadataFuture = project.getMetadata()
        val tasksFuture = project.getTasks()
        val contentRootsFuture = project.getContentRoots()
        val dependenciesFuture = project.getDependencies()

        JavaProjectSnapshot(
          metadata = metadataFuture.get() as JavaProjectMetadata,
          tasks = tasksFuture.get() ?: emptyList(),
          contentRoots = contentRootsFuture.get() ?: emptyList(),
          dependencies = dependenciesFuture.get() ?: emptyList()
        )
      }

      else -> {
        val metadataFuture = project.getMetadata()
        val tasksFuture = project.getTasks()

        GradleProjectSnapshot(
          metadata = metadataFuture.get(),
          tasks = tasksFuture.get() ?: emptyList(),
          type = ProjectType.Gradle
        )
      }
    }
  }

  override fun selectProject(param: StringParameter): CompletableFuture<SelectProjectResult> {
    return CompletableFuture.supplyAsync {
      synchronized(lock) {
        this.selectedProject.project = getProject(param.value)
        SelectProjectResult(this.selectedProject.project != null)
      }
    }
  }

  override fun getType(): CompletableFuture<ProjectType> {
    return CompletableFuture.supplyAsync {
      synchronized(lock) {
        return@supplyAsync when (this.selectedProject.project) {
          is IAndroidProject -> ProjectType.Android
          is IJavaProject -> ProjectType.Java
          is IGradleProject -> ProjectType.Gradle
          else -> ProjectType.Unknown
        }
      }
    }
  }

  override fun asGradleProject(): IGradleProject {
    return this.selectedProject
  }

  override fun asAndroidProject(): IAndroidProject {
    return this.selectedProject
  }

  override fun asJavaProject(): IJavaProject {
    return this.selectedProject
  }
}