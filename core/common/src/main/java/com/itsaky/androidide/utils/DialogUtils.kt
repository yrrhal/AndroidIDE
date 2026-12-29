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
package com.itsaky.androidide.utils

import android.content.Context
import android.content.DialogInterface.OnClickListener
import android.view.LayoutInflater
import android.view.View
import androidx.core.view.isVisible
import com.blankj.utilcode.util.ClipboardUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.itsaky.androidide.common.databinding.LayoutDialogErrorBinding
import com.itsaky.androidide.common.databinding.LayoutDialogProgressBinding
import com.itsaky.androidide.resources.R.string
import com.itsaky.androidide.resources.R.style
import java.util.concurrent.atomic.AtomicInteger
import org.jetbrains.annotations.Contract

/**
 * Utility class for creating dialogs.
 *
 * @author Akash Yadav
 */
object DialogUtils {

  /**
   * Creates a Material alert dialog displaying a plain localized [UserFacingError] message with an
   * optional expandable and copyable technical details section (collapsed by default).
   */
  @JvmStatic
  @JvmOverloads
  fun newErrorDialog(
    context: Context,
    error: UserFacingError,
    titleOverride: String? = null,
  ): MaterialAlertDialogBuilder {
    val binding = LayoutDialogErrorBinding.inflate(LayoutInflater.from(context))
    binding.errorSummary.text = error.formatMessage()

    val details = error.technicalDetails
    if (!details.isNullOrBlank()) {
      binding.detailsActions.isVisible = true
      binding.technicalDetails.text = details
      binding.technicalDetailsContainer.isVisible = false
      binding.btnToggleDetails.setText(string.action_show_technical_details)

      binding.btnToggleDetails.setOnClickListener {
        val show = !binding.technicalDetailsContainer.isVisible
        binding.technicalDetailsContainer.isVisible = show
        binding.btnToggleDetails.setText(
          if (show) string.action_hide_technical_details else string.action_show_technical_details
        )
      }

      binding.btnCopyDetails.setOnClickListener {
        ClipboardUtils.copyText(details)
        flashSuccess(string.copied)
      }
    }

    return newMaterialDialogBuilder(context)
      .setTitle(titleOverride ?: error.title)
      .setView(binding.root)
      .setPositiveButton(android.R.string.ok, null)
  }

  /**
   * Maps [throwable] using [UserFacingErrorMapper] and builds an error dialog with plain localized
   * copy and optional expandable/copyable technical details.
   */
  @JvmStatic
  @JvmOverloads
  fun newErrorDialog(
    context: Context,
    throwable: Throwable?,
    errorContext: ErrorContext = ErrorContext.GENERIC,
    titleOverride: String? = null,
  ): MaterialAlertDialogBuilder {
    val mapped = UserFacingErrorMapper.map(context, throwable, errorContext)
    return newErrorDialog(context, mapped, titleOverride)
  }

  @JvmStatic
  @JvmOverloads
  fun newProgressDialog(
    context: Context,
    title: String,
    message: String? = null,
    cancelable: Boolean = false,
    onCancelClick: OnClickListener? = null,
  ): MaterialAlertDialogBuilder {
    val binding = LayoutDialogProgressBinding.inflate(LayoutInflater.from(context))
    binding.progress.isIndeterminate = true
    val builder = newMaterialDialogBuilder(context)
    builder.setTitle(title)
    builder.setView(binding.root)
    builder.setCancelable(cancelable)

    if (message != null) {
      binding.message.text = message
      binding.message.visibility = View.VISIBLE
    }

    if (onCancelClick != null) {
      builder.setPositiveButton(android.R.string.cancel) { dialog, which ->
        dialog.dismiss()
        onCancelClick.onClick(dialog, which)
      }
    }

    return builder
  }

