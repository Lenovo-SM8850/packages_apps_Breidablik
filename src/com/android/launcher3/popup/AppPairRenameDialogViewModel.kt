/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.popup

import androidx.compose.ui.text.input.TextFieldValue
import com.android.launcher3.LockedDragNotice
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.apppairs.AppPairIcon
import com.android.launcher3.model.data.AppPairInfo
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.views.DialogViewModel
import kotlinx.coroutines.flow.MutableStateFlow

/** Model for showing the shared launcher rename dialog when renaming an app pair. */
class AppPairRenameDialogViewModel(
    private val activityContext: ActivityContext,
    private val info: AppPairInfo,
    private val icon: AppPairIcon?,
) :
    DialogViewModel<AppPairRenameDialogViewModel>(
        title = activityContext.asContext().getString(R.string.rename_app_pair_title),
        content = { viewModel ->
            ResettableRenameView(
                viewModel = viewModel,
                name = viewModel.name,
                maxLength = MAX_NAME_LENGTH,
                onReset = if (info.hasCustomTitle) ({ viewModel.resetName() }) else null,
            )
        },
        neutralButton =
            activityContext
                .asContext()
                .getString(R.string.home_screen_files_rename_dialog_neutral_button),
        positiveButton =
            activityContext
                .asContext()
                .getString(R.string.home_screen_files_rename_dialog_positive_button),
        onPositiveButtonClick = { viewModel -> viewModel.submitName() },
    ) {

    private val initialName = info.title?.toString().orEmpty().take(MAX_NAME_LENGTH)

    val name = MutableStateFlow(TextFieldValue(text = initialName))

    fun submitName(): Boolean {
        if (!canRename()) return true
        val newName = name.value.text.trim()
        if (newName.isEmpty()) return false
        // Keep following the names of the apps if nothing was changed.
        if (newName != initialName) setName(newName)
        return true
    }

    private fun canRename(): Boolean {
        if (Utilities.isWorkspaceEditAllowed(activityContext.asContext())) return true
        LockedDragNotice.show(activityContext)
        return false
    }

    private fun resetName() {
        if (canRename()) setName(null)
    }

    private fun setName(newName: String?) {
        info.setCustomTitle(activityContext.asContext(), newName)
        activityContext.modelWriter.updateItemInDatabase(info)
        icon?.updateTitleAndA11yTitle()
    }

    companion object {
        private const val MAX_NAME_LENGTH = 64
    }
}
