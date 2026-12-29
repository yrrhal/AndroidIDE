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

package com.itsaky.androidide.fragments.debugger

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.itsaky.androidide.activities.editor.EditorHandlerActivity
import com.itsaky.androidide.databinding.FragmentDebuggerBinding
import com.itsaky.androidide.debugger.model.DebugSessionSnapshot
import com.itsaky.androidide.debugger.model.DebugSessionState
import com.itsaky.androidide.debugger.model.DebugStackFrame
import com.itsaky.androidide.debugger.model.DebugThread
import com.itsaky.androidide.lookup.Lookup
import com.itsaky.androidide.models.Position
import com.itsaky.androidide.models.Range
import com.itsaky.androidide.resources.R
import com.itsaky.androidide.services.debugger.IDebuggerService
import com.itsaky.androidide.utils.DialogUtils
import com.itsaky.androidide.utils.flashError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Bottom sheet tab providing interactive debugger controls (Resume, Pause, Step Over, Step Into,
 * Step Out, Stop), Wireless ADB pairing, process attachment, active threads, clickable call stack
 * frames, and an expandable local variables / object fields tree.
 */
class DebuggerFragment : Fragment() {

  private var _binding: FragmentDebuggerBinding? = null
  private val binding: FragmentDebuggerBinding
    get() = checkNotNull(_binding) { "DebuggerFragment binding is not initialized" }

  private lateinit var framesAdapter: StackFramesAdapter
  private lateinit var variablesAdapter: VariablesTreeAdapter
  private var snapshotJob: Job? = null
  private var currentThreads: List<DebugThread> = emptyList()
  private var suppressThreadSelection = false

