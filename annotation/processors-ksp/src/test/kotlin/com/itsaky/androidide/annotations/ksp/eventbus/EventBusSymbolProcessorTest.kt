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

import com.google.common.truth.Truth.assertThat
import com.google.devtools.ksp.KspExperimental
import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.KSBuiltIns
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSName
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeParameter
import com.google.devtools.ksp.symbol.KSTypeReference
import com.google.devtools.ksp.symbol.KSValueArgument
import com.google.devtools.ksp.symbol.KSValueParameter
import com.google.devtools.ksp.symbol.KSVisitor
import com.google.devtools.ksp.symbol.Modifier
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.ByteArrayOutputStream
import org.junit.Test

@OptIn(KspExperimental::class)
class EventBusSymbolProcessorTest {

  private fun ksName(value: String): KSName = mockk { every { asString() } returns value }

  private fun mockClass(
    pkg: String,
    simpleName: String,
    modifiers: Set<Modifier> = setOf(Modifier.PUBLIC),
    superClass: KSClassDeclaration? = null,
    parentClass: KSClassDeclaration? = null,
  ): KSClassDeclaration {
    val qualified =
      if (parentClass != null) {
        "${parentClass.qualifiedName!!.asString()}.$simpleName"
      } else if (pkg.isNotEmpty()) {
        "$pkg.$simpleName"
      } else {
        simpleName
      }
    val decl = mockk<KSClassDeclaration>(relaxed = true)
    every { decl.packageName } returns ksName(pkg)
    every { decl.simpleName } returns ksName(simpleName)
    every { decl.qualifiedName } returns ksName(qualified)
    every { decl.modifiers } returns modifiers
    every { decl.classKind } returns ClassKind.CLASS
    every { decl.parentDeclaration } returns parentClass
    if (superClass != null) {
      val superType =
        mockk<KSType> {
          every { isError } returns false
          every { declaration } returns superClass
        }
      val superRef = mockk<KSTypeReference> { every { resolve() } returns superType }
      every { decl.superTypes } returns sequenceOf(superRef)
    } else {
      every { decl.superTypes } returns emptySequence()
    }
    return decl
  }

  private fun mockSubscribeAnnotation(
    threadMode: String = "POSTING",
    priority: Int = 0,
    sticky: Boolean = false,
  ): KSAnnotation {
    val annDecl =
      mockk<KSClassDeclaration> {
        every { qualifiedName } returns ksName(EventBusSymbolProcessor.SUBSCRIBE_ANNOTATION)
      }
    val annType =
      mockk<KSType> {
        every { isError } returns false
        every { declaration } returns annDecl
      }
    val annTypeRef = mockk<KSTypeReference> { every { resolve() } returns annType }

    val threadModeDecl =
      mockk<KSClassDeclaration> { every { simpleName } returns ksName(threadMode) }
    val threadModeArg =
      mockk<KSValueArgument> {
        every { name } returns ksName("threadMode")
        every { value } returns threadModeDecl
      }
    val priorityArg =
      mockk<KSValueArgument> {
        every { name } returns ksName("priority")
        every { value } returns priority
      }
    val stickyArg =
      mockk<KSValueArgument> {
        every { name } returns ksName("sticky")
        every { value } returns sticky
      }

    return mockk {
      every { annotationType } returns annTypeRef
      every { arguments } returns listOf(threadModeArg, priorityArg, stickyArg)
    }
  }

  private fun mockParam(type: KSType): KSValueParameter {
    val typeRef = mockk<KSTypeReference> { every { resolve() } returns type }
    return mockk(relaxed = true) { every { this@mockk.type } returns typeRef }
  }

