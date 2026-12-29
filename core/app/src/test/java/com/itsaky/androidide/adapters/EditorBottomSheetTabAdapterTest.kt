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

package com.itsaky.androidide.adapters

import android.app.Application
import android.os.Build
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.fragments.DiagnosticsListFragment
import com.itsaky.androidide.fragments.SearchResultFragment
import com.itsaky.androidide.fragments.debugger.DebuggerFragment
import com.itsaky.androidide.fragments.output.AppLogFragment
import com.itsaky.androidide.fragments.output.BuildOutputFragment
import com.itsaky.androidide.fragments.output.IDELogFragment
import com.itsaky.androidide.resources.R
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.S])
class EditorBottomSheetTabAdapterTest {

  @Test
  fun `registers coding tabs before IDE logs and preserves fragment lookup`() {
    val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
    val adapter = EditorBottomSheetTabAdapter(activity)

    assertThat(adapter.itemCount).isEqualTo(6)

    assertThat(adapter.getTitle(0)).isEqualTo(activity.getString(R.string.build_output))
    assertThat(adapter.getTitle(1)).isEqualTo(activity.getString(R.string.view_diags))
    assertThat(adapter.getTitle(2)).isEqualTo(activity.getString(R.string.app_logs))
    assertThat(adapter.getTitle(3)).isEqualTo(activity.getString(R.string.view_search_results))
    assertThat(adapter.getTitle(4)).isEqualTo(activity.getString(R.string.title_debugger))
    assertThat(adapter.getTitle(5)).isEqualTo(activity.getString(R.string.ide_logs))

    assertThat(adapter.findIndexOfFragmentByClass(BuildOutputFragment::class.java)).isEqualTo(0)
    assertThat(adapter.findIndexOfFragmentByClass(DiagnosticsListFragment::class.java)).isEqualTo(1)
    assertThat(adapter.findIndexOfFragmentByClass(AppLogFragment::class.java)).isEqualTo(2)
    assertThat(adapter.findIndexOfFragmentByClass(SearchResultFragment::class.java)).isEqualTo(3)
    assertThat(adapter.findIndexOfFragmentByClass(DebuggerFragment::class.java)).isEqualTo(4)
    assertThat(adapter.findIndexOfFragmentByClass(IDELogFragment::class.java)).isEqualTo(5)
    assertThat(adapter.findIndexOfFragmentByClass(Fragment::class.java)).isEqualTo(-1)
  }
}
