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

package com.itsaky.androidide.uidesigner

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.core.view.GravityCompat
import androidx.core.view.isVisible
import com.google.common.truth.Truth.assertThat
import com.itsaky.androidide.app.BaseApplication
import com.itsaky.androidide.inflater.DefaultComponentFactory
import com.itsaky.androidide.inflater.IComponentFactory
import com.itsaky.androidide.inflater.ILayoutInflater
import com.itsaky.androidide.inflater.IView
import com.itsaky.androidide.inflater.IViewGroup
import com.itsaky.androidide.inflater.events.IInflateEventsListener
import com.itsaky.androidide.inflater.events.InflationFinishEvent
import com.itsaky.androidide.inflater.events.InflationStartEvent
import com.itsaky.androidide.projects.android.AndroidModule
import com.itsaky.androidide.uidesigner.fragments.DesignerWorkspaceFragment
import com.itsaky.androidide.uidesigner.viewmodel.WorkspaceViewModel
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(application = BaseApplication::class)
class UIDesignerRecoveryTest {

  @get:Rule val tempFolder = TemporaryFolder()

  private fun createLayoutFile(content: String = "<LinearLayout />"): File {
    return tempFolder.newFile("activity_main.xml").apply { writeText(content) }
  }

  @Test
  fun `missing EXTRA_FILE finishes cleanly with RESULT_CANCELED without crashing`() {
    val controller = Robolectric.buildActivity(UIDesignerActivity::class.java, Intent()).setup()
    val activity = controller.get()

    assertThat(activity.isFinishing).isTrue()
    assertThat(shadowOf(activity).resultCode).isEqualTo(Activity.RESULT_CANCELED)
  }

  @Test
  fun `non-existent EXTRA_FILE finishes cleanly with RESULT_CANCELED without throwing`() {
    val missingFile = File(tempFolder.root, "does_not_exist.xml")
    val intent = Intent().putExtra(UIDesignerActivity.EXTRA_FILE, missingFile.absolutePath)

    val controller = Robolectric.buildActivity(UIDesignerActivity::class.java, intent).setup()
    val activity = controller.get()

    assertThat(activity.isFinishing).isTrue()
    assertThat(shadowOf(activity).resultCode).isEqualTo(Activity.RESULT_CANCELED)
  }

  @Test
  fun `back press closes open start and end drawers before attempting to exit`() {
    val file = createLayoutFile()
    val intent = Intent().putExtra(UIDesignerActivity.EXTRA_FILE, file.absolutePath)
    val controller = Robolectric.buildActivity(UIDesignerActivity::class.java, intent).setup()
    val activity = controller.get()

    val drawer = activity.binding!!.root
    drawer.openDrawer(GravityCompat.START, false)
    ShadowLooper.idleMainLooper()
    assertThat(drawer.isDrawerOpen(GravityCompat.START)).isTrue()

    activity.onBackPressedDispatcher.onBackPressed()
    repeat(30) {
      drawer.computeScroll()
      ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
    }

    assertThat(drawer.isDrawerOpen(GravityCompat.START)).isFalse()
    assertThat(activity.viewModel.drawerOpened).isFalse()
    assertThat(activity.isFinishing).isFalse()

    drawer.openDrawer(GravityCompat.END, false)
    ShadowLooper.idleMainLooper()
    assertThat(drawer.isDrawerOpen(GravityCompat.END)).isTrue()

    activity.onBackPressedDispatcher.onBackPressed()
    repeat(30) {
      drawer.computeScroll()
      ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
    }

    assertThat(drawer.isDrawerOpen(GravityCompat.END)).isFalse()
    assertThat(activity.isFinishing).isFalse()
  }

