/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.widgetpicker.listeners

import com.android.launcher3.Launcher
import com.android.launcher3.logging.StatsLogManager.LauncherEvent
import com.android.launcher3.util.ContextTracker.SchedulerCallback
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.widget.LauncherAppWidgetProviderInfo
import com.android.launcher3.widget.PendingAddWidgetInfo
import com.android.launcher3.widgetpicker.shared.model.WidgetInfo

/** Puts the widget that was tapped in the list in the place of the widget [itemId]. */
class WidgetPickerReplaceItemListener(
    private val itemId: Int,
    private val container: Int,
    private val widgetInfo: WidgetInfo.AppWidgetInfo,
) : SchedulerCallback<Launcher> {

    override fun init(launcher: Launcher?, isHomeStarted: Boolean): Boolean {
        checkNotNull(launcher)
        val providerInfo =
            LauncherAppWidgetProviderInfo.fromProviderInfo(
                launcher,
                widgetInfo.appWidgetProviderInfo,
            )
        val pendingInfo = PendingAddWidgetInfo(providerInfo, container)
        launcher.runWhenBackHome { startWhenLoaded(launcher, pendingInfo, MAX_LOADS) }
        return false
    }

    /** Waits for the load when the home screen was made again behind the list. */
    private fun startWhenLoaded(launcher: Launcher, pendingInfo: PendingAddWidgetInfo, loads: Int) {
        if (launcher.isDestroyed) return
        if (loads > 0 && (!launcher.model.isModelLoaded() || launcher.isWorkspaceLoading)) {
            // Its load is queued before this. Another one can have replaced it by then.
            MODEL_EXECUTOR.execute {
                MAIN_EXECUTOR.execute {
                    // Home can have gone to the back again.
                    launcher.runWhenBackHome { startWhenLoaded(launcher, pendingInfo, loads - 1) }
                }
            }
            return
        }
        if (launcher.widgetReplaceController.start(itemId, pendingInfo, container)) {
            launcher.statsLogManager
                .logger()
                .withItemInfo(pendingInfo)
                .log(LauncherEvent.LAUNCHER_WIDGET_ADD_BUTTON_TAP)
        }
    }

    private companion object {
        /** Loads to wait for before the replacement is given up with a message. */
        const val MAX_LOADS = 5
    }
}
