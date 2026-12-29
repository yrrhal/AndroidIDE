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
import com.itsaky.androidide.templates.Language.Java
import com.itsaky.androidide.templates.Language.Kotlin
import com.itsaky.androidide.templates.base.baseProject
import com.itsaky.androidide.templates.base.modules.android.ManifestActivity
import com.itsaky.androidide.templates.base.modules.android.defaultAppModule
import com.itsaky.androidide.templates.base.modules.createConstructor
import com.itsaky.androidide.templates.base.modules.createMethod
import com.itsaky.androidide.templates.impl.base.createRecipe
import com.itsaky.androidide.templates.impl.basicActivity.basicActivityProject
import com.itsaky.androidide.templates.impl.bottomNavActivity.bottomNavActivityProject
import com.itsaky.androidide.templates.impl.composeActivity.composeActivityProject
import com.itsaky.androidide.templates.impl.emptyActivity.emptyActivityProject
import com.itsaky.androidide.templates.impl.navDrawerActivity.navDrawerActivityProject
import com.itsaky.androidide.templates.impl.noActivity.noActivityProjectTemplate
import com.itsaky.androidide.templates.impl.noAndroidXActivity.noAndroidXActivityProject
import com.itsaky.androidide.templates.impl.tabbedActivity.tabbedActivityProject
import com.itsaky.androidide.xml.permissions.Permission.INTERNET
import com.squareup.javapoet.ArrayTypeName
import com.squareup.javapoet.ParameterSpec
import com.squareup.javapoet.TypeName
import jdkx.lang.model.element.Modifier.PRIVATE
import jdkx.lang.model.element.Modifier.PUBLIC
import jdkx.lang.model.element.Modifier.STATIC
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Locale

/**
 * Test template builder.
 *
 * @author Akash Yadav
 */
@RunWith(RobolectricTestRunner::class)
class TemplateBuilderTest {

  @Test
  fun `root project generator test`() {
    val template = testTemplate("Root", generate = false) {
      baseProject {
        templateName = -123
        thumb = -123
      }
    }

    template.apply {

      assertThat(templateName).isEqualTo(-123)
      assertThat(thumb).isEqualTo(-123)
      assertThat(recipe).isNotNull()

      parameters.apply {
        assertThat(this).isNotEmpty()
        assertThat(this).hasSize(6)
        assertParameterTypes {
          when (it) {
            0 -> StringParameter::class
            1 -> StringParameter::class
            2 -> StringParameter::class
            3 -> EnumParameter::class
            4 -> EnumParameter::class
            5 -> BooleanParameter::class
            else -> throw IndexOutOfBoundsException("index $it")
          }
        }
      }

      widgets.apply {
        assertThat(this).isNotEmpty()
        assertThat(this).hasSize(6)
        assertWidgetTypes {
          when (it) {
            0 -> TextFieldWidget::class
            1 -> TextFieldWidget::class
            2 -> TextFieldWidget::class
            3 -> SpinnerWidget::class
            4 -> SpinnerWidget::class
            5 -> CheckBoxWidget::class
            else -> throw IndexOutOfBoundsException("index $it")
          }
        }
      }
    }
  }

  @Test
  fun `test project with module`() {
    testTemplate("Test", generate = false) {
      baseProject {

        templateName = -123
        thumb = -123

        defaultAppModule {
          manifest {
            addPermission(INTERNET)
            addActivity(
              ManifestActivity(name = ".MainActivity", isExported = true,
                isLauncher = true))
          }

          recipe = createRecipe {
            sources {
              createClass("com.itsaky", "TestClass") {
                createConstructor {
                  addModifiers(PRIVATE)
                  addStatement("throw \$T()",
                    TypeName.get(UnsupportedOperationException::class.java))
                }
                createMethod("main") {
                  addModifiers(PUBLIC, STATIC)
                  returns(TypeName.VOID)
                  addParameter(
                    ParameterSpec.builder(ArrayTypeName.get(String::class.java),
                      "args").build())
                  addStatement("System.out.println(\"Hello world!\")")
                }
              }
            }
          }

          addDependency("androidx.appcompat", "appcompat", "1.5.0")
        }
      }
    }
  }

