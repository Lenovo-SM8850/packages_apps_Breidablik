/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import androidx.compose.ui.text.input.TextFieldValue
import com.android.launcher3.LockedDragNotice
import com.android.launcher3.R
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.popup.ResettableRenameView
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.views.DialogViewModel
import kotlinx.coroutines.flow.MutableStateFlow

/** Changes the name of the open [folder], or gives it its automatic name back. */
class FolderRenameDialogViewModel(
    private val activityContext: ActivityContext,
    private val folder: Folder,
) :
    DialogViewModel<FolderRenameDialogViewModel>(
        title =
            activityContext
                .asContext()
                .getString(R.string.home_screen_files_rename_dialog_folder_title),
        content = { viewModel ->
            ResettableRenameView(
                viewModel = viewModel,
                name = viewModel.name,
                maxLength = MAX_NAME_LENGTH,
                onReset = if (viewModel.hasOwnName) viewModel::resetName else null,
                resetLabel = R.string.rename_folder_default,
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

    private val info = folder.info
    private val hasOwnName = info.hasOption(FolderInfo.FLAG_MANUAL_FOLDER_NAME)

    /** The name that fits the apps, for a home folder that is not linked to the app list. */
    private val suggestion =
        info.suggestedFolderNames?.takeIf { it.hasPrimary() }?.labels?.get(0)?.toString().orEmpty()

    val name =
        MutableStateFlow(
            TextFieldValue(text = info.title?.toString().orEmpty().ifEmpty { suggestion })
        )

    fun submitName(): Boolean {
        if (!canRename()) return true
        val newName = name.value.text.trim()
        if (newName.isEmpty()) return false
        if (newName != info.title?.toString()) folder.setTitle(newName)
        return true
    }

    // The store knows the automatic name of the folders it has.
    private fun resetName() {
        if (canRename()) folder.setTitle(if (folder.hasSource()) "" else suggestion)
    }

    private fun canRename(): Boolean {
        if (FolderColors.canEdit(info)) return true
        LockedDragNotice.show(activityContext)
        return false
    }

    companion object {
        private const val MAX_NAME_LENGTH = 64
    }
}
