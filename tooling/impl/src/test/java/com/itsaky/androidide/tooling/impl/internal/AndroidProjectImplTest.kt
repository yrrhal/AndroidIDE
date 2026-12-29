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

package com.itsaky.androidide.tooling.impl.internal

import com.android.builder.model.v2.dsl.BuildType
import com.android.builder.model.v2.dsl.ProductFlavor
import com.android.builder.model.v2.ide.AndroidArtifact
import com.android.builder.model.v2.ide.ApiVersion
import com.android.builder.model.v2.ide.BasicArtifact
import com.android.builder.model.v2.ide.BasicVariant
import com.android.builder.model.v2.ide.ProjectType
import com.android.builder.model.v2.ide.SourceProvider
import com.android.builder.model.v2.ide.SourceSetContainer
import com.android.builder.model.v2.ide.Variant
import com.android.builder.model.v2.models.AndroidDsl
import com.android.builder.model.v2.models.AndroidProject
import com.android.builder.model.v2.models.BasicAndroidProject
import com.android.builder.model.v2.models.VariantDependencies
import com.android.builder.model.v2.models.Versions
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.tooling.api.IAndroidProject
import com.itsaky.androidide.tooling.api.models.AndroidProjectMetadata
import io.mockk.every
import io.mockk.mockk
import org.gradle.tooling.model.GradleProject
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.io.File

@RunWith(JUnit4::class)
class AndroidProjectImplTest {

  private fun mockSourceProvider(
    name: String,
    baseDir: File
  ): SourceProvider = mockk(relaxed = true) {
    every { this@mockk.name } returns name
    every { manifestFile } returns File(baseDir, "AndroidManifest.xml")
    every { javaDirectories } returns listOf(File(baseDir, "java"))
    every { kotlinDirectories } returns listOf(File(baseDir, "kotlin"))
    every { resDirectories } returns listOf(File(baseDir, "res"))
    every { resourcesDirectories } returns listOf(File(baseDir, "resources"))
    every { aidlDirectories } returns listOf(File(baseDir, "aidl"))
    every { assetsDirectories } returns listOf(File(baseDir, "assets"))
    every { jniLibsDirectories } returns listOf(File(baseDir, "jniLibs"))
    every { mlModelsDirectories } returns null
    every { renderscriptDirectories } returns null
    every { shadersDirectories } returns null
    every { baselineProfileDirectories } returns null
    every { customDirectories } returns null
  }

  private fun mockSourceSetContainer(provider: SourceProvider): SourceSetContainer =
    mockk(relaxed = true) {
      every { sourceProvider } returns provider
      every { androidTestSourceProvider } returns null
      every { unitTestSourceProvider } returns null
      every { testFixturesSourceProvider } returns null
    }

  private fun mockGradleProject(projectDir: File): GradleProject = mockk(relaxed = true) {
    every { name } returns "app"
    every { path } returns ":app"
    every { description } returns "Test app"
    every { projectDirectory } returns projectDir
    every { buildDirectory } returns File(projectDir, "build")
    every { buildScript } returns mockk(relaxed = true) {
      every { sourceFile } returns File(projectDir, "build.gradle.kts")
    }
  }

