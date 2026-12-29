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

package com.itsaky.androidide.lsp.kotlin.compiler

import com.itsaky.androidide.eventbus.events.editor.DocumentChangeEvent
import com.itsaky.androidide.progress.ICancelChecker
import com.itsaky.androidide.projects.FileManager
import com.itsaky.androidide.projects.ModuleProject
import com.itsaky.androidide.projects.android.AndroidModule
import com.itsaky.androidide.utils.DocumentUtils
import java.io.File
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.jetbrains.kotlin.cli.common.CLIConfigurationKeys
import org.jetbrains.kotlin.cli.common.config.addKotlinSourceRoots
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.cli.jvm.compiler.NoScopeRecordCliBindingTrace
import org.jetbrains.kotlin.cli.jvm.compiler.TopDownAnalyzerFacadeForJVM
import org.jetbrains.kotlin.cli.jvm.config.addJavaSourceRoots
import org.jetbrains.kotlin.cli.jvm.config.addJvmClasspathRoots
import org.jetbrains.kotlin.com.intellij.openapi.Disposable
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.com.intellij.psi.search.GlobalSearchScope
import org.jetbrains.kotlin.config.CommonConfigurationKeys
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.JVMConfigurationKeys
import org.jetbrains.kotlin.config.JvmTarget
import org.jetbrains.kotlin.descriptors.ModuleDescriptor
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.resolve.BindingContext
import org.jetbrains.kotlin.resolve.lazy.declarations.FileBasedDeclarationProviderFactory
import org.slf4j.LoggerFactory

/** Result of analyzing a Kotlin file (alongside its module's Kotlin sources). */
data class KotlinAnalysisResult(
  val ktFile: KtFile,
  val content: String,
  val bindingContext: BindingContext,
  val moduleDescriptor: ModuleDescriptor?,
  val allKtFiles: Map<Path, KtFile>,
  val isSemanticAnalysisAvailable: Boolean,
)

/**
 * In-process embedded Kotlin compiler service backed by [KotlinCoreEnvironment] and
 * [TopDownAnalyzerFacadeForJVM].
 *
 * Reuses already-resolved classpaths and source directories from [ModuleProject] without running
 * any duplicate Gradle resolution pass, and disposes its [Disposable] cleanly on [destroy].
 */
class KotlinCompilerService(val module: ModuleProject?) {

  private data class CachedKtFile(val lastModified: Instant, val ktFile: KtFile)

  private data class CachedAnalysisResult(
    val targetFile: Path,
    val content: String,
    val revision: Long,
    val result: KotlinAnalysisResult,
  )

  private val lock = ReentrantLock()
  private val ktFileCache = ConcurrentHashMap<Path, CachedKtFile>()
  private val sourceRevision = AtomicLong(0L)
  private var lastAnalysis: CachedAnalysisResult? = null

  @Volatile private var disposable: Disposable? = null

  @Volatile private var environment: KotlinCoreEnvironment? = null

  @Volatile private var destroyed = false

  /** Lazily initialized (or recreated if previously destroyed) [KotlinCoreEnvironment]. */
  private fun getOrCreateEnvironment(): KotlinCoreEnvironment {
    val existing = environment
    if (existing != null && !destroyed) {
      return existing
    }

    ktFileCache.clear()
    lastAnalysis = null
    configureSystemPropertiesForEmbeddedEnv()

    val newDisposable =
      Disposer.newDisposable("KotlinCompilerService:${module?.path ?: "no-module"}")
    val config = createCompilerConfiguration(module)
    val env =
      KotlinCoreEnvironment.createForProduction(
        newDisposable,
        config,
        EnvironmentConfigFiles.JVM_CONFIG_FILES,
      )

    disposable = newDisposable
    environment = env
    destroyed = false
    return env
  }

  /**
   * Parse [content] into a [KtFile] without running full semantic resolution. Safe to invoke even
   * before Gradle sync completes.
   */
  fun parseFile(
    file: Path,
    content: String = FileManager.getDocumentContents(file),
    cancelChecker: ICancelChecker? = null,
  ): KtFile {
    cancelChecker?.abortIfCancelled()
    return lock.withLock {
      cancelChecker?.abortIfCancelled()
      val env = getOrCreateEnvironment()
      val psiFactory = KtPsiFactory(env.project, markGenerated = false)
      psiFactory.createPhysicalFile(file.fileName.toString(), content)
    }
  }

