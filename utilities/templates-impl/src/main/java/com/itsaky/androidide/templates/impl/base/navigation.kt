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

package com.itsaky.androidide.templates.impl.base

import com.itsaky.androidide.templates.base.AndroidModuleTemplateBuilder
import java.util.Locale

internal fun AndroidModuleTemplateBuilder.navFragmentSrcKt(
  screenName: String,
  blankLineBeforeBindingImport: Boolean = false
): String {
  val lower = screenName.lowercase(Locale.ROOT)
  val capitalized = lower.replaceFirstChar { it.uppercase(Locale.ROOT) }
  val bindingImportPrefix = if (blankLineBeforeBindingImport) "\n" else ""
  return """
package ${data.packageName}.ui.$lower

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
${bindingImportPrefix}import ${data.packageName}.databinding.Fragment${capitalized}Binding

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

internal fun AndroidModuleTemplateBuilder.navFragmentSrcJava(
  screenName: String
): String {
  val lower = screenName.lowercase(Locale.ROOT)
  val capitalized = lower.replaceFirstChar { it.uppercase(Locale.ROOT) }
  return """
package ${data.packageName}.ui.$lower;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import ${data.packageName}.databinding.Fragment${capitalized}Binding;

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
}

internal fun AndroidModuleTemplateBuilder.navViewModelSrcKt(
  screenName: String
): String {
  val lower = screenName.lowercase(Locale.ROOT)
  val capitalized = lower.replaceFirstChar { it.uppercase(Locale.ROOT) }
  return """
package ${data.packageName}.ui.$lower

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
}

internal fun AndroidModuleTemplateBuilder.navViewModelSrcJava(
  screenName: String
): String {
  val lower = screenName.lowercase(Locale.ROOT)
  val capitalized = lower.replaceFirstChar { it.uppercase(Locale.ROOT) }
  return """
package ${data.packageName}.ui.$lower;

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
}

internal fun AndroidModuleTemplateBuilder.navMobileNavigationXmlSrc(
  idPrefix: String,
  labelPrefix: String,
  startDestination: String,
  screens: List<String>
): String {
  val start = startDestination.lowercase(Locale.ROOT)
  val fragments = screens.joinToString(separator = "\n\n") { screenName ->
    val lower = screenName.lowercase(Locale.ROOT)
    val capitalized = lower.replaceFirstChar { it.uppercase(Locale.ROOT) }
    """
    <fragment
        android:id="@+id/${idPrefix}${lower}"
        android:name="${data.packageName}.ui.${lower}.${capitalized}Fragment"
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
    app:startDestination="@+id/${idPrefix}${start}">

$fragments
</navigation>
""".trim()
}
