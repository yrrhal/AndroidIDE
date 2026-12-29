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

package com.termux.shared

import android.os.Bundle
import com.google.common.truth.Truth.assertThat
import com.termux.shared.data.DataUtils
import com.termux.shared.errors.Errno
import com.termux.shared.errors.Error
import com.termux.shared.file.filesystem.FilePermission
import com.termux.shared.file.filesystem.FilePermissions
import com.termux.shared.file.filesystem.FileType
import com.termux.shared.file.filesystem.FileTypes
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TermuxSharedUtilsTest {

  @Test
  fun `DataUtils truncates output, parses primitives, formats hex, and indents strings`() {
    assertThat(DataUtils.getTruncatedCommandOutput(null, 10, true, false, false)).isNull()
    assertThat(DataUtils.getTruncatedCommandOutput("hello world", 5, true, false, false))
      .isEqualTo("hello")
    assertThat(DataUtils.getTruncatedCommandOutput("line1\nline2\nline3", 10, false, true, false))
      .isEqualTo("line3")
    assertThat(DataUtils.getTruncatedCommandOutput("01234567890123456789", 18, true, false, true))
      .isEqualTo("(truncated) 012345")

    val items = arrayOf("foo-bar", "bar-baz")
    DataUtils.replaceSubStringsInStringArrayItems(items, "bar", "qux")
    assertThat(items.toList()).containsExactly("foo-qux", "qux-baz").inOrder()

    assertThat(DataUtils.getFloatFromString("2.5", 0f)).isEqualTo(2.5f)
    assertThat(DataUtils.getFloatFromString("bad", 1.5f)).isEqualTo(1.5f)
    assertThat(DataUtils.getIntFromString("42", -1)).isEqualTo(42)
    assertThat(DataUtils.getIntFromString(null, -1)).isEqualTo(-1)
    assertThat(DataUtils.getStringFromInteger(7, "def")).isEqualTo("7")
    assertThat(DataUtils.getStringFromInteger(null, "def")).isEqualTo("def")

    assertThat(DataUtils.bytesToHex(byteArrayOf(0x0A, 0xFF.toByte(), 0x10))).isEqualTo("0AFF10")

    val bundle = Bundle().apply { putString("port", "8080") }
    assertThat(DataUtils.getIntStoredAsStringFromBundle(bundle, "port", 80)).isEqualTo(8080)
    assertThat(DataUtils.getIntStoredAsStringFromBundle(null, "port", 80)).isEqualTo(80)

    assertThat(DataUtils.clamp(5, 1, 10)).isEqualTo(5)
    assertThat(DataUtils.clamp(-3, 1, 10)).isEqualTo(1)
    assertThat(DataUtils.clamp(42, 1, 10)).isEqualTo(10)
    assertThat(DataUtils.rangedOrDefault(5f, 1f, 0f, 10f)).isEqualTo(5f)
    assertThat(DataUtils.rangedOrDefault(25f, 1f, 0f, 10f)).isEqualTo(1f)

    assertThat(DataUtils.getSpaceIndentedString("a\nb", 1)).isEqualTo("    a\n    b")
    assertThat(DataUtils.getTabIndentedString("a\nb", 2)).isEqualTo("\t\ta\n\t\tb")
    assertThat(DataUtils.getDefaultIfNull<String>(null, "fallback")).isEqualTo("fallback")
    assertThat(DataUtils.getDefaultIfUnset("", "fallback")).isEqualTo("fallback")
    assertThat(DataUtils.isNullOrEmpty("")).isTrue()
    assertThat(DataUtils.isNullOrEmpty("x")).isFalse()
    assertThat(DataUtils.getSerializedSize("hello")).isGreaterThan(0L)
  }

  @Test
  fun `Errno and Error track failure states, formatting, and lookup`() {
    val customErrno = Errno("TestDomain", 77, "Failed on %s")
    assertThat(Errno.valueOf("TestDomain", 77)).isSameInstanceAs(customErrno)
    assertThat(Errno.valueOf("", 77)).isNull()

    val formattedError = customErrno.getError("disk")
    assertThat(formattedError.isStateFailed).isTrue()
    assertThat(formattedError.type).isEqualTo("TestDomain")
    assertThat(formattedError.code).isEqualTo(77)
    assertThat(formattedError.message).isEqualTo("Failed on disk")
    assertThat(customErrno.equalsErrorTypeAndCode(formattedError)).isTrue()

    formattedError.prependMessage("[IO] ")
    formattedError.appendMessage("!")
    assertThat(formattedError.message).isEqualTo("[IO] Failed on disk!")

    val ok = Error()
    assertThat(ok.isStateFailed).isFalse()
    assertThat(ok.code).isEqualTo(Errno.ERRNO_SUCCESS.code)

    val cause = IllegalStateException("boom")
    val withCause = customErrno.getError(cause, "net")
    assertThat(withCause.throwablesList).containsExactly(cause)
  }

  @Test
  fun `FilePermissions and FileTypes convert POSIX permission strings and flags`() {
    val perms = FilePermissions.fromString("rwxr-x---")
    assertThat(perms)
      .containsExactly(
        FilePermission.OWNER_READ,
        FilePermission.OWNER_WRITE,
        FilePermission.OWNER_EXECUTE,
        FilePermission.GROUP_READ,
        FilePermission.GROUP_EXECUTE,
      )
    assertThat(FilePermissions.toString(perms)).isEqualTo("rwxr-x---")

    assertThrows(IllegalArgumentException::class.java) { FilePermissions.fromString("rwx") }
    assertThrows(IllegalArgumentException::class.java) { FilePermissions.fromString("rwxrwxrwa") }

    assertThat(FileTypes.convertFileTypeFlagsToNamesString(FileTypes.FILE_TYPE_NORMAL_FLAGS))
      .isEqualTo("regular,directory,symlink")
    assertThat(FileTypes.getFileType("", false)).isEqualTo(FileType.NO_EXIST)
    assertThat(FileTypes.getFileType(null, false)).isEqualTo(FileType.NO_EXIST)
  }
}
