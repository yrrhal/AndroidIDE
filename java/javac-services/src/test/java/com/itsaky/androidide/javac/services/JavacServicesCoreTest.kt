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

package com.itsaky.androidide.javac.services

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.javac.services.compiler.CancelServiceImpl
import com.itsaky.androidide.javac.services.util.JavaDiagnosticUtils
import com.itsaky.androidide.javac.services.util.ReparserUtils
import java.util.Locale
import jdkx.tools.Diagnostic
import jdkx.tools.JavaFileObject
import openjdk.tools.javac.util.Context
import openjdk.tools.javac.util.Position
import org.junit.Assert.assertThrows
import org.junit.Test

class JavacServicesCoreTest {

  @Test
  fun `CancelService registers in Context and aborts when cancelled`() {
    val context = Context()
    val defaultService = CancelService.instance(context)
    assertThat(defaultService.isCanceled).isFalse()
    defaultService.abortIfCanceled()

    val customContext = Context()
    val cancelImpl = CancelServiceImpl()
    CancelService.preRegister(customContext, cancelImpl)
    assertThat(CancelService.instance(customContext)).isSameInstanceAs(cancelImpl)
    assertThat(cancelImpl.isCanceled).isFalse()
    assertThat(cancelImpl.cancel()).isTrue()
    assertThat(cancelImpl.cancel()).isFalse()
    assertThat(cancelImpl.isCanceled).isTrue()

    assertThrows(CancelAbort::class.java) { cancelImpl.abortIfCanceled() }
  }

  @Test
  fun `JavaDiagnosticUtils returns null for non-javac Diagnostic implementations`() {
    val customDiagnostic =
      object : Diagnostic<JavaFileObject> {
        override fun getKind(): Diagnostic.Kind = Diagnostic.Kind.ERROR

        override fun getSource(): JavaFileObject? = null

        override fun getPosition(): Long = Diagnostic.NOPOS

        override fun getStartPosition(): Long = Diagnostic.NOPOS

        override fun getEndPosition(): Long = Diagnostic.NOPOS

        override fun getLineNumber(): Long = Diagnostic.NOPOS

        override fun getColumnNumber(): Long = Diagnostic.NOPOS

        override fun getCode(): String = "custom.error"

        override fun getMessage(locale: Locale?): String = "custom message"
      }

    assertThat(JavaDiagnosticUtils.asJCDiagnostic(customDiagnostic)).isNull()
    assertThat(JavaDiagnosticUtils.asUnwrapper(customDiagnostic)).isNull()
  }

  @Test
  fun `ReparserUtils builds line map when reparse reflection is available`() {
    val source = "class A {\n  int x;\n}\n".toCharArray()
    val lineMap = Position.makeLineMap(source, source.size, false)
    assertThat(lineMap.getLineNumber(0)).isEqualTo(1)
    assertThat(lineMap.getLineNumber(12)).isEqualTo(2)

    if (ReparserUtils.canReparse()) {
      val updated = "a\nb\nc\n".toCharArray()
      ReparserUtils.buildLineMap(lineMap, updated, updated.size)
      assertThat(lineMap.getLineNumber(4)).isEqualTo(3)
    }
  }
}
