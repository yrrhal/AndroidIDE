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

import android.content.ActivityNotFoundException
import android.content.Context
import android.view.InflateException
import com.itsaky.androidide.resources.R.string
import java.io.FileNotFoundException
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.net.ConnectException
import java.net.MalformedURLException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URISyntaxException
import java.net.UnknownHostException
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.NoSuchFileException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import javax.net.ssl.SSLException
import javax.xml.parsers.ParserConfigurationException
import org.xml.sax.SAXException
import org.xmlpull.v1.XmlPullParserException

/**
 * Localized, plain-language representation of a failure for user-facing UI, with optional technical
 * details kept separate for on-demand inspection.
 */
data class UserFacingError(
  val title: String,
  val summary: String,
  val recoveryHint: String? = null,
  val technicalDetails: String? = null,
) {

  /**
   * Formats [summary] and [recoveryHint] for multi-line containers such as dialogs or workspace
   * error views.
   */
  fun formatMessage(): String = buildString {
    append(summary)
    if (!recoveryHint.isNullOrBlank()) {
      append("\n\n")
      append(recoveryHint)
    }
  }

  /**
   * Formats [summary] and [recoveryHint] into a compact single-paragraph message suitable for
   * flashbars or toasts.
   */
  fun formatCompactMessage(): String = buildString {
    append(summary)
    if (!recoveryHint.isNullOrBlank()) {
      append(' ')
      append(recoveryHint)
    }
  }
}

/**
 * High-level workflow context used to tailor error titles and fallback copy when an exception is
 * generic or absent.
 */
enum class ErrorContext {
  GENERIC,
  GIT_CLONE,
  FILE_OPERATION,
  TEMPLATE_CREATION,
  LAYOUT_INFLATION,
  XML_GENERATION,
  DIRECTORY_PICKER,
  OPEN_EXTERNAL_APP,
}

/**
 * Maps raw [Throwable] instances into plain, localized [UserFacingError] models while keeping raw
 * exception text out of primary user-facing copy.
 */
object UserFacingErrorMapper {

  private const val MAX_CAUSE_DEPTH = 32

  /**
   * Unwraps common wrapper exceptions (such as [CompletionException], [ExecutionException],
   * [InvocationTargetException], and plain [RuntimeException] wrappers) while guarding against
   * cyclic cause chains.
   */
  @JvmStatic
  fun unwrapCause(throwable: Throwable?): Throwable? {
    if (throwable == null) {
      return null
    }

    val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    var current: Throwable = throwable
    var depth = 0

    while (depth < MAX_CAUSE_DEPTH && visited.add(current)) {
      val next = current.cause ?: break
      if (isWrapperException(current)) {
        current = next
        depth++
      } else {
        break
      }
    }

    return current
  }

  @JvmStatic
  @JvmOverloads
  fun map(
    context: Context,
    throwable: Throwable?,
    errorContext: ErrorContext = ErrorContext.GENERIC,
  ): UserFacingError {
    val unwrapped = unwrapCause(throwable)
    val chain = collectCauseChain(unwrapped)
    val technicalDetails = buildTechnicalDetails(unwrapped, chain)

    // 1. Missing external app (ActivityNotFoundException)
    if (chain.any { it is ActivityNotFoundException }) {
      return when (errorContext) {
        ErrorContext.DIRECTORY_PICKER ->
          UserFacingError(
            title = context.getString(string.err_title_dir_picker),
            summary = context.getString(string.msg_dir_picker_failed),
            recoveryHint = context.getString(string.err_dir_picker_hint),
            technicalDetails = technicalDetails,
          )
        else ->
          UserFacingError(
            title = context.getString(string.err_title_app_unavailable),
            summary = context.getString(string.msg_app_unavailable_for_intent),
            recoveryHint = context.getString(string.err_hint_app_unavailable),
            technicalDetails = technicalDetails,
          )
      }
    }

    // 2. Git transport, authentication, remote, and clone failures
    if (errorContext == ErrorContext.GIT_CLONE || chain.any { isJGitException(it) }) {
      return mapGitError(context, chain, technicalDetails)
    }

    // 3. XML layout inflation & XML generation failures
    if (errorContext == ErrorContext.XML_GENERATION) {
      return UserFacingError(
        title = context.getString(string.msg_generate_xml_failed),
        summary = context.getString(string.err_xml_generation_summary),
        recoveryHint = context.getString(string.err_xml_generation_hint),
        technicalDetails = technicalDetails,
      )
    }

    if (
      errorContext == ErrorContext.LAYOUT_INFLATION || chain.any { isLayoutInflationException(it) }
    ) {
      return UserFacingError(
        title = context.getString(string.err_title_layout_inflation),
        summary = context.getString(string.err_layout_inflation_summary),
        recoveryHint = context.getString(string.err_layout_inflation_hint),
        technicalDetails = technicalDetails,
      )
    }

    // 4. File I/O and permission errors
    val fileOrPermissionError =
      mapFileOrPermissionError(context, chain, errorContext, technicalDetails)
    if (fileOrPermissionError != null) {
      return fileOrPermissionError
    }

    // 5. Template recipe errors
    if (errorContext == ErrorContext.TEMPLATE_CREATION || chain.any { isTemplateException(it) }) {
      return UserFacingError(
        title = context.getString(string.project_creation_failed),
        summary = context.getString(string.err_template_creation_summary),
        recoveryHint = context.getString(string.err_template_creation_hint),
        technicalDetails = technicalDetails,
      )
    }

    // 6. Directory picker errors
    if (errorContext == ErrorContext.DIRECTORY_PICKER) {
      return UserFacingError(
        title = context.getString(string.err_title_dir_picker),
        summary = context.getString(string.msg_dir_picker_failed),
        recoveryHint = context.getString(string.err_dir_picker_hint),
        technicalDetails = technicalDetails,
      )
    }

    // 7. Generic localized fallback
    return UserFacingError(
      title = defaultTitleForContext(context, errorContext),
      summary = defaultSummaryForContext(context, errorContext),
      recoveryHint = context.getString(string.err_generic_hint),
      technicalDetails = technicalDetails,
    )
  }

