/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model.data

import com.android.launcher3.allapps.folders.DrawerFolder
import com.android.launcher3.allapps.folders.DrawerFolderStore
import com.android.launcher3.model.IModelWriter

/**
 * A user or automatic folder of the app list. It has no rows in the home database: edits go to
 * [store], and the model writer of the caller is never used.
 */
class DrawerFolderInfo(val folderId: String, private val store: DrawerFolderStore) : FolderInfo() {

    /** Whether the folder was made for a category. */
    val isAutomatic: Boolean
        get() = DrawerFolder.isAutomaticId(folderId)

    constructor(folder: DrawerFolder, store: DrawerFolderStore) : this(folder.id, store) {
        // A null title would count as unlabeled, and the folder icon names those itself.
        title = folder.title.orEmpty()
        super.setOption(FolderInfo.FLAG_MANUAL_FOLDER_NAME, folder.manualTitle, null)
        super.setColorIndex(folder.color, null)
        super.setShapeIndex(folder.shape, null)
    }

    override fun setTitle(title: CharSequence?, modelWriter: IModelWriter?) {
        val old = this.title
        super.setTitle(title, null)
        if (this.title === old) return
        store.rename(
            folderId,
            this.title?.toString(),
            hasOption(FolderInfo.FLAG_MANUAL_FOLDER_NAME),
        )
        // The store replaces an emptied name with the automatic one.
        store.folder(folderId)?.let {
            this.title = it.title.orEmpty()
            super.setOption(FolderInfo.FLAG_MANUAL_FOLDER_NAME, it.manualTitle, null)
        }
    }

    override fun setColorIndex(colorIndex: Int, writer: IModelWriter?) {
        val old = options
        super.setColorIndex(colorIndex, null)
        if (options != old) store.setColor(folderId, colorIndex)
    }

    override fun setShapeIndex(shapeIndex: Int, writer: IModelWriter?) {
        val old = options
        super.setShapeIndex(shapeIndex, null)
        if (options != old) store.setShape(folderId, shapeIndex)
    }

    override fun setOption(option: Int, isEnabled: Boolean, writer: IModelWriter?) {
        super.setOption(option, isEnabled, null)
    }

    override fun makeShallowCopy(): ItemInfo =
        DrawerFolderInfo(folderId, store).also {
            it.copyFrom(this)
            it.options = options
        }
}
