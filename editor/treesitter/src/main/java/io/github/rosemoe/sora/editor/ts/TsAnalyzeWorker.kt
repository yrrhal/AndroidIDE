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

package io.github.rosemoe.sora.editor.ts

import androidx.annotation.VisibleForTesting
import com.itsaky.androidide.treesitter.TSInputEdit
import com.itsaky.androidide.treesitter.TSPoint
import com.itsaky.androidide.treesitter.TSQueryCursor
import com.itsaky.androidide.treesitter.TSTree
import com.itsaky.androidide.treesitter.api.TreeSitterInputEdit
import com.itsaky.androidide.treesitter.api.TreeSitterQueryCapture
import com.itsaky.androidide.treesitter.api.safeExecQueryCursor
import com.itsaky.androidide.treesitter.string.UTF16String
import com.itsaky.androidide.treesitter.string.UTF16StringFactory
import io.github.rosemoe.sora.data.ObjectAllocator
import io.github.rosemoe.sora.editor.ts.spans.TsSpanFactory
import io.github.rosemoe.sora.lang.analysis.StyleReceiver
import io.github.rosemoe.sora.lang.styling.CodeBlock
import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.text.ContentReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import org.slf4j.LoggerFactory
import java.util.concurrent.CancellationException
import java.util.concurrent.LinkedBlockingQueue

/**
 * @author Akash Yadav
 */