  private fun mapGitError(
    context: Context,
    chain: List<Throwable>,
    technicalDetails: String?,
  ): UserFacingError {
    val title = context.getString(string.git_clone_failed)
    val combinedMessages = chain.mapNotNull { it.message?.lowercase() }

    val isAuthFailure =
      combinedMessages.any { msg ->
        msg.contains("not authorized") ||
          msg.contains("authentication") ||
          msg.contains("auth fail") ||
          msg.contains("credentials") ||
          msg.contains("401") ||
          msg.contains("403")
      }
    if (isAuthFailure) {
      return UserFacingError(
        title = title,
        summary = context.getString(string.err_git_auth_summary),
        recoveryHint = context.getString(string.err_git_auth_hint),
        technicalDetails = technicalDetails,
      )
    }

    val isDestExists =
      combinedMessages.any { msg ->
        msg.contains("already exists") || msg.contains("not an empty directory")
      }
    if (isDestExists) {
      return UserFacingError(
        title = title,
        summary = context.getString(string.err_git_dest_exists_summary),
        recoveryHint = context.getString(string.err_git_dest_exists_hint),
        technicalDetails = technicalDetails,
      )
    }

    val isInvalidRemote =
      chain.any {
        it is MalformedURLException ||
          it is URISyntaxException ||
          hasClassInHierarchy(it, "org.eclipse.jgit.api.errors.InvalidRemoteException")
      } ||
        combinedMessages.any { msg ->
          msg.contains("not found") ||
            msg.contains("404") ||
            msg.contains("does not appear to be a git repository") ||
            msg.contains("invalid remote")
        }
    if (isInvalidRemote) {
      return UserFacingError(
        title = title,
        summary = context.getString(string.err_git_invalid_remote_summary),
        recoveryHint = context.getString(string.err_git_invalid_remote_hint),
        technicalDetails = technicalDetails,
      )
    }

    val isTransportFailure =
      chain.any {
        it is UnknownHostException ||
          it is ConnectException ||
          it is SocketTimeoutException ||
          it is NoRouteToHostException ||
          it is SSLException ||
          hasClassInHierarchy(it, "org.eclipse.jgit.api.errors.TransportException") ||
          hasClassInHierarchy(it, "org.eclipse.jgit.errors.TransportException")
      }
    if (isTransportFailure) {
      return UserFacingError(
        title = title,
        summary = context.getString(string.err_git_transport_summary),
        recoveryHint = context.getString(string.err_git_transport_hint),
        technicalDetails = technicalDetails,
      )
    }

    return UserFacingError(
      title = title,
      summary = context.getString(string.err_git_clone_summary),
      recoveryHint = context.getString(string.err_git_clone_hint),
      technicalDetails = technicalDetails,
    )
  }

