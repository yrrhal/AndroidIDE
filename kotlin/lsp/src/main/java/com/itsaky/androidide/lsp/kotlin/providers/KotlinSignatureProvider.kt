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
import com.itsaky.androidide.lsp.models.MarkupContent
import com.itsaky.androidide.lsp.models.MarkupKind
import com.itsaky.androidide.lsp.models.ParameterInformation
import com.itsaky.androidide.lsp.models.SignatureHelp
import com.itsaky.androidide.lsp.models.SignatureHelpParams
import com.itsaky.androidide.lsp.models.SignatureInformation
import com.itsaky.androidide.progress.ICancelChecker
import com.itsaky.androidide.projects.FileManager
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.descriptors.ClassDescriptor
import org.jetbrains.kotlin.descriptors.FunctionDescriptor
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.renderer.DescriptorRenderer
import org.jetbrains.kotlin.resolve.BindingContext
import org.slf4j.LoggerFactory
import java.util.concurrent.CancellationException

/**
 * Provides signature help (callable parameter hints and active parameter index) for Kotlin call sites.
 */
class KotlinSignatureProvider(
  private val compiler: KotlinCompilerService,
  private val cancelChecker: ICancelChecker
) {

  fun signatureHelp(params: SignatureHelpParams): SignatureHelp {
    return try {
      cancelChecker.abortIfCancelled()
      val content = FileManager.getDocumentContents(params.file)
      val analysis = compiler.analyzeFile(params.file, content, cancelChecker)
      cancelChecker.abortIfCancelled()

      val offset = PositionUtils.positionToOffset(content, params.position)
      val callExpr = findEnclosingCallExpression(analysis.ktFile, offset)
        ?: return EMPTY_SIGNATURE_HELP

      val argList = callExpr.valueArgumentList
      val activeParameter = if (argList != null) {
        computeActiveParameter(content, argList, offset)
      } else {
        0
      }

      val signatures = mutableListOf<SignatureInformation>()

      // 1. Try semantic call resolution via BindingContext
      val calleeExpr = callExpr.calleeExpression
      if (calleeExpr != null && analysis.isSemanticAnalysisAvailable) {
        val call = analysis.bindingContext[BindingContext.CALL, calleeExpr]
        val resolvedCall = if (call != null) {
          analysis.bindingContext[BindingContext.RESOLVED_CALL, call]
        } else {
          null
        }

        val descriptor = resolvedCall?.resultingDescriptor
          ?: if (calleeExpr is KtReferenceExpression) {
            analysis.bindingContext[BindingContext.REFERENCE_TARGET, calleeExpr]
          } else {
            null
          }

        when (descriptor) {
          is FunctionDescriptor -> signatures.add(formatFunctionDescriptor(descriptor))
          is ClassDescriptor -> {
            descriptor.constructors.forEach { ctor ->
              signatures.add(formatFunctionDescriptor(ctor))
            }
          }
        }

        if (signatures.isEmpty() && calleeExpr is KtReferenceExpression) {
          val candidates = analysis.bindingContext[BindingContext.AMBIGUOUS_REFERENCE_TARGET, calleeExpr]
          candidates?.filterIsInstance<FunctionDescriptor>()?.forEach { fn ->
            signatures.add(formatFunctionDescriptor(fn))
          }
        }
      }

      // 2. PSI fallback for local/module functions and constructors
      if (signatures.isEmpty() && calleeExpr != null) {
        val calleeName = calleeExpr.text
        findPsiSignatures(calleeName, analysis, signatures)
      }

      if (signatures.isEmpty()) {
        return EMPTY_SIGNATURE_HELP
      }

      val clampedParam = activeParameter.coerceAtLeast(0)
      SignatureHelp(signatures.distinctBy { it.label }, activeSignature = 0, activeParameter = clampedParam)
    } catch (_: CancellationException) {
      EMPTY_SIGNATURE_HELP
    } catch (e: Throwable) {
      log.warn("Failed to compute Kotlin signature help", e)
      EMPTY_SIGNATURE_HELP
    }
  }

  private fun findEnclosingCallExpression(ktFile: org.jetbrains.kotlin.psi.KtFile, offset: Int): KtCallExpression? {
    val leaf = ktFile.findElementAt(offset)
      ?: if (offset > 0) ktFile.findElementAt(offset - 1) else null
      ?: return null

    var current = PsiTreeUtil.getParentOfType(leaf, KtCallExpression::class.java, false)
    while (current != null) {
      val argList = current.valueArgumentList
      if (argList != null) {
        val range = argList.textRange
        if (offset >= range.startOffset && offset <= range.endOffset) {
          return current
        }
      }
      current = PsiTreeUtil.getParentOfType(current.parent, KtCallExpression::class.java, false)
    }
    return null
  }

  private fun computeActiveParameter(content: String, argList: KtValueArgumentList, offset: Int): Int {
    val start = (argList.textRange.startOffset + 1).coerceAtMost(content.length)
    val end = offset.coerceIn(start, content.length)
    var commas = 0
    var depth = 0
    var inString = false
    var i = start
    while (i < end) {
      val c = content[i]
      if (c == '"' && (i == 0 || content[i - 1] != '\\')) {
        inString = !inString
      } else if (!inString) {
        when (c) {
          '(', '[', '{', '<' -> depth++
          ')', ']', '}', '>' -> if (depth > 0) depth--
          ',' -> if (depth == 0) commas++
        }
      }
      i++
    }
    return commas
  }

  private fun formatFunctionDescriptor(descriptor: FunctionDescriptor): SignatureInformation {
    val params = descriptor.valueParameters.map { param ->
      val typeStr = DescriptorRenderer.SHORT_NAMES_IN_TYPES.renderType(param.type)
      val defaultSuffix = if (param.declaresDefaultValue()) " = ..." else ""
      val paramLabel = "${param.name.asString()}: $typeStr$defaultSuffix"
      ParameterInformation(paramLabel, MarkupContent("", MarkupKind.PLAIN))
    }

    val returnTypeStr = descriptor.returnType?.let {
      DescriptorRenderer.SHORT_NAMES_IN_TYPES.renderType(it)
    } ?: "Unit"

    val name = if (descriptor.name.isSpecial) {
      descriptor.containingDeclaration.name.asString()
    } else {
      descriptor.name.asString()
    }

    val label = "$name(${params.joinToString(", ") { it.label }}): $returnTypeStr"
    return SignatureInformation(label, MarkupContent("", MarkupKind.PLAIN), params)
  }

  private fun findPsiSignatures(
    calleeName: String,
    analysis: KotlinAnalysisResult,
    out: MutableList<SignatureInformation>
  ) {
    for ((_, ktFile) in analysis.allKtFiles) {
      cancelChecker.abortIfCancelled()
      val functions = PsiTreeUtil.findChildrenOfType(ktFile, KtNamedFunction::class.java)
      for (fn in functions) {
        if (fn.name == calleeName) {
          val params = fn.valueParameters.map { p ->
            val pLabel = "${p.name ?: "_"}: ${p.typeReference?.text ?: "Any"}"
            ParameterInformation(pLabel, MarkupContent("", MarkupKind.PLAIN))
          }
          val ret = fn.typeReference?.text ?: "Unit"
          val label = "$calleeName(${params.joinToString(", ") { it.label }}): $ret"
          out.add(SignatureInformation(label, MarkupContent("", MarkupKind.PLAIN), params))
        }
      }

      val classes = PsiTreeUtil.findChildrenOfType(ktFile, KtClass::class.java)
      for (cls in classes) {
        if (cls.name == calleeName) {
          val params = cls.primaryConstructorParameters.map { p ->
            val pLabel = "${p.name ?: "_"}: ${p.typeReference?.text ?: "Any"}"
            ParameterInformation(pLabel, MarkupContent("", MarkupKind.PLAIN))
          }
          val label = "$calleeName(${params.joinToString(", ") { it.label }})"
          out.add(SignatureInformation(label, MarkupContent("", MarkupKind.PLAIN), params))
        }
      }
    }
  }

  companion object {
    val EMPTY_SIGNATURE_HELP = SignatureHelp(emptyList(), -1, -1)
    private val log = LoggerFactory.getLogger(KotlinSignatureProvider::class.java)
  }
}