  /**
   * Parse and semantically analyze [file] together with other Kotlin source files in [module].
   * Falls back to syntax-only analysis ([BindingContext.EMPTY]) if semantic analysis cannot run
   * (e.g. before Gradle sync completes or on malformed environments).
   */
  fun analyzeFile(
    file: Path,
    content: String = FileManager.getDocumentContents(file),
    cancelChecker: ICancelChecker? = null,
  ): KotlinAnalysisResult {
    cancelChecker?.abortIfCancelled()
    return lock.withLock {
      cancelChecker?.abortIfCancelled()
      val env = getOrCreateEnvironment()
      val normalizedTarget = file.toAbsolutePath().normalize()
      val revisionBefore = sourceRevision.get()

      val cachedResult = lastAnalysis
      if (
        cachedResult != null &&
          cachedResult.targetFile == normalizedTarget &&
          cachedResult.content == content &&
          cachedResult.revision == revisionBefore
      ) {
        return@withLock cachedResult.result
      }

      val psiFactory = KtPsiFactory(env.project, markGenerated = false)
      // Do not store targetKtFile in ktFileCache so transient completion content (e.g.
      // COMPLETION_DUMMY)
      // never overwrites cached real-file PSI trees.
      val targetKtFile = psiFactory.createPhysicalFile(file.fileName.toString(), content)
      val allKtFiles = LinkedHashMap<Path, KtFile>()
      allKtFiles[normalizedTarget] = targetKtFile

      // Include sibling module Kotlin files for cross-file resolution, reusing cached KtFile trees
      if (module != null) {
        val kotlinSources = collectModuleKotlinSources(module)
        for (normalized in kotlinSources) {
          cancelChecker?.abortIfCancelled()
          if (normalized == normalizedTarget) {
            continue
          }
          try {
            val lastModified = FileManager.getLastModified(normalized)
            val cached = ktFileCache[normalized]
            val ktFile =
              if (cached != null && cached.lastModified == lastModified) {
                cached.ktFile
              } else {
                val sourceContent = FileManager.getDocumentContents(normalized)
                psiFactory.createPhysicalFile(normalized.fileName.toString(), sourceContent).also {
                  ktFileCache[normalized] = CachedKtFile(lastModified, it)
                }
              }
            allKtFiles[normalized] = ktFile
          } catch (e: Exception) {
            ktFileCache.remove(normalized)
            log.debug("Skipping unreadable Kotlin source file: {}", normalized, e)
          }
        }
      }

      cancelChecker?.abortIfCancelled()

      val ktFileList = allKtFiles.values.toList()
      val result =
        try {
          val trace = NoScopeRecordCliBindingTrace()
          val analysisResult =
            TopDownAnalyzerFacadeForJVM.analyzeFilesWithJavaIntegration(
              project = env.project,
              files = ktFileList,
              trace = trace,
              configuration = env.configuration,
              packagePartProvider = { scope: GlobalSearchScope ->
                env.createPackagePartProvider(scope)
              },
              declarationProviderFactory = { storageManager, files ->
                FileBasedDeclarationProviderFactory(storageManager, files)
              },
            )

          KotlinAnalysisResult(
            ktFile = targetKtFile,
            content = content,
            bindingContext = analysisResult.bindingContext,
            moduleDescriptor = analysisResult.moduleDescriptor,
            allKtFiles = allKtFiles,
            isSemanticAnalysisAvailable = true,
          )
        } catch (e: Throwable) {
          if (e is java.util.concurrent.CancellationException) {
            throw e
          }
          log.warn("Semantic Kotlin analysis failed for {}, falling back to PSI-only mode", file, e)
          KotlinAnalysisResult(
            ktFile = targetKtFile,
            content = content,
            bindingContext = BindingContext.EMPTY,
            moduleDescriptor = null,
            allKtFiles = allKtFiles,
            isSemanticAnalysisAvailable = false,
          )
        }

      if (sourceRevision.get() == revisionBefore) {
        lastAnalysis =
          CachedAnalysisResult(
            targetFile = normalizedTarget,
            content = content,
            revision = revisionBefore,
            result = result,
          )
      }
      result
    }
  }

  /** Called when an open Kotlin document changes. */
  fun onDocumentChange(event: DocumentChangeEvent) {
    val normalized = event.changedFile.toAbsolutePath().normalize()
    ktFileCache.remove(normalized)
    sourceRevision.incrementAndGet()
  }

  /** Dispose the underlying [KotlinCoreEnvironment] and release compiler resources. */
  fun destroy() {
    lock.withLock {
      destroyed = true
      ktFileCache.clear()
      lastAnalysis = null
      sourceRevision.incrementAndGet()
      environment = null
      val toDispose = disposable
      disposable = null
      if (toDispose != null) {
        try {
          Disposer.dispose(toDispose)
        } catch (e: Throwable) {
          log.warn("Failed to dispose KotlinCoreEnvironment", e)
        }
      }
    }
  }

  val isDestroyed: Boolean
    get() = destroyed

  internal val cachedKtFileCount: Int
    get() = ktFileCache.size

