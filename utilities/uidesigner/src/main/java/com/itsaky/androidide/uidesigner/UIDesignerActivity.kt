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

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.view.menu.MenuBuilder
import androidx.core.view.GravityCompat
import androidx.fragment.app.Fragment
import com.itsaky.androidide.actions.ActionData
import com.itsaky.androidide.actions.ActionItem.Location.UI_DESIGNER_TOOLBAR
import com.itsaky.androidide.actions.ActionsRegistry
import com.itsaky.androidide.actions.FillMenuParams
import com.itsaky.androidide.app.BaseIDEActivity
import com.itsaky.androidide.inflater.internal.ViewGroupImpl
import com.itsaky.androidide.uidesigner.actions.clearUiDesignerActions
import com.itsaky.androidide.uidesigner.actions.registerUiDesignerActions
import com.itsaky.androidide.uidesigner.databinding.ActivityUiDesignerBinding
import com.itsaky.androidide.uidesigner.fragments.DesignerWorkspaceFragment
import com.itsaky.androidide.uidesigner.utils.ViewToXml
import com.itsaky.androidide.uidesigner.viewmodel.WorkspaceViewModel
import com.itsaky.androidide.utils.DialogUtils
import com.itsaky.androidide.utils.flashError
import java.io.File
import org.slf4j.LoggerFactory

/**
 * The UI Designer activity allows the user to design XML layouts with a drag-n-drop interface.
 *
 * @author Akash Yadav
 */
class UIDesignerActivity : BaseIDEActivity() {

  internal var binding: ActivityUiDesignerBinding? = null
  internal val viewModel by viewModels<WorkspaceViewModel>()

  private var isExportingXml = false

  internal var xmlExporter:
    (
      context: Context,
      workspace: ViewGroupImpl,
      onGenerated: (String) -> Unit,
      onFailure: (String?, Throwable?) -> Unit,
    ) -> Unit =
    { context, workspace, onGenerated, onFailure ->
      ViewToXml.generateXml(context, workspace, onGenerated, onFailure)
    }

  private val workspace: DesignerWorkspaceFragment?
    get() = this.binding?.workspace?.getFragment<DesignerWorkspaceFragment>()

  private val backPressHandler =
    object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        val drawer = binding?.root
        if (drawer != null) {
          val startOpen = drawer.isDrawerOpen(GravityCompat.START)
          val endOpen = drawer.isDrawerOpen(GravityCompat.END)
          if (startOpen || endOpen) {
            if (startOpen) {
              drawer.closeDrawer(GravityCompat.START)
              viewModel.drawerOpened = false
            }
            if (endOpen) {
              drawer.closeDrawer(GravityCompat.END)
            }
            return
          }
        }

        val frag =
          workspace()
            ?: run {
              onFailedToReturnXml("Workspace fragment not found")
              return
            }

        if (viewModel.layoutHasError) {
          exitToEditXml()
          return
        }

        if (frag.workspaceView.childCount <= 0) {
          showEmptyWorkspaceDialog()
          return
        }

