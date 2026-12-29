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

import com.itsaky.androidide.lsp.api.IServerSettings
import com.itsaky.androidide.lsp.kotlin.compiler.KotlinAnalysisResult
import com.itsaky.androidide.lsp.kotlin.compiler.KotlinCompilerService
import com.itsaky.androidide.lsp.kotlin.utils.PositionUtils
import com.itsaky.androidide.lsp.models.ClassCompletionData
import com.itsaky.androidide.lsp.models.CompletionItem
import com.itsaky.androidide.lsp.models.CompletionItemKind
import com.itsaky.androidide.lsp.models.CompletionParams
import com.itsaky.androidide.lsp.models.CompletionResult
import com.itsaky.androidide.lsp.models.InsertTextFormat
import com.itsaky.androidide.lsp.models.MatchLevel
import com.itsaky.androidide.lsp.models.TextEdit
import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.progress.ICancelChecker
import com.itsaky.androidide.projects.FileManager
import com.itsaky.androidide.utils.DocumentUtils
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.descriptors.ClassDescriptor
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DeclarationDescriptor
import org.jetbrains.kotlin.descriptors.FunctionDescriptor
import org.jetbrains.kotlin.descriptors.PropertyDescriptor
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtReferenceExpression
import org.jetbrains.kotlin.psi.KtSafeQualifiedExpression
import org.jetbrains.kotlin.renderer.DescriptorRenderer
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.scopes.DescriptorKindFilter
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.concurrent.CancellationException

/**
 * Provides type-aware member completion, in-scope symbol completion, keyword completion,
 * Kotlin DSL hints, and classpath auto-import completion for `.kt` and `.kts` files.
 */
class KotlinCompletionProvider {

  fun canComplete(file: Path?): Boolean {
    return DocumentUtils.isKotlinFile(file)
  }

  fun complete(
    compiler: KotlinCompilerService,
    settings: IServerSettings,
    params: CompletionParams
  ): CompletionResult {
    val cancelChecker = params.cancelChecker
    return try {
      cancelChecker.abortIfCancelled()
      val content = params.content?.toString() ?: FileManager.getDocumentContents(params.file)
      val offset = PositionUtils.positionToOffset(content, params.position)
      val prefix = params.prefix ?: extractPrefix(content, offset)
      val prefixStart = (offset - prefix.length).coerceAtLeast(0)
      val isMemberAccess = prefixStart > 0 && content[prefixStart - 1] == '.'

      val items = LinkedHashMap<String, CompletionItem>()

      if (isMemberAccess) {
        completeMemberAccess(compiler, params.file, content, prefixStart, offset, prefix, cancelChecker, items)
      } else {
        completeIdentifier(compiler, params.file, content, offset, prefix, cancelChecker, items)
      }

      if (items.isEmpty()) {
        CompletionResult.EMPTY
      } else {
        CompletionResult(items.values)
      }
    } catch (_: CancellationException) {
      CompletionResult.EMPTY
    } catch (e: Throwable) {
      log.warn("Failed to compute Kotlin completions", e)
      CompletionResult.EMPTY
    }
  }