  private fun collectModuleKotlinSources(module: ModuleProject): List<Path> {
    val fromTrie = module.compileKotlinSourceClasses.allSources().map { it.file }
    val sources =
      if (fromTrie.isNotEmpty()) {
        fromTrie
      } else {
        val result = mutableListOf<Path>()
        for (dir in module.getCompileSourceDirectories()) {
          if (!dir.exists() || !dir.isDirectory) {
            continue
          }
          dir
            .walkTopDown()
            .filter { it.isFile && DocumentUtils.isKotlinFile(it.toPath()) }
            .forEach { result.add(it.toPath()) }
        }
        result
      }

    val normalizedSources = sources.map { it.toAbsolutePath().normalize() }
    val activeSources = normalizedSources.toHashSet()
    ktFileCache.keys.retainAll(activeSources)
    return normalizedSources
  }

  companion object {
    private val log = LoggerFactory.getLogger(KotlinCompilerService::class.java)

    /** Fallback compiler instance used when no Gradle workspace/module is initialized yet. */
    @JvmField val NO_MODULE_COMPILER = KotlinCompilerService(null)

    private fun configureSystemPropertiesForEmbeddedEnv() {
      // Avoid desktop-only JNA/native file watchers and prevent background keepalive threads
      System.setProperty("idea.io.use.nio2", "true")
      System.setProperty("kotlin.environment.keepalive", "false")
      System.setProperty("idea.use.native.fs.for.win", "false")
    }

    internal fun createCompilerConfiguration(module: ModuleProject?): CompilerConfiguration {
      val config = CompilerConfiguration()
      config.put(CLIConfigurationKeys.MESSAGE_COLLECTOR_KEY, MessageCollector.NONE)
      config.put(CommonConfigurationKeys.MODULE_NAME, module?.name ?: "androidide-kotlin-module")
      config.put(JVMConfigurationKeys.JVM_TARGET, JvmTarget.JVM_11)

      val classpathFiles = LinkedHashSet<File>()
      var hasBootClasspath = false

      if (module != null) {
        // Reuse already-resolved compile classpaths from ModuleProject
        module.getCompileClasspaths().filter { it.exists() }.forEach { classpathFiles.add(it) }

        // Reuse Android boot classpaths if this is an AndroidModule
        if (module is AndroidModule) {
          module.bootClassPaths
            .filter { it.exists() }
            .forEach {
              classpathFiles.add(it)
              hasBootClasspath = true
            }
        }

        // Add module Java & Kotlin source roots for cross-language resolution
        val sourceDirs = module.getCompileSourceDirectories().filter { it.exists() }
        if (sourceDirs.isNotEmpty()) {
          config.addJavaSourceRoots(sourceDirs.toList())
          config.addKotlinSourceRoots(sourceDirs.map { it.absolutePath })
        }
      }

      // Include Environment.ANDROID_JAR if available and not already present
      if (!hasBootClasspath) {
        try {
          val androidJar = com.itsaky.androidide.utils.Environment.ANDROID_JAR
          if (androidJar != null && androidJar.exists()) {
            classpathFiles.add(androidJar)
            hasBootClasspath = true
          }
        } catch (_: Throwable) {
          // Ignore if Environment is not initialized (e.g., standalone unit tests)
        }
      }

      // Configure JDK_HOME when running with a standard JDK (e.g. JVM tests or JDK-backed runtime)
      val jdkHome = findJdkHome()
      if (!hasBootClasspath && jdkHome != null) {
        config.put(JVMConfigurationKeys.JDK_HOME, jdkHome)
        config.put(JVMConfigurationKeys.NO_JDK, false)
      } else {
        config.put(JVMConfigurationKeys.NO_JDK, hasBootClasspath)
      }

      // Ensure kotlin-stdlib from the current runtime is available for basic stdlib types (String,
      // List, etc.)
      findKotlinStdlibJar()?.let { classpathFiles.add(it) }

      if (classpathFiles.isNotEmpty()) {
        config.addJvmClasspathRoots(classpathFiles.toList())
      }

      return config
    }

    private fun findJdkHome(): File? {
      val javaHome = System.getProperty("java.home") ?: return null
      val dir = File(javaHome)
      return if (
        dir.exists() &&
          dir.isDirectory &&
          (File(dir, "lib/jrt-fs.jar").exists() ||
            File(dir, "jre/lib/rt.jar").exists() ||
            File(dir, "lib/rt.jar").exists())
      ) {
        dir
      } else {
        null
      }
    }

    private fun findKotlinStdlibJar(): File? {
      return try {
        val url = Unit::class.java.protectionDomain?.codeSource?.location ?: return null
        val file = File(url.toURI())
        if (file.exists() && file.extension == "jar") file else null
      } catch (_: Throwable) {
        null
      }
    }
  }
}