  @Test
  fun `back press on empty workspace shows recovery dialog with keep editing and confirmed clear`() {
    val file = createLayoutFile()
    val intent = Intent().putExtra(UIDesignerActivity.EXTRA_FILE, file.absolutePath)
    val controller = Robolectric.buildActivity(UIDesignerActivity::class.java, intent).setup()
    val activity = controller.get()

    // Clear error state so workspace is empty (childCount == 0, layoutHasError == false)
    activity.viewModel.clearError()

    activity.onBackPressedDispatcher.onBackPressed()
    ShadowLooper.idleMainLooper()

    assertThat(activity.isFinishing).isFalse()
    val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    assertThat(dialog.isShowing).isTrue()

    // Keep editing keeps activity open
    dialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick()
    ShadowLooper.idleMainLooper()
    assertThat(activity.isFinishing).isFalse()

    // Press Back again and confirm saving empty layout
    activity.onBackPressedDispatcher.onBackPressed()
    ShadowLooper.idleMainLooper()
    val confirmDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    confirmDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    ShadowLooper.idleMainLooper()

    assertThat(activity.isFinishing).isTrue()
    val shadowActivity = shadowOf(activity)
    assertThat(shadowActivity.resultCode).isEqualTo(Activity.RESULT_OK)
    assertThat(shadowActivity.resultIntent.getStringExtra(UIDesignerActivity.RESULT_GENERATED_XML))
      .isEqualTo("")
    assertThat(
        shadowActivity.resultIntent.getBooleanExtra(
          UIDesignerActivity.RESULT_ALLOW_EMPTY_XML,
          false,
        )
      )
      .isTrue()
  }

  @Test
  fun `simulated XML export failure keeps activity open and offers Retry and Discard`() {
    val file = createLayoutFile()
    val intent = Intent().putExtra(UIDesignerActivity.EXTRA_FILE, file.absolutePath)
    val controller = Robolectric.buildActivity(UIDesignerActivity::class.java, intent).setup()
    val activity = controller.get()

    val frag = activity.binding!!.workspace.getFragment<DesignerWorkspaceFragment>()
    activity.viewModel.clearError()
    val rootLayout = activity.createLayout()
    frag.workspaceView.addChild(rootLayout)

    var exportAttempts = 0
    activity.xmlExporter = { _, _, onGenerated, onFailure ->
      exportAttempts++
      if (exportAttempts == 1) {
        onFailure(null, IllegalStateException("Simulated export failure"))
      } else {
        onGenerated("<LinearLayout />")
      }
    }

    activity.onBackPressedDispatcher.onBackPressed()
    ShadowLooper.idleMainLooper()

    assertThat(exportAttempts).isEqualTo(1)
    assertThat(activity.isFinishing).isFalse()

    val failureDialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
    assertThat(failureDialog.isShowing).isTrue()

    // Clicking Retry re-invokes exporter and succeeds on second attempt
    failureDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
    ShadowLooper.idleMainLooper()

    assertThat(exportAttempts).isEqualTo(2)
    assertThat(activity.isFinishing).isTrue()
    assertThat(shadowOf(activity).resultCode).isEqualTo(Activity.RESULT_OK)
    assertThat(
        shadowOf(activity).resultIntent.getStringExtra(UIDesignerActivity.RESULT_GENERATED_XML)
      )
      .isEqualTo("<LinearLayout />")
  }

  @Test
  fun `inflation error screen shows plain-language summary, expandable details, Retry and Edit XML`() {
    val file = createLayoutFile("<broken")
    val intent = Intent().putExtra(UIDesignerActivity.EXTRA_FILE, file.absolutePath)
    val controller = Robolectric.buildActivity(UIDesignerActivity::class.java, intent).setup()
    val activity = controller.get()

    val frag = activity.binding!!.workspace.getFragment<DesignerWorkspaceFragment>()
    assertThat(activity.viewModel.layoutHasError).isTrue()
    assertThat(activity.viewModel.workspaceScreen).isEqualTo(WorkspaceViewModel.SCREEN_ERROR)

    val errTitle = frag.requireView().findViewById<android.widget.TextView>(R.id.err_title)
    val errText = frag.requireView().findViewById<android.widget.TextView>(R.id.err_text)
    val errDetails = frag.requireView().findViewById<android.widget.TextView>(R.id.err_details)
    val btnToggleDetails = frag.requireView().findViewById<View>(R.id.btn_toggle_details)
    val btnRetry = frag.requireView().findViewById<View>(R.id.btn_retry)
    val btnEditXml = frag.requireView().findViewById<View>(R.id.btn_edit_xml)

    assertThat(errTitle.text.toString())
      .isEqualTo(activity.getString(R.string.uidesigner_err_inflation_title))
    assertThat(errText.text.toString())
      .isEqualTo(activity.getString(R.string.uidesigner_err_inflation_message))
    assertThat(btnToggleDetails.isVisible).isTrue()
    assertThat(errDetails.isVisible).isFalse()

    // Expand technical details
    btnToggleDetails.performClick()
    assertThat(errDetails.isVisible).isTrue()
    assertThat(errDetails.text.toString()).isNotEmpty()

    // Swap inflaterFactory to succeed on Retry
    var retryInvoked = false
    frag.inflaterFactory = {
      FakeLayoutInflater { _, _, parent ->
        retryInvoked = true
        val view = activity.createLayout()
        parent.addChild(view)
        listOf(view)
      }
    }

    btnRetry.performClick()
    assertThat(retryInvoked).isTrue()
    assertThat(activity.viewModel.layoutHasError).isFalse()
    assertThat(activity.viewModel.workspaceScreen).isEqualTo(WorkspaceViewModel.SCREEN_WORKSPACE)

    // Edit XML finishes cleanly with RESULT_CANCELED
    btnEditXml.performClick()
    assertThat(activity.isFinishing).isTrue()
    assertThat(shadowOf(activity).resultCode).isEqualTo(Activity.RESULT_CANCELED)
  }