  private fun mockFunction(
    owner: KSClassDeclaration,
    name: String,
    params: List<KSValueParameter>,
    modifiers: Set<Modifier> = setOf(Modifier.PUBLIC),
    threadMode: String = "POSTING",
    priority: Int = 0,
    sticky: Boolean = false,
    containingFile: KSFile = mockk(relaxed = true),
  ): KSFunctionDeclaration {
    val subscribeAnn = mockSubscribeAnnotation(threadMode, priority, sticky)
    val fn = mockk<KSFunctionDeclaration>(relaxed = true)
    every { fn.simpleName } returns ksName(name)
    every { fn.parentDeclaration } returns owner
    every { fn.modifiers } returns modifiers
    every { fn.parameters } returns params
    every { fn.annotations } returns sequenceOf(subscribeAnn)
    every { fn.containingFile } returns containingFile
    every { fn.typeParameters } returns emptyList()
    every { fn.returnType } returns null
    every { fn.accept(any<KSVisitor<Any?, Any?>>(), any()) } returns true
    return fn
  }

  private fun mockClassType(decl: KSClassDeclaration): KSType = mockk {
    every { isError } returns false
    every { declaration } returns decl
    every { arguments } returns emptyList()
  }

  private fun createEnv(
    symbols: List<KSFunctionDeclaration>,
    indexName: String? = "com.example.events.TestEventsIndex",
    jvmNames: Map<KSFunctionDeclaration, String> = emptyMap(),
  ): Triple<EventBusSymbolProcessor, ByteArrayOutputStream, KSPLogger> {
    val out = ByteArrayOutputStream()
    val codeGenerator = mockk<CodeGenerator>()
    every { codeGenerator.createNewFile(any(), any(), any(), any()) } returns out

    val logger = mockk<KSPLogger>(relaxed = true)
    val options =
      if (indexName != null) {
        mapOf(EventBusSymbolProcessor.OPTION_EVENT_BUS_INDEX to indexName)
      } else {
        emptyMap()
      }

    val processor = EventBusSymbolProcessor(codeGenerator, logger, options)

    val anyClass = mockClass("kotlin", "Any")
    val anyType = mockClassType(anyClass)
    val builtIns = mockk<KSBuiltIns> { every { this@mockk.anyType } returns anyType }

    val resolver = mockk<Resolver>()
    every {
      resolver.getSymbolsWithAnnotation(EventBusSymbolProcessor.SUBSCRIBE_ANNOTATION)
    } returns symbols.asSequence()
    every { resolver.builtIns } returns builtIns
    for (fn in symbols) {
      every { resolver.getJvmName(fn) } returns (jvmNames[fn] ?: fn.simpleName.asString())
    }

    processor.process(resolver)
    processor.finish()
    return Triple(processor, out, logger)
  }

  @Test
  fun `generates index for public subscribers with threadMode priority and sticky`() {
    val subscriberClass = mockClass("com.example.ui", "MainActivity")
    val eventA = mockClass("com.example.events", "LocalEvent")
    val eventB = mockClass("com.example.other", "RemoteEvent")

    val fn1 =
      mockFunction(
        owner = subscriberClass,
        name = "onLocal",
        params = listOf(mockParam(mockClassType(eventA))),
        threadMode = "POSTING",
      )
    val fn2 =
      mockFunction(
        owner = subscriberClass,
        name = "onRemote",
        params = listOf(mockParam(mockClassType(eventB))),
        threadMode = "ASYNC",
        priority = 5,
        sticky = true,
      )
    val fn3 =
      mockFunction(
        owner = subscriberClass,
        name = "onInternalEvent",
        params = listOf(mockParam(mockClassType(eventB))),
        modifiers = setOf(Modifier.INTERNAL),
        threadMode = "MAIN",
      )

    val (_, out, logger) =
      createEnv(
        symbols = listOf(fn1, fn2, fn3),
        jvmNames = mapOf(fn3 to "onInternalEvent\$app_debug"),
      )

    val generated = out.toString(Charsets.UTF_8.name())
    assertThat(generated).contains("package com.example.events;")
    assertThat(generated).contains("public class TestEventsIndex implements SubscriberInfoIndex")
    assertThat(generated)
      .contains("putIndex(new SimpleSubscriberInfo(com.example.ui.MainActivity.class,")
    assertThat(generated).contains("""new SubscriberMethodInfo("onLocal", LocalEvent.class),""")
    assertThat(generated)
      .contains(
        """new SubscriberMethodInfo("onRemote", com.example.other.RemoteEvent.class, ThreadMode.ASYNC, 5, true),"""
      )
    assertThat(generated)
      .contains(
        """new SubscriberMethodInfo("onInternalEvent${'$'}app_debug", com.example.other.RemoteEvent.class, ThreadMode.MAIN),"""
      )
    verify(exactly = 0) { logger.error(any(), any()) }
  }

