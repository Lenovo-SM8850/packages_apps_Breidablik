/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import android.content.Context
import com.android.launcher3.BuildConfig
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.InvariantDeviceProfile.TYPE_DESKTOP
import com.android.launcher3.InvariantDeviceProfile.TYPE_MULTI_DISPLAY
import com.android.launcher3.InvariantDeviceProfile.TYPE_TABLET
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.Utilities
import com.android.launcher3.derpfest.DerpFestUtils
import com.android.launcher3.display.DisplayController
import com.android.launcher3.taskbar.TaskbarManagerImpl.ENABLE_TASKBAR_URI
import com.android.launcher3.util.NavigationMode
import com.android.launcher3.util.SettingsCache
import com.android.launcher3.util.window.WindowManagerProxy
import com.android.systemui.shared.system.BlurUtils
import com.kieronquinn.app.smartspacer.sdk.SmartspacerConstants

/** Tells which entries of the settings pages this device has. */
object SettingsEntries {

    private const val SANDBOX_PACKAGE = "com.crdroid.sandbox"

    /** Whether the entry with this key is on its page. The search hides it as well otherwise. */
    @JvmStatic
    fun isAvailable(context: Context, key: String?): Boolean {
        val idp = InvariantDeviceProfile.INSTANCE.get(context)
        return when (key) {
            SettingsActivity.FIXED_LANDSCAPE_MODE ->
                idp.deviceType != TYPE_MULTI_DISPLAY &&
                    idp.deviceType != TYPE_TABLET &&
                    !isLargeScreen(context)
            LauncherPrefs.HOME_ROTATION.sharedPrefKey -> idp.deviceType == TYPE_TABLET
            SettingsHomescreen.GRID_SIZE_KEY -> idp.deviceType != TYPE_DESKTOP
            LauncherPrefs.SMARTSPACER_ENABLED.sharedPrefKey -> isSmartspacerInstalled(context)
            SettingsHomescreen.INSTALL_SMARTSPACER_KEY -> !isSmartspacerInstalled(context)
            "pref_hidden_apps" -> DerpFestUtils.isPackageEnabled(context, SANDBOX_PACKAGE)
            LauncherPrefs.TASKBAR_START_ALIGN.sharedPrefKey ->
                isTaskbarPresent(context) &&
                    DisplayController.getNavigationMode(context) == NavigationMode.THREE_BUTTONS
            "pref_recents_style" -> !isLargeScreen(context)
            "pref_recents_style_large" -> isLargeScreen(context)
            LauncherPrefs.RECENTS_LENS.sharedPrefKey -> Utilities.isGSAEnabled(context)
            LauncherPrefs.RECENTS_SELECT.sharedPrefKey ->
                Utilities.isContentSuggestionsEnabled(context)
            LauncherPrefs.RECENTS_ADD_DESK.sharedPrefKey ->
                WindowManagerProxy.INSTANCE.get(context).addDeskLabel != 0
            NOTIFICATION_DOTS_KEY,
            NOTIFICATION_BADGE_COUNTS_KEY -> BuildConfig.NOTIFICATION_DOTS_ENABLED
            LauncherPrefs.BLUR_DEPTH.sharedPrefKey -> BlurUtils.supportsBlursOnWindows()
            else -> true
        }
    }

    private fun isSmartspacerInstalled(context: Context): Boolean =
        DerpFestUtils.isPackageEnabled(context, SmartspacerConstants.SMARTSPACER_PACKAGE_NAME)

    @JvmStatic
    fun isTaskbarPresent(context: Context): Boolean =
        InvariantDeviceProfile.INSTANCE.get(context)
            .getDeviceProfile(context)
            .deviceProperties
            .taskbarConfiguration
            .isTaskbarPresent &&
            SettingsCache.INSTANCE.get(context).getValue(ENABLE_TASKBAR_URI)

    private fun isLargeScreen(context: Context): Boolean =
        DisplayController.INSTANCE.get(context).info.let { it.isLargeScreen(it.realBounds) }

    private const val NOTIFICATION_DOTS_KEY = "pref_icon_badging"
    private const val NOTIFICATION_BADGE_COUNTS_KEY = "pref_notification_badge_counts"
}
