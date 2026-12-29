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

package com.itsaky.androidide.lsp.java.actions

import com.itsaky.androidide.actions.ActionData
import com.itsaky.androidide.actions.requirePath
import com.itsaky.androidide.lsp.java.compiler.CompileTask
import com.itsaky.androidide.lsp.java.rewrite.Rewrite
import com.itsaky.androidide.lsp.models.DiagnosticItem
import org.slf4j.LoggerFactory
import java.nio.file.Path

/**
 * Base class for Java diagnostic quick-fix actions that compile the current file and apply a
 * [Rewrite].
 */
abstract class BaseJavaDiagnosticAction : BaseJavaCodeAction() {

  override var label: String = ""

  protected abstract val diagnosticCode: String

  protected open val failureMessage: String
    get() = "Unable to perform diagnostic action: $id"

  companion object {

    private val log = LoggerFactory.getLogger(BaseJavaDiagnosticAction::class.java)
  }

  override fun prepare(data: ActionData) {
    super.prepare(data)
    prepareDiagnostic(data, diagnosticCode)
  }

  override suspend fun execAction(data: ActionData): Any {
    val diagnostic = data[DiagnosticItem::class.java] ?: return Any()
    val compiler = data.findCompiler() ?: return Any()
    val file = data.requirePath()
    return compiler.compile(file).get { task ->
      createRewrite(task, file, diagnostic) ?: Any()
    }
  }

  override fun postExec(data: ActionData, result: Any) {
    if (result !is Rewrite) {
      log.warn(failureMessage)
      return
    }

    performCodeAction(data, result)
  }

  protected abstract fun createRewrite(
    task: CompileTask,
    file: Path,
    diagnostic: DiagnosticItem
  ): Rewrite?
}