  @Test
  fun `getMainSourceSet aggregates active multi-dimensional variant directories in AGP overlay order`() {
    val rootDir = File("/tmp/test-app")
    val mainProvider = mockSourceProvider("main", File(rootDir, "src/main"))
    val freeProvider = mockSourceProvider("free", File(rootDir, "src/free"))
    val demoProvider = mockSourceProvider("demo", File(rootDir, "src/demo"))
    val freeDemoProvider = mockSourceProvider("freeDemo", File(rootDir, "src/freeDemo"))
    val debugProvider = mockSourceProvider("debug", File(rootDir, "src/debug"))
    val freeDemoDebugProvider = mockSourceProvider("freeDemoDebug", File(rootDir, "src/freeDemoDebug"))
    val paidProvider = mockSourceProvider("paid", File(rootDir, "src/paid"))
    val releaseProvider = mockSourceProvider("release", File(rootDir, "src/release"))

    val basicArtifact = mockk<BasicArtifact> {
      every { multiFlavorSourceProvider } returns freeDemoProvider
      every { variantSourceProvider } returns freeDemoDebugProvider
    }

    val basicVariant = mockk<BasicVariant> {
      every { name } returns "freeDemoDebug"
      every { buildType } returns "debug"
      // Dimension order: first dimension ("free") has higher priority than second ("demo")
      every { productFlavors } returns listOf("free", "demo")
      every { mainArtifact } returns basicArtifact
    }

    val basicAndroidProject = mockk<BasicAndroidProject>(relaxed = true) {
      every { mainSourceSet } returns mockSourceSetContainer(mainProvider)
      every { productFlavorSourceSets } returns listOf(
        mockSourceSetContainer(paidProvider),
        mockSourceSetContainer(freeProvider),
        mockSourceSetContainer(demoProvider)
      )
      every { buildTypeSourceSets } returns listOf(
        mockSourceSetContainer(releaseProvider),
        mockSourceSetContainer(debugProvider)
      )
      every { variants } returns listOf(basicVariant)
    }

    val projectImpl = AndroidProjectImpl(
      gradleProject = mockGradleProject(rootDir),
      configuredVariant = "freeDemoDebug",
      basicAndroidProject = basicAndroidProject,
      androidProject = mockk(relaxed = true),
      variantDependencies = mockk(relaxed = true),
      versions = mockk(relaxed = true),
      androidDsl = mockk(relaxed = true)
    )

    val container = projectImpl.getMainSourceSet().get()
    assertThat(container).isNotNull()

    val provider = container!!.sourceProvider
    // Overlay order (lowest to highest priority):
    // main -> demo -> free -> freeDemo -> debug -> freeDemoDebug
    assertThat(provider.javaDirectories).containsExactly(
      File(rootDir, "src/main/java"),
      File(rootDir, "src/demo/java"),
      File(rootDir, "src/free/java"),
      File(rootDir, "src/freeDemo/java"),
      File(rootDir, "src/debug/java"),
      File(rootDir, "src/freeDemoDebug/java")
    ).inOrder()

    assertThat(provider.kotlinDirectories).containsExactly(
      File(rootDir, "src/main/kotlin"),
      File(rootDir, "src/demo/kotlin"),
      File(rootDir, "src/free/kotlin"),
      File(rootDir, "src/freeDemo/kotlin"),
      File(rootDir, "src/debug/kotlin"),
      File(rootDir, "src/freeDemoDebug/kotlin")
    ).inOrder()

    assertThat(provider.resDirectories).containsExactly(
      File(rootDir, "src/main/res"),
      File(rootDir, "src/demo/res"),
      File(rootDir, "src/free/res"),
      File(rootDir, "src/freeDemo/res"),
      File(rootDir, "src/debug/res"),
      File(rootDir, "src/freeDemoDebug/res")
    ).inOrder()

    // Inactive flavor/buildType directories must not be included
    assertThat(provider.resDirectories).doesNotContain(File(rootDir, "src/paid/res"))
    assertThat(provider.resDirectories).doesNotContain(File(rootDir, "src/release/res"))
  }

