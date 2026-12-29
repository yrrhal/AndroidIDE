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

package com.itsaky.androidide.utils

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.app.configuration.CpuArch
import com.itsaky.androidide.app.configuration.IJdkDistributionProvider
import com.itsaky.androidide.fragments.onboarding.JdkVersion
import com.itsaky.androidide.fragments.onboarding.SdkVersion
import com.itsaky.androidide.models.JdkDistribution
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ToolchainSetupHelperTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private class FakeJdkDistributionProvider(
    override val installedDistributions: List<JdkDistribution>
  ) : IJdkDistributionProvider {
    override fun loadDistributions() = Unit
  }

  @Test
  fun `supportedVersions filters SDK versions by x86_64 architecture`() {
    val versions = SdkVersion.supportedVersions(CpuArch.X86_64)
    assertThat(versions).containsExactly(SdkVersion.SDK_34_0_4)
    assertThat(SdkVersion.latestSupported(CpuArch.X86_64)).isEqualTo(SdkVersion.SDK_34_0_4)
  }

  @Test
  fun `supportedVersions returns ARM-compatible versions in descending order`() {
    val aarch64Versions = SdkVersion.supportedVersions(CpuArch.AARCH64)
    assertThat(aarch64Versions)
      .containsExactly(
        SdkVersion.SDK_34_0_4,
        SdkVersion.SDK_34_0_3,
        SdkVersion.SDK_34_0_1,
        SdkVersion.SDK_34_0_0,
        SdkVersion.SDK_33_0_1,
      )
      .inOrder()
    assertThat(SdkVersion.latestSupported(CpuArch.AARCH64)).isEqualTo(SdkVersion.SDK_34_0_4)

    val armVersions = SdkVersion.supportedVersions(CpuArch.ARM)
    assertThat(armVersions).isEqualTo(aarch64Versions)
  }

  @Test
  fun `isToolchainInstalled returns false when JDK or ANDROID_HOME is missing`() {
    val existingDir = tempFolder.newFolder("android-sdk")
    val missingDir = File(tempFolder.root, "missing-sdk")
    val jdkDist =
      JdkDistribution(
        "17.0.9",
        "/data/data/com.itsaky.androidide/files/usr/lib/jvm/java-17-openjdk",
      )

    val emptyJdks = FakeJdkDistributionProvider(emptyList())
    val hasJdks = FakeJdkDistributionProvider(listOf(jdkDist))

    assertThat(ToolchainSetupHelper.isToolchainInstalled(emptyJdks, existingDir)).isFalse()
    assertThat(ToolchainSetupHelper.isToolchainInstalled(hasJdks, missingDir)).isFalse()
    assertThat(ToolchainSetupHelper.isToolchainInstalled(hasJdks, null)).isFalse()
    assertThat(ToolchainSetupHelper.isToolchainInstalled(hasJdks, existingDir)).isTrue()
  }

  @Test
  fun `buildDefaultIdeSetupArguments selects latest arch-compatible SDK and default tools`() {
    val args =
      ToolchainSetupHelper.buildDefaultIdeSetupArguments(
        cpuArch = CpuArch.X86_64,
        installDir = "/data/home",
      )

    assertThat(args.toList())
      .containsExactly(
        "--install-dir",
        "/data/home",
        "--sdk",
        "34.0.4",
        "--jdk",
        "17",
        "--assume-yes",
        "",
        "--with-git",
        "",
        "--with-openssh",
        "",
      )
      .inOrder()
  }

  @Test
  fun `buildIdeSetupArguments omits optional git and openssh flags when disabled`() {
    val args =
      ToolchainSetupHelper.buildIdeSetupArguments(
        sdkVersion = SdkVersion.SDK_34_0_3,
        jdkVersion = JdkVersion.JDK_21,
        installGit = false,
        installOpenssh = false,
        installDir = "/custom/home",
      )

    assertThat(args.toList())
      .containsExactly(
        "--install-dir",
        "/custom/home",
        "--sdk",
        "34.0.3",
        "--jdk",
        "21",
        "--assume-yes",
        "",
      )
      .inOrder()
  }
}
