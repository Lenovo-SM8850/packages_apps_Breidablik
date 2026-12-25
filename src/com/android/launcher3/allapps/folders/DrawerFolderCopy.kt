/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.android.launcher3.DeviceProfile
import com.android.launcher3.Launcher
import com.android.launcher3.Utilities
import com.android.launcher3.folder.FolderGridOrganizer
import com.android.launcher3.model.IModelWriter
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.DrawerFolderInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_NOT_PINNABLE
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import java.util.function.Consumer

/**
 * Copies a list folder to the home screen. The list folder and its store are not changed. The home
 * folder stays linked to it, see [com.android.launcher3.model.LinkedFolders].
 */
object DrawerFolderCopy {

    /** A home folder that is not written yet. Its contents have to be written with it. */
    class HomeFolder : FolderInfo()

    /**
     * A [HomeFolder] of the apps shown now, or null without any. If the folder cannot be linked and
     * has only one app, this is the home item of that app.
     */
    @JvmStatic
    fun toHomeItem(
        context: Context,
        info: DrawerFolderInfo,
        deviceProfile: DeviceProfile,
    ): ItemInfo? {
        val items =
            info
                .getContents()
                .map { it as AppInfo }
                .filter { it.runtimeStatusFlags and FLAG_NOT_PINNABLE == 0 }
                .map { app -> app.makeWorkspaceItem(context).also { it.id = ItemInfo.NO_ID } }
        val folder = HomeFolder()
        folder.sourceId = info.folderId
        if (items.isEmpty() || items.size == 1 && folder.sourceId == null) {
            return items.firstOrNull()
        }
        folder.title = info.title
        folder.setColorIndex(info.colorIndex, null)
        folder.setShapeIndex(info.shapeIndex, null)
        folder.setOption(
            FolderInfo.FLAG_MANUAL_FOLDER_NAME,
            info.hasOption(FolderInfo.FLAG_MANUAL_FOLDER_NAME),
            null,
        )
        items.forEach { folder.add(it) }
        // Binding the folder view writes every item whose rank does not match, before it has an id.
        val grid =
            FolderGridOrganizer.createFolderGridOrganizer(deviceProfile).setFolderInfo(folder)
        items.forEachIndexed { rank, item ->
            val cell = grid.getPosForRank(rank)
            item.container = ItemInfo.NO_ID
            item.screenId = 0
            item.rank = rank
            item.cellX = cell.x
            item.cellY = cell.y
        }
        return folder
    }

    /**
     * Adds the copy of [info] to a free place of the home screen. [callback] receives whether it
     * was added. Returns false if nothing was started.
     */
    @JvmStatic
    @JvmOverloads
    fun addToHome(
        launcher: Launcher,
        info: DrawerFolderInfo,
        callback: Consumer<Boolean>? = null,
    ): Boolean {
        val copy =
            if (Utilities.isWorkspaceEditAllowed(launcher)) {
                toHomeItem(launcher, info, launcher.deviceProfile)
            } else null
        if (copy == null) {
            callback?.accept(false)
            return false
        }
        return launcher.accessibilityDelegate.addToWorkspace(copy, false, callback)
    }

    /** Gives the folder and its contents their ids and the folder its place. Nothing is written. */
    @JvmStatic
    fun place(
        launcher: Launcher,
        folder: HomeFolder,
        container: Int,
        screenId: Int,
        cellX: Int,
        cellY: Int,
    ) {
        val pos = launcher.cellPosMapper.mapPresenterToModel(cellX, cellY, screenId, container)
        folder.container = container
        folder.screenId = pos.screenId
        folder.cellX = pos.cellX
        folder.cellY = pos.cellY
        assignIds(folder, launcher.model.modelDbController::generateNewItemId)
    }

    /**
     * Writes a placed folder. [onSaved] runs once it is in the database. If the write failed, or
     * the model was reloaded meanwhile, the model is reloaded instead, so that the screen shows
     * what the database holds, and [onReload] receives whether the folder was written.
     */
    @JvmStatic
    fun save(
        launcher: Launcher,
        folder: HomeFolder,
        onSaved: Runnable?,
        onReload: Consumer<Boolean>?,
    ) {
        val loadId = launcher.model.lastLoadId
        write(launcher.modelWriter, folder) { success ->
            // A loader queued before this write may have bound the screen without the folder.
            if (!success || launcher.model.lastLoadId != loadId || launcher.isDestroyed) {
                launcher.model.reloadIfActive("DrawerFolderCopy")
                onReload?.accept(success)
            } else {
                // The source can have changed since the apps were copied.
                launcher.model.enqueueModelUpdateTask { controller, _, _ ->
                    controller.linkedFolders.schedule()
                }
                onSaved?.run()
            }
        }
    }

    @VisibleForTesting
    fun assignIds(folder: FolderInfo, newId: () -> Int) {
        folder.id = newId()
        folder.getContents().forEach {
            it.id = newId()
            it.container = folder.id
        }
    }

    @VisibleForTesting
    fun write(writer: IModelWriter, folder: FolderInfo, onComplete: Consumer<Boolean>) {
        // One transaction, which fails on any refused insert: never only a part of the folder.
        writer.scheduleTransaction<Unit>({ success, _ ->
            MAIN_EXECUTOR.execute { onComplete.accept(success) }
        }) {
            it.addItemsToDatabase(listOf<ItemInfo>(folder) + folder.getContents())
        }
    }
}
