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
package com.itsaky.androidide.lsp.java.actions.diagnostics

import com.itsaky.androidide.lsp.java.actions.BaseJavaDiagnosticAction
import com.itsaky.androidide.lsp.java.compiler.CompileTask
import com.itsaky.androidide.lsp.java.models.DiagnosticCode
import com.itsaky.androidide.lsp.java.rewrite.RemoveMethod
import com.itsaky.androidide.lsp.java.rewrite.Rewrite
import com.itsaky.androidide.lsp.java.utils.CodeActionUtils.findMethod
import com.itsaky.androidide.lsp.models.DiagnosticItem
import com.itsaky.androidide.resources.R
import java.nio.file.Path

/** @author Akash Yadav */
class RemoveMethodAction : BaseJavaDiagnosticAction() {

  override val id: String = "ide.editor.lsp.java.diagnostics.removeMethod"
  override val diagnosticCode = DiagnosticCode.UNUSED_METHOD.id
  override val titleTextRes: Int = R.string.action_remove_method
  override val failureMessage: String = "Unable to remove method"

  override fun createRewrite(
    task: CompileTask,
    file: Path,
    diagnostic: DiagnosticItem
  ): Rewrite {
    val unusedMethod = findMethod(task, diagnostic.range)
    return RemoveMethod(
      unusedMethod.className,
      unusedMethod.methodName,
      unusedMethod.erasedParameterTypes
    )
  }
}
