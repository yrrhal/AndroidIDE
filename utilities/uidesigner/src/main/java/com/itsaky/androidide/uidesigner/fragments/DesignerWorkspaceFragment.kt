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

package com.itsaky.androidide.uidesigner.fragments

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewConfiguration.get
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.fragment.app.viewModels
import com.blankj.utilcode.util.ClipboardUtils
import com.blankj.utilcode.util.SizeUtils
import com.itsaky.androidide.fragments.BaseFragment
import com.itsaky.androidide.inflater.ILayoutInflater
import com.itsaky.androidide.inflater.IView
import com.itsaky.androidide.inflater.internal.LayoutFile
import com.itsaky.androidide.inflater.internal.ViewImpl
import com.itsaky.androidide.inflater.utils.endParse
import com.itsaky.androidide.inflater.utils.startParse
import com.itsaky.androidide.resources.R.string
import com.itsaky.androidide.uidesigner.R
import com.itsaky.androidide.uidesigner.UIDesignerActivity
import com.itsaky.androidide.uidesigner.databinding.FragmentDesignerWorkspaceBinding
import com.itsaky.androidide.uidesigner.drag.WidgetDragListener
import com.itsaky.androidide.uidesigner.drag.WidgetTouchListener
import com.itsaky.androidide.uidesigner.drawable.UiViewLayeredForeground
import com.itsaky.androidide.uidesigner.models.CommonUiView
import com.itsaky.androidide.uidesigner.models.PlaceholderView
import com.itsaky.androidide.uidesigner.models.RootWorkspaceView
import com.itsaky.androidide.uidesigner.models.UiViewGroup
import com.itsaky.androidide.uidesigner.undo.UndoManager
import com.itsaky.androidide.uidesigner.utils.UiLayoutInflater
import com.itsaky.androidide.uidesigner.utils.ViewToXml
import com.itsaky.androidide.uidesigner.utils.bgDesignerView
import com.itsaky.androidide.uidesigner.utils.layeredForeground
import com.itsaky.androidide.uidesigner.viewmodel.WorkspaceViewModel
import com.itsaky.androidide.utils.ErrorContext
import com.itsaky.androidide.utils.UserFacingErrorMapper
import com.itsaky.androidide.utils.flashSuccess
import java.io.File
import org.slf4j.LoggerFactory

/**
 * The fragement that previews the inflated layout.
 *
 * @author Akash Yadav
 */
class DesignerWorkspaceFragment : BaseFragment() {

  private var binding: FragmentDesignerWorkspaceBinding? = null
  internal val viewModel by viewModels<WorkspaceViewModel>(ownerProducer = { requireActivity() })

  private val touchSlop by lazy { get(requireContext()).scaledTouchSlop }

  internal var isInflating = false
  private var _workspaceView: RootWorkspaceView? = null
  internal val workspaceView: RootWorkspaceView
    get() = _workspaceView ?: createWorkspaceView().also { _workspaceView = it }

  internal var inflaterFactory: () -> ILayoutInflater = { UiLayoutInflater() }

  val undoManager: UndoManager
    get() = viewModel.undoManager

  private var _placeholder: PlaceholderView? = null
  internal val placeholder: PlaceholderView
    get() = _placeholder ?: createPlaceholder().also { _placeholder = it }

  private val hierarchyHandler by lazy { WorkspaceViewHierarchyHandler() }
  private val attrHandler by lazy { WorkspaceViewAttrHandler() }

  private var detailsExpanded = false

  companion object {

    private val log = LoggerFactory.getLogger(DesignerWorkspaceFragment::class.java)

    const val DRAGGING_WIDGET = "DRAGGING_WIDGET"
    const val DRAGGING_WIDGET_MIME = "androidide/uidesigner_widget"
    const val HIERARCHY_CHANGE_TRANSITION_DURATION = 100L

    private const val PLACEHOLDER_WIDTH_DP = 40f
    private const val PLACEHOLDER_HEIGHT_DP = 20f
  }

  private fun createWorkspaceView(): RootWorkspaceView {
    return RootWorkspaceView(
      LayoutFile(File(""), ""),
      LinearLayout::class.qualifiedName!!,
      binding!!.workspace,
    )
  }