  private val debuggerService: IDebuggerService?
    get() = Lookup.getDefault().lookup(IDebuggerService.KEY_DEBUGGER_SERVICE)

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    savedInstanceState: Bundle?
  ): View {
    _binding = FragmentDebuggerBinding.inflate(inflater, container, false)
    return binding.root
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)

    framesAdapter = StackFramesAdapter { index, frame ->
      debuggerService?.selectFrame(index)
      navigateToFrame(frame)
    }

    variablesAdapter = VariablesTreeAdapter { position, variable ->
      val service = debuggerService ?: return@VariablesTreeAdapter
      viewLifecycleOwner.lifecycleScope.launch {
        val children = service.expandVariable(variable)
        variablesAdapter.setExpandedChildren(position, children)
      }
    }

    binding.recyclerFrames.layoutManager = LinearLayoutManager(requireContext())
    binding.recyclerFrames.adapter = framesAdapter

    binding.recyclerVariables.layoutManager = LinearLayoutManager(requireContext())
    binding.recyclerVariables.adapter = variablesAdapter

    binding.btnResume.setOnClickListener { debuggerService?.resume() }
    binding.btnPause.setOnClickListener { debuggerService?.pause() }
    binding.btnStepOver.setOnClickListener { debuggerService?.stepOver() }
    binding.btnStepInto.setOnClickListener { debuggerService?.stepInto() }
    binding.btnStepOut.setOnClickListener { debuggerService?.stepOut() }
    binding.btnStop.setOnClickListener { debuggerService?.stopSession() }

    binding.btnWirelessAdb.setOnClickListener { showWirelessAdbDialog() }
    binding.btnAttachProcess.setOnClickListener { showAttachProcessDialog() }

    binding.spinnerThreads.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
      override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) {
        if (suppressThreadSelection) return
        val thread = currentThreads.getOrNull(position) ?: return
        debuggerService?.selectThread(thread.id)
      }

      override fun onNothingSelected(parent: AdapterView<*>?) {}
    }

    bindToDebuggerService()
  }

  fun bindToDebuggerService() {
    val service = debuggerService ?: return
    snapshotJob?.cancel()
    snapshotJob = viewLifecycleOwner.lifecycleScope.launch {
      service.sessionSnapshot.collect { snapshot ->
        renderSnapshot(snapshot)
      }
    }
  }

  fun showWirelessAdbDialog() {
    val service = debuggerService ?: run {
      flashError("Debugger service is not ready yet.")
      return
    }
    WirelessAdbPairDialog.show(
      context = requireContext(),
      debuggerService = service,
      lifecycleScope = viewLifecycleOwner.lifecycleScope
    )
  }

  private fun showAttachProcessDialog() {
    val service = debuggerService ?: run {
      flashError("Debugger service is not ready yet.")
      return
    }
    viewLifecycleOwner.lifecycleScope.launch {
      val processes = service.listDebuggableProcesses()
      withContext(Dispatchers.Main) {
        if (!isAdded) return@withContext
        if (processes.isEmpty()) {
          DialogUtils.newMaterialDialogBuilder(requireContext())
            .setTitle(R.string.debugger_attach_title)
            .setMessage(R.string.debugger_attach_empty)
            .setPositiveButton(R.string.debugger_btn_open_wireless_adb) { _, _ ->
              showWirelessAdbDialog()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
          return@withContext
        }

        val labels = processes.map { "${it.processName} (PID ${it.pid})" }.toTypedArray()
        DialogUtils.newMaterialDialogBuilder(requireContext())
          .setTitle(R.string.debugger_attach_title)
          .setItems(labels) { _, which ->
            val selected = processes[which]
            viewLifecycleOwner.lifecycleScope.launch {
              val result = service.attachToProcess(selected)
              result.onFailure { err ->
                withContext(Dispatchers.Main) {
                  flashError(err.message ?: "Failed to attach to ${selected.processName}")
                }
              }
            }
          }
          .setNegativeButton(android.R.string.cancel, null)
          .show()
      }
    }
  }

  private fun renderSnapshot(snapshot: DebugSessionSnapshot) {
    if (_binding == null) return

    binding.debuggerStatus.text = when (snapshot.state) {
      DebugSessionState.DISCONNECTED -> getString(R.string.debugger_status_disconnected)
      DebugSessionState.CONNECTING -> snapshot.statusMessage ?: getString(R.string.debugger_status_connecting)
      DebugSessionState.RUNNING -> getString(
        R.string.debugger_status_running,
        snapshot.targetPackage ?: ""
      )
      DebugSessionState.PAUSED -> snapshot.statusMessage ?: getString(R.string.debugger_status_paused_generic)
      DebugSessionState.ERROR -> getString(
        R.string.debugger_status_error,
        snapshot.errorMessage ?: "Unknown error"
      )
    }

    val isPaused = snapshot.state == DebugSessionState.PAUSED
    val isRunning = snapshot.state == DebugSessionState.RUNNING
    val isActive = isPaused || isRunning || snapshot.state == DebugSessionState.CONNECTING

    binding.btnResume.isEnabled = isPaused
    binding.btnPause.isEnabled = isRunning
    binding.btnStepOver.isEnabled = isPaused
    binding.btnStepInto.isEnabled = isPaused
    binding.btnStepOut.isEnabled = isPaused
    binding.btnStop.isEnabled = isActive

    // Update threads spinner
    currentThreads = snapshot.threads
    val threadLabels = currentThreads.map { "${it.name} [${it.status}]" }
    suppressThreadSelection = true
    val spinnerAdapter = ArrayAdapter(
      requireContext(),
      android.R.layout.simple_spinner_item,
      threadLabels
    ).apply {
      setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    }
    binding.spinnerThreads.adapter = spinnerAdapter
    val activeIdx = currentThreads.indexOfFirst { it.id == snapshot.activeThreadId }
    if (activeIdx >= 0) {
      binding.spinnerThreads.setSelection(activeIdx, false)
    }
    suppressThreadSelection = false

    // Update call stack frames
    framesAdapter.submitFrames(snapshot.frames, snapshot.selectedFrameIndex)
    binding.emptyFrames.isVisible = snapshot.frames.isEmpty()

    // Update local variables
    variablesAdapter.submitRootVariables(snapshot.variables)
    binding.emptyVariables.isVisible = snapshot.variables.isEmpty()
  }

  private fun navigateToFrame(frame: DebugStackFrame) {
    val activity = activity as? EditorHandlerActivity ?: return
    val resolvedPath = debuggerService?.sessionSnapshot?.value?.pausedFilePath
    val targetFile = if (!resolvedPath.isNullOrBlank()) {
      File(resolvedPath)
    } else {
      findProjectFileForFrame(frame)
    } ?: return

    if (!targetFile.exists()) return
    val zeroBasedLine = (frame.lineNumber - 1).coerceAtLeast(0)
    val pos = Position(zeroBasedLine, 0)
    activity.openFileAndSelect(targetFile, Range(pos, pos))
  }

  private fun findProjectFileForFrame(frame: DebugStackFrame): File? {
    val fileName = frame.sourceFile ?: return null
    val activity = activity as? EditorHandlerActivity ?: return null
    for (i in 0 until activity.editorViewModel.getOpenedFileCount()) {
      val opened = activity.editorViewModel.getOpenedFile(i)
      if (opened.name == fileName) {
        return opened
      }
    }
    return null
  }

  override fun onDestroyView() {
    super.onDestroyView()
    snapshotJob?.cancel()
    snapshotJob = null
    _binding = null
  }
}