  private fun completeMemberAccess(
    compiler: KotlinCompilerService,
    file: Path,
    content: String,
    prefixStart: Int,
    offset: Int,
    prefix: String,
    cancelChecker: ICancelChecker,
    out: MutableMap<String, CompletionItem>
  ) {
    // Insert a dummy identifier right after '.' so Kotlin parses a valid dot-qualified expression
    val patched = StringBuilder(content.length + COMPLETION_DUMMY.length)
      .append(content, 0, prefixStart)
      .append(COMPLETION_DUMMY)
      .append(content, offset, content.length)
      .toString()

    val analysis = compiler.analyzeFile(file, patched, cancelChecker)
    cancelChecker.abortIfCancelled()

    val dummyLeaf = analysis.ktFile.findElementAt(prefixStart)
    val dotExpr = PsiTreeUtil.getParentOfType(dummyLeaf, KtDotQualifiedExpression::class.java, false)
    val safeExpr = PsiTreeUtil.getParentOfType(dummyLeaf, KtSafeQualifiedExpression::class.java, false)
    val receiver = dotExpr?.receiverExpression ?: safeExpr?.receiverExpression ?: return

    var resolvedAny = false

    if (analysis.isSemanticAnalysisAvailable) {
      // 1. Instance receiver type
      val receiverType = analysis.bindingContext[BindingContext.EXPRESSION_TYPE_INFO, receiver]?.type
      if (receiverType != null) {
        val descriptors = receiverType.memberScope.getContributedDescriptors(DescriptorKindFilter.ALL) { true }
        for (desc in descriptors) {
          cancelChecker.abortIfCancelled()
          if (addDescriptorCompletion(desc, prefix, out)) {
            resolvedAny = true
          }
        }
      }

      // 2. Class / companion / object receiver (e.g. String. or MyClass.)
      if (!resolvedAny && receiver is KtReferenceExpression) {
        val target = analysis.bindingContext[BindingContext.REFERENCE_TARGET, receiver]
        if (target is ClassDescriptor) {
          val scopes = listOfNotNull(
            target.staticScope,
            target.unsubstitutedMemberScope,
            target.companionObjectDescriptor?.unsubstitutedMemberScope
          )
          for (scope in scopes) {
            for (desc in scope.getContributedDescriptors(DescriptorKindFilter.ALL) { true }) {
              cancelChecker.abortIfCancelled()
              if (addDescriptorCompletion(desc, prefix, out)) {
                resolvedAny = true
              }
            }
          }
        }
      }
    }

    // 3. PSI fallback for receiver declared in module files
    if (!resolvedAny) {
      val receiverText = receiver.text.trim()
      findPsiClassMembers(receiverText, analysis, prefix, cancelChecker, out)
    }
  }

  private fun completeIdentifier(
    compiler: KotlinCompilerService,
    file: Path,
    content: String,
    offset: Int,
    prefix: String,
    cancelChecker: ICancelChecker,
    out: MutableMap<String, CompletionItem>
  ) {
    val analysis = compiler.analyzeFile(file, content, cancelChecker)
    cancelChecker.abortIfCancelled()

    val currentPackage = analysis.ktFile.packageFqName.asString()
    val existingImports = analysis.ktFile.importDirectives
      .mapNotNull { it.importPath?.pathStr }
      .toSet()

    // 1. Local variables, parameters, class members, and top-level declarations in module files
    collectPsiDeclarationsInScope(analysis, offset, prefix, cancelChecker, out)

    // 2. Module source classes (Kotlin & Java) and compile classpath classes with auto-import edits
    val module = compiler.module
    if (module != null && prefix.isNotEmpty()) {
      // Kotlin source classes in module
      for (node in module.compileKotlinSourceClasses.allSources()) {
        cancelChecker.abortIfCancelled()
        addClassCompletion(
          simpleName = node.name,
          fqName = node.qualifiedName.removePrefix("."),
          packageName = node.packageName,
          currentPackage = currentPackage,
          existingImports = existingImports,
          ktFile = analysis.ktFile,
          content = content,
          prefix = prefix,
          out = out
        )
      }

      // Java source classes in module
      for (node in module.compileJavaSourceClasses.allSources()) {
        cancelChecker.abortIfCancelled()
        addClassCompletion(
          simpleName = node.name,
          fqName = node.qualifiedName.removePrefix("."),
          packageName = node.packageName,
          currentPackage = currentPackage,
          existingImports = existingImports,
          ktFile = analysis.ktFile,
          content = content,
          prefix = prefix,
          out = out
        )
      }

      // Compile classpath classes (dependencies + Android SDK)
      if (prefix.length >= 2) {
        for (node in module.compileClasspathClasses.allClassNodes()) {
          cancelChecker.abortIfCancelled()
          val fqName = node.qualifiedName
          val simpleName = node.name
          val pkg = fqName.substringBeforeLast('.', "")
          addClassCompletion(
            simpleName = simpleName,
            fqName = fqName,
            packageName = pkg,
            currentPackage = currentPackage,
            existingImports = existingImports,
            ktFile = analysis.ktFile,
            content = content,
            prefix = prefix,
            out = out
          )
        }
      }
    }

    // 3. Kotlin DSL blocks for .kts files (e.g. build.gradle.kts)
    if (DocumentUtils.isKotlinScriptFile(file)) {
      for (dslSymbol in GRADLE_KTS_SYMBOLS) {
        val match = matchLevel(dslSymbol, prefix)
        if (match != MatchLevel.NO_MATCH) {
          out.putIfAbsent(
            "dsl:$dslSymbol",
            CompletionItem(
              ideLabel = dslSymbol,
              detail = "Gradle Kotlin DSL",
              insertText = dslSymbol,
              insertTextFormat = InsertTextFormat.PLAIN_TEXT,
              sortText = "2_$dslSymbol",
              command = null,
              completionKind = CompletionItemKind.FUNCTION,
              matchLevel = match,
              additionalTextEdits = emptyList(),
              data = null
            )
          )
        }
      }
    }

    // 4. Kotlin keywords
    for (kw in KOTLIN_KEYWORDS) {
      val match = matchLevel(kw, prefix)
      if (match != MatchLevel.NO_MATCH) {
        out.putIfAbsent(
          "kw:$kw",
          CompletionItem(
            ideLabel = kw,
            detail = "keyword",
            insertText = kw,
            insertTextFormat = InsertTextFormat.PLAIN_TEXT,
            sortText = "3_$kw",
            command = null,
            completionKind = CompletionItemKind.KEYWORD,
            matchLevel = match,
            additionalTextEdits = emptyList(),
            data = null
          )
        )
      }
    }
  }

