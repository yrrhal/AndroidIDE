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

import com.itsaky.androidide.lsp.kotlin.compiler.KotlinAnalysisResult
import com.itsaky.androidide.lsp.kotlin.compiler.KotlinCompilerService
import com.itsaky.androidide.lsp.kotlin.utils.PositionUtils
import com.itsaky.androidide.lsp.models.DefinitionParams
import com.itsaky.androidide.lsp.models.DefinitionResult
import com.itsaky.androidide.models.Location
import com.itsaky.androidide.progress.ICancelChecker
import com.itsaky.androidide.projects.FileManager
import org.jetbrains.kotlin.com.intellij.psi.PsiElement
import org.jetbrains.kotlin.com.intellij.psi.PsiNamedElement
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.descriptors.DeclarationDescriptor
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.DescriptorToSourceUtils
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.concurrent.CancellationException

/**
 * Resolves go-to-definition targets for symbols in Kotlin files.
 */
class KotlinDefinitionProvider(
  private val compiler: KotlinCompilerService,
  private val cancelChecker: ICancelChecker
) {

  fun findDefinition(params: DefinitionParams): DefinitionResult {
    return try {
      cancelChecker.abortIfCancelled()
      val content = FileManager.getDocumentContents(params.file)
      val analysis = compiler.analyzeFile(params.file, content, cancelChecker)
      cancelChecker.abortIfCancelled()

      val offset = PositionUtils.positionToOffset(content, params.position)
      val element = findTargetElementAtOffset(analysis.ktFile, offset)
        ?: return DefinitionResult(emptyList())

      val locations = mutableListOf<Location>()

      // 1. Try semantic resolution via BindingContext
      val refExpr = PsiTreeUtil.getParentOfType(element, KtReferenceExpression::class.java, false)
      if (refExpr != null && analysis.isSemanticAnalysisAvailable) {
        val descriptor = analysis.bindingContext[BindingContext.REFERENCE_TARGET, refExpr]
        if (descriptor != null) {
          addDescriptorLocation(descriptor, analysis, locations)
        }
        if (locations.isEmpty()) {
          val candidates = analysis.bindingContext[BindingContext.AMBIGUOUS_REFERENCE_TARGET, refExpr]
          candidates?.forEach { candidate ->
            addDescriptorLocation(candidate, analysis, locations)
          }
        }
      }

      // 2. If cursor is already on a declaration, return its own location
      if (locations.isEmpty()) {
        val declaration = PsiTreeUtil.getParentOfType(element, KtNamedDeclaration::class.java, false)
        if (declaration != null && declaration.nameIdentifier == element) {
          toLocation(declaration, analysis)?.let { locations.add(it) }
        }
      }

      // 3. PSI fallback for pre-sync / unresolved references within module Kotlin files
      if (locations.isEmpty() && refExpr != null) {
        val targetName = (refExpr as? KtSimpleNameExpression)?.getReferencedName() ?: refExpr.text
        if (targetName.isNotEmpty()) {
          findDeclarationsByName(targetName, analysis, locations)
        }
      }

      DefinitionResult(locations.distinct())
    } catch (_: CancellationException) {
      DefinitionResult(emptyList())
    } catch (e: Throwable) {
      log.warn("Failed to find Kotlin definition", e)
      DefinitionResult(emptyList())
    }
  }

  private fun addDescriptorLocation(
    descriptor: DeclarationDescriptor,
    analysis: KotlinAnalysisResult,
    out: MutableList<Location>
  ) {
    val targetPsi = DescriptorToSourceUtils.descriptorToDeclaration(descriptor) ?: return
    toLocation(targetPsi, analysis)?.let { out.add(it) }
  }

  private fun findDeclarationsByName(
    name: String,
    analysis: KotlinAnalysisResult,
    out: MutableList<Location>
  ) {
    for ((path, ktFile) in analysis.allKtFiles) {
      cancelChecker.abortIfCancelled()
      val declarations = PsiTreeUtil.findChildrenOfType(ktFile, KtNamedDeclaration::class.java)
      for (decl in declarations) {
        if (decl.name == name) {
          val textRange = decl.nameIdentifier?.textRange ?: decl.textRange ?: continue
          val fileText = ktFile.text
          out.add(Location(path, PositionUtils.textRangeToRange(fileText, textRange)))
        }
      }
    }
  }

  companion object {
    private val log = LoggerFactory.getLogger(KotlinDefinitionProvider::class.java)

    internal fun findTargetElementAtOffset(ktFile: KtFile, offset: Int): PsiElement? {
      val direct = ktFile.findElementAt(offset)
      if (direct != null && direct.text.isNotBlank() && isIdentifierChar(direct.text[0])) {
        return direct
      }
      if (offset > 0) {
        val prev = ktFile.findElementAt(offset - 1)
        if (prev != null && prev.text.isNotBlank()) {
          return prev
        }
      }
      return direct
    }

    private fun isIdentifierChar(c: Char): Boolean {
      return c.isLetterOrDigit() || c == '_'
    }

    internal fun toLocation(element: PsiElement, analysis: KotlinAnalysisResult): Location? {
      val containingFile = element.containingFile as? KtFile ?: return null
      val path: Path = analysis.allKtFiles.entries
        .firstOrNull { it.value === containingFile || it.value.name == containingFile.name }
        ?.key ?: return null

      val textRange = when (element) {
        is KtNamedDeclaration -> element.nameIdentifier?.textRange ?: element.textRange
        is PsiNamedElement -> element.textRange
        else -> element.textRange
      } ?: return null

      val fileText = containingFile.text
      return Location(path, PositionUtils.textRangeToRange(fileText, textRange))
    }
  }
}
