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
import com.itsaky.androidide.lsp.models.ReferenceParams
import com.itsaky.androidide.lsp.models.ReferenceResult
import com.itsaky.androidide.models.Location
import com.itsaky.androidide.progress.ICancelChecker
import com.itsaky.androidide.projects.FileManager
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.descriptors.DeclarationDescriptor
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.DescriptorToSourceUtils
import org.slf4j.LoggerFactory
import java.util.concurrent.CancellationException

/**
 * Finds references to a Kotlin symbol across the current file and module Kotlin sources.
 */
class KotlinReferenceProvider(
  private val compiler: KotlinCompilerService,
  private val cancelChecker: ICancelChecker
) {

  fun findReferences(params: ReferenceParams): ReferenceResult {
    return try {
      cancelChecker.abortIfCancelled()
      val content = FileManager.getDocumentContents(params.file)
      val analysis = compiler.analyzeFile(params.file, content, cancelChecker)
      cancelChecker.abortIfCancelled()

      val offset = PositionUtils.positionToOffset(content, params.position)
      val element = KotlinDefinitionProvider.findTargetElementAtOffset(analysis.ktFile, offset)
        ?: return ReferenceResult(emptyList())

      var targetDescriptor: DeclarationDescriptor? = null
      var targetDeclaration: KtNamedDeclaration? = null
      var targetName: String? = null

      val refExpr = PsiTreeUtil.getParentOfType(element, KtReferenceExpression::class.java, false)
      if (refExpr != null) {
        targetName = (refExpr as? KtSimpleNameExpression)?.getReferencedName() ?: refExpr.text
        if (analysis.isSemanticAnalysisAvailable) {
          targetDescriptor = analysis.bindingContext[BindingContext.REFERENCE_TARGET, refExpr]
          if (targetDescriptor != null) {
            targetDeclaration = DescriptorToSourceUtils.descriptorToDeclaration(targetDescriptor) as? KtNamedDeclaration
          }
        }
      } else {
        val decl = PsiTreeUtil.getParentOfType(element, KtNamedDeclaration::class.java, false)
        if (decl != null) {
          targetDeclaration = decl
          targetName = decl.name
          if (analysis.isSemanticAnalysisAvailable) {
            targetDescriptor = analysis.bindingContext[BindingContext.DECLARATION_TO_DESCRIPTOR, decl]
          }
        }
      }

      if (targetName.isNullOrEmpty() && targetDescriptor == null) {
        return ReferenceResult(emptyList())
      }

      val locations = mutableListOf<Location>()

      if (params.includeDeclaration && targetDeclaration != null) {
        KotlinDefinitionProvider.toLocation(targetDeclaration, analysis)?.let { locations.add(it) }
      }

      for ((path, ktFile) in analysis.allKtFiles) {
        cancelChecker.abortIfCancelled()
        val fileText = ktFile.text
        val references = PsiTreeUtil.findChildrenOfType(ktFile, KtNameReferenceExpression::class.java)
        for (ref in references) {
          cancelChecker.abortIfCancelled()
          val matches = if (targetDescriptor != null && analysis.isSemanticAnalysisAvailable) {
            val resolved = analysis.bindingContext[BindingContext.REFERENCE_TARGET, ref]
            resolved != null && descriptorsMatch(resolved, targetDescriptor)
          } else {
            ref.getReferencedName() == targetName
          }

          if (matches) {
            val textRange = ref.textRange ?: continue
            locations.add(Location(path, PositionUtils.textRangeToRange(fileText, textRange)))
          }
        }
      }

      ReferenceResult(locations.distinct())
    } catch (_: CancellationException) {
      ReferenceResult(emptyList())
    } catch (e: Throwable) {
      log.warn("Failed to find Kotlin references", e)
      ReferenceResult(emptyList())
    }
  }

  private fun descriptorsMatch(a: DeclarationDescriptor, b: DeclarationDescriptor): Boolean {
    if (a == b || a.original == b.original) {
      return true
    }
    val declA = DescriptorToSourceUtils.descriptorToDeclaration(a)
    val declB = DescriptorToSourceUtils.descriptorToDeclaration(b)
    return declA != null && declA === declB
  }

  companion object {
    private val log = LoggerFactory.getLogger(KotlinReferenceProvider::class.java)
  }
}