  @Test
  fun `getClassesJar resolves compiled classes jar from active variant artifact`() {
    val rootDir = File("/tmp/test-lib")
    val expectedJar = File(
      rootDir,
      "build/intermediates/compile_library_classes_jar/freeDebug/bundleLibCompileToJarFreeDebug/classes.jar"
    )
    val rJar = File(rootDir, "build/intermediates/compile_r_class_jar/freeDebug/R.jar")

    val mainArtifact = mockk<AndroidArtifact>(relaxed = true) {
      every { classesFolders } returns linkedSetOf(rJar, expectedJar)
      every { minSdkVersion } returns mockk<ApiVersion> { every { apiLevel } returns 24 }
      every { targetSdkVersionOverride } returns null
    }

    val variant = mockk<Variant> {
      every { name } returns "freeDebug"
      every { this@mockk.mainArtifact } returns mainArtifact
    }

    val androidProject = mockk<AndroidProject>(relaxed = true) {
      every { variants } returns listOf(variant)
      every { namespace } returns "com.example.lib"
    }

    val basicAndroidProject = mockk<BasicAndroidProject>(relaxed = true) {
      every { projectType } returns ProjectType.LIBRARY
      every { variants } returns emptyList()
    }

    val versions = mockk<Versions> {
      every { agp } returns "8.5.0"
    }

    val projectImpl = AndroidProjectImpl(
      gradleProject = mockGradleProject(rootDir),
      configuredVariant = "freeDebug",
      basicAndroidProject = basicAndroidProject,
      androidProject = androidProject,
      variantDependencies = mockk(relaxed = true),
      versions = versions,
      androidDsl = mockk(relaxed = true)
    )

    val metadata = projectImpl.getMetadata().get() as AndroidProjectMetadata
    assertThat(metadata.classesJar).isEqualTo(expectedJar)

    val classpaths = projectImpl.getClasspaths().get()
    assertThat(classpaths).containsExactly(expectedJar, rJar)
  }

  @Test
  fun `getClassesJar falls back to legacy intermediates path when artifact has no classes jar`() {
    val rootDir = File("/tmp/test-lib")
    val rJar = File(rootDir, "build/intermediates/compile_r_class_jar/debug/R.jar")

    val mainArtifact = mockk<AndroidArtifact>(relaxed = true) {
      every { classesFolders } returns linkedSetOf(rJar)
    }

    val variant = mockk<Variant> {
      every { name } returns "debug"
      every { this@mockk.mainArtifact } returns mainArtifact
    }

    val androidProject = mockk<AndroidProject>(relaxed = true) {
      every { variants } returns listOf(variant)
    }

    val projectImpl = AndroidProjectImpl(
      gradleProject = mockGradleProject(rootDir),
      configuredVariant = "debug",
      basicAndroidProject = mockk(relaxed = true) {
        every { projectType } returns ProjectType.LIBRARY
      },
      androidProject = androidProject,
      variantDependencies = mockk(relaxed = true),
      versions = mockk(relaxed = true) { every { agp } returns "8.5.0" },
      androidDsl = mockk(relaxed = true)
    )

    val metadata = projectImpl.getMetadata().get() as AndroidProjectMetadata
    assertThat(metadata.classesJar).isEqualTo(
      File(rootDir, "build/${IAndroidProject.FD_INTERMEDIATES}/compile_library_classes_jar/debug/classes.jar")
    )
  }

