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

package com.itsaky.androidide.lsp.kotlin.providers

import com.itsaky.androidide.lsp.kotlin.compiler.KotlinCompilerService
import com.itsaky.androidide.lsp.kotlin.utils.PositionUtils
import com.itsaky.androidide.lsp.models.DiagnosticItem
import com.itsaky.androidide.lsp.models.DiagnosticResult
import com.itsaky.androidide.lsp.models.DiagnosticSeverity
import com.itsaky.androidide.progress.ICancelChecker
import com.itsaky.androidide.projects.FileManager
import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement
import org.jetbrains.kotlin.com.intellij.psi.PsiRecursiveElementVisitor
import org.jetbrains.kotlin.diagnostics.Severity
import org.jetbrains.kotlin.diagnostics.rendering.DefaultErrorMessages
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Provides syntax and semantic diagnostics for Kotlin files using [KotlinCompilerService].
 */
class KotlinDiagnosticProvider {

  private val analyzing = AtomicBoolean(false)
  private val currentCancelChecker = AtomicReference<ICancelChecker.Default?>(null)
  private val timestamps = ConcurrentHashMap<Path, Instant>()

  fun isAnalyzing(): Boolean = analyzing.get()

  fun cancel() {
    currentCancelChecker.get()?.cancel()
  }

  fun clearTimestamp(file: Path) {
    timestamps.remove(file.normalize())
  }

  fun clearAllTimestamps() {
    timestamps.clear()
  }

  fun analyze(
    compiler: KotlinCompilerService,
    file: Path,
    content: String = FileManager.getDocumentContents(file),
    forceAnalyze: Boolean = false
  ): DiagnosticResult {
    val normalized = file.normalize()
    val lastModified = FileManager.getLastModified(normalized)
    if (!forceAnalyze) {
      val cachedTimestamp = timestamps[normalized]
      if (cachedTimestamp != null && !lastModified.isAfter(cachedTimestamp)) {
        return DiagnosticResult.NO_UPDATE
      }
    }

    val cancelChecker = ICancelChecker.Default()
    currentCancelChecker.set(cancelChecker)
    analyzing.set(true)

    return try {
      val analysis = compiler.analyzeFile(normalized, content, cancelChecker)
      cancelChecker.abortIfCancelled()

      val items = mutableListOf<DiagnosticItem>()
      val seenKeys = HashSet<String>()

      // 1. Collect PSI syntax errors (always available, even before Gradle sync)
      analysis.ktFile.accept(object : PsiRecursiveElementVisitor() {
        override fun visitErrorElement(element: PsiErrorElement) {
          cancelChecker.abortIfCancelled()
          val textRange = element.textRange
          val range = PositionUtils.textRangeToRange(analysis.content, textRange)
          val message = element.errorDescription.ifBlank { "Syntax error" }
          val key = "SYNTAX_ERROR:${textRange.startOffset}:$message"
          if (seenKeys.add(key)) {
            items.add(
              DiagnosticItem(
                message = message,
                code = "SYNTAX_ERROR",
                range = range,
                source = DIAGNOSTIC_SOURCE,
                severity = DiagnosticSeverity.ERROR
              )
            )
          }
          super.visitErrorElement(element)
        }
      })

      // 2. Collect semantic diagnostics from Kotlin FE 1.0 BindingContext
      if (analysis.isSemanticAnalysisAvailable) {
        val targetFileName = analysis.ktFile.name
        for (diagnostic in analysis.bindingContext.diagnostics.all()) {
          cancelChecker.abortIfCancelled()
          if (diagnostic.psiFile != analysis.ktFile && diagnostic.psiFile.name != targetFileName) {
            continue
          }

          val textRange = diagnostic.textRanges.firstOrNull()
            ?: diagnostic.psiElement.textRange
            ?: continue

          val severity = when (diagnostic.severity) {
            Severity.ERROR -> DiagnosticSeverity.ERROR
            Severity.WARNING -> DiagnosticSeverity.WARNING
            Severity.INFO -> DiagnosticSeverity.INFO
          }

          val code = diagnostic.factory.name
          val message = try {
            DefaultErrorMessages.render(diagnostic)
          } catch (_: Throwable) {
            code
          }

          val key = "$code:${textRange.startOffset}:$message"
          if (seenKeys.add(key)) {
            items.add(
              DiagnosticItem(
                message = message,
                code = code,
                range = PositionUtils.textRangeToRange(analysis.content, textRange),
                source = DIAGNOSTIC_SOURCE,
                severity = severity
              )
            )
          }
        }
      }

      items.sortWith(DiagnosticItem.START_COMPARATOR)
      timestamps[normalized] = lastModified
      DiagnosticResult(normalized, items)
    } catch (_: CancellationException) {
      log.debug("Kotlin analysis cancelled for {}", normalized)
      DiagnosticResult.NO_UPDATE
    } catch (e: Throwable) {
      log.error("Failed to analyze Kotlin file: {}", normalized, e)
      DiagnosticResult.NO_UPDATE
    } finally {
      analyzing.set(false)
      currentCancelChecker.compareAndSet(cancelChecker, null)
    }
  }

  companion object {
    const val DIAGNOSTIC_SOURCE = "kotlin"
    private val log = LoggerFactory.getLogger(KotlinDiagnosticProvider::class.java)
  }
}
