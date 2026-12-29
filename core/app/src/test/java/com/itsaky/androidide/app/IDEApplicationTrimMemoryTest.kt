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

package com.itsaky.androidide.app

import android.content.ComponentCallbacks2
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.lsp.api.ILanguageClient
import com.itsaky.androidide.lsp.api.ILanguageServer
import com.itsaky.androidide.lsp.api.ILanguageServerRegistry
import com.itsaky.androidide.lsp.api.IServerSettings
import com.itsaky.androidide.lsp.java.compiler.JavaCompilerService
import com.itsaky.androidide.lsp.models.CompletionParams
import com.itsaky.androidide.lsp.models.CompletionResult
import com.itsaky.androidide.lsp.models.DefinitionParams
import com.itsaky.androidide.lsp.models.DefinitionResult
import com.itsaky.androidide.lsp.models.DiagnosticResult
import com.itsaky.androidide.lsp.models.ExpandSelectionParams
import com.itsaky.androidide.lsp.models.ReferenceParams
import com.itsaky.androidide.lsp.models.ReferenceResult
import com.itsaky.androidide.lsp.models.SignatureHelp
import com.itsaky.androidide.lsp.models.SignatureHelpParams
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.projects.IWorkspace
import com.itsaky.androidide.projects.util.BootClasspathProvider
import com.itsaky.androidide.projects.util.StringSearch
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class IDEApplicationTrimMemoryTest {

  private lateinit var tempDir: File
  private lateinit var sampleJavaFile: Path
  private lateinit var stubBootJar: File
  private lateinit var recordingServer: RecordingLanguageServer

  private class RecordingLanguageServer(override val serverId: String) : ILanguageServer {
    val receivedTrimLevels = CopyOnWriteArrayList<Int>()
    val lastTrimThread = AtomicReference<Thread?>()
    @Volatile var latch: CountDownLatch? = null

    override val client: ILanguageClient? = null

    override fun shutdown() {}

    override fun connectClient(client: ILanguageClient?) {}

    override fun applySettings(settings: IServerSettings?) {}

    override fun setupWorkspace(workspace: IWorkspace) {}

    override fun complete(params: CompletionParams?): CompletionResult = CompletionResult.EMPTY

    override suspend fun findReferences(params: ReferenceParams): ReferenceResult =
      ReferenceResult(emptyList())

    override suspend fun findDefinition(params: DefinitionParams): DefinitionResult =
      DefinitionResult(emptyList())

    override suspend fun expandSelection(params: ExpandSelectionParams): Range = params.selection

    override suspend fun signatureHelp(params: SignatureHelpParams): SignatureHelp =
      SignatureHelp(emptyList(), -1, -1)

    override suspend fun analyze(file: Path): DiagnosticResult = DiagnosticResult.NO_UPDATE

    override fun onTrimMemory(level: Int) {
      lastTrimThread.set(Thread.currentThread())
      receivedTrimLevels.add(level)
      latch?.countDown()
    }
  }

  @Before
  fun setUp() {
    tempDir = Files.createTempDirectory("ide-app-trim-test").toFile()
    sampleJavaFile =
      File(tempDir, "Sample.java")
        .apply { writeText("public class Sample { public interface Inner {} }") }
        .toPath()
    stubBootJar = File(tempDir, "boot-stub.jar")
    JarOutputStream(FileOutputStream(stubBootJar)).use { jos ->
      jos.putNextEntry(JarEntry("android/os/Bundle.class"))
      jos.write(byteArrayOf(0))
      jos.closeEntry()
    }

    recordingServer = RecordingLanguageServer("test.trim.server")
    ILanguageServerRegistry.getDefault().register(recordingServer)
  }

  @After
  fun tearDown() {
    runCatching { ILanguageServerRegistry.getDefault().unregister(recordingServer.serverId) }
    JavaCompilerService.clearCaches()
    StringSearch.clearCache()
    BootClasspathProvider.drop(stubBootJar.path)
    tempDir.deleteRecursively()
  }

  private fun populateStaticCaches() {
    JavaCompilerService.putCachedWordForTesting(sampleJavaFile, "Sample", true)
    assertThat(StringSearch.containsClass(sampleJavaFile, "Sample")).isTrue()
    BootClasspathProvider.update(listOf(stubBootJar.path))

    assertThat(JavaCompilerService.getStaticCacheSize()).isGreaterThan(0)
    assertThat(StringSearch.getCacheSize()).isGreaterThan(0)
    assertThat(BootClasspathProvider.contains(stubBootJar.path)).isTrue()
  }

  @Test
  fun `onTrimMemory dispatches work off the calling thread`() {
    val app = IDEApplication()
    val latch = CountDownLatch(1)
    recordingServer.latch = latch
    val callerThread = Thread.currentThread()

    app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)

    assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue()
    assertThat(recordingServer.receivedTrimLevels)
      .containsExactly(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
    assertThat(recordingServer.lastTrimThread.get()).isNotSameInstanceAs(callerThread)
  }

  @Test
  fun `moderate and UI hidden trim clears static caches but keeps boot classpath`() {
    val app = IDEApplication().apply { trimMemoryExecutor = Executor { it.run() } }
    populateStaticCaches()

    app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)

    assertThat(recordingServer.receivedTrimLevels)
      .containsExactly(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
    assertThat(JavaCompilerService.getStaticCacheSize()).isEqualTo(0)
    assertThat(StringSearch.getCacheSize()).isEqualTo(0)
    // Tier 1 should not drop boot classpath tries.
    assertThat(BootClasspathProvider.contains(stubBootJar.path)).isTrue()
  }

  @Test
  fun `running low and critical trim clears static caches and drops boot classpath`() {
    val app = IDEApplication().apply { trimMemoryExecutor = Executor { it.run() } }
    populateStaticCaches()

    app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)

    assertThat(recordingServer.receivedTrimLevels)
      .containsExactly(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
    assertThat(JavaCompilerService.getStaticCacheSize()).isEqualTo(0)
    assertThat(StringSearch.getCacheSize()).isEqualTo(0)
    assertThat(BootClasspathProvider.contains(stubBootJar.path)).isFalse()

    // Re-populate and verify TRIM_MEMORY_RUNNING_CRITICAL also drops boot classpath.
    populateStaticCaches()
    app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
    assertThat(JavaCompilerService.getStaticCacheSize()).isEqualTo(0)
    assertThat(StringSearch.getCacheSize()).isEqualTo(0)
    assertThat(BootClasspathProvider.contains(stubBootJar.path)).isFalse()
  }

  @Test
  fun `onLowMemory forwards TRIM_MEMORY_COMPLETE and clears all caches and boot classpath`() {
    val app = IDEApplication().apply { trimMemoryExecutor = Executor { it.run() } }
    populateStaticCaches()

    app.onLowMemory()

    assertThat(recordingServer.receivedTrimLevels)
      .containsExactly(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
    assertThat(JavaCompilerService.getStaticCacheSize()).isEqualTo(0)
    assertThat(StringSearch.getCacheSize()).isEqualTo(0)
    assertThat(BootClasspathProvider.contains(stubBootJar.path)).isFalse()
  }
}
