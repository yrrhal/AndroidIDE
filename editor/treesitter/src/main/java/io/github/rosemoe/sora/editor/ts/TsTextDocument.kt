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

import com.itsaky.androidide.treesitter.TSLanguage
import com.itsaky.androidide.treesitter.TSParser
import com.itsaky.androidide.treesitter.TSTree
import com.itsaky.androidide.treesitter.string.UTF16String
import com.itsaky.androidide.treesitter.string.UTF16StringFactory

/**
 * A text document which maintains a [TSTree] and the associated [UTF16String].
 *
 * @author Akash Yadav
 */
class TsTextDocument(
  language: TSLanguage
) : AutoCloseable {

  @Volatile
  private var documentVersion = 1L

  @Volatile
  private var sourceTextVersion = 1L

  /**
   * The version of this text document's syntax tree.
   */
  val version: Long
    get() = documentVersion

  /**
   * The version of [text] after the latest applied text modification.
   */
  val textVersion: Long
    get() = sourceTextVersion

  /**
   * The source text.
   */
  val text = UTF16StringFactory.newString()

  /**
   * The parser used to parse the source text into a syntax tree.
   */
  val parser = TSParser.create().also {
    it.language = language
  }

  /**
   * The syntax tree.
   */
  var tree: TSTree? = null
    internal set

  companion object {

    /**
     * Apply a text modification to the given [UTF16String].
     */
    fun applyTextMod(
      text: UTF16String,
      start: Int,
      startByte: Int,
      oldEndByte: Int,
      changedText: String?
    ) {
      if (changedText == null) {
        text.deleteBytes(startByte, oldEndByte)
      } else {
        if (start == text.length) {
          text.append(changedText)
        } else {
          text.insert(start, changedText)
        }
      }
    }
  }

  /**
   * Request the parser to cancel parsing if a parsing is in progress.
   */
  fun requestCancellationAndWaitIfParsing() {
    if (parser.isParsing) {
      parser.requestCancellationAndWait()
    }
  }

  internal fun setTreeVersion(version: Long) {
    documentVersion = version
  }

  /**
   * Initialize the source text with the given initialization message. The caller is responsible
   * for handling the source text state i.e. this method does not check whether the text is already
   * initialized or not.
   */
  internal fun doInit(init: TextInit) {
    text.append(init.text)
    sourceTextVersion = init.contentVersion
    documentVersion = init.contentVersion
  }

  /**
   * Apply the given [text modification][TextMod] to the source text.
   *
   * @param mod The text modification.
   */
  internal fun doMod(mod: TextMod) {
    val edit = mod.edit
    applyTextMod(
      text = text,
      start = mod.start,
      startByte = edit.startByte,
      oldEndByte = edit.oldEndByte,
      changedText = mod.changedText
    )

    sourceTextVersion = mod.contentVersion
  }

  /**
   * Parse the source text into a syntax tree, using the given [oldTree] for incremental parsing.
   */
  internal fun reparse(oldTree: TSTree? = null): TSTree? {
    tree = parser.parseString(oldTree, text)
    return tree
  }

  override fun close() {
    text?.close()
    tree?.close()
    parser.close()
  }
}