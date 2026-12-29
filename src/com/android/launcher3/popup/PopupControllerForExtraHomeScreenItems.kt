/*
 * Copyright (C) 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.launcher3.popup

import android.content.Context
import android.os.Trace
import android.view.View
import com.android.launcher3.AppWidgetResizeFrame
import com.android.launcher3.Launcher
import com.android.launcher3.LockedDragNotice
import com.android.launcher3.Utilities
import com.android.launcher3.dragndrop.LauncherDragController
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.model.data.CollectionInfo
import com.android.launcher3.model.data.DrawerFolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.android.launcher3.widget.NavigableAppWidgetHostView
import com.android.launcher3.widget.WidgetStackView

/**
 * Controller for home screen items: folders, app pairs, widgets, and file system based items. This
 * controller does not handle apps or app shortcuts. This controller handles actions for the popups
 * such as showing and dismissing them.
 */
class PopupControllerForExtraHomeScreenItems<T>(
    private val popupDataRepository: PopupDataRepository,
    private val dragController: LauncherDragController,
) : PopupController<T> where T : Context, T : ActivityContext {
    override fun show(view: View): Popup? {
        val container: PopupContainer<T>
        val activityContext: T = ActivityContext.lookupContext(view.context) as T
        val itemInfo = view.tag as ItemInfo
        val lockedWidget =
            view is NavigableAppWidgetHostView && !Utilities.isWorkspaceEditAllowed(view.context)
        val itemData =
            if (view is WidgetStackView) {
                if (lockedWidget) null else listOf(PopupDataSource.removePopupData)
            } else popupDataRepository.getAllSupportedPopupActions(itemInfo)
        val stackData =
            (activityContext as? Launcher)?.let {
                AppWidgetSystemShortcuts.getStackPopupData(it, itemInfo, view)
            }
        val popupData = if (stackData == null) itemData else itemData.orEmpty() + stackData
        if (lockedWidget && popupData.isNullOrEmpty()) {
            LockedDragNotice.show(activityContext)
            return null
        }
        // A folder or an app pair without entries gets no menu, not even an empty one.
        if (popupData == null && itemInfo is CollectionInfo) return null
        try {
            Trace.beginSection("showPopupMenu")
            container =
                PopupContainer.create(
                    context = view.context,
                    originalView = view,
                    itemInfo = itemInfo,
                )
            dragController.addDragListener(container)
            popupData?.let { container.showForSystemShortcuts(it, activityContext, view) }
            if (itemInfo is DrawerFolderInfo) closeOnDetach(container, view)
            if (!lockedWidget) showResizeFrameIfNeeded(activityContext, itemInfo, view)
        } finally {
            logEvent(activityContext.statsLogManager, itemInfo.itemType, PopupEvent.OPEN)
            Trace.endSection()
        }
        return container
    }

    /** The app list replaces the icon of a folder that is gone or changed. */
    private fun closeOnDetach(popup: PopupContainer<T>, view: View) {
        val listener =
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}

                override fun onViewDetachedFromWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    // Posted, because the list may be in its layout pass.
                    popup.post { if (popup.isOpen) popup.close(true) }
                }
            }
        view.addOnAttachStateChangeListener(listener)
        // The icon outlives the popup.
        popup.addOnCloseCallback { view.removeOnAttachStateChangeListener(listener) }
    }

    private fun showResizeFrameIfNeeded(
        activityContext: ActivityContext,
        itemInfo: ItemInfo,
        view: View,
    ) {
        // A list folder is on no cell layout; asking for one would give a home page.
        if (itemInfo is DrawerFolderInfo) return
        val cellLayout = activityContext.getCellLayout(itemInfo.container, itemInfo.screenId)
        val resizeStrategy = DefaultPopupResizeStrategy()
        if (resizeStrategy.shouldShowResizeFrame(itemInfo, view, cellLayout)) {
            when (view) {
                is FolderIcon -> AppWidgetResizeFrame.showForFolder(view, cellLayout)

                is LauncherAppWidgetHostView -> AppWidgetResizeFrame.showForWidget(view, cellLayout)
            }
        }
    }

    override fun dismiss() {}
}
