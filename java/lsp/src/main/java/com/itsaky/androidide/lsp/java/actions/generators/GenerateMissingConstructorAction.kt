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
package com.itsaky.androidide.lsp.java.actions.generators

import com.itsaky.androidide.lsp.java.actions.BaseJavaDiagnosticAction
import com.itsaky.androidide.lsp.java.compiler.CompileTask
import com.itsaky.androidide.lsp.java.models.DiagnosticCode
import com.itsaky.androidide.lsp.java.rewrite.GenerateRecordConstructor
import com.itsaky.androidide.lsp.java.rewrite.Rewrite
import com.itsaky.androidide.lsp.java.utils.CodeActionUtils
import com.itsaky.androidide.lsp.models.DiagnosticItem
import com.itsaky.androidide.resources.R
import java.nio.file.Path

/** @author Akash Yadav */
class GenerateMissingConstructorAction : BaseJavaDiagnosticAction() {

  override val id = "ide.editor.lsp.java.generator.missingConstructor"
  override val diagnosticCode = DiagnosticCode.MISSING_CONSTRUCTOR.id
  override val titleTextRes: Int = R.string.action_generate_missing_constructor
  override val failureMessage: String = "Unable to generate constructor"

  override fun createRewrite(
    task: CompileTask,
    file: Path,
    diagnostic: DiagnosticItem
  ): Rewrite? {
    val needsConstructor =
      CodeActionUtils.findClassNeedingConstructor(task, diagnostic.range) ?: return null
    return GenerateRecordConstructor(needsConstructor)
  }
}
