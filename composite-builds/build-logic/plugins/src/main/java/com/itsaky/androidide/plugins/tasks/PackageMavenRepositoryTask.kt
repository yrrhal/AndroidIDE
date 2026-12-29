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

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/** Packages published local Maven repositories into a single zip archive inside app assets. */
abstract class PackageMavenRepositoryTask : DefaultTask() {

  @get:InputFiles
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val repositoryDirs: ConfigurableFileCollection

  @get:Input abstract val baseAssetsPath: Property<String>

  @get:Input abstract val archiveName: Property<String>

  @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

  @TaskAction
  fun packageRepository() {
    var basePath = baseAssetsPath.getOrElse("data/common").trim()
    if (basePath.isBlank()) {
      basePath = "data/common"
    }
    while (basePath.endsWith('/')) {
      basePath = basePath.removeSuffix("/")
    }

    val zipName = archiveName.getOrElse("maven-repo.zip")
    val outFile =
      outputDirectory.file("$basePath/$zipName").get().asFile.also {
        it.parentFile.mkdirs()
        if (it.exists()) {
          it.delete()
        }
      }

    val entries = sortedMapOf<String, File>()
    for (repoDir in repositoryDirs.files.sortedBy { it.absolutePath }) {
      if (!repoDir.exists() || !repoDir.isDirectory) {
        throw IllegalStateException("Local Maven repository directory does not exist: $repoDir")
      }

      repoDir
        .walkTopDown()
        .filter { it.isFile && it.name != "repos.txt" }
        .forEach { file ->
          val relativePath = file.relativeTo(repoDir).invariantSeparatorsPath
          entries[relativePath] = file
        }
    }

    if (entries.isEmpty()) {
      throw IllegalStateException("No Maven artifacts found to package into $outFile")
    }

    ZipOutputStream(outFile.outputStream().buffered()).use { zipOut ->
      for ((entryName, file) in entries) {
        val entry = ZipEntry(entryName)
        entry.time = 0L
        zipOut.putNextEntry(entry)
        file.inputStream().buffered().use { input -> input.transferTo(zipOut) }
        zipOut.closeEntry()
      }
      zipOut.flush()
    }
  }
}