  private fun mapFileOrPermissionError(
    context: Context,
    chain: List<Throwable>,
    errorContext: ErrorContext,
    technicalDetails: String?,
  ): UserFacingError? {
    val contextTitle =
      when (errorContext) {
        ErrorContext.TEMPLATE_CREATION -> context.getString(string.project_creation_failed)
        ErrorContext.FILE_OPERATION -> context.getString(string.msg_file_creation_failed)
        else -> null
      }

    if (chain.any { it is SecurityException || it is AccessDeniedException }) {
      return UserFacingError(
        title = contextTitle ?: context.getString(string.err_title_permission_denied),
        summary = context.getString(string.err_permission_denied_summary),
        recoveryHint = context.getString(string.err_permission_denied_hint),
        technicalDetails = technicalDetails,
      )
    }

    if (chain.any { it is FileAlreadyExistsException }) {
      return UserFacingError(
        title = contextTitle ?: context.getString(string.msg_file_exists),
        summary = context.getString(string.err_file_already_exists_summary),
        recoveryHint = context.getString(string.err_file_already_exists_hint),
        technicalDetails = technicalDetails,
      )
    }

    if (chain.any { it is FileNotFoundException || it is NoSuchFileException }) {
      return UserFacingError(
        title = contextTitle ?: context.getString(string.err_title_file_error),
        summary = context.getString(string.err_file_not_found_summary),
        recoveryHint = context.getString(string.err_file_not_found_hint),
        technicalDetails = technicalDetails,
      )
    }

    if (chain.any { it is IOException }) {
      return UserFacingError(
        title = contextTitle ?: context.getString(string.err_title_file_error),
        summary = context.getString(string.err_io_summary),
        recoveryHint = context.getString(string.err_io_hint),
        technicalDetails = technicalDetails,
      )
    }

    return null
  }

  private fun defaultTitleForContext(context: Context, errorContext: ErrorContext): String {
    return when (errorContext) {
      ErrorContext.GIT_CLONE -> context.getString(string.git_clone_failed)
      ErrorContext.FILE_OPERATION -> context.getString(string.msg_file_creation_failed)
      ErrorContext.TEMPLATE_CREATION -> context.getString(string.project_creation_failed)
      ErrorContext.LAYOUT_INFLATION -> context.getString(string.err_title_layout_inflation)
      ErrorContext.XML_GENERATION -> context.getString(string.msg_generate_xml_failed)
      ErrorContext.DIRECTORY_PICKER -> context.getString(string.err_title_dir_picker)
      ErrorContext.OPEN_EXTERNAL_APP -> context.getString(string.err_title_app_unavailable)
      ErrorContext.GENERIC -> context.getString(string.err_title_generic)
    }
  }

  private fun defaultSummaryForContext(context: Context, errorContext: ErrorContext): String {
    return when (errorContext) {
      ErrorContext.OPEN_EXTERNAL_APP -> context.getString(string.msg_app_unavailable_for_intent)
      else -> context.getString(string.err_generic_summary)
    }
  }

  private fun isWrapperException(throwable: Throwable): Boolean {
    return throwable is CompletionException ||
      throwable is ExecutionException ||
      throwable is InvocationTargetException ||
      (throwable::class.java == RuntimeException::class.java && throwable.cause != null)
  }

  private fun isJGitException(throwable: Throwable): Boolean {
    var clazz: Class<*>? = throwable::class.java
    while (clazz != null) {
      if (clazz.name.startsWith("org.eclipse.jgit.")) {
        return true
      }
      clazz = clazz.superclass
    }
    return false
  }

  private fun isLayoutInflationException(throwable: Throwable): Boolean {
    return throwable is InflateException ||
      throwable is XmlPullParserException ||
      throwable is SAXException ||
      throwable is ParserConfigurationException ||
      hasClassInHierarchy(throwable, "com.itsaky.androidide.inflater.InflateException")
  }

  private fun isTemplateException(throwable: Throwable): Boolean {
    var clazz: Class<*>? = throwable::class.java
    while (clazz != null) {
      if (clazz.name.startsWith("com.itsaky.androidide.templates.")) {
        return true
      }
      clazz = clazz.superclass
    }
    return false
  }

  private fun hasClassInHierarchy(throwable: Throwable, className: String): Boolean {
    var clazz: Class<*>? = throwable::class.java
    while (clazz != null) {
      if (clazz.name == className) {
        return true
      }
      clazz = clazz.superclass
    }
    return false
  }

  private fun collectCauseChain(start: Throwable?): List<Throwable> {
    if (start == null) {
      return emptyList()
    }

    val result = mutableListOf<Throwable>()
    val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    var current: Throwable? = start
    var depth = 0

    while (current != null && depth < MAX_CAUSE_DEPTH && visited.add(current)) {
      result.add(current)
      current = current.cause
      depth++
    }

    return result
  }

  private fun buildTechnicalDetails(unwrapped: Throwable?, chain: List<Throwable>): String? {
    if (unwrapped == null) {
      return null
    }

    val lines = mutableListOf<String>()
    val primary = formatThrowableLine(unwrapped)
    lines.add(primary)

    val root = chain.lastOrNull()
    if (root != null && root !== unwrapped) {
      val rootLine = formatThrowableLine(root)
      if (rootLine != primary) {
        lines.add("Caused by: $rootLine")
      }
    }

    return lines.joinToString(separator = "\n")
  }

  private fun formatThrowableLine(throwable: Throwable): String {
    val name = throwable::class.java.simpleName.ifBlank { throwable::class.java.name }
    val msg = throwable.message?.trim()
    return if (msg.isNullOrEmpty()) name else "$name: $msg"
  }
}
