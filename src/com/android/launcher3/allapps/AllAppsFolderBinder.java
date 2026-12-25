/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.allapps;

import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.android.launcher3.Launcher;
import com.android.launcher3.R;
import com.android.launcher3.folder.FolderIcon;
import com.android.launcher3.model.data.DrawerFolderInfo;
import com.android.launcher3.model.data.FolderInfo;
import com.android.launcher3.views.ActivityContext;

/** Creates and fills the cells of folders in the app list, for all of its styles. */
final class AllAppsFolderBinder {

    private final ActivityContext mActivityContext;
    private final boolean mOverrideTextColor;
    private final int mTextColor;

    AllAppsFolderBinder(ActivityContext activityContext, boolean overrideTextColor,
            int textColor) {
        mActivityContext = activityContext;
        mOverrideTextColor = overrideTextColor;
        mTextColor = textColor;
    }

    /** Creates an empty cell. Its folder icon is replaced on each {@link #bind}. */
    ViewGroup createCell(int height) {
        FrameLayout cell = new FrameLayout(mActivityContext.asContext());
        cell.setLayoutParams(new ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, height));
        return cell;
    }

    void bind(ViewGroup cell, FolderInfo folderInfo, boolean horizontalList) {
        cell.removeAllViews();
        // Use lookupContext inline to preserve the intersection type Context & ActivityContext
        @SuppressWarnings({"unchecked", "rawtypes"})
        FolderIcon folderIcon = FolderIcon.inflateFolderAndIcon(
                horizontalList
                        ? R.layout.all_apps_folder_icon_horizontal_list
                        : R.layout.all_apps_folder_icon,
                ActivityContext.lookupContext(mActivityContext.asContext()),
                cell, folderInfo);
        if (mOverrideTextColor) {
            folderIcon.getFolderName().setTextColor(mTextColor);
        }
        if (folderInfo instanceof DrawerFolderInfo && mActivityContext instanceof Launcher) {
            folderIcon.setOnLongClickListener(mActivityContext.getAllAppsItemLongClickListener());
            folderIcon.setCustomActionsListener(
                    mActivityContext.getAllAppsItemCustomActionsListener());
        } else {
            // Other lists offer no menu and no dragging, by right click either.
            folderIcon.setCustomActionsListener(null);
        }
        cell.addView(folderIcon);
    }
}
