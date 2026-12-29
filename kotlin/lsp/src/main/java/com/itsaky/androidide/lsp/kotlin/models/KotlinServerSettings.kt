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

package com.itsaky.androidide.lsp.kotlin.models

import com.facebook.ktfmt.format.Formatter
import com.facebook.ktfmt.format.FormattingOptions
import com.itsaky.androidide.lsp.util.PrefBasedServerSettings

/**
 * Server settings for [com.itsaky.androidide.lsp.kotlin.KotlinLanguageServer].
 */
open class KotlinServerSettings : PrefBasedServerSettings() {

  enum class FormatStyle {
    KOTLINLANG,
    GOOGLE,
    META
  }

  var formatStyle: FormatStyle = FormatStyle.KOTLINLANG

  fun getFormattingOptions(): FormattingOptions {
    return when (formatStyle) {
      FormatStyle.KOTLINLANG -> Formatter.KOTLINLANG_FORMAT
      FormatStyle.GOOGLE -> Formatter.GOOGLE_FORMAT
      FormatStyle.META -> FormattingOptions()
    }
  }

  companion object {
    @Volatile
    private var instance: KotlinServerSettings? = null

    @JvmStatic
    fun getInstance(): KotlinServerSettings {
      return instance ?: synchronized(this) {
        instance ?: KotlinServerSettings().also { instance = it }
      }
    }
  }
}
