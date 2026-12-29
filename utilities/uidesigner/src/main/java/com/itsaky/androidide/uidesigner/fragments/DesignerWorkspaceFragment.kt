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
import com.itsaky.androidide.inflater.INamespace
import com.itsaky.androidide.inflater.IView
import com.itsaky.androidide.inflater.internal.LayoutFile
import com.itsaky.androidide.inflater.models.UiWidget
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
import com.itsaky.androidide.uidesigner.utils.WidgetPlacementController
import com.itsaky.androidide.uidesigner.utils.bgDesignerView
import com.itsaky.androidide.uidesigner.utils.layeredForeground
import com.itsaky.androidide.uidesigner.viewmodel.WorkspaceViewModel
import com.itsaky.androidide.utils.DialogUtils
import com.itsaky.androidide.utils.ErrorContext
import com.itsaky.androidide.utils.UserFacingErrorMapper
import com.itsaky.androidide.utils.flashError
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
  internal val workspaceView by lazy {
    RootWorkspaceView(
      LayoutFile(File(""), ""),
      LinearLayout::class.qualifiedName!!,
      binding!!.workspace,
    )
  }

  val undoManager: UndoManager
    get() = viewModel.undoManager

  internal val placeholder by lazy {
    val view =
      View(requireContext()).apply {
        setBackgroundResource(R.drawable.bg_widget_drag_placeholder)
        layoutParams =
          ViewGroup.LayoutParams(
            SizeUtils.dp2px(PLACEHOLDER_WIDTH_DP),
            SizeUtils.dp2px(PLACEHOLDER_HEIGHT_DP),
          )
      }
    PlaceholderView(view)
  }

  private val hierarchyHandler by lazy { WorkspaceViewHierarchyHandler() }
  private val attrHandler by lazy { WorkspaceViewAttrHandler() }
  internal val placementController = WidgetPlacementController()

  companion object {

    private val log = LoggerFactory.getLogger(DesignerWorkspaceFragment::class.java)

    const val DRAGGING_WIDGET = "DRAGGING_WIDGET"
    const val DRAGGING_WIDGET_MIME = "androidide/uidesigner_widget"
    const val HIERARCHY_CHANGE_TRANSITION_DURATION = 100L

    private const val PLACEHOLDER_WIDTH_DP = 40f
    private const val PLACEHOLDER_HEIGHT_DP = 20f
  }

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?,
  ): View {
    this.binding = FragmentDesignerWorkspaceBinding.inflate(inflater, container, false)
    hierarchyHandler.init(this)
    attrHandler.init(this)
    return this.binding!!.root
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)

    viewModel._workspaceScreen.observe(viewLifecycleOwner) { binding?.flipper?.displayedChild = it }
    viewModel._errText.observe(viewLifecycleOwner) { binding?.errText?.text = it }
    viewModel._errDetails.observe(viewLifecycleOwner) { details ->
      val currentBinding = binding ?: return@observe
      val hasDetails = !details.isNullOrBlank()
      currentBinding.errDetailsActions.isVisible = hasDetails
      currentBinding.errDetailsContainer.isVisible = false
      currentBinding.btnToggleErrDetails.setText(string.action_show_technical_details)
      currentBinding.errDetailsText.text = details.orEmpty()
    }

    binding?.btnToggleErrDetails?.setOnClickListener {
      val currentBinding = binding ?: return@setOnClickListener
      val show = !currentBinding.errDetailsContainer.isVisible
      currentBinding.errDetailsContainer.isVisible = show
      currentBinding.btnToggleErrDetails.setText(
        if (show) string.action_hide_technical_details else string.action_show_technical_details
      )
    }

    binding?.btnCopyErrDetails?.setOnClickListener {
      val details = viewModel.errDetails
      if (!details.isNullOrBlank()) {
        ClipboardUtils.copyText(details)
        flashSuccess(string.copied)
      }
    }

    val inflationHandler = WorkspaceLayoutInflationHandler()
    inflationHandler.init(this)

    val inflater = UiLayoutInflater()
    inflater.inflationEventListener = inflationHandler

    val inflated =
      try {
        startParse(viewModel.file)
        inflater.inflate(viewModel.file, workspaceView).also { viewModel.layoutHasError = false }
      } catch (e: Throwable) {
        log.error("Failed to inflate layout", e)
        val mapped = UserFacingErrorMapper.map(requireContext(), e, ErrorContext.LAYOUT_INFLATION)
        viewModel.errDetails = mapped.technicalDetails
        viewModel.errText = mapped.formatMessage()
        viewModel.layoutHasError = true
        emptyList()
      } finally {
        inflationHandler.release()
        inflater.close()
      }

    if (inflated.isEmpty() && !viewModel.layoutHasError) {
      viewModel.errDetails = null
      viewModel.errText = getString(R.string.msg_empty_ui_layout)
    }

    setupViewGroup(workspaceView)
  }

  override fun onDestroyView() {
    super.onDestroyView()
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
    viewGroup.view.setOnDragListener(
      WidgetDragListener(viewGroup, placeholder, touchSlop, placementController)
    )
    viewGroup.addOnHierarchyChangeListener(hierarchyHandler)
  }

  internal fun insertWidgetFromPalette(widget: UiWidget) {
    val pendingTarget = viewModel.pendingInsertTarget
    viewModel.pendingInsertTarget = null

    if (
      pendingTarget != null &&
        placementController.isAttachedTo(workspaceView, pendingTarget) &&
        placementController.canInsertWidget(widget, pendingTarget)
    ) {
      if (performInsertWidget(widget, pendingTarget) != null) {
        viewModel.drawerOpened = false
      }
      return
    }

    val eligible = placementController.findEligibleContainersForInsert(workspaceView, widget)
    when (eligible.size) {
      0 -> {
        val message = getString(R.string.msg_uidesigner_no_eligible_container)
        announceHierarchyChange(message)
        flashError(message)
      }
      1 -> {
        if (performInsertWidget(widget, eligible[0]) != null) {
          viewModel.drawerOpened = false
        }
      }
      else -> {
        showContainerPicker(eligible) { target ->
          if (performInsertWidget(widget, target) != null) {
            viewModel.drawerOpened = false
          }
        }
      }
    }
  }

  private fun performInsertWidget(widget: UiWidget, target: UiViewGroup): IView? {
    val inserted = placementController.insertWidget(widget, target) ?: return null
    val widgetLabel = getString(widget.label)
    val targetLabel = formatContainerName(target)
    announceHierarchyChange(
      getString(R.string.msg_uidesigner_widget_added, widgetLabel, targetLabel)
    )
    inserted.view.post {
      if (!inserted.view.requestFocus()) {
        binding?.workspace?.requestFocus()
      }
    }
    return inserted
  }

  internal fun moveViewUp(view: IView, announceTarget: View? = null): Boolean {
    if (!placementController.moveUp(view)) {
      return false
    }
    announceHierarchyChange(
      getString(R.string.msg_uidesigner_widget_moved_up, view.simpleName),
      announceTarget,
    )
    return true
  }

  internal fun moveViewDown(view: IView, announceTarget: View? = null): Boolean {
    if (!placementController.moveDown(view)) {
      return false
    }
    announceHierarchyChange(
      getString(R.string.msg_uidesigner_widget_moved_down, view.simpleName),
      announceTarget,
    )
    return true
  }

  internal fun moveViewToContainer(
    view: IView,
    target: UiViewGroup,
    announceTarget: View? = null,
  ): Boolean {
    if (!placementController.moveView(view, target)) {
      return false
    }
    announceHierarchyChange(
      getString(
        R.string.msg_uidesigner_widget_moved_to_container,
        view.simpleName,
        formatContainerName(target),
      ),
      announceTarget,
    )
    return true
  }

  internal fun showMoveToContainerPicker(
    view: IView,
    announceTarget: View? = null,
    onMoved: ((UiViewGroup) -> Unit)? = null,
  ) {
    val eligible = placementController.findEligibleContainersForMove(workspaceView, view)
    if (eligible.isEmpty()) {
      val message = getString(R.string.msg_uidesigner_no_eligible_container)
      announceHierarchyChange(message, announceTarget)
      return
    }

    showContainerPicker(eligible) { target ->
      if (moveViewToContainer(view, target, announceTarget)) {
        onMoved?.invoke(target)
      }
    }
  }

  internal fun requestAddChildWidget(container: UiViewGroup) {
    if (!placementController.canAddChildWidget(container)) {
      return
    }
    viewModel.pendingInsertTarget = container
    (activity as? UIDesignerActivity)?.closeHierarchyView()
    viewModel.drawerOpened = true
  }

  private fun showContainerPicker(
    containers: List<UiViewGroup>,
    onSelected: (UiViewGroup) -> Unit,
  ) {
    val labels = containers.map { formatContainerPickerLabel(it) }.toTypedArray()
    DialogUtils.newMaterialDialogBuilder(requireContext())
      .setTitle(R.string.title_uidesigner_select_container)
      .setItems(labels) { dialog, which ->
        dialog.dismiss()
        containers.getOrNull(which)?.let(onSelected)
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun formatContainerPickerLabel(container: UiViewGroup): String {
    val depth = computeDepth(container)
    val indent = "  ".repeat(depth)
    return "$indent${formatContainerName(container)}"
  }

  private fun formatContainerName(container: UiViewGroup): String {
    if (container is RootWorkspaceView) {
      return getString(R.string.label_uidesigner_workspace_root)
    }
    val idAttr = container.findAttribute("id", INamespace.ANDROID.uri)?.value
    return if (!idAttr.isNullOrBlank()) {
      "${container.simpleName} ($idAttr)"
    } else {
      container.simpleName
    }
  }

  private fun computeDepth(view: IView): Int {
    var depth = 0
    var current = view.parent
    while (current != null && current !is RootWorkspaceView) {
      depth++
      current = current.parent
    }
    return depth
  }

  private fun announceHierarchyChange(message: String, anchor: View? = null) {
    val target = anchor ?: binding?.root ?: view
    target?.announceForAccessibility(message)
  }

  fun updateHierarchy() {
    val activity = activity as? UIDesignerActivity ?: return
    if (workspaceView.childCount > 0) {
      activity.setupHierarchy(workspaceView[0])
    } else {
      activity.clearHierarchy()
    }
  }
}