  @Test
  fun `skips private subscriber class and private event type for reflection fallback`() {
    val publicSubscriber = mockClass("com.example.ui", "PublicSubscriber")
    val privateSubscriber =
      mockClass("com.example.ui", "PrivateSubscriber", modifiers = setOf(Modifier.PRIVATE))
    val publicEvent = mockClass("com.example.events", "PublicEvent")
    val privateEvent =
      mockClass("com.example.other", "PrivateEvent", modifiers = setOf(Modifier.PRIVATE))

    val publicFn =
      mockFunction(
        owner = publicSubscriber,
        name = "onPublic",
        params = listOf(mockParam(mockClassType(publicEvent))),
      )
    val privateClassFn =
      mockFunction(
        owner = privateSubscriber,
        name = "onEvent",
        params = listOf(mockParam(mockClassType(publicEvent))),
      )
    val subscriberWithPrivateEvent = mockClass("com.example.ui", "UsesPrivateEvent")
    val privateEventFn =
      mockFunction(
        owner = subscriberWithPrivateEvent,
        name = "onPrivate",
        params = listOf(mockParam(mockClassType(privateEvent))),
      )

    val (_, out, logger) = createEnv(symbols = listOf(publicFn, privateClassFn, privateEventFn))
    val generated = out.toString(Charsets.UTF_8.name())

    assertThat(generated).contains("com.example.ui.PublicSubscriber.class")
    assertThat(generated).doesNotContain("PrivateSubscriber")
    assertThat(generated).doesNotContain("UsesPrivateEvent")
    verify { logger.info(match { it.contains("class is not public") }, any()) }
    verify { logger.info(match { it.contains("event type is not public") }, any()) }
  }

  @Test
  fun `resolves generic event parameter to its upper bound`() {
    val subscriberClass = mockClass("com.example.ui", "GenericSubscriber")
    val baseEvent = mockClass("com.example.other", "BaseEvent")
    val baseEventType = mockClassType(baseEvent)
    val boundRef = mockk<KSTypeReference> { every { resolve() } returns baseEventType }

    val typeParam =
      mockk<KSTypeParameter>(relaxed = true) { every { bounds } returns sequenceOf(boundRef) }
    val genericParamType =
      mockk<KSType> {
        every { isError } returns false
        every { declaration } returns typeParam
        every { arguments } returns emptyList()
      }

    val fn =
      mockFunction(
        owner = subscriberClass,
        name = "onGeneric",
        params = listOf(mockParam(genericParamType)),
        threadMode = "BACKGROUND",
      )

    val (_, out, logger) = createEnv(symbols = listOf(fn))
    val generated = out.toString(Charsets.UTF_8.name())

    assertThat(generated).contains("com.example.ui.GenericSubscriber.class")
    assertThat(generated)
      .contains(
        """new SubscriberMethodInfo("onGeneric", com.example.other.BaseEvent.class, ThreadMode.BACKGROUND),"""
      )
    verify { logger.info(match { it.contains("Using upper bound type") }, any()) }
  }

  @Test
  fun `no-ops silently when eventBusIndex option is omitted and no Subscribe symbols exist`() {
    val (_, out, logger) = createEnv(symbols = emptyList(), indexName = null)
    assertThat(out.size()).isEqualTo(0)
    verify(exactly = 0) { logger.error(any(), any()) }
    verify(exactly = 0) { logger.warn(any(), any()) }
  }
}