  private fun collectPsiDeclarationsInScope(
    analysis: KotlinAnalysisResult,
    offset: Int,
    prefix: String,
    cancelChecker: ICancelChecker,
    out: MutableMap<String, CompletionItem>
  ) {
    // Current file: parameters, locals before offset, class members, top-level declarations
    val declarations = PsiTreeUtil.findChildrenOfType(analysis.ktFile, KtNamedDeclaration::class.java)
    for (decl in declarations) {
      cancelChecker.abortIfCancelled()
      val name = decl.name ?: continue
      if (name == COMPLETION_DUMMY) continue

      // Skip local properties declared after the cursor inside the same function
      if (decl is KtProperty && decl.isLocal && decl.textRange.startOffset > offset) {
        continue
      }

      val match = matchLevel(name, prefix)
      if (match == MatchLevel.NO_MATCH) continue

      val (kind, detail, insertText) = when (decl) {
        is KtNamedFunction -> {
          val params = decl.valueParameters.joinToString(", ") { "${it.name}: ${it.typeReference?.text ?: "Any"}" }
          val ret = decl.typeReference?.text ?: "Unit"
          val suffix = if (decl.valueParameters.isEmpty()) "()" else "("
          Triple(CompletionItemKind.FUNCTION, "($params): $ret", "$name$suffix")
        }
        is KtProperty -> Triple(CompletionItemKind.PROPERTY, decl.typeReference?.text ?: "val", name)
        is KtParameter -> Triple(CompletionItemKind.VARIABLE, decl.typeReference?.text ?: "param", name)
        is KtClassOrObject -> Triple(CompletionItemKind.CLASS, analysis.ktFile.packageFqName.asString(), name)
        else -> Triple(CompletionItemKind.VARIABLE, "", name)
      }

      out.putIfAbsent(
        "local:$kind:$name",
        CompletionItem(
          ideLabel = name,
          detail = detail,
          insertText = insertText,
          insertTextFormat = InsertTextFormat.PLAIN_TEXT,
          sortText = "0_$name",
          command = null,
          completionKind = kind,
          matchLevel = match,
          additionalTextEdits = emptyList(),
          data = null
        )
      )
    }

    // Sibling module Kotlin files: top-level classes, functions, properties
    for ((_, ktFile) in analysis.allKtFiles) {
      if (ktFile === analysis.ktFile) continue
      cancelChecker.abortIfCancelled()
      val pkg = ktFile.packageFqName.asString()
      for (decl in ktFile.declarations) {
        if (decl !is KtNamedDeclaration) continue
        val name = decl.name ?: continue
        val match = matchLevel(name, prefix)
        if (match == MatchLevel.NO_MATCH) continue

        val kind = when (decl) {
          is KtNamedFunction -> CompletionItemKind.FUNCTION
          is KtProperty -> CompletionItemKind.PROPERTY
          is KtClassOrObject -> CompletionItemKind.CLASS
          else -> CompletionItemKind.VARIABLE
        }

        out.putIfAbsent(
          "module:$kind:$pkg.$name",
          CompletionItem(
            ideLabel = name,
            detail = pkg,
            insertText = name,
            insertTextFormat = InsertTextFormat.PLAIN_TEXT,
            sortText = "1_$name",
            command = null,
            completionKind = kind,
            matchLevel = match,
            additionalTextEdits = emptyList(),
            data = if (decl is KtClassOrObject && pkg.isNotEmpty()) ClassCompletionData("$pkg.$name") else null
          )
        )
      }
    }
  }