        exportWorkspaceAndExit(frag)
      }
    }

  companion object {

    private val log = LoggerFactory.getLogger(UIDesignerActivity::class.java)

    const val EXTRA_FILE = "layout_file"
    const val RESULT_GENERATED_XML = "ide.uidesigner.generatedXml"
    const val RESULT_ALLOW_EMPTY_XML = "ide.uidesigner.allowEmptyXml"
  }

  private fun exportWorkspaceAndExit(frag: DesignerWorkspaceFragment) {
    if (isExportingXml) {
      return
    }
    isExportingXml = true

    xmlExporter(
      frag.requireContext(),
      frag.workspaceView,
      { xml ->
        isExportingXml = false
        onXmlGenerated(xml)
      },
    ) { result, error ->
      if (result != null && error == null) {
        isExportingXml = false
        return@xmlExporter
      }

      runOnUiThread {
        isExportingXml = false
        if (isFinishing || isDestroyed) {
          return@runOnUiThread
        }
        val reason = error?.cause?.message ?: error?.message
        log.error("Failed to generate XML code: {}", reason ?: "Unknown error", error)
        flashError(R.string.msg_generate_xml_failed)
        showXmlExportFailureDialog(frag, reason)
      }
    }
  }

  private fun showEmptyWorkspaceDialog() {
    if (isFinishing || isDestroyed) {
      return
    }
    DialogUtils.newMaterialDialogBuilder(this)
      .setTitle(R.string.uidesigner_empty_layout_title)
      .setMessage(R.string.uidesigner_empty_layout_message)
      .setCancelable(true)
      .setPositiveButton(R.string.uidesigner_action_clear_layout) { dialog, _ ->
        dialog.dismiss()
        onEmptyLayoutConfirmed()
      }
      .setNeutralButton(R.string.uidesigner_action_keep_editing) { dialog, _ -> dialog.dismiss() }
      .setNegativeButton(R.string.uidesigner_action_discard_exit) { dialog, _ ->
        dialog.dismiss()
        onDiscardAndExit()
      }
      .show()
  }

  private fun showXmlExportFailureDialog(frag: DesignerWorkspaceFragment, reason: String?) {
    if (isFinishing || isDestroyed) {
      return
    }
    val baseMessage = getString(R.string.uidesigner_export_failed_message)
    val fullMessage = if (!reason.isNullOrBlank()) "$baseMessage\n\n$reason" else baseMessage

    DialogUtils.newMaterialDialogBuilder(this)
      .setTitle(R.string.msg_generate_xml_failed)
      .setMessage(fullMessage)
      .setCancelable(true)
      .setPositiveButton(R.string.uidesigner_action_retry) { dialog, _ ->
        dialog.dismiss()
        exportWorkspaceAndExit(frag)
      }
      .setNeutralButton(R.string.uidesigner_action_edit_xml) { dialog, _ ->
        dialog.dismiss()
        exitToEditXml()
      }
      .setNegativeButton(R.string.uidesigner_action_discard_exit) { dialog, _ ->
        dialog.dismiss()
        onDiscardAndExit()
      }
      .show()
  }

  private fun onXmlGenerated(xml: String) {
    finishCleanly(RESULT_OK, Intent().apply { putExtra(RESULT_GENERATED_XML, xml) })
  }

  private fun onEmptyLayoutConfirmed() {
    finishCleanly(
      RESULT_OK,
      Intent().apply {
        putExtra(RESULT_GENERATED_XML, "")
        putExtra(RESULT_ALLOW_EMPTY_XML, true)
      },
    )
  }

  internal fun exitToEditXml() {
    finishCleanly(RESULT_CANCELED)
  }

  private fun onDiscardAndExit() {
    finishCleanly(RESULT_CANCELED)
  }

  private fun onFailedToReturnXml(reason: String) {
    log.error("Failed to generate XML code because '{}'", reason)
    finishCleanly(RESULT_CANCELED)
  }

  private fun finishCleanly(resultCode: Int, data: Intent? = null) {
    viewModel.isExitingCleanly = true
    viewModel.clearDraft()
    if (data != null) {
      setResult(resultCode, data)
    } else {
      setResult(resultCode)
    }
    finish()
  }

  private fun resolveLayoutFile(): File? {
    val path = intent?.getStringExtra(EXTRA_FILE) ?: viewModel.fileOrNull?.absolutePath
    if (path.isNullOrBlank()) {
      return null
    }
    val file = File(path)
    if (!file.exists() || !file.isFile) {
      return null
    }
    return file
  }

  override fun preSetContentLayout() {
    val file = resolveLayoutFile()
    if (file != null) {
      viewModel.file = file
    }
  }

  override fun bindLayout(): View {
    this.binding = ActivityUiDesignerBinding.inflate(layoutInflater)
    this.binding!!.root.childId = this.binding!!.container.id
    return this.binding!!.root
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    val file = resolveLayoutFile()
    if (file == null) {
      log.error("Cannot open UI Designer: missing or invalid layout file extra")
      flashError(R.string.uidesigner_err_invalid_layout_file)
      finishCleanly(RESULT_CANCELED)
      return
    }
    viewModel.file = file

    setSupportActionBar(this.binding!!.toolbar)
    supportActionBar?.title = viewModel.file.nameWithoutExtension

    ActionBarDrawerToggle(
        this,
        binding!!.root,
        binding!!.toolbar,
        R.string.app_name,
        R.string.app_name,
      )
      .apply {
        binding!!.root.addDrawerListener(this)
        syncState()
      }

    viewModel._drawerOpened.observe(this) { opened ->
      if (binding == null) {
        return@observe
      }

      if (opened) {
        binding!!.root.openDrawer(GravityCompat.START)
      } else {
        binding!!.root.closeDrawer(GravityCompat.START)
      }
    }

    onBackPressedDispatcher.addCallback(backPressHandler)

    registerUiDesignerActions(this)
  }

  override fun onResume() {
    super.onResume()
    registerUiDesignerActions(this)
  }

  override fun onPause() {
    super.onPause()
    clearUiDesignerActions()
  }

  override fun onDestroy() {
    super.onDestroy()
    binding = null
  }

  override fun onPrepareOptionsMenu(menu: Menu): Boolean {
    ensureToolbarMenu(menu)
    return true
  }

  @SuppressLint("RestrictedApi")
  override fun onCreateOptionsMenu(menu: Menu): Boolean {
    if (menu is MenuBuilder) {
      menu.setOptionalIconsVisible(true)
    }
    return true
  }

  private fun ensureToolbarMenu(menu: Menu) {
    menu.clear()

    val data = ActionData()
    data.put(Context::class.java, this)
    data.put(Fragment::class.java, workspace())

    ActionsRegistry.getInstance().fillMenu(FillMenuParams(data, UI_DESIGNER_TOOLBAR, menu))
  }

  private fun workspace(): DesignerWorkspaceFragment? {
    return workspace
  }

  fun setupHierarchy(view: com.itsaky.androidide.inflater.IView) {
    binding?.hierarchy?.setupWithView(view) { workspace()?.showViewInfo(it) }
  }

  fun openHierarchyView() {
    binding?.root?.openDrawer(GravityCompat.END)
  }
}
