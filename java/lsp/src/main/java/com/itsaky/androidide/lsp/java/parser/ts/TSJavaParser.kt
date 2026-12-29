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

package com.itsaky.androidide.lsp.java.parser.ts

import androidx.annotation.VisibleForTesting
import com.google.common.hash.Hashing
import com.itsaky.androidide.eventbus.events.file.FileDeletionEvent
import com.itsaky.androidide.eventbus.events.file.FileRenameEvent
import com.itsaky.androidide.lsp.java.parser.IJavaParser
import com.itsaky.androidide.treesitter.TSParser
import com.itsaky.androidide.treesitter.java.TSLanguageJava
import com.itsaky.androidide.utils.StopWatch
import jdkx.tools.JavaFileObject
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.slf4j.LoggerFactory

/**
 * [IJavaParser] which uses tree sitter to parse source files.
 *
 * @author Akash Yadav
 */
object TSJavaParser : IJavaParser<TSParseResult> {

  private val cache = TSParseCache(15) // cache 15 results at max
  private val parserLock = Any()

  @Volatile
  private var isClosed = false

  @VisibleForTesting
  internal var parserFactory: () -> TSParser = {
    TSParser.create().also { it.language = TSLanguageJava.getInstance() }
  }

  private var parserInstance: TSParser? = null

  private val parser: TSParser
    get() {
      check(!isClosed) { "${javaClass.simpleName} instance has been closed" }
      return parserInstance ?: parserFactory().also { parserInstance = it }
    }

  private val log = LoggerFactory.getLogger(TSJavaParser::class.java)

  init {
    EventBus.getDefault().register(this)
  }

  @Subscribe(threadMode = ThreadMode.ASYNC)
  fun onFileDeleted(event: FileDeletionEvent) {
    synchronized(this.cache) { this.cache.remove(event.file.toPath().toAbsolutePath().toUri()) }
  }

  @Subscribe(threadMode = ThreadMode.ASYNC)
  fun onFileRenamed(event: FileRenameEvent) {
    synchronized(this.cache) {
      // Remove the old URI entry rather than re-inserting it after remove() closes its tree.
      this.cache.remove(event.file.toPath().toAbsolutePath().toUri())
    }
  }

  override fun parse(file: JavaFileObject): TSParseResult {
    return withParseResult(file) { it }
  }

  /**
   * Parses (or retrieves from cache) the given [file] and invokes [action] while synchronizing
   * against cache eviction/removal so the borrowed [TSParseResult.tree] remains live for the
   * entire duration of [action].
   */
  fun <R> withParseResult(
    file: JavaFileObject,
    content: CharSequence? = null,
    action: (TSParseResult) -> R
  ): R {
    check(file.kind == JavaFileObject.Kind.SOURCE) { "File must a source file object" }

    val sourceContent = content ?: file.getCharContent(false)
    val contentHash = computeContentHash(sourceContent)
    val uri = file.toUri()
    val lastModified = file.lastModified

    synchronized(this.cache) {
      check(!isClosed) { "${javaClass.simpleName} instance has been closed" }
      val result = this.cache[uri]
      if (result != null) {
        if (result.fileModified == lastModified && result.contentHash == contentHash) {
          // cache hit and both modification timestamp and content hash match
          log.info("Using cached parse tree")
          return action(result)
        }
        // cache hit, but modified timestamp or content hash differs; need to reparse
      }
    }

    val parseTree = synchronized(this.parserLock) {
      val currentParser = this.parser
      currentParser.reset()
      val watch = StopWatch("[TreeSitter] Parsing")
      if (currentParser.isParsing) {
        currentParser.requestCancellationAndWait()
      }
      val tree = currentParser.parseString(sourceContent.toString())
      watch.log()
      tree
    }

    val result = TSParseResult(uri, lastModified, contentHash, parseTree)

    synchronized(this.cache) {
      if (isClosed) {
        result.closeInternal()
        throw IllegalStateException("${javaClass.simpleName} instance has been closed")
      }
      this.cache.put(result.uri, result)
      return action(result)
    }
  }

  override fun close() {
    synchronized(this.cache) {
      if (isClosed) {
        return
      }
      isClosed = true
      this.cache.evictAll()
    }
    synchronized(this.parserLock) {
      parserInstance?.close()
      parserInstance = null
    }
    if (EventBus.getDefault().isRegistered(this)) {
      EventBus.getDefault().unregister(this)
    }
  }

  internal fun computeContentHash(content: CharSequence): String {
    return Hashing.murmur3_128().hashUnencodedChars(content).toString()
  }

  @VisibleForTesting
  internal fun resetForTesting(
    factory: () -> TSParser = {
      TSParser.create().also { it.language = TSLanguageJava.getInstance() }
    }
  ) {
    synchronized(this.cache) {
      this.cache.evictAll()
      isClosed = false
    }
    synchronized(this.parserLock) {
      parserInstance?.close()
      parserInstance = null
      parserFactory = factory
    }
    if (!EventBus.getDefault().isRegistered(this)) {
      EventBus.getDefault().register(this)
    }
  }
}