  private fun addDescriptorCompletion(
    descriptor: DeclarationDescriptor,
    prefix: String,
    out: MutableMap<String, CompletionItem>
  ): Boolean {
    val name = descriptor.name.asString()
    if (descriptor.name.isSpecial || name.startsWith("<")) {
      return false
    }

    val match = matchLevel(name, prefix)
    if (match == MatchLevel.NO_MATCH) {
      return false
    }

    val item = when (descriptor) {
      is FunctionDescriptor -> {
        val params = descriptor.valueParameters.joinToString(", ") {
          "${it.name.asString()}: ${DescriptorRenderer.SHORT_NAMES_IN_TYPES.renderType(it.type)}"
        }
        val ret = descriptor.returnType?.let {
          DescriptorRenderer.SHORT_NAMES_IN_TYPES.renderType(it)
        } ?: "Unit"
        val insert = if (descriptor.valueParameters.isEmpty()) "$name()" else "$name("
        CompletionItem(
          ideLabel = name,
          detail = "($params): $ret",
          insertText = insert,
          insertTextFormat = InsertTextFormat.PLAIN_TEXT,
          sortText = "0_$name",
          command = null,
          completionKind = CompletionItemKind.METHOD,
          matchLevel = match,
          additionalTextEdits = emptyList(),
          data = null
        )
      }
      is PropertyDescriptor -> {
        val type = DescriptorRenderer.SHORT_NAMES_IN_TYPES.renderType(descriptor.type)
        CompletionItem(
          ideLabel = name,
          detail = type,
          insertText = name,
          insertTextFormat = InsertTextFormat.PLAIN_TEXT,
          sortText = "0_$name",
          command = null,
          completionKind = CompletionItemKind.PROPERTY,
          matchLevel = match,
          additionalTextEdits = emptyList(),
          data = null
        )
      }
      is ClassDescriptor -> {
        val kind = when (descriptor.kind) {
          ClassKind.INTERFACE -> CompletionItemKind.INTERFACE
          ClassKind.ENUM_CLASS, ClassKind.ENUM_ENTRY -> CompletionItemKind.ENUM
          ClassKind.ANNOTATION_CLASS -> CompletionItemKind.ANNOTATION_TYPE
          else -> CompletionItemKind.CLASS
        }
        CompletionItem(
          ideLabel = name,
          detail = descriptor.containingDeclaration.name.asString(),
          insertText = name,
          insertTextFormat = InsertTextFormat.PLAIN_TEXT,
          sortText = "1_$name",
          command = null,
          completionKind = kind,
          matchLevel = match,
          additionalTextEdits = emptyList(),
          data = null
        )
      }
      else -> return false
    }

    val key = "${item.completionKind}:${item.ideLabel}:${item.detail}"
    out.putIfAbsent(key, item)
    return true
  }

  private fun findPsiClassMembers(
    receiverName: String,
    analysis: KotlinAnalysisResult,
    prefix: String,
    cancelChecker: ICancelChecker,
    out: MutableMap<String, CompletionItem>
  ) {
    for ((_, ktFile) in analysis.allKtFiles) {
      cancelChecker.abortIfCancelled()
      val classes = PsiTreeUtil.findChildrenOfType(ktFile, KtClassOrObject::class.java)
      for (cls in classes) {
        if (cls.name != receiverName) continue
        for (decl in cls.declarations) {
          if (decl !is KtNamedDeclaration) continue
          val name = decl.name ?: continue
          val match = matchLevel(name, prefix)
          if (match == MatchLevel.NO_MATCH) continue

          val kind = when (decl) {
            is KtNamedFunction -> CompletionItemKind.METHOD
            is KtProperty -> CompletionItemKind.PROPERTY
            else -> CompletionItemKind.CLASS
          }

          out.putIfAbsent(
            "psi:$kind:$name",
            CompletionItem(
              ideLabel = name,
              detail = cls.name ?: "",
              insertText = name,
              insertTextFormat = InsertTextFormat.PLAIN_TEXT,
              sortText = "0_$name",
              command = null,
              completionKind = kind,
              matchLevel = match,
              additionalTextEdits = emptyList(),
              data = null
            )
          )
        }
      }
    }
  }

