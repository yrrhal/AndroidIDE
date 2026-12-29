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

package com.itsaky.androidide.utils

import java.io.File

/**
 * Pure validation and URL parsing helpers for Git clone operations on the home screen.
 */
object GitCloneHelper {

  sealed class TargetValidationResult {
    data class Valid(
      val normalizedUrl: String,
      val repoName: String,
      val targetDir: File
    ) : TargetValidationResult()

    data object InvalidUrl : TargetValidationResult()

    data class TargetAlreadyExists(
      val repoName: String,
      val targetDir: File
    ) : TargetValidationResult()
  }

  fun normalizeCloneUrl(rawUrl: String?): String? {
    val trimmed = rawUrl?.trim()?.trimEnd('/') ?: return null
    if (trimmed.isBlank()) {
      return null
    }
    return if (trimmed.endsWith(".git")) trimmed else "$trimmed.git"
  }

  fun extractRepoName(normalizedUrl: String): String {
    val withoutGit = normalizedUrl.removeSuffix(".git").trimEnd('/')
    val afterSlash = withoutGit.substringAfterLast('/')
    val afterColon = afterSlash.substringAfterLast(':')
    return afterColon.trim()
  }

  fun validateCloneTarget(projectsDir: File, rawUrl: String?): TargetValidationResult {
    val normalizedUrl = normalizeCloneUrl(rawUrl) ?: return TargetValidationResult.InvalidUrl
    val repoName = extractRepoName(normalizedUrl)
    if (repoName.isBlank() || repoName == "." || repoName == "..") {
      return TargetValidationResult.InvalidUrl
    }

    val targetDir = File(projectsDir, repoName)
    if (targetDir.exists()) {
      return TargetValidationResult.TargetAlreadyExists(repoName, targetDir)
    }

    return TargetValidationResult.Valid(
      normalizedUrl = normalizedUrl,
      repoName = repoName,
      targetDir = targetDir
    )
  }
}