class TsAnalyzeWorker(
  private val analyzer: TsAnalyzeManager,
  private val languageSpec: TsLanguageSpec,
  private val theme: TsTheme,
  private val styles: Styles,
  private val reference: ContentReference,
  private val spanFactory: TsSpanFactory
) {

  companion object {

    private val log = LoggerFactory.getLogger(TsAnalyzeWorker::class.java)
    private const val MAX_RETAINED_APPLIED_MODS = 128
  }

  var stylesReceiver: StyleReceiver? = null

  @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
  private val analyzerContext = newSingleThreadContext("TsAnalyzeWorkerContext")

  private val analyzerScope = CoroutineScope(analyzerContext)
  private val messageChannel = LinkedBlockingQueue<Message<*>>()
  private var analyzerJob: Job? = null

  private var isInitialized = false
  @Volatile
  private var isDestroyed = false

  private val documentLock = Any()
  private val pendingMods = ArrayDeque<PendingTextMod>()
  private var prunedUpToVersion = 0L

  val document = TsTextDocument(languageSpec.language)

  internal val tree: TSTree?
    get() = document.tree

  internal val text: UTF16String
    get() = document.text

  /**
   * Capture a thread-safe snapshot of the current syntax tree (and, when [targetVersion] differs
   * from the tree's version, pending text modifications plus an optional native copy of the source
   * text when [cachedTextVersion] cannot be bridged incrementally).
   *
   * The caller owns the returned [IndentTreeSnapshot] and must close it after use.
   */
  fun snapshotForIndent(
    targetVersion: Long,
    cachedTextVersion: Long = -1L
  ): IndentTreeSnapshot? {
    synchronized(documentLock) {
      if (isDestroyed) {
        return null
      }

      val currentTree = document.tree
      if (currentTree == null || !currentTree.canAccess()) {
        return null
      }

      val treeCopy = currentTree.copy() ?: return null
      val currentTreeVersion = document.version
      if (currentTreeVersion == targetVersion) {
        return IndentTreeSnapshot(
          tree = treeCopy,
          treeVersion = currentTreeVersion,
          text = null,
          textVersion = currentTreeVersion,
          pendingTreeMods = emptyList(),
          pendingTextMods = emptyList()
        )
      }

      val canBridgeCachedText = cachedTextVersion >= 0L
        && cachedTextVersion >= prunedUpToVersion
        && cachedTextVersion <= targetVersion

      val baseTextVersion: Long
      val textCopy: UTF16String?
      if (canBridgeCachedText) {
        baseTextVersion = cachedTextVersion
        textCopy = null
      } else {
        baseTextVersion = document.textVersion
        textCopy = if (document.text.canAccess()) {
          if (document.text.length == 0) {
            UTF16StringFactory.newString()
          } else {
            document.text.subseqChars(0, document.text.length)
          }
        } else {
          null
        }
      }

      val treeMods = mutableListOf<PendingTextMod>()
      val textMods = mutableListOf<PendingTextMod>()
      for (mod in pendingMods) {
        if (mod.contentVersion > targetVersion) {
          break
        }
        if (mod.contentVersion > currentTreeVersion) {
          treeMods.add(mod)
        }
        if (mod.contentVersion > baseTextVersion) {
          textMods.add(mod)
        }
      }

      return IndentTreeSnapshot(
        tree = treeCopy,
        treeVersion = currentTreeVersion,
        text = textCopy,
        textVersion = baseTextVersion,
        pendingTreeMods = treeMods,
        pendingTextMods = textMods
      )
    }
  }

  @VisibleForTesting
  fun initSynchronouslyForTest(text: String, contentVersion: Long) {
    synchronized(documentLock) {
      document.doInit(TextInit(text, contentVersion))
      val parsed = document.parser.parseString(null, document.text)
      document.tree?.close()
      document.tree = parsed
      document.setTreeVersion(contentVersion)
      pendingMods.clear()
      prunedUpToVersion = contentVersion
    }
    isInitialized = true
  }

  @VisibleForTesting
  fun recordPendingModForTest(
    start: Int,
    end: Int,
    edit: TSInputEdit,
    changedText: String?,
    contentVersion: Long
  ) {
    onMod(Mod(TextMod(start, end, edit, changedText, contentVersion)))
  }

  internal fun init(init: Init) {
    if (isDestroyed) {
      log.warn("Received Init after TsAnalyzeWorker has been destroyed. Ignoring...")
      return
    }

    messageChannel.offer(init)
  }

  internal fun onMod(mod: Mod) {
    if (isDestroyed) {
      log.warn("Received Mod after TsAnalyzeWorker has been destroyed. Ignoring...")
      return
    }

    val textMod = mod.data
    val edit = textMod.edit
    val pending = PendingTextMod(
      start = textMod.start,
      end = textMod.end,
      startByte = edit.startByte,
      oldEndByte = edit.oldEndByte,
      newEndByte = edit.newEndByte,
      startRow = edit.startPoint.row,
      startColumn = edit.startPoint.column,
      oldEndRow = edit.oldEndPoint.row,
      oldEndColumn = edit.oldEndPoint.column,
      newEndRow = edit.newEndPoint.row,
      newEndColumn = edit.newEndPoint.column,
      changedText = textMod.changedText,
      contentVersion = textMod.contentVersion
    )

    synchronized(documentLock) {
      if (!isDestroyed) {
        pendingMods.addLast(pending)
      }
    }

    messageChannel.offer(mod)
  }

  fun stop() {
    log.debug("Stopping TsAnalyzeWorker...")
    isDestroyed = true

    document.requestCancellationAndWaitIfParsing()

    analyzerContext.close()
    messageChannel.clear()
    analyzerJob?.cancel(CancellationException("Requested to be stopped"))
    analyzerScope.cancel(CancellationException("Requested to be stopped"))
    synchronized(documentLock) {
      pendingMods.clear()
      document.close()
    }
  }

  fun start() {
    check(!isDestroyed) { "TsAnalyeWorker has already been destroyed" }

    analyzerJob = analyzerScope.launch {
      while (!isDestroyed && isActive) {
        processNextMessage()
      }
    }.also { job ->
      job.invokeOnCompletion { error ->
        if (error != null && error !is CancellationException) {
          log.error("Analyzer job failed", error)
        } else {
          log.info("Analyzer job completed")
        }
      }
    }
  }

  private fun processNextMessage() {
    val message = messageChannel.take()
    if (isDestroyed) {
      return
    }

    try {
      when (message) {
        is Init -> doInit(message)
        is Mod -> doMod(message)
      }
    } catch (err: Throwable) {
      val langName = languageSpec.language.name
      val msgType = message.javaClass.simpleName
      val msgTypeSuffix = if (message is Mod) {
        "[start=${message.data.start}, end=${message.data.end}, type=${if (message.data.changedText == null) "delete" else "insert"}]"
      } else ""
      val pendingMsgs = messageChannel.size
      log.error(
        "AnalyzeWorker[lang={}, message={}{}], pendingMsgs={}] crashed",
        langName,
        msgType,
        msgTypeSuffix,
        pendingMsgs,
        err)
    }
  }

  private fun doInit(init: Init) {
    document.requestCancellationAndWaitIfParsing()

    check(!isInitialized) {
      "'Init' must be the first message to TsAnalyzeWorker"
    }

    synchronized(documentLock) {
      if (isDestroyed) {
        return
      }
      document.doInit(init.data)
      pendingMods.clear()
      prunedUpToVersion = init.data.contentVersion
    }

    val newTree = document.parser.parseString(null, document.text)

    synchronized(documentLock) {
      if (isDestroyed) {
        newTree?.close()
        return
      }
      val previousTree = document.tree
      document.tree = newTree
      document.setTreeVersion(init.data.contentVersion)
      previousTree?.close()
    }

    updateStyles()

    isInitialized = true
  }

  private fun doMod(mod: Mod) {

    check(isInitialized) {
      "'Init' must be the first message to TsAnalyzeWorker"
    }

    val textMod = mod.data
    val edit = textMod.edit

    val oldTreeCopy = synchronized(documentLock) {
      if (isDestroyed) {
        null
      } else {
        document.tree?.takeIf { it.canAccess() }?.copy()
      }
    }

    try {
      oldTreeCopy?.edit(edit)

      synchronized(documentLock) {
        if (isDestroyed) {
          return
        }
        document.doMod(textMod)
      }
    } finally {
      (edit as? TreeSitterInputEdit?)?.recycle()
    }

    try {
      document.requestCancellationAndWaitIfParsing()

      if (isDestroyed) {
        return
      }

      val newTree = document.parser.parseString(oldTreeCopy, document.text)

      synchronized(documentLock) {
        if (isDestroyed) {
          newTree?.close()
          return
        }
        val previousTree = document.tree
        document.tree = newTree
        document.setTreeVersion(textMod.contentVersion)
        prunePendingModsLocked(textMod.contentVersion)
        previousTree?.close()
      }
    } finally {
      oldTreeCopy?.close()
    }

    updateStyles()
  }

  private fun prunePendingModsLocked(appliedVersion: Long) {
    while (pendingMods.size > MAX_RETAINED_APPLIED_MODS
      && pendingMods.first().contentVersion <= appliedVersion
    ) {
      prunedUpToVersion = pendingMods.removeFirst().contentVersion
    }
  }

  private fun updateStyles() {
    if (isDestroyed || messageChannel.isNotEmpty() || tree?.canAccess() != true) {
      // analyzer stopped or
      // more message need to be processed
      return
    }

    val tree = tree!!
    val scopedVariables = TsScopedVariables(tree, text, languageSpec)
    val oldTree = (styles.spans as? LineSpansGenerator?)?.tree
    val copied = tree.copy()

    styles.spans = LineSpansGenerator(
      copied,
      reference.lineCount,
      reference.reference,
      theme,
      languageSpec,
      scopedVariables,
      spanFactory
    )

    val oldBlocks = styles.blocks
    updateCodeBlocks()
    oldBlocks?.also { ObjectAllocator.recycleBlockLines(it) }

    stylesReceiver?.setStyles(analyzer, styles) {
      oldTree?.close()
    }

    stylesReceiver?.updateBracketProvider(analyzer, TsBracketPairs(copied, languageSpec))
  }

  private fun updateCodeBlocks() {
    if (languageSpec.blocksQuery.patternCount == 0
      || !languageSpec.blocksQuery.canAccess()
      || tree?.canAccess() != true
    ) {
      return
    }

    val blocks = mutableListOf<CodeBlock>()
    TSQueryCursor.create().use { cursor ->

      cursor.safeExecQueryCursor(
        query = languageSpec.blocksQuery,
        tree = tree,
        recycleNodeAfterUse = true,
        matchCondition = { !isDestroyed },
        onClosedOrEdited = { blocks.clear() },
        debugName = "TsAnalyzeManager.updateCodeBlocks()"
      ) { match ->
        if (!languageSpec.blocksPredicator.doPredicate(
            languageSpec.predicates,
            text,
            match
          )
        ) {
          return@safeExecQueryCursor
        }

        match.captures.forEach { capture ->
          val block = ObjectAllocator.obtainBlockLine()
          var node = capture.node
          val start = node.startPoint

          block.startLine = start.row
          block.startColumn = start.column / 2

          val end = if (languageSpec.blocksQuery.getCaptureNameForId(capture.index)
              .endsWith(".marked")
          ) {
            // Goto last terminal element
            while (node.childCount > 0) {
              node = node.getChild(node.childCount - 1)
            }
            node.startPoint
          } else {
            node.endPoint
          }
          block.endLine = end.row
          block.endColumn = end.column / 2
          if (block.endLine - block.startLine > 1) {
            blocks.add(block)
          }

          (capture as? TreeSitterQueryCapture?)?.recycle()
        }
      }
    }

    val distinct = blocks.asSequence().distinct().toMutableList()
    styles.blocks = distinct
    styles.finishBuilding()
  }
}