  @Test
  fun `test empty activity template`() {
    testTemplate("EmptyActivity") {
      emptyActivityProject()
    }
  }

  @Test
  fun `test basic activity template`() {
    testTemplate("BasicActivity") {
      basicActivityProject()
    }
  }

  @Test
  fun `test navigation drawer activity template`() {
    testTemplate("NavigationDrawerActivity") {
      navDrawerActivityProject()
    }

    assertNavigationTemplateFiles(
      templateName = "NavigationDrawerActivity",
      screens = listOf("home", "gallery", "slideshow"),
      idPrefix = "nav_",
      labelPrefix = "menu_",
      startDestination = "home",
      blankLineBeforeKotlinBindingImport = true
    )
  }

  @Test
  fun `test bottom navigation activity project`() {
    testTemplate("BottomNavigationActivity") {
      bottomNavActivityProject()
    }

    assertNavigationTemplateFiles(
      templateName = "BottomNavigationActivity",
      screens = listOf("home", "dashboard", "notifications"),
      idPrefix = "navigation_",
      labelPrefix = "title_",
      startDestination = "home",
      blankLineBeforeKotlinBindingImport = false
    )
  }

  @Test
  fun `test tabbed activity project`() {
    testTemplate("TabbedActivity") {
      tabbedActivityProject()
    }
  }

  @Test
  fun `test no activity project`() {
    testTemplate("NoActivity") {
      noActivityProjectTemplate()
    }
  }

  @Test
  fun `test no AndroidX activity template`() {
    testTemplate("NoAndroidXActivity") {
      noAndroidXActivityProject()
    }
  }

  @Test
  fun `test compose activity template`() {
    testTemplate("ComposeActivity", languages = arrayOf(Kotlin)) {
      composeActivityProject()
    }
  }

  @Test()
  fun `test compose activity template with Java language should fail at generation`() {
    assertThrows("Compose activity requires Kotlin language",
      IllegalArgumentException::class.java) {

      testTemplate("ComposeActivityJava", languages = arrayOf(Java)) {
        composeActivityProject()
      }
    }
  }

  private fun assertNavigationTemplateFiles(
    templateName: String,
    screens: List<String>,
    idPrefix: String,
    labelPrefix: String,
    startDestination: String,
    blankLineBeforeKotlinBindingImport: Boolean
  ) {
    for (language in Language.values()) {
      for (useKts in listOf(false, true)) {
        val ktsSuffix = if (useKts) "WithKts" else "WithoutKts"
        val projectDir = File(testProjectsDir,
          "${templateName}GradleProject${language.name}$ktsSuffix")
        val packageName = if (useKts) {
          "com.itsaky.androidide.template.${language.lang}.kts"
        } else {
          "com.itsaky.androidide.template.${language.lang}"
        }
        val packagePath = packageName.replace('.', '/')

        val navXmlFile = File(projectDir,
          "app/src/main/res/navigation/mobile_navigation.xml")
        assertThat(navXmlFile.exists()).isTrue()
        assertThat(navXmlFile.readText()).isEqualTo(
          expectedMobileNavigationXml(
            packageName = packageName,
            idPrefix = idPrefix,
            labelPrefix = labelPrefix,
            startDestination = startDestination,
            screens = screens
          )
        )

        for (screen in screens) {
          val lower = screen.lowercase(Locale.ROOT)
          val capitalized = lower.replaceFirstChar { it.uppercase(Locale.ROOT) }
          val ext = language.ext
          val fragmentFile = File(projectDir,
            "app/src/main/java/$packagePath/ui/$lower/${capitalized}Fragment.$ext")
          val viewModelFile = File(projectDir,
            "app/src/main/java/$packagePath/ui/$lower/${capitalized}ViewModel.$ext")

          assertThat(fragmentFile.exists()).isTrue()
          assertThat(viewModelFile.exists()).isTrue()

          if (language == Kotlin) {
            assertThat(fragmentFile.readText()).isEqualTo(
              expectedKotlinFragment(
                packageName = packageName,
                lower = lower,
                capitalized = capitalized,
                blankLineBeforeBindingImport = blankLineBeforeKotlinBindingImport
              )
            )
            assertThat(viewModelFile.readText()).isEqualTo(
              expectedKotlinViewModel(
                packageName = packageName,
                lower = lower,
                capitalized = capitalized
              )
            )
          } else {
            assertThat(fragmentFile.readText()).isEqualTo(
              expectedJavaFragment(
                packageName = packageName,
                lower = lower,
                capitalized = capitalized
              )
            )
            assertThat(viewModelFile.readText()).isEqualTo(
              expectedJavaViewModel(
                packageName = packageName,
                lower = lower,
                capitalized = capitalized
              )
            )
          }
        }
      }
    }
  }

