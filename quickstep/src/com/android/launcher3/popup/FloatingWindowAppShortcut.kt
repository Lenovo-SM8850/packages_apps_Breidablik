/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.popup

import android.app.WindowConfiguration.ACTIVITY_TYPE_STANDARD
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.util.Log
import android.view.View
import androidx.annotation.VisibleForTesting
import com.android.internal.policy.DesktopModeCompatPolicy
import com.android.internal.policy.WindowingExemptionsInfo
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.LauncherState.NORMAL
import com.android.launcher3.R
import com.android.launcher3.dagger.LauncherComponentProvider.appComponent
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.ItemInfoWithIcon
import com.android.launcher3.views.ActivityContext
import com.android.quickstep.FloatingWindowShortcut
import com.android.wm.shell.shared.desktopmode.DesktopState

/** A menu item, "Floating window", that opens the app of an icon in a floating window. */
class FloatingWindowAppShortcut<T>
private constructor(target: T, itemInfo: ItemInfo, originalView: View) :
    SystemShortcut<T>(
        R.drawable.ic_floating_window,
        R.string.recent_task_option_floating_window,
        target,
        itemInfo,
        originalView,
    ) where T : Context, T : ActivityContext {

    override fun onClick(view: View) {
        dismissTaskMenuView()
        val component = mItemInfo.targetComponent ?: return
        val launchIntent =
            try {
                mTarget
                    .getSystemService(LauncherApps::class.java)
                    ?.getMainActivityLaunchIntent(component, null, mItemInfo.user)
            } catch (e: SecurityException) {
                Log.w(TAG, "Cannot open the app", e)
                null
            } ?: return
        val launcher = mTarget as? Launcher
        if (launcher?.isInState(NORMAL) == false) launcher.stateManager.goToState(NORMAL)
        mTarget.sendBroadcast(
            Intent(FloatingWindowShortcut.ACTION_LAUNCH_FLOATING_WINDOW)
                .setPackage(FloatingWindowShortcut.SYSTEMUI_PACKAGE)
                .putExtra(EXTRA_PENDING_INTENT, launchIntent)
        )
    }

    companion object {
        private const val TAG = "FloatingWindowAppShortcut"
        private const val EXTRA_PENDING_INTENT = "pending_intent"

        /** Returns null for items that cannot open in a floating window here. */
        @JvmStatic
        fun <T> create(target: T, itemInfo: ItemInfo, originalView: View): SystemShortcut<T>?
            where T : Context, T : ActivityContext {
            val component = target.appComponent
            val canOpen =
                canOpenFloating(
                    itemInfo,
                    target.displayId,
                    target.userId,
                    component.desktopState,
                    component.desktopModeCompatPolicy,
                )
            return if (canOpen) FloatingWindowAppShortcut(target, itemInfo, originalView) else null
        }

        /** [userId] is the launcher's user, which the policy needs to find the home app. */
        @VisibleForTesting
        fun canOpenFloating(
            itemInfo: ItemInfo,
            displayId: Int,
            userId: Int,
            desktopState: DesktopState,
            compatPolicy: DesktopModeCompatPolicy,
        ): Boolean {
            val component = itemInfo.targetComponent ?: return false
            return itemInfo.itemType == ITEM_TYPE_APPLICATION &&
                itemInfo is ItemInfoWithIcon &&
                !itemInfo.isDisabled &&
                !itemInfo.isNonResizeable &&
                FloatingWindowShortcut.isFloatingSupported(displayId, desktopState) &&
                !compatPolicy.shouldDisableDesktopEntryPoints(
                    WindowingExemptionsInfo.Builder()
                        .setBaseActivity(component)
                        .setNumActivities(1)
                        .setUserId(userId)
                        .setTopActivityType(ACTIVITY_TYPE_STANDARD)
                        .build()
                )
        }
    }
}
