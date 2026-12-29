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

import com.facebook.ktfmt.format.Formatter
import com.itsaky.androidide.lsp.api.IServerSettings
import com.itsaky.androidide.lsp.kotlin.models.KotlinServerSettings
import com.itsaky.androidide.lsp.models.CodeFormatResult
import com.itsaky.androidide.lsp.models.FormatCodeParams
import org.slf4j.LoggerFactory

/**
 * Formats Kotlin source code (`.kt` and `.kts`) using `ktfmt`.
 */
class KotlinFormatProvider(
  private val settings: IServerSettings
) {

  fun format(params: FormatCodeParams?): CodeFormatResult {
    if (params == null) {
      return CodeFormatResult.NONE
    }

    val content = params.content.toString()
    if (content.isBlank()) {
      return CodeFormatResult.NONE
    }

    val kotlinSettings = settings as? KotlinServerSettings ?: KotlinServerSettings.getInstance()
    return try {
      val formatted = Formatter.format(kotlinSettings.getFormattingOptions(), content)
      if (formatted == content) {
        CodeFormatResult.NONE
      } else {
        CodeFormatResult.forWholeContent(content, formatted)
      }
    } catch (e: Throwable) {
      log.warn("Failed to format Kotlin code: {}", e.message)
      CodeFormatResult.NONE
    }
  }

  companion object {
    private val log = LoggerFactory.getLogger(KotlinFormatProvider::class.java)
  }
}