  private fun createPlaceholder(): PlaceholderView {
    val view =
      View(requireContext()).apply {
        setBackgroundResource(R.drawable.bg_widget_drag_placeholder)
        layoutParams =
          ViewGroup.LayoutParams(
            SizeUtils.dp2px(PLACEHOLDER_WIDTH_DP),
            SizeUtils.dp2px(PLACEHOLDER_HEIGHT_DP),
          )
      }
    return PlaceholderView(view)
  }

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View {
    this.binding = FragmentDesignerWorkspaceBinding.inflate(inflater, container, false)
    this._workspaceView = createWorkspaceView()
    this._placeholder = createPlaceholder()
    hierarchyHandler.init(this)
    attrHandler.init(this)
    return this.binding!!.root
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)

    val b = binding ?: return
    detailsExpanded = false

    viewModel._workspaceScreen.observe(viewLifecycleOwner) { binding?.flipper?.displayedChild = it }
    viewModel._errTitle.observe(viewLifecycleOwner) { title ->
      binding?.errTitle?.apply {
        text = title
        isVisible = title.isNotBlank()
      }
    }
    viewModel._errText.observe(viewLifecycleOwner) { binding?.errText?.text = it }
    viewModel._errDetails.observe(viewLifecycleOwner) { details ->
      val hasDetails = !details.isNullOrBlank()
      binding?.apply {
        errDetails.text = details.orEmpty()
        errDetailsActions.isVisible = hasDetails
        btnToggleDetails.isVisible = hasDetails
        if (!hasDetails) {
          detailsExpanded = false
          errDetails.isVisible = false
          btnToggleDetails.setText(R.string.uidesigner_action_show_details)
        } else {
          errDetails.isVisible = detailsExpanded
          btnToggleDetails.setText(
            if (detailsExpanded) R.string.uidesigner_action_hide_details
            else R.string.uidesigner_action_show_details
          )
        }
      }
    }

    b.btnRetry.setOnClickListener { inflateWorkspace(useDraft = false) }

    b.btnEditXml.setOnClickListener { (activity as? UIDesignerActivity)?.exitToEditXml() }

    b.btnToggleDetails.setOnClickListener {
      detailsExpanded = !detailsExpanded
      binding?.apply {
        errDetails.isVisible = detailsExpanded
        btnToggleDetails.setText(
          if (detailsExpanded) R.string.uidesigner_action_hide_details
          else R.string.uidesigner_action_show_details
        )
      }
    }

    b.btnCopyErrDetails.setOnClickListener {
      val details = viewModel.errDetails
      if (!details.isNullOrBlank()) {
        ClipboardUtils.copyText(details)
        flashSuccess(string.copied)
      }
    }

    if (!viewModel.hasFile) {
      return
    }

    inflateWorkspace(useDraft = true)

