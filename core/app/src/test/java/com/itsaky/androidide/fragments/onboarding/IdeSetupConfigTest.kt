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

package com.itsaky.androidide.fragments.onboarding

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.app.configuration.CpuArch
import org.junit.Test

class IdeSetupConfigTest {

  @Test
  fun `test forCpuArch returns all SDKs for AARCH64`() {
    assertThat(SdkVersion.forCpuArch(CpuArch.AARCH64))
      .containsExactlyElementsIn(SdkVersion.entries)
      .inOrder()
  }

  @Test
  fun `test forCpuArch returns all SDKs for ARM`() {
    assertThat(SdkVersion.forCpuArch(CpuArch.ARM))
      .containsExactlyElementsIn(SdkVersion.entries)
      .inOrder()
  }

  @Test
  fun `test forCpuArch returns only SDK_34_0_4 for X86_64`() {
    assertThat(SdkVersion.forCpuArch(CpuArch.X86_64))
      .containsExactly(SdkVersion.SDK_34_0_4)
  }

  @Test
  fun `test forCpuArch returns empty list for X86`() {
    assertThat(SdkVersion.forCpuArch(CpuArch.X86)).isEmpty()
  }
}