  /**
   * Create a new alert dialog with two buttons: <span>Yes</span> and <span>No</span>. This method
   * simply calls [.newYesNoDialog] with default values for title and message.
   *
   * @param context The context for the dialog.
   * @param positiveClickListener A listener that will be invoked on the <span>Yes</span> button
   *   click.
   * @param negativeClickListener A listener that will be invoked on the <span>No</span> button
   *   click.
   * @return The newly created dialog.
   */
  @JvmStatic
  @JvmOverloads
  fun newYesNoDialog(
    context: Context,
    positiveClickListener: OnClickListener? = null,
    negativeClickListener: OnClickListener? = null,
  ): MaterialAlertDialogBuilder {
    return newYesNoDialog(
      context,
      context.getString(string.msg_yesno_def_title),
      context.getString(string.msg_yesno_def_message),
      positiveClickListener,
      negativeClickListener,
    )
  }

  /**
   * Create a new alert dialog with two buttons: <span>Yes</span> and <span>No</span>.
   *
   * @param context The context for the dialog.
   * @param title The title of the dialog.
   * @param message The message of the dialog.
   * @param positiveClickListener A listener that will be invoked on the <span>Yes</span> button
   *   click.
   * @param negativeClickListener A listener that will be invoked on the <span>No</span> button
   *   click.
   * @return The newly created dialog instance.
   */
  @JvmStatic
  @JvmOverloads
  fun newYesNoDialog(
    context: Context,
    title: String,
    message: String? = null,
    positiveClickListener: OnClickListener? = null,
    negativeClickListener: OnClickListener? = null,
  ): MaterialAlertDialogBuilder {
    val builder = newMaterialDialogBuilder(context)
    builder.setTitle(title)
    builder.setMessage(message)
    builder.setPositiveButton(string.yes, positiveClickListener)
    builder.setNegativeButton(string.no, negativeClickListener)
    return builder
  }

  /** Create a new alert dialog with three buttons: positive, negative, and neutral. */
  @JvmStatic
  @JvmOverloads
  fun newThreeButtonDialog(
    context: Context,
    title: String,
    message: String? = null,
    positiveText: CharSequence,
    negativeText: CharSequence,
    neutralText: CharSequence = context.getString(android.R.string.cancel),
    positiveClickListener: OnClickListener? = null,
    negativeClickListener: OnClickListener? = null,
    neutralClickListener: OnClickListener? = null,
  ): MaterialAlertDialogBuilder {
    val builder = newMaterialDialogBuilder(context)
    builder.setTitle(title)
    builder.setMessage(message)
    builder.setPositiveButton(positiveText, positiveClickListener)
    builder.setNegativeButton(negativeText, negativeClickListener)
    builder.setNeutralButton(neutralText, neutralClickListener)
    return builder
  }

  /**
   * Creates a new MaterialAlertDialogBuilder with the app's default style.
   *
   * @param context The context for the dialog builder.
   * @return The new MaterialAlertDialogBuilder instance.
   */
  @JvmStatic
  @Contract("_ -> new")
  fun newMaterialDialogBuilder(context: Context): MaterialAlertDialogBuilder {
    return MaterialAlertDialogBuilder(context, style.AppTheme_MaterialAlertDialog)
  }

  /**
   * Creates a new single-choice material alert dialog builder.
   *
   * @param context The context used to build the [MaterialAlertDialogBuilder].
   * @param title The title for the dialog.
   * @param choices The choices for the dialog.
   * @param checkedChoice The index of the item which should be checked.
   * @param cancelable Whether the dialog should be cancellable or not.
   * @param onSelected The function which will be called once the user confirms the selection.
   */
  @JvmStatic
  fun newSingleChoiceDialog(
    context: Context,
    title: String,
    choices: Array<CharSequence>,
    checkedChoice: Int,
    cancelable: Boolean = false,
    onSelected: (Int) -> Unit,
  ): MaterialAlertDialogBuilder {
    val selection = AtomicInteger(checkedChoice)
    return newMaterialDialogBuilder(context)
      .setTitle(title)
      .setSingleChoiceItems(choices, checkedChoice) { _, which -> selection.set(which) }
      .setPositiveButton(android.R.string.ok) { dialog, _ ->
        dialog.dismiss()
        onSelected(selection.get())
      }
      .setNegativeButton(android.R.string.cancel, null)
      .setCancelable(cancelable)
  }
}