  private fun addClassCompletion(
    simpleName: String,
    fqName: String,
    packageName: String,
    currentPackage: String,
    existingImports: Set<String>,
    ktFile: KtFile,
    content: String,
    prefix: String,
    out: MutableMap<String, CompletionItem>
  ) {
    if (simpleName.isEmpty() || simpleName.contains('$')) return
    val match = matchLevel(simpleName, prefix)
    if (match == MatchLevel.NO_MATCH) return

    val additionalEdits = if (
      packageName.isNotEmpty() &&
      packageName != currentPackage &&
      packageName != "kotlin" &&
      packageName != "java.lang" &&
      !existingImports.contains(fqName) &&
      !existingImports.contains("$packageName.*")
    ) {
      listOf(createImportTextEdit(ktFile, content, fqName))
    } else {
      emptyList()
    }

    out.putIfAbsent(
      "class:$fqName",
      CompletionItem(
        ideLabel = simpleName,
        detail = packageName,
        insertText = simpleName,
        insertTextFormat = InsertTextFormat.PLAIN_TEXT,
        sortText = "1_$simpleName",
        command = null,
        completionKind = CompletionItemKind.CLASS,
        matchLevel = match,
        additionalTextEdits = additionalEdits,
        data = ClassCompletionData(fqName)
      )
    )
  }

  private fun createImportTextEdit(ktFile: KtFile, content: String, fqName: String): TextEdit {
    val lastImport = ktFile.importDirectives.lastOrNull()
    val pkgDirective = ktFile.packageDirective

    val insertOffset = when {
      lastImport != null -> lastImport.textRange.endOffset
      pkgDirective != null && pkgDirective.text.isNotBlank() -> pkgDirective.textRange.endOffset
      else -> 0
    }

    val pos = PositionUtils.offsetToPosition(content, insertOffset)
    val prefixNewline = if (insertOffset > 0) "\n" else ""
    val suffixNewline = if (insertOffset == 0) "\n" else ""
    val importLine = "${prefixNewline}import $fqName$suffixNewline"
    return TextEdit(Range(pos, pos), importLine)
  }

  private fun matchLevel(candidate: String, prefix: String): MatchLevel {
    if (prefix.isEmpty()) {
      return MatchLevel.CASE_SENSITIVE_PREFIX
    }
    return CompletionItem.matchLevel(candidate, prefix)
  }

  private fun extractPrefix(content: String, offset: Int): String {
    var start = offset.coerceIn(0, content.length)
    while (start > 0 && isIdentifierPart(content[start - 1])) {
      start--
    }
    return content.substring(start, offset.coerceIn(start, content.length))
  }

  private fun isIdentifierPart(c: Char): Boolean {
    return c.isLetterOrDigit() || c == '_'
  }

  companion object {
    private const val COMPLETION_DUMMY = "AndroidIdeCompletionRulezzz"
    private val log = LoggerFactory.getLogger(KotlinCompletionProvider::class.java)

    private val KOTLIN_KEYWORDS = listOf(
      "abstract", "actual", "annotation", "as", "break", "by", "catch", "class",
      "companion", "const", "constructor", "continue", "crossinline", "data", "do",
      "else", "enum", "expect", "external", "false", "final", "finally", "for",
      "fun", "if", "import", "in", "infix", "init", "inline", "inner", "interface",
      "internal", "is", "lateinit", "noinline", "null", "object", "open", "operator",
      "out", "override", "package", "private", "protected", "public", "reified",
      "return", "sealed", "super", "suspend", "tailrec", "this", "throw", "true",
      "try", "typealias", "typeof", "val", "var", "vararg", "when", "while"
    )

    private val GRADLE_KTS_SYMBOLS = listOf(
      "plugins", "android", "dependencies", "implementation", "api", "compileOnly",
      "runtimeOnly", "testImplementation", "androidTestImplementation", "debugImplementation",
      "kapt", "ksp", "compileSdk", "minSdk", "targetSdk", "namespace", "defaultConfig",
      "buildTypes", "release", "debug", "buildFeatures", "compose", "viewBinding",
      "composeOptions", "compileOptions", "kotlinOptions", "packaging", "repositories",
      "google", "mavenCentral", "project", "libs"
    )
  }
}
