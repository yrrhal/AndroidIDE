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

package com.itsaky.androidide.build

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.lsp.models.DiagnosticSeverity
import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import org.junit.Test
import java.io.File

class BuildErrorParserTest {

  private val projectRoot = File("/workspace/sample-app")

  @Test
  fun `parses javac error with line only`() {
    val line = "/workspace/sample-app/app/src/main/java/com/example/MainActivity.java:25: error: cannot find symbol"
    val parsed = BuildErrorParser.parseLine(line, projectRoot)

    assertThat(parsed).isNotNull()
    assertThat(parsed!!.file.path).isEqualTo("/workspace/sample-app/app/src/main/java/com/example/MainActivity.java")
    assertThat(parsed.line).isEqualTo(24)
    assertThat(parsed.column).isEqualTo(0)
    assertThat(parsed.severity).isEqualTo(DiagnosticSeverity.ERROR)
    assertThat(parsed.source).isEqualTo("javac")
    assertThat(parsed.message).isEqualTo("cannot find symbol")
    assertThat(line.substring(parsed.linkStart, parsed.linkEnd))
      .isEqualTo("/workspace/sample-app/app/src/main/java/com/example/MainActivity.java:25")
  }

  @Test
  fun `parses javac warning with line and column`() {
    val line = "app/src/main/java/com/example/MainActivity.java:40:12: warning: [deprecation] foo() has been deprecated"
    val parsed = BuildErrorParser.parseLine(line, projectRoot)

    assertThat(parsed).isNotNull()
    assertThat(parsed!!.file).isEqualTo(File(projectRoot, "app/src/main/java/com/example/MainActivity.java"))
    assertThat(parsed.line).isEqualTo(39)
    assertThat(parsed.column).isEqualTo(11)
    assertThat(parsed.severity).isEqualTo(DiagnosticSeverity.WARNING)
    assertThat(parsed.source).isEqualTo("javac")
    assertThat(parsed.message).isEqualTo("[deprecation] foo() has been deprecated")
    assertThat(line.substring(parsed.linkStart, parsed.linkEnd))
      .isEqualTo("app/src/main/java/com/example/MainActivity.java:40:12")
  }

  @Test
  fun `parses modern kotlinc file URI error`() {
    val line = "e: file:///workspace/sample-app/app/src/main/java/MainActivity.kt:42:13 Unresolved reference: foo"
    val parsed = BuildErrorParser.parseLine(line, projectRoot)

    assertThat(parsed).isNotNull()
    assertThat(parsed!!.file.path).isEqualTo("/workspace/sample-app/app/src/main/java/MainActivity.kt")
    assertThat(parsed.line).isEqualTo(41)
    assertThat(parsed.column).isEqualTo(12)
    assertThat(parsed.severity).isEqualTo(DiagnosticSeverity.ERROR)
    assertThat(parsed.source).isEqualTo("kotlinc")
    assertThat(parsed.message).isEqualTo("Unresolved reference: foo")
    assertThat(line.substring(parsed.linkStart, parsed.linkEnd))
      .isEqualTo("file:///workspace/sample-app/app/src/main/java/MainActivity.kt:42:13")
  }

  @Test
  fun `parses legacy kotlinc parenthesis warning`() {
    val line = "w: app/src/main/java/Helper.kt: (12, 5): Variable 'x' is never used"
    val parsed = BuildErrorParser.parseLine(line, projectRoot)

    assertThat(parsed).isNotNull()
    assertThat(parsed!!.file).isEqualTo(File(projectRoot, "app/src/main/java/Helper.kt"))
    assertThat(parsed.line).isEqualTo(11)
    assertThat(parsed.column).isEqualTo(4)
    assertThat(parsed.severity).isEqualTo(DiagnosticSeverity.WARNING)
    assertThat(parsed.source).isEqualTo("kotlinc")
    assertThat(parsed.message).isEqualTo("Variable 'x' is never used")
  }

  @Test
  fun `parses AAPT2 prefixed XML resource error`() {
    val line = "ERROR:/workspace/sample-app/app/src/main/res/layout/activity_main.xml:15: AAPT: error: resource drawable/missing not found."
    val parsed = BuildErrorParser.parseLine(line, projectRoot)

    assertThat(parsed).isNotNull()
    assertThat(parsed!!.file.path).isEqualTo("/workspace/sample-app/app/src/main/res/layout/activity_main.xml")
    assertThat(parsed.line).isEqualTo(14)
    assertThat(parsed.column).isEqualTo(0)
    assertThat(parsed.severity).isEqualTo(DiagnosticSeverity.ERROR)
    assertThat(parsed.source).isEqualTo("aapt2")
    assertThat(parsed.message).isEqualTo("resource drawable/missing not found.")
    assertThat(line.substring(parsed.linkStart, parsed.linkEnd))
      .isEqualTo("/workspace/sample-app/app/src/main/res/layout/activity_main.xml:15")
  }

  @Test
  fun `parses XML fatal error`() {
    val line = "[Fatal Error] app/src/main/res/layout/activity_main.xml:18:3: The element type \"LinearLayout\" must be terminated."
    val parsed = BuildErrorParser.parseLine(line, projectRoot)

    assertThat(parsed).isNotNull()
    assertThat(parsed!!.file).isEqualTo(File(projectRoot, "app/src/main/res/layout/activity_main.xml"))
    assertThat(parsed.line).isEqualTo(17)
    assertThat(parsed.column).isEqualTo(2)
    assertThat(parsed.severity).isEqualTo(DiagnosticSeverity.ERROR)
    assertThat(parsed.source).isEqualTo("aapt2")
  }