internal interface Message<T> {

  val data: T
}

internal data class Init(override val data: TextInit) : Message<TextInit>

internal data class Mod(override val data: TextMod) : Message<TextMod>

internal data class TextInit(
  val text: String,
  val contentVersion: Long
)

internal data class TextMod(
  val start: Int,
  val end: Int,
  val edit: TSInputEdit,
  val changedText: String?,
  val contentVersion: Long
)

/**
 * Thread-safe, non-pooled representation of a pending text modification recorded on the UI thread
 * before [TsAnalyzeWorker] finishes applying it asynchronously.
 */
data class PendingTextMod(
  val start: Int,
  val end: Int,
  val startByte: Int,
  val oldEndByte: Int,
  val newEndByte: Int,
  val startRow: Int,
  val startColumn: Int,
  val oldEndRow: Int,
  val oldEndColumn: Int,
  val newEndRow: Int,
  val newEndColumn: Int,
  val changedText: String?,
  val contentVersion: Long
) {

  fun toTSInputEdit(): TSInputEdit = TSInputEdit.create(
    startByte,
    oldEndByte,
    newEndByte,
    TSPoint.create(startRow, startColumn),
    TSPoint.create(oldEndRow, oldEndColumn),
    TSPoint.create(newEndRow, newEndColumn)
  )!!
}

/**
 * Snapshot of [TsTextDocument] state owned by the caller for UI-thread indentation computation.
 */
class IndentTreeSnapshot(
  val tree: TSTree,
  val treeVersion: Long,
  text: UTF16String?,
  val textVersion: Long,
  val pendingTreeMods: List<PendingTextMod>,
  val pendingTextMods: List<PendingTextMod>
) : AutoCloseable {

  var text: UTF16String? = text
    private set

  /**
   * Detach ownership of [text] so the caller can retain and close it independently.
   */
  fun detachText(): UTF16String? {
    val current = text
    text = null
    return current
  }

  override fun close() {
    text?.close()
    text = null
    tree.close()
  }
}