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

package com.itsaky.androidide.templates

import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.templates.base.models.Dependency
import com.itsaky.androidide.templates.base.models.DependencyConfiguration
import com.itsaky.androidide.templates.base.modules.android.ManifestActivity
import com.itsaky.androidide.templates.base.util.AndroidManifestBuilder
import com.itsaky.androidide.xml.permissions.Permission
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TemplatesApiTest {

  @Test
  fun `StringParameter notifies observers, respects notify=false, and resets to default`() {
    val param =
      StringParameter(
        name = android.R.string.ok,
        description = null,
        default = "com.example.app",
        startIcon = null,
        endIcon = null,
        onStartIconClick = null,
        onEndIconClick = null,
        constraints = listOf(ParameterConstraint.NONEMPTY, ParameterConstraint.PACKAGE),
      )

    val observed = mutableListOf<String>()
    val observer = Parameter.Observer<String> { observed.add(it.value) }
    assertThat(param.observe(observer)).isTrue()
    assertThat(param.value).isEqualTo("com.example.app")

    param.setValue("com.example.updated", notify = true)
    assertThat(param.value).isEqualTo("com.example.updated")
    assertThat(observed).containsExactly("com.example.updated")

    param.setValue("com.example.silent", notify = false)
    assertThat(param.value).isEqualTo("com.example.silent")
    assertThat(observed).hasSize(1)

    param.reset(notify = true)
    assertThat(param.value).isEqualTo("com.example.app")
    assertThat(observed).containsExactly("com.example.updated", "com.example.app").inOrder()
  }

  @Test
  fun `Dependency formats standard and platform declarations`() {
    val dep =
      Dependency(
        configuration = DependencyConfiguration.Implementation,
        group = "androidx.core",
        artifact = "core-ktx",
        version = "1.13.1",
      )

    assertThat(dep.value()).isEqualTo("implementation(\"androidx.core:core-ktx:1.13.1\")")
    assertThat(dep.platformValue())
      .isEqualTo("implementation(platform(\"androidx.core:core-ktx:1.13.1\"))")
  }

  @Test
  fun `AndroidManifestBuilder generates manifest XML with permissions and launcher activity`() {
    val builder =
      AndroidManifestBuilder().apply {
        packageName = "com.example.demo"
        appLabelRes = "demo_app"
        themeRes = "Theme.Demo"
        addPermission(Permission.INTERNET)
        addActivity(
          ManifestActivity(
            name = "com.example.demo.MainActivity",
            isLauncher = true,
            isExported = true,
          )
        )
      }

    val captured = slot<String>()
    val executor = mockk<RecipeExecutor> { every { save(capture(captured), any()) } returns Unit }

    with(builder) { executor.generate(File("/tmp/AndroidManifest.xml")) }

    val xml = captured.captured
    assertThat(xml).contains("android.permission.INTERNET")
    assertThat(xml).contains("android:label=\"@string/demo_app\"")
    assertThat(xml).contains("android:theme=\"@style/Theme.Demo\"")
    assertThat(xml).contains("android:name=\".MainActivity\"")
    assertThat(xml).contains("android.intent.action.MAIN")
    assertThat(xml).contains("android.intent.category.LAUNCHER")
  }
}