  @Test
  fun `computeApplicationIdLegacy resolves multi-dimensional flavor applicationId and suffixes`() {
    val rootDir = File("/tmp/test-app")

    val defaultConfig = mockk<ProductFlavor>(relaxed = true) {
      every { applicationId } returns "com.example.base"
      every { applicationIdSuffix } returns ".base"
    }

    val freeFlavor = mockk<ProductFlavor>(relaxed = true) {
      every { name } returns "free"
      every { applicationId } returns "com.example.free"
      every { applicationIdSuffix } returns ".free"
    }

    val demoFlavor = mockk<ProductFlavor>(relaxed = true) {
      every { name } returns "demo"
      every { applicationId } returns "com.example.demo"
      every { applicationIdSuffix } returns ".demo"
    }

    val debugBuildType = mockk<BuildType>(relaxed = true) {
      every { name } returns "debug"
      every { applicationIdSuffix } returns ".debug"
    }

    val basicVariant = mockk<BasicVariant> {
      every { name } returns "freeDemoDebug"
      every { buildType } returns "debug"
      // Dimension order: "free" has higher priority than "demo"
      every { productFlavors } returns listOf("free", "demo")
    }

    val androidArtifact = mockk<AndroidArtifact>(relaxed = true) {
      every { minSdkVersion } returns mockk<ApiVersion> { every { apiLevel } returns 24 }
      every { targetSdkVersionOverride } returns null
    }

    val variant = mockk<Variant> {
      every { name } returns "freeDemoDebug"
      every { mainArtifact } returns androidArtifact
    }

    val projectImpl = AndroidProjectImpl(
      gradleProject = mockGradleProject(rootDir),
      configuredVariant = "freeDemoDebug",
      basicAndroidProject = mockk(relaxed = true) {
        every { projectType } returns ProjectType.APPLICATION
        every { variants } returns listOf(basicVariant)
      },
      androidProject = mockk(relaxed = true) {
        every { namespace } returns "com.example.ns"
        every { variants } returns listOf(variant)
      },
      variantDependencies = mockk(relaxed = true),
      // AGP < 7.4.0 exercises computeApplicationIdLegacy
      versions = mockk { every { agp } returns "7.3.1" },
      androidDsl = mockk(relaxed = true) {
        every { this@mockk.defaultConfig } returns defaultConfig
        every { productFlavors } returns listOf(demoFlavor, freeFlavor)
        every { buildTypes } returns listOf(debugBuildType)
      }
    )

    val variants = projectImpl.getVariants().get()
    assertThat(variants).hasSize(1)
    // Higher-priority dimension ("free") provides base applicationId;
    // suffixes combine defaultConfig -> lower-priority flavor ("demo") -> higher-priority flavor ("free") -> buildType
    assertThat(variants.first().mainArtifact.applicationId)
      .isEqualTo("com.example.free.base.demo.free.debug")
  }

  @Test
  fun `computeApplicationIdLegacy handles null buildType without throwing NPE`() {
    val rootDir = File("/tmp/test-app")

    val defaultConfig = mockk<ProductFlavor>(relaxed = true) {
      every { applicationId } returns null
      every { applicationIdSuffix } returns null
    }

    val freeFlavor = mockk<ProductFlavor>(relaxed = true) {
      every { name } returns "free"
      every { applicationId } returns null
      every { applicationIdSuffix } returns ".free"
    }

    val basicVariant = mockk<BasicVariant> {
      every { name } returns "freeCustom"
      every { buildType } returns null
      every { productFlavors } returns listOf("free")
    }

    val androidArtifact = mockk<AndroidArtifact>(relaxed = true) {
      every { minSdkVersion } returns mockk<ApiVersion> { every { apiLevel } returns 24 }
      every { targetSdkVersionOverride } returns null
    }

    val variant = mockk<Variant> {
      every { name } returns "freeCustom"
      every { mainArtifact } returns androidArtifact
    }

    val projectImpl = AndroidProjectImpl(
      gradleProject = mockGradleProject(rootDir),
      configuredVariant = "freeCustom",
      basicAndroidProject = mockk(relaxed = true) {
        every { projectType } returns ProjectType.APPLICATION
        every { variants } returns listOf(basicVariant)
      },
      androidProject = mockk(relaxed = true) {
        every { namespace } returns "com.example.ns"
        every { variants } returns listOf(variant)
      },
      variantDependencies = mockk(relaxed = true),
      versions = mockk { every { agp } returns "7.3.1" },
      androidDsl = mockk(relaxed = true) {
        every { this@mockk.defaultConfig } returns defaultConfig
        every { productFlavors } returns listOf(freeFlavor)
        every { buildTypes } returns emptyList()
      }
    )

    val variants = projectImpl.getVariants().get()
    assertThat(variants).hasSize(1)
    assertThat(variants.first().mainArtifact.applicationId).isEqualTo("com.example.ns.free")
  }
}
