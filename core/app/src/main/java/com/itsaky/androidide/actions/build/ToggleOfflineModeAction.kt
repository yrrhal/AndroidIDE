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

package com.itsaky.androidide.actions.build

import android.content.Context
import androidx.core.content.ContextCompat
import com.itsaky.androidide.actions.ActionData
import com.itsaky.androidide.actions.EditorActivityAction
import com.itsaky.androidide.actions.markInvisible
import com.itsaky.androidide.preferences.internal.BuildPreferences
import com.itsaky.androidide.preferences.internal.BuildPreferences.OfflineMode
import com.itsaky.androidide.resources.R
import com.itsaky.androidide.utils.flashInfo

/**
 * Toolbar action that cycles Gradle offline mode between Automatic, Forced offline, and Forced
 * online without restarting the editor activity.
 */
class ToggleOfflineModeAction(context: Context, override val order: Int) : EditorActivityAction() {

  override val id: String = "ide.editor.build.toggleOfflineMode"
  override var requiresUIThread: Boolean = true

  init {
    applyModePresentation(context, BuildPreferences.offlineMode)
  }

  override fun prepare(data: ActionData) {
    super.prepare(data)
    val context = data[Context::class.java]
    if (context == null) {
      markInvisible()
      return
    }
    visible = true
    enabled = true
    applyModePresentation(context, BuildPreferences.offlineMode)
  }

  override suspend fun execAction(data: ActionData): Any {
    val context = data[Context::class.java] ?: return false
    val nextMode = BuildPreferences.cycleOfflineMode()
    applyModePresentation(context, nextMode)

    val activity = data.getActivity()
    if (activity != null) {
      val feedbackRes = when (nextMode) {
        OfflineMode.AUTO -> R.string.msg_offline_mode_set_auto
        OfflineMode.OFFLINE -> R.string.msg_offline_mode_set_forced_offline
        OfflineMode.ONLINE -> R.string.msg_offline_mode_set_forced_online
      }
      activity.setStatus(label)
      activity.flashInfo(feedbackRes)
      activity.invalidateOptionsMenu()
    }
    return true
  }

  private fun applyModePresentation(context: Context, mode: OfflineMode) {
    val (labelRes, iconRes) = when (mode) {
      OfflineMode.AUTO -> R.string.title_offline_mode_auto to R.drawable.ic_offline_auto
      OfflineMode.OFFLINE ->
        R.string.title_offline_mode_forced_offline to R.drawable.ic_offline_enabled
      OfflineMode.ONLINE ->
        R.string.title_offline_mode_forced_online to R.drawable.ic_offline_disabled
    }
    label = context.getString(labelRes)
    icon = ContextCompat.getDrawable(context, iconRes)
  }
}
