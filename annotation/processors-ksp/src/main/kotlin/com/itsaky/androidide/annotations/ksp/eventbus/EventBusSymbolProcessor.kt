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

package com.itsaky.androidide.annotations.ksp.eventbus

import com.google.devtools.ksp.KspExperimental
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeAlias
import com.google.devtools.ksp.symbol.KSTypeParameter
import com.google.devtools.ksp.symbol.KSValueParameter
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Visibility
import com.google.devtools.ksp.validate
import java.io.BufferedWriter
import java.io.IOException
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

/**
 * KSP [SymbolProcessor] that generates EventBus `SubscriberInfoIndex` classes from `@Subscribe`
 * annotations, preserving the visibility checks, generic upper-bound resolution, and reflection
 * fallback behavior of the legacy EventBus annotation processor.
 */
class EventBusSymbolProcessor(
  private val codeGenerator: CodeGenerator,
  private val logger: KSPLogger,
  private val options: Map<String, String>,
) : SymbolProcessor {

  companion object {
    const val OPTION_EVENT_BUS_INDEX = "eventBusIndex"
    const val OPTION_VERBOSE = "verbose"
    const val SUBSCRIBE_ANNOTATION = "org.greenrobot.eventbus.Subscribe"
    private const val JVM_STATIC_ANNOTATION = "kotlin.jvm.JvmStatic"
    private const val DEFAULT_THREAD_MODE = "POSTING"

    private val KOTLIN_JAVA_LANG_TYPES =
      mapOf(
        "kotlin.Any" to "Object",
        "kotlin.String" to "String",
        "kotlin.CharSequence" to "CharSequence",
        "kotlin.Throwable" to "Throwable",
        "kotlin.Number" to "Number",
        "kotlin.Comparable" to "Comparable",
      )

    private val NON_REFERENCE_KOTLIN_TYPES =
      setOf(
        "kotlin.Boolean",
        "kotlin.Byte",
        "kotlin.Short",
        "kotlin.Int",
        "kotlin.Long",
        "kotlin.Char",
        "kotlin.Float",
        "kotlin.Double",
        "kotlin.Unit",
        "kotlin.Nothing",
        "kotlin.Array",
        "kotlin.BooleanArray",
        "kotlin.ByteArray",
        "kotlin.ShortArray",
        "kotlin.IntArray",
        "kotlin.LongArray",
        "kotlin.CharArray",
        "kotlin.FloatArray",
        "kotlin.DoubleArray",
      )
  }

  private val methodsByClass =
    LinkedHashMap<KSClassDeclaration, MutableList<KSFunctionDeclaration>>()
  private val originatingFiles = LinkedHashSet<KSFile>()
  private val classesToSkip = HashSet<KSClassDeclaration>()

  private var writerRoundDone = false
  private var round = 0
  private val verbose = options[OPTION_VERBOSE]?.toBoolean() == true

  override fun process(resolver: Resolver): List<KSAnnotated> {
    val symbols = resolver.getSymbolsWithAnnotation(SUBSCRIBE_ANNOTATION).toList()
    val index = options[OPTION_EVENT_BUS_INDEX]?.takeIf { it.isNotBlank() }

    if (index == null) {
      if (symbols.isNotEmpty()) {
        logger.error("No option $OPTION_EVENT_BUS_INDEX passed to symbol processor")
      }
      return emptyList()
    }

    val lastPeriod = index.lastIndexOf('.')
    val indexPackage = if (lastPeriod != -1) index.substring(0, lastPeriod) else null

    round++
    if (verbose) {
      logger.info("Processing round $round, new annotations: ${symbols.isNotEmpty()}")
    }

    if (symbols.isEmpty()) {
      return emptyList()
    }

    if (writerRoundDone) {
      logger.error("Unexpected processing state: annotations still available after writing.")
      return emptyList()
    }

    val deferred = symbols.filterNot { it.validate() }
    if (deferred.isNotEmpty()) {
      return deferred
    }

    collectSubscribers(symbols)
    checkForSubscribersToSkip(resolver, indexPackage)

    if (methodsByClass.isNotEmpty()) {
      createInfoIndexFile(resolver, index)
      writerRoundDone = true
    } else {
      logger.warn("No @Subscribe annotations found")
      writerRoundDone = true
    }

    return emptyList()
  }

  override fun finish() {
    val index = options[OPTION_EVENT_BUS_INDEX]?.takeIf { it.isNotBlank() }
    if (!writerRoundDone && index != null) {
      logger.warn("No @Subscribe annotations found")
    }
  }

  private fun collectSubscribers(symbols: List<KSAnnotated>) {
    for (symbol in symbols) {
      if (symbol is KSFunctionDeclaration) {
        if (checkHasNoErrors(symbol)) {
          val classDecl = symbol.parentDeclaration as? KSClassDeclaration
          if (classDecl == null) {
            logger.error("@Subscribe is only valid for methods inside a class", symbol)
            continue
          }
          methodsByClass.getOrPut(classDecl) { mutableListOf() }.add(symbol)
          symbol.containingFile?.let { originatingFiles.add(it) }
        }
      } else {
        logger.error("@Subscribe is only valid for methods", symbol)
      }
    }
  }

  private fun checkHasNoErrors(function: KSFunctionDeclaration): Boolean {
    if (isStatic(function)) {
      logger.error("Subscriber method must not be static", function)
      return false
    }

    val visibility = function.getVisibility()
    if (visibility != Visibility.PUBLIC && visibility != Visibility.INTERNAL) {
      logger.error("Subscriber method must be public", function)
      return false
    }

    if (function.parameters.size != 1) {
      logger.error("Subscriber method must have exactly 1 parameter", function)
      return false
    }

    return true
  }

  private fun isStatic(function: KSFunctionDeclaration): Boolean {
    if (Modifier.JAVA_STATIC in function.modifiers) {
      return true
    }
    return function.annotations.any {
      it.annotationType.resolve().declaration.qualifiedName?.asString() == JVM_STATIC_ANNOTATION
    }
  }

  /**
   * Subscriber classes should be skipped if their class or any involved event class are not visible
   * to the index.
   */
  private fun checkForSubscribersToSkip(resolver: Resolver, myPackage: String?) {
    for (skipCandidate in methodsByClass.keys) {
      var subscriberClass: KSClassDeclaration? = skipCandidate
      while (subscriberClass != null) {
        if (!isVisible(myPackage, subscriberClass)) {
          if (classesToSkip.add(skipCandidate)) {
            val msg =
              if (subscriberClass == skipCandidate) {
                "Falling back to reflection because class is not public"
              } else {
                "Falling back to reflection because ${skipCandidate.qualifiedName?.asString()} has a non-public super class"
              }
            logger.info(msg, subscriberClass)
          }
          break
        }

        val methods = methodsByClass[subscriberClass]
        if (methods != null) {
          for (method in methods) {
            var skipReason: String? = null
            val param = method.parameters[0]
            val eventTypeDecl = resolveEventTypeDeclaration(resolver, param, logGenericNote = true)
            if (eventTypeDecl == null) {
              skipReason = "event type cannot be processed"
            } else if (!isVisible(myPackage, eventTypeDecl)) {
              skipReason = "event type is not public"
            }

            if (skipReason != null) {
              if (classesToSkip.add(skipCandidate)) {
                var msg = "Falling back to reflection because $skipReason"
                if (subscriberClass != skipCandidate) {
                  msg += " (found in super class for ${skipCandidate.qualifiedName?.asString()})"
                }
                logger.info(msg, param)
              }
              break
            }
          }
        }
        subscriberClass = getSuperclass(subscriberClass)
      }
    }
  }

  private fun resolveEventTypeDeclaration(
    resolver: Resolver,
    param: KSValueParameter,
    logGenericNote: Boolean,
  ): KSClassDeclaration? {
    val resolvedType = param.type.resolve()
    if (resolvedType.isError) {
      return null
    }
    return resolveDeclarationFromType(resolver, resolvedType, param, logGenericNote)
  }

  private fun resolveDeclarationFromType(
    resolver: Resolver,
    type: KSType,
    param: KSValueParameter,
    logGenericNote: Boolean,
  ): KSClassDeclaration? {
    if (type.isError) {
      return null
    }
    return when (val decl = type.declaration) {
      is KSTypeParameter -> {
        val upperBound = decl.bounds.firstOrNull()?.resolve()
        if (upperBound != null && !upperBound.isError) {
          val boundDecl =
            resolveDeclarationFromType(resolver, upperBound, param, logGenericNote = false)
          if (boundDecl != null) {
            if (logGenericNote) {
              logger.info("Using upper bound type $upperBound for generic parameter", param)
            }
            boundDecl
          } else {
            null
          }
        } else {
          val anyDecl = resolver.builtIns.anyType.declaration as? KSClassDeclaration
          if (anyDecl != null && logGenericNote) {
            logger.info("Using upper bound type java.lang.Object for generic parameter", param)
          }
          anyDecl
        }
      }
      is KSTypeAlias -> {
        resolveDeclarationFromType(resolver, decl.type.resolve(), param, logGenericNote)
      }
      is KSClassDeclaration -> {
        val qName = decl.qualifiedName?.asString()
        if (qName != null && qName in NON_REFERENCE_KOTLIN_TYPES) {
          null
        } else {
          decl
        }
      }
      else -> null
    }
  }

  private fun getSuperclass(type: KSClassDeclaration): KSClassDeclaration? {
    for (superTypeRef in type.superTypes) {
      val superType = superTypeRef.resolve()
      if (superType.isError) {
        continue
      }
      val superDecl = superType.declaration as? KSClassDeclaration ?: continue
      if (superDecl.classKind == ClassKind.CLASS) {
        val name = superDecl.qualifiedName?.asString() ?: return null
        if (
          name.startsWith("java.") ||
            name.startsWith("javax.") ||
            name.startsWith("android.") ||
            name.startsWith("kotlin.")
        ) {
          // Skip system classes, this just degrades performance
          return null
        }
        return superDecl
      }
    }
    return null
  }

  private fun getClassString(typeDecl: KSClassDeclaration, myPackage: String?): String {
    val qualifiedName = typeDecl.qualifiedName?.asString() ?: typeDecl.simpleName.asString()
    KOTLIN_JAVA_LANG_TYPES[qualifiedName]?.let {
      return it
    }

    val packageString = typeDecl.packageName.asString()
    if (packageString.isNotEmpty()) {
      if (packageString == myPackage) {
        return cutPackage(myPackage, qualifiedName)
      } else if (packageString == "java.lang") {
        return cutPackage("java.lang", qualifiedName)
      }
    }
    return qualifiedName
  }

  private fun cutPackage(pkg: String, className: String): String {
    if (className.startsWith("$pkg.")) {
      return className.substring(pkg.length + 1)
    }
    throw IllegalStateException("Mismatching $pkg vs. $className")
  }

  private fun findSubscribeAnnotation(method: KSFunctionDeclaration): KSAnnotation? {
    return method.annotations.firstOrNull {
      it.annotationType.resolve().declaration.qualifiedName?.asString() == SUBSCRIBE_ANNOTATION
    }
  }

  private fun extractThreadMode(annotation: KSAnnotation?): String {
    val arg = annotation?.arguments?.firstOrNull { it.name?.asString() == "threadMode" }
    val value = arg?.value ?: return DEFAULT_THREAD_MODE
    return when (value) {
      is KSClassDeclaration -> value.simpleName.asString()
      is KSType -> value.declaration.simpleName.asString()
      is Enum<*> -> value.name
      is String -> value.substringAfterLast('.')
      else -> DEFAULT_THREAD_MODE
    }
  }

  private fun extractPriority(annotation: KSAnnotation?): Int {
    val arg = annotation?.arguments?.firstOrNull { it.name?.asString() == "priority" }
    return (arg?.value as? Int) ?: 0
  }

  private fun extractSticky(annotation: KSAnnotation?): Boolean {
    val arg = annotation?.arguments?.firstOrNull { it.name?.asString() == "sticky" }
    return (arg?.value as? Boolean) ?: false
  }

  @OptIn(KspExperimental::class)
  private fun writeCreateSubscriberMethods(
    resolver: Resolver,
    writer: BufferedWriter,
    methods: List<KSFunctionDeclaration>,
    callPrefix: String,
    myPackage: String?,
  ) {
    for (method in methods) {
      val param = method.parameters[0]
      val paramDecl =
        resolveEventTypeDeclaration(resolver, param, logGenericNote = false) ?: continue
      val methodName = resolver.getJvmName(method) ?: method.simpleName.asString()
      val eventClass = "${getClassString(paramDecl, myPackage)}.class"

      val subscribe = findSubscribeAnnotation(method)
      val threadMode = extractThreadMode(subscribe)
      val priority = extractPriority(subscribe)
      val sticky = extractSticky(subscribe)

      val parts = mutableListOf<String>()
      parts.add("$callPrefix(\"$methodName\",")
      val lineEnd = "),"
      if (priority == 0 && !sticky) {
        if (threadMode == DEFAULT_THREAD_MODE) {
          parts.add(eventClass + lineEnd)
        } else {
          parts.add("$eventClass,")
          parts.add("ThreadMode.$threadMode$lineEnd")
        }
      } else {
        parts.add("$eventClass,")
        parts.add("ThreadMode.$threadMode,")
        parts.add("$priority,")
        parts.add("$sticky$lineEnd")
      }
      writeLine(writer, 3, *parts.toTypedArray())

      if (verbose) {
        val enclosingName = method.parentDeclaration?.simpleName?.asString() ?: ""
        logger.info(
          "Indexed @Subscribe at $enclosingName.$methodName(${paramDecl.simpleName.asString()})"
        )
      }
    }
  }

  private fun createInfoIndexFile(resolver: Resolver, index: String) {
    val period = index.lastIndexOf('.')
    val myPackage = if (period > 0) index.substring(0, period) else null
    val clazz = index.substring(period + 1)

    try {
      val outputStream =
        codeGenerator.createNewFile(
          dependencies = Dependencies(aggregating = true, *originatingFiles.toTypedArray()),
          packageName = myPackage.orEmpty(),
          fileName = clazz,
          extensionName = "java",
        )
      BufferedWriter(OutputStreamWriter(outputStream, StandardCharsets.UTF_8)).use { writer ->
        if (myPackage != null) {
          writer.write("package $myPackage;\n\n")
        }
        writer.write("import org.greenrobot.eventbus.meta.SimpleSubscriberInfo;\n")
        writer.write("import org.greenrobot.eventbus.meta.SubscriberMethodInfo;\n")
        writer.write("import org.greenrobot.eventbus.meta.SubscriberInfo;\n")
        writer.write("import org.greenrobot.eventbus.meta.SubscriberInfoIndex;\n\n")
        writer.write("import org.greenrobot.eventbus.ThreadMode;\n\n")
        writer.write("import java.util.HashMap;\n")
        writer.write("import java.util.Map;\n\n")
        writer.write("/** This class is generated by EventBus, do not edit. */\n")
        writer.write("public class $clazz implements SubscriberInfoIndex {\n")
        writer.write("    private static final Map<Class<?>, SubscriberInfo> SUBSCRIBER_INDEX;\n\n")
        writer.write("    static {\n")
        writer.write("        SUBSCRIBER_INDEX = new HashMap<Class<?>, SubscriberInfo>();\n\n")
        writeIndexLines(resolver, writer, myPackage)
        writer.write("    }\n\n")
        writer.write("    private static void putIndex(SubscriberInfo info) {\n")
        writer.write("        SUBSCRIBER_INDEX.put(info.getSubscriberClass(), info);\n")
        writer.write("    }\n\n")
        writer.write("    @Override\n")
        writer.write("    public SubscriberInfo getSubscriberInfo(Class<?> subscriberClass) {\n")
        writer.write("        SubscriberInfo info = SUBSCRIBER_INDEX.get(subscriberClass);\n")
        writer.write("        if (info != null) {\n")
        writer.write("            return info;\n")
        writer.write("        } else {\n")
        writer.write("            return null;\n")
        writer.write("        }\n")
        writer.write("    }\n")
        writer.write("}\n")
      }
    } catch (e: IOException) {
      throw RuntimeException("Could not write source for $index", e)
    }
  }

  private fun writeIndexLines(resolver: Resolver, writer: BufferedWriter, myPackage: String?) {
    for ((subscriberClassDecl, methods) in methodsByClass) {
      if (subscriberClassDecl in classesToSkip) {
        continue
      }

      val subscriberClass = getClassString(subscriberClassDecl, myPackage)
      if (isVisible(myPackage, subscriberClassDecl)) {
        writeLine(
          writer,
          2,
          "putIndex(new SimpleSubscriberInfo($subscriberClass.class,",
          "true,",
          "new SubscriberMethodInfo[] {",
        )
        writeCreateSubscriberMethods(
          resolver,
          writer,
          methods,
          "new SubscriberMethodInfo",
          myPackage,
        )
        writer.write("        }));\n\n")
      } else {
        writer.write("        // Subscriber not visible to index: $subscriberClass\n")
      }
    }
  }

  private fun isVisible(myPackage: String?, typeDecl: KSClassDeclaration): Boolean {
    val parentClass = typeDecl.parentDeclaration as? KSClassDeclaration
    if (parentClass != null && !isVisible(myPackage, parentClass)) {
      return false
    }

    return when (typeDecl.getVisibility()) {
      Visibility.PUBLIC,
      Visibility.INTERNAL -> true
      Visibility.PRIVATE,
      Visibility.PROTECTED,
      Visibility.LOCAL -> false
      Visibility.JAVA_PACKAGE -> {
        val subscriberPackage = typeDecl.packageName.asString()
        if (myPackage == null) {
          subscriberPackage.isEmpty()
        } else {
          myPackage == subscriberPackage
        }
      }
    }
  }

  private fun writeLine(writer: BufferedWriter, indentLevel: Int, vararg parts: String) {
    writeLine(writer, indentLevel, 2, *parts)
  }

  private fun writeLine(
    writer: BufferedWriter,
    initialIndentLevel: Int,
    indentLevelIncrease: Int,
    vararg parts: String,
  ) {
    var indentLevel = initialIndentLevel
    writeIndent(writer, indentLevel)
    var len = indentLevel * 4
    for (i in parts.indices) {
      val part = parts[i]
      if (i != 0) {
        if (len + part.length > 118) {
          writer.write("\n")
          if (indentLevel < 12) {
            indentLevel += indentLevelIncrease
          }
          writeIndent(writer, indentLevel)
          len = indentLevel * 4
        } else {
          writer.write(" ")
        }
      }
      writer.write(part)
      len += part.length
    }
    writer.write("\n")
  }

  private fun writeIndent(writer: BufferedWriter, indentLevel: Int) {
    repeat(indentLevel) { writer.write("    ") }
  }
}