  private fun expectedKotlinFragment(
    packageName: String,
    lower: String,
    capitalized: String,
    blankLineBeforeBindingImport: Boolean
  ): String {
    val blankLine = if (blankLineBeforeBindingImport) "\n" else ""
    return """
package $packageName.ui.$lower

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
${blankLine}import $packageName.databinding.Fragment${capitalized}Binding

class ${capitalized}Fragment : Fragment() {

    private var _binding: Fragment${capitalized}Binding? = null

    // This property is only valid between onCreateView and
    // onDestroyView.
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ${lower}ViewModel =
            ViewModelProvider(this).get(${capitalized}ViewModel::class.java)

        _binding = Fragment${capitalized}Binding.inflate(inflater, container, false)
        val root: View = binding.root

        val textView: TextView = binding.text${capitalized}
        ${lower}ViewModel.text.observe(viewLifecycleOwner) {
            textView.text = it
        }
        return root
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
""".trim()
  }

  private fun expectedJavaFragment(
    packageName: String,
    lower: String,
    capitalized: String
  ): String = """
package $packageName.ui.$lower;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import $packageName.databinding.Fragment${capitalized}Binding;

public class ${capitalized}Fragment extends Fragment {

    private Fragment${capitalized}Binding binding;

    public View onCreateView(@NonNull LayoutInflater inflater,
                             ViewGroup container, Bundle savedInstanceState) {
        ${capitalized}ViewModel ${lower}ViewModel =
                new ViewModelProvider(this).get(${capitalized}ViewModel.class);

        binding = Fragment${capitalized}Binding.inflate(inflater, container, false);
        View root = binding.getRoot();

        final TextView textView = binding.text${capitalized};
        ${lower}ViewModel.getText().observe(getViewLifecycleOwner(), textView::setText);
        return root;
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }
}
""".trim()

  private fun expectedKotlinViewModel(
    packageName: String,
    lower: String,
    capitalized: String
  ): String = """
package $packageName.ui.$lower

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel

class ${capitalized}ViewModel : ViewModel() {

    private val _text = MutableLiveData<String>().apply {
        value = "This is $lower Fragment"
    }
    val text: LiveData<String> = _text
}
""".trim()

  private fun expectedJavaViewModel(
    packageName: String,
    lower: String,
    capitalized: String
  ): String = """
package $packageName.ui.$lower;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

public class ${capitalized}ViewModel extends ViewModel {

    private final MutableLiveData<String> mText;

    public ${capitalized}ViewModel() {
        mText = new MutableLiveData<>();
        mText.setValue("This is $lower fragment");
    }

    public LiveData<String> getText() {
        return mText;
    }
}
""".trim()

  private fun expectedMobileNavigationXml(
    packageName: String,
    idPrefix: String,
    labelPrefix: String,
    startDestination: String,
    screens: List<String>
  ): String {
    val entries = screens.joinToString("\n\n") { screen ->
      val lower = screen.lowercase(Locale.ROOT)
      val capitalized = lower.replaceFirstChar { it.uppercase(Locale.ROOT) }
      """
    <fragment
        android:id="@+id/${idPrefix}${lower}"
        android:name="$packageName.ui.$lower.${capitalized}Fragment"
        android:label="@string/${labelPrefix}${lower}"
        tools:layout="@layout/fragment_${lower}" />
      """.trimIndent().prependIndent("    ")
    }
    return """
<?xml version="1.0" encoding="utf-8"?>
<navigation xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto"
    xmlns:tools="http://schemas.android.com/tools"
    android:id="@+id/mobile_navigation"
    app:startDestination="@+id/${idPrefix}${startDestination}">

$entries
</navigation>
""".trim()
  }
}