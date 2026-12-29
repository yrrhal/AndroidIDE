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

package com.itsaky.androidide.a11y

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.R
import com.itsaky.androidide.adapters.ContributorsGridAdapter
import com.itsaky.androidide.contributors.Contributor
import com.itsaky.androidide.databinding.LayoutCrashReportBinding
import com.itsaky.androidide.databinding.LayoutEditorBottomSheetBinding
import com.itsaky.androidide.databinding.LayoutRunTaskDialogBinding
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AccessibilityLabelsTest {

  private fun themedContext() =
    ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_AndroidIDE)

  @Test
  fun editorBottomSheetFabsHaveContentDescriptions() {
    val context = themedContext()
    val binding = LayoutEditorBottomSheetBinding.inflate(LayoutInflater.from(context))

    val expectedClear = context.getString(R.string.title_clear_output)
    val expectedShare = context.getString(R.string.title_share_output)

    assertThat(expectedClear).isNotEmpty()
    assertThat(expectedShare).isNotEmpty()
    assertThat(binding.clearFab.contentDescription?.toString()).isEqualTo(expectedClear)
    assertThat(binding.shareOutputFab.contentDescription?.toString()).isEqualTo(expectedShare)
  }

  @Test
  fun crashReportCloseButtonHasContentDescriptionAndTooltip() {
    val context = themedContext()
    val binding = LayoutCrashReportBinding.inflate(LayoutInflater.from(context))
    val expectedClose = context.getString(R.string.btn_close)

    assertThat(expectedClose).isNotEmpty()
    assertThat(binding.closeButton.contentDescription?.toString()).isEqualTo(expectedClose)
    assertThat(binding.closeButton.tooltipText?.toString()).isEqualTo(expectedClose)
  }

  @Test
  fun runTaskDialogExecButtonHasContentDescriptionMatchingTooltip() {
    val context = themedContext()
    val binding = LayoutRunTaskDialogBinding.inflate(LayoutInflater.from(context))
    val expectedRun = context.getString(R.string.run)

    assertThat(expectedRun).isNotEmpty()
    assertThat(binding.exec.contentDescription?.toString()).isEqualTo(expectedRun)
    assertThat(binding.exec.tooltipText?.toString()).isEqualTo(expectedRun)
  }

  @Test
  fun contributorsGridAdapterSetsAndClearsContentDescription() {
    val context = themedContext()
    val contributor =
      object : Contributor {
        override val id: Int = 1
        override val username: String = "octocat"
        override val avatarUrl: String = ""
        override val profileUrl: String = "https://github.com/octocat"
      }

    val adapter =
      ContributorsGridAdapter(listOf(contributor, ContributorsGridAdapter.EmptyContributor))
    val parent = FrameLayout(context)
    val holder = adapter.onCreateViewHolder(parent, 0)

    adapter.onBindViewHolder(holder, 0)
    val expectedDesc = context.getString(R.string.desc_contributor_profile, "octocat")
    assertThat(holder.binding.root.visibility).isEqualTo(View.VISIBLE)
    assertThat(holder.binding.root.contentDescription?.toString()).isEqualTo(expectedDesc)

    adapter.onBindViewHolder(holder, 1)
    assertThat(holder.binding.root.visibility).isEqualTo(View.INVISIBLE)
    assertThat(holder.binding.root.contentDescription).isNull()
  }
}