  @Test
  fun `parses Gradle build script line error`() {
    val line = "Build file '/workspace/sample-app/app/build.gradle' line: 23"
    val parsed = BuildErrorParser.parseLine(line, projectRoot)

    assertThat(parsed).isNotNull()
    assertThat(parsed!!.file.path).isEqualTo("/workspace/sample-app/app/build.gradle")
    assertThat(parsed.line).isEqualTo(22)
    assertThat(parsed.column).isEqualTo(0)
    assertThat(parsed.severity).isEqualTo(DiagnosticSeverity.ERROR)
    assertThat(parsed.source).isEqualTo("gradle")
    assertThat(parsed.message).isEqualTo("Gradle script error")
  }

  @Test
  fun `parses Gradle Kotlin DSL script error`() {
    val line = "e: file:///workspace/sample-app/app/build.gradle.kts:14:5 Unresolved reference: implementation"
    val parsed = BuildErrorParser.parseLine(line, projectRoot)

    assertThat(parsed).isNotNull()
    assertThat(parsed!!.file.path).isEqualTo("/workspace/sample-app/app/build.gradle.kts")
    assertThat(parsed.line).isEqualTo(13)
    assertThat(parsed.column).isEqualTo(4)
    assertThat(parsed.source).isEqualTo("gradle")
    assertThat(parsed.message).isEqualTo("Unresolved reference: implementation")
  }

  @Test
  fun `parses Windows-style absolute and relative paths`() {
    val winAbs = """C:\Users\dev\sample-app\app\src\main\java\MainActivity.java:10:8: error: ';' expected"""
    val parsedAbs = BuildErrorParser.parseLine(winAbs, projectRoot)

    assertThat(parsedAbs).isNotNull()
    assertThat(parsedAbs!!.rawPath).isEqualTo("""C:\Users\dev\sample-app\app\src\main\java\MainActivity.java""")
    assertThat(parsedAbs.line).isEqualTo(9)
    assertThat(parsedAbs.column).isEqualTo(7)

    val winRel = """app\src\main\java\MainActivity.java:7: error: cannot find symbol"""
    val parsedRel = BuildErrorParser.parseLine(winRel, projectRoot)

    assertThat(parsedRel).isNotNull()
    assertThat(parsedRel!!.file).isEqualTo(File(projectRoot, "app/src/main/java/MainActivity.java"))
    assertThat(parsedRel.line).isEqualTo(6)
  }

  @Test
  fun `guards zero, negative, and out-of-range line and column numbers`() {
    val zeroLine = "/workspace/sample-app/app/src/main/java/Main.java:0:0: error: invalid"
    val parsedZero = BuildErrorParser.parseLine(zeroLine, projectRoot)
    assertThat(parsedZero).isNotNull()
    assertThat(parsedZero!!.line).isEqualTo(0)
    assertThat(parsedZero.column).isEqualTo(0)

    val negativeLine = "/workspace/sample-app/app/src/main/java/Main.java:-5:-2: error: negative"
    val parsedNeg = BuildErrorParser.parseLine(negativeLine, projectRoot)
    assertThat(parsedNeg).isNotNull()
    assertThat(parsedNeg!!.line).isEqualTo(0)
    assertThat(parsedNeg.column).isEqualTo(0)

    val hugeLine = "/workspace/sample-app/app/src/main/java/Main.java:999999:500: error: stale"
    val parsedHuge = BuildErrorParser.parseLine(hugeLine, projectRoot)
    assertThat(parsedHuge).isNotNull()
    val diagnostic = BuildErrorParser.toDiagnosticItem(parsedHuge!!)
    val clamped = BuildErrorParser.clampRange(diagnostic.range, lineCount = 10) { 20 }
    assertThat(clamped).isEqualTo(Range(Position(9, 20), Position(9, 20)))
  }

  @Test
  fun `formats diagnostic item message with 1-based line number`() {
    val line = "e: file:///workspace/sample-app/app/src/main/java/Main.kt:42:13 Unresolved reference: foo"
    val parsed = BuildErrorParser.parseLine(line, projectRoot)!!
    val item = BuildErrorParser.toDiagnosticItem(parsed)

    assertThat(item.message).isEqualTo("Line 42:13: Unresolved reference: foo")
    assertThat(item.range).isEqualTo(Range.pointRange(41, 12))
    assertThat(item.severity).isEqualTo(DiagnosticSeverity.ERROR)
    assertThat(item.source).isEqualTo("kotlinc")
  }

  @Test
  fun `ignores non-error log lines and oversized lines`() {
    assertThat(BuildErrorParser.parseLine("> Task :app:compileDebugKotlin FAILED", projectRoot)).isNull()
    assertThat(BuildErrorParser.parseLine("BUILD FAILED in 3s", projectRoot)).isNull()
    assertThat(BuildErrorParser.parseLine("", projectRoot)).isNull()
    assertThat(BuildErrorParser.parseLine(null, projectRoot)).isNull()
    assertThat(BuildErrorParser.parseLine("a".repeat(5000) + ":1: error: too long", projectRoot)).isNull()
  }
}
