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

import android.content.Context
import android.view.LayoutInflater
import androidx.lifecycle.LifecycleCoroutineScope
import com.itsaky.androidide.databinding.DialogWirelessAdbPairBinding
import com.itsaky.androidide.debugger.adb.WirelessAdbManager
import com.itsaky.androidide.resources.R
import com.itsaky.androidide.services.debugger.IDebuggerService
import com.itsaky.androidide.utils.DialogUtils
import com.itsaky.androidide.utils.flashError
import com.itsaky.androidide.utils.flashSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dialog for Android 11+ Wireless ADB pairing and loopback connection with automatic mDNS
 * service discovery (`_adb-tls-pairing._tcp.` and `_adb-tls-connect._tcp.`).
 */
object WirelessAdbPairDialog {

  fun show(
    context: Context,
    debuggerService: IDebuggerService,
    lifecycleScope: LifecycleCoroutineScope,
    onConnected: () -> Unit = {}
  ) {
    val binding = DialogWirelessAdbPairBinding.inflate(LayoutInflater.from(context))

    debuggerService.adbManager.startMdnsDiscovery(
      context = context,
      onPairingServiceFound = { endpoint ->
        lifecycleScope.launch(Dispatchers.Main) {
          if (binding.inputPairPort.text.isNullOrBlank()) {
            binding.inputAdbHost.setText(endpoint.host)
            binding.inputPairPort.setText(endpoint.port.toString())
          }
          binding.adbDiscoveryStatus.text = "Found pairing service at ${endpoint.host}:${endpoint.port}"
        }
      },
      onConnectServiceFound = { endpoint ->
        lifecycleScope.launch(Dispatchers.Main) {
          if (binding.inputConnectPort.text.isNullOrBlank()) {
            binding.inputAdbHost.setText(endpoint.host)
            binding.inputConnectPort.setText(endpoint.port.toString())
          }
          binding.adbDiscoveryStatus.text = "Found wireless ADB at ${endpoint.host}:${endpoint.port}"
        }
      }
    )

    val dialog = DialogUtils.newMaterialDialogBuilder(context)
      .setTitle(R.string.debugger_pair_title)
      .setView(binding.root)
      .setPositiveButton(R.string.debugger_pair_btn_connect, null)
      .setNeutralButton(R.string.debugger_pair_btn_pair, null)
      .setNegativeButton(android.R.string.cancel, null)
      .setOnDismissListener {
        debuggerService.adbManager.stopMdnsDiscovery()
      }
      .create()

    dialog.setOnShowListener {
      dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
        val host = binding.inputAdbHost.text?.toString()?.trim()
          ?.ifBlank { WirelessAdbManager.DEFAULT_LOOPBACK_HOST }
          ?: WirelessAdbManager.DEFAULT_LOOPBACK_HOST
        val pairPort = binding.inputPairPort.text?.toString()?.trim()?.toIntOrNull()
        val pairCode = binding.inputPairCode.text?.toString()?.trim().orEmpty()
        if (pairPort == null || pairCode.isBlank()) {
          flashError("Enter both pairing port and 6-digit pairing code.")
          return@setOnClickListener
        }
        lifecycleScope.launch {
          val result = debuggerService.pairWirelessAdb(host, pairPort, pairCode)
          withContext(Dispatchers.Main) {
            if (result.success) {
              flashSuccess("Paired with Wireless ADB at $host:$pairPort")
            } else {
              flashError(result.error.ifBlank { result.output.ifBlank { "Wireless ADB pairing failed" } })
            }
          }
        }
      }

      dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val host = binding.inputAdbHost.text?.toString()?.trim()
          ?.ifBlank { WirelessAdbManager.DEFAULT_LOOPBACK_HOST }
          ?: WirelessAdbManager.DEFAULT_LOOPBACK_HOST
        val connectPort = binding.inputConnectPort.text?.toString()?.trim()?.toIntOrNull()
        if (connectPort == null) {
          flashError("Enter the Wireless Debugging connect port.")
          return@setOnClickListener
        }
        lifecycleScope.launch {
          val result = debuggerService.connectWirelessAdb(host, connectPort)
          withContext(Dispatchers.Main) {
            if (result.success) {
              flashSuccess("Connected to Wireless ADB at $host:$connectPort")
              dialog.dismiss()
              onConnected()
            } else {
              flashError(result.error.ifBlank { result.output.ifBlank { "Wireless ADB connection failed" } })
            }
          }
        }
      }
    }

    dialog.show()
  }
}