    b.workspace.setOnDragListener(WidgetDragListener(workspaceView, this.placeholder, touchSlop))
  }

  internal fun inflateWorkspace(useDraft: Boolean = true) {
    if (binding == null || !viewModel.hasFile) {
      return
    }

    // Always reset UndoManager on inflation/recreation so no ViewAction retains detached views
    viewModel.resetUndoManager()
    activity?.invalidateOptionsMenu()

    isInflating = true
    undoManager.disable()
    while (workspaceView.childCount > 0) {
      workspaceView.removeChild(0)
    }
    binding?.workspace?.removeAllViews()
    isInflating = false
    undoManager.enable()

    detailsExpanded = false
    viewModel.clearError()
    viewModel.workspaceScreen = WorkspaceViewModel.SCREEN_WORKSPACE

    val draftXml = if (useDraft) viewModel.readDraftXml() else null
    if (draftXml != null && draftXml.isBlank()) {
      showEmptyWorkspaceState()
      return
    }

    val inflationHandler = WorkspaceLayoutInflationHandler()
    inflationHandler.init(this)

    val inflater = inflaterFactory()
    inflater.inflationEventListener = inflationHandler

    val inflated =
      try {
        startParse(viewModel.file)
        val result =
          if (draftXml != null) {
            inflater.inflate(viewModel.file, draftXml, workspaceView)
          } else {
            inflater.inflate(viewModel.file, workspaceView)
          }
        result.also { viewModel.layoutHasError = false }
      } catch (e: Throwable) {
        log.error("Failed to inflate layout", e)
        val mapped = UserFacingErrorMapper.map(requireContext(), e, ErrorContext.LAYOUT_INFLATION)
        val details =
          mapped.technicalDetails?.takeIf { it.isNotBlank() }
            ?: buildString {
              e.message?.takeIf { it.isNotBlank() }?.let { append(it) }
              e.cause
                ?.message
                ?.takeIf { it.isNotBlank() }
                ?.let { causeMsg ->
                  if (isNotEmpty()) append('\n')
                  append(causeMsg)
                }
              if (isEmpty()) {
                append(e::class.java.simpleName)
              }
            }
        viewModel.setWorkspaceError(
          title = getString(R.string.uidesigner_err_inflation_title),
          message = getString(R.string.uidesigner_err_inflation_message),
          details = details,
          hasError = true,
        )
        emptyList()
      } finally {
        isInflating = false
        undoManager.enable()
        inflationHandler.release()
        inflater.close()
      }

    if (inflated.isEmpty() && !viewModel.layoutHasError) {
      showEmptyWorkspaceState()
    }
  }

  internal fun showEmptyWorkspaceState() {
    viewModel.setWorkspaceError(
      title = getString(R.string.uidesigner_empty_layout_title),
      message = getString(R.string.msg_empty_ui_layout),
      details = null,
      hasError = false,
    )
  }

  internal fun captureDraftSnapshot() {
    val ctx = context ?: return
    if (
      binding == null ||
        _workspaceView == null ||
        isInflating ||
        viewModel.layoutHasError ||
        !viewModel.hasFile ||
        viewModel.isExitingCleanly
    ) {
      return
    }

    val ws = _workspaceView ?: return
    try {
      when (ws.childCount) {
        1 -> {
          val rootView = ws[0] as? ViewImpl ?: return
          val xml = ViewToXml.generateXml(rootView)
          viewModel.saveDraftXml(ctx, xml)
        }
        0 -> {
          viewModel.saveDraftXml(ctx, "")
        }
      }
    } catch (err: Throwable) {
      log.error("Failed to capture XML draft snapshot", err)
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    captureDraftSnapshot()
    super.onSaveInstanceState(outState)
  }

  override fun onDestroyView() {
    if (activity?.isFinishing != true && !viewModel.isExitingCleanly) {
      captureDraftSnapshot()
    }
    super.onDestroyView()
    this._workspaceView = null
    this._placeholder = null
    this.binding = null
    this.hierarchyHandler.release()
    this.attrHandler.release()

    endParse()
  }

  internal fun setupView(view: IView) {
    if (view is CommonUiView && !view.needSetup) {
      return
    }

    view.registerAttributeChangeListener(attrHandler)
    view.view.setOnTouchListener(
      WidgetTouchListener(view, requireContext()) {
        showViewInfo(it)
        true
      }
    )

    when (val fg = view.view.foreground) {
      null -> view.view.foreground = bgDesignerView(requireContext())
      is UiViewLayeredForeground ->
        log.warn(
          "Attempt to reset UiViewLayeredForeground on view {} with foreground drawable type {}",
          view.name,
          fg::class.java,
        )
      else -> view.view.foreground = layeredForeground(requireContext(), fg)
    }

    if (view is UiViewGroup && view.canModifyChildViews()) {
      setupViewGroup(view)
    }

    if (view is CommonUiView) {
      view.needSetup = false
    }
  }

  internal fun showViewInfo(view: IView) {
    viewModel.view = view

    val existing = childFragmentManager.findFragmentByTag(ViewInfoSheet.TAG)
    if (existing == null) {
      val viewInfo = ViewInfoSheet()
      viewInfo.show(childFragmentManager, ViewInfoSheet.TAG)
    }
  }

  private fun setupViewGroup(viewGroup: UiViewGroup) {
    viewGroup.view.setOnDragListener(WidgetDragListener(viewGroup, placeholder, touchSlop))
    viewGroup.addOnHierarchyChangeListener(hierarchyHandler)
  }

  fun updateHierarchy() {
    if (workspaceView.childCount > 0) {
      (requireActivity() as UIDesignerActivity).setupHierarchy(workspaceView[0])
    }
  }
}
