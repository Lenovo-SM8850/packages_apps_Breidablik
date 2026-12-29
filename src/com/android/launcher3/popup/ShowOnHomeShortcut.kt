/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.popup

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.util.Property
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.CellLayout
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_ALL_APPS
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_ALL_APPS_PREDICTION
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.anim.AnimatorListeners
import com.android.launcher3.folder.Folder
import com.android.launcher3.folder.FolderIcon
import com.android.launcher3.model.HiddenApps
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.ItemInfoWithIcon
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_APP_LOCK_ENABLED
import com.android.launcher3.pm.UserCache
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.HomeIconFinder
import java.util.function.Predicate

private const val PULSE_SCALE = 1.2f
private const val PULSE_MILLIS = 500L

/** Takes the user to the icon that an app of the app list has on the home screen. */
class ShowOnHomeShortcut
private constructor(
    private val launcher: Launcher,
    itemInfo: ItemInfo,
    originalView: View,
    private val app: Predicate<ItemInfo>,
) :
    SystemShortcut<Launcher>(
        R.drawable.ic_show_on_home,
        R.string.show_on_home_screen,
        launcher,
        itemInfo,
        originalView,
    ) {

    override fun onClick(view: View) {
        AbstractFloatingView.closeAllOpenViews(launcher)
        launcher.stateManager.goToState(
            LauncherState.NORMAL,
            true /* animated */,
            AnimatorListeners.forSuccessCallback { showPage() },
        )
    }

    /** Whether the home screen is still what the user looks at. */
    private fun isHomeShown() =
        launcher.isStarted &&
            launcher.isInState(LauncherState.NORMAL) &&
            !launcher.dragController.isDragging

    private fun showPage() {
        if (!isHomeShown()) return
        val found = launcher.findHomeIcon(app) ?: return
        val workspace = launcher.workspace
        val page = found.page?.let { workspace.getLeftmostVisiblePageForIndex(it) }
        if (page != null && page != workspace.nextPage) workspace.snapToPage(page)
        workspace.runWhenPagesSettled { showIcon(found.item.id, page) }
    }

    private fun showIcon(id: Int, page: Int?) {
        val workspace = launcher.workspace
        // The user can have swiped on while the pages moved.
        if (!isHomeShown() || (page != null && page != workspace.nextPage)) return
        val found = launcher.findHomeIcon { it.id == id } ?: return
        if (found.page?.let { workspace.getLeftmostVisiblePageForIndex(it) } != page) return

        val cells = found.page?.let { workspace.getPageAt(it) as CellLayout } ?: launcher.hotseat
        val folder = found.folder
        if (folder == null) {
            cells.mapOverItems { info, _ -> info === found.item }?.let { highlight(it) }
        } else {
            val icon = cells.mapOverItems { info, _ -> info === folder } as? FolderIcon
            icon?.let { openFolder(it.folder, found.item) }
        }
    }

    private fun openFolder(folder: Folder, item: ItemInfo) {
        if (folder.isOpen || folder.isDestroyed) return
        val listener =
            object : Folder.OnFolderStateChangedListener {
                override fun onFolderStateChanged(newState: Int) {
                    if (newState == Folder.STATE_ANIMATING) return
                    val self = this
                    // Posted because the folder is still going through its listeners.
                    MAIN_EXECUTOR.handler.post {
                        folder.removeOnFolderStateChangedListener(self)
                        if (newState == Folder.STATE_OPEN && folder.isOpen) {
                            folder.mapOverItems { info, _ -> info === item }?.let { highlight(it) }
                        }
                    }
                }
            }
        folder.addOnFolderStateChangedListener(listener)
        folder.animateOpenAt(item)
        if (!folder.isOpen) folder.removeOnFolderStateChangedListener(listener)
    }

    private fun highlight(icon: View) {
        // After an opening folder has placed the focus itself.
        MAIN_EXECUTOR.handler.post {
            if (!isHomeShown() || !icon.isAttachedToWindow) return@post
            // Ends at once, with the scale it had, if animations are off.
            ObjectAnimator.ofPropertyValuesHolder(
                    icon,
                    pulse(View.SCALE_X, icon.scaleX),
                    pulse(View.SCALE_Y, icon.scaleY),
                )
                .setDuration(PULSE_MILLIS)
                .start()
            icon.performAccessibilityAction(
                AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS,
                null,
            )
        }
    }

    private fun pulse(property: Property<View, Float>, scale: Float) =
        PropertyValuesHolder.ofFloat(property, scale, scale * PULSE_SCALE, scale)

    companion object {
        /** For apps of the app list, its search results and the suggestions above it. */
        @JvmField
        val FACTORY =
            SystemShortcut.Factory<Launcher> { launcher, itemInfo, originalView ->
                create(launcher, itemInfo, originalView)
            }

        private fun create(
            launcher: Launcher,
            item: ItemInfo,
            originalView: View,
        ): ShowOnHomeShortcut? {
            if (
                item.container != CONTAINER_ALL_APPS &&
                    item.container != CONTAINER_ALL_APPS_PREDICTION
            ) {
                return null
            }
            if (item.itemType != ITEM_TYPE_APPLICATION) return null
            val component = item.targetComponent ?: return null
            // Nothing for private space, paused, locked or hidden apps.
            if (UserCache.INSTANCE[launcher].isPrivate(item.user)) return null
            if (item.isDisabled) return null
            if (
                item is ItemInfoWithIcon &&
                    item.runtimeStatusFlags and FLAG_APP_LOCK_ENABLED != 0
            ) {
                return null
            }
            if (HiddenApps.INSTANCE[launcher].isHidden(component.packageName, item.user)) {
                return null
            }
            val app = HomeIconFinder.isApp(component, item.user)
            if (launcher.findHomeIcon(app) == null) return null
            return ShowOnHomeShortcut(launcher, item, originalView, app)
        }
    }
}