  @Test
  fun `draft snapshot is captured before view destruction and used on re-inflation with reset UndoManager`() {
    val file = createLayoutFile("<LinearLayout />")
    val intent = Intent().putExtra(UIDesignerActivity.EXTRA_FILE, file.absolutePath)
    val controller = Robolectric.buildActivity(UIDesignerActivity::class.java, intent).setup()
    val activity = controller.get()

    val frag = activity.binding!!.workspace.getFragment<DesignerWorkspaceFragment>()
    activity.viewModel.clearError()

    val rootLayout = activity.createLayout()
    val childView = activity.createView(parent = rootLayout)
    rootLayout.addChild(childView)
    frag.workspaceView.addChild(rootLayout)
    frag.undoManager.push(
      com.itsaky.androidide.uidesigner.undo.ViewAddedAction(childView, rootLayout)
    )
    assertThat(frag.undoManager.canUndo()).isTrue()

    // Capture draft snapshot (as invoked in onSaveInstanceState / onDestroyView)
    frag.captureDraftSnapshot()
    val capturedDraft = activity.viewModel.readDraftXml()
    assertThat(capturedDraft).isNotNull()
    assertThat(capturedDraft).contains("LinearLayout")
    assertThat(capturedDraft).contains("View")

    // Verify re-inflation uses the captured draft XML and resets UndoManager
    var inflatedDraftXml: String? = null
    frag.inflaterFactory = {
      FakeLayoutInflater { _, xml, parent ->
        inflatedDraftXml = xml
        val recreatedRoot = activity.createLayout()
        parent.addChild(recreatedRoot)
        listOf(recreatedRoot)
      }
    }

    frag.inflateWorkspace(useDraft = true)

    assertThat(inflatedDraftXml).isEqualTo(capturedDraft)
    assertThat(frag.undoManager.canUndo()).isFalse()
    assertThat(frag.undoManager.canRedo()).isFalse()
  }

  private class FakeLayoutInflater(
    private val onInflate: (File, String?, IViewGroup) -> List<IView>
  ) : ILayoutInflater {
    override var inflationEventListener: IInflateEventsListener? = null
    override var componentFactory: IComponentFactory = DefaultComponentFactory()
    override var module: AndroidModule? = null

    override fun inflate(file: File, parent: android.view.ViewGroup): List<IView> = emptyList()

    override fun inflate(file: File, parent: IViewGroup): List<IView> {
      inflationEventListener?.onEvent(InflationStartEvent())
      return onInflate(file, null, parent).also {
        inflationEventListener?.onEvent(InflationFinishEvent(it))
      }
    }

    override fun inflate(file: File, xml: String, parent: android.view.ViewGroup): List<IView> =
      emptyList()

    override fun inflate(file: File, xml: String, parent: IViewGroup): List<IView> {
      inflationEventListener?.onEvent(InflationStartEvent())
      return onInflate(file, xml, parent).also {
        inflationEventListener?.onEvent(InflationFinishEvent(it))
      }
    }

    override fun inflate(
      file: File,
      inputStream: InputStream,
      parent: android.view.ViewGroup,
    ): List<IView> = emptyList()

    override fun inflate(file: File, inputStream: InputStream, parent: IViewGroup): List<IView> {
      return inflate(file, inputStream.bufferedReader().readText(), parent)
    }

    override fun close() {}
  }
}
