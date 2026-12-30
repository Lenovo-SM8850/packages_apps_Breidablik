/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import android.content.Context
import androidx.annotation.StringRes
import com.android.launcher3.BuildConfig
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.InvariantDeviceProfile.TYPE_DESKTOP
import com.android.launcher3.InvariantDeviceProfile.TYPE_MULTI_DISPLAY
import com.android.launcher3.InvariantDeviceProfile.TYPE_TABLET
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.SessionCommitReceiver
import com.android.launcher3.Utilities
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.allapps.AppDrawerStyle
import com.android.launcher3.deviceprofile.parser.DeviceTypedMap.INDEX_LANDSCAPE
import com.android.launcher3.display.DisplayController
import com.android.launcher3.graphics.ThemeManager
import com.android.launcher3.taskbar.TaskbarManagerImpl.ENABLE_TASKBAR_URI
import com.android.launcher3.util.GestureActions
import com.android.launcher3.util.NavigationMode
import com.android.launcher3.util.PackageUtils
import com.android.launcher3.util.SettingsCache
import com.android.launcher3.util.SettingsCache.NOTIFICATION_BADGING_URI
import com.android.launcher3.util.window.WindowManagerProxy
import com.android.systemui.shared.system.BlurUtils
import com.kieronquinn.app.smartspacer.sdk.SmartspacerConstants
import org.lineageos.internal.util.DeviceKeysConstants.Action

/** Tells which entries of the settings pages this device has. */
object SettingsEntries {

    private const val SANDBOX_PACKAGE = "com.crdroid.sandbox"

    /** Whether the entry with this key is on its page. The search hides it as well otherwise. */
    @JvmStatic
    fun isAvailable(context: Context, key: String?): Boolean {
        val idp = InvariantDeviceProfile.INSTANCE.get(context)
        return when (key) {
            in SettingsLinks.KEYS -> SettingsLinks.isAvailable(context, key)
            SettingsActivity.FIXED_LANDSCAPE_MODE ->
                idp.deviceType != TYPE_MULTI_DISPLAY &&
                    idp.deviceType != TYPE_TABLET &&
                    !isLargeScreen(context)
            LauncherPrefs.HOME_ROTATION.sharedPrefKey -> idp.deviceType == TYPE_TABLET
            SettingsHomescreen.GRID_SIZE_KEY,
            SettingsAppDrawer.DRAWER_GRID_KEY,
            LauncherPrefs.DRAWER_GRID_FOLLOWS_HOME.sharedPrefKey -> idp.deviceType != TYPE_DESKTOP
            LauncherPrefs.SMARTSPACER_ENABLED.sharedPrefKey -> isSmartspacerInstalled(context)
            SettingsHomescreen.INSTALL_SMARTSPACER_KEY -> !isSmartspacerInstalled(context)
            "pref_hidden_apps" -> PackageUtils.isPackageEnabled(context, SANDBOX_PACKAGE)
            LauncherPrefs.SEARCH_BAR_ABOVE_DOCK.sharedPrefKey ->
                idp.inlineQsb[INDEX_LANDSCAPE] && !idp.isFixedLandscape
            ENABLE_TASKBAR_KEY -> isLargeScreen(context) && isTaskbarSupported(context)
            LauncherPrefs.TASKBAR_SHOW_RECENTS.sharedPrefKey -> isTaskbarPresent(context)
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
            LauncherPrefs.FOLDER_BADGE_STYLE.sharedPrefKey,
            NOTIFICATION_BADGE_COUNTS_KEY -> BuildConfig.NOTIFICATION_DOTS_ENABLED
            LauncherPrefs.BLUR_DEPTH.sharedPrefKey -> BlurUtils.supportsBlursOnWindows()
            WALLPAPER_STYLE_APP_KEY -> Utilities.isWallpaperAllowed(context)
            else -> true
        }
    }

    /** Whether the entry does something with what is chosen in the others. Hidden otherwise. */
    @JvmStatic
    fun isRelevant(context: Context, key: String?): Boolean =
        when (key) {
            LauncherPrefs.SMARTSPACER_ENABLED.sharedPrefKey,
            SettingsHomescreen.INSTALL_SMARTSPACER_KEY ->
                LauncherPrefs.SHOW_AT_A_GLANCE.get(context)
            LauncherPrefs.STATUS_BAR_ICON_COLOR.sharedPrefKey ->
                LauncherPrefs.SHOW_STATUS_BAR.get(context)
            WorkspaceFreeMode.PREF_CLEAR_KEY -> WorkspaceFreeMode.hasFreeStore(context)
            SettingsAppDrawer.DRAWER_GRID_KEY,
            LauncherPrefs.DRAWER_GRID_FOLLOWS_HOME.sharedPrefKey ->
                !AppDrawerStyle.isHorizontalList(AppDrawerStyle.get(context))
            LauncherPrefs.DRAWER_OPEN_KEYBOARD.sharedPrefKey ->
                LauncherPrefs.DRAWER_SEARCH.get(context)
            LauncherPrefs.APP_DRAWER_CUSTOM_COLOR_LIGHT.sharedPrefKey,
            LauncherPrefs.APP_DRAWER_CUSTOM_COLOR_DARK.sharedPrefKey ->
                AppDrawerStyle.getBackgroundMode(context) == LauncherPrefs.DRAWER_BACKGROUND_CUSTOM
            // Also used by the taskbar.
            LauncherPrefs.DOCK_BG_OPACITY.sharedPrefKey ->
                LauncherPrefs.SHOW_HOTSEAT_BG.get(context) || isTaskbarPresent(context)
            LauncherPrefs.SEARCH_BAR_ABOVE_DOCK.sharedPrefKey,
            LauncherPrefs.DOCK_AI_MUSIC_SEARCH.sharedPrefKey,
            LauncherPrefs.QSB_OUTER_OPACITY.sharedPrefKey ->
                LauncherPrefs.SHOW_SEARCH_BAR.get(context)
            LauncherPrefs.SWIPE_DOWN_SIDE.sharedPrefKey ->
                GestureActions.getSwipeDownAction(context) !in
                    setOf(Action.NOTHING, Action.NOTIFICATIONS)
            LauncherPrefs.SHORT_PARALLAX.sharedPrefKey,
            LauncherPrefs.SINGLE_PAGE_CENTER.sharedPrefKey ->
                LauncherPrefs.WALLPAPER_SCROLLING.get(context)
            LauncherPrefs.FOLDER_BADGE_STYLE.sharedPrefKey,
            NOTIFICATION_BADGE_COUNTS_KEY ->
                SettingsCache.INSTANCE.get(context).getValue(NOTIFICATION_BADGING_URI) &&
                    NotificationDotsPreference.hasNotificationAccess(context)
            else -> true
        }

    /** Why the entry cannot be used with what is chosen elsewhere, or 0 if it can. */
    @JvmStatic
    @StringRes
    fun getDisabledReason(context: Context, key: String?): Int =
        when (key) {
            SessionCommitReceiver.ADD_ICON_PREFERENCE_KEY ->
                if (Utilities.isWorkspaceEditAllowed(context)) 0 else R.string.lock_layout_is_on
            LauncherPrefs.FILL_EMPTY_CELLS.sharedPrefKey ->
                if (WorkspaceFreeMode.isEnabled(context)) R.string.fill_empty_cells_unavailable
                else if (!Utilities.isWorkspaceEditAllowed(context)) R.string.lock_layout_is_on
                else 0
            LauncherPrefs.DRAWER_GRID_FOLLOWS_HOME.sharedPrefKey ->
                if (InvariantDeviceProfile.INSTANCE.get(context).isFixedLandscape)
                    R.string.grid_size_unavailable
                else 0
            // The folders are circles without it as well.
            ThemeManager.PREF_FOLDER_FOLLOWS_ICON_SHAPE.sharedPrefKey ->
                if (
                    ThemeManager.INSTANCE.get(context).iconState.let {
                        it.isCircle && it.folderRadius == 1f
                    }
                )
                    R.string.folder_follows_icon_shape_unavailable
                else 0
            else -> 0
        }

    private fun isSmartspacerInstalled(context: Context): Boolean =
        PackageUtils.isPackageEnabled(context, SmartspacerConstants.SMARTSPACER_PACKAGE_NAME)

    /** Whether the taskbar can be turned on. */
    @JvmStatic
    fun isTaskbarSupported(context: Context): Boolean =
        InvariantDeviceProfile.INSTANCE.get(context)
            .getDeviceProfile(context)
            .deviceProperties
            .taskbarConfiguration
            .isTaskbarPresent

    @JvmStatic
    fun isTaskbarPresent(context: Context): Boolean =
        isTaskbarSupported(context) &&
            SettingsCache.INSTANCE.get(context).getValue(ENABLE_TASKBAR_URI)

    fun isLargeScreen(context: Context): Boolean =
        DisplayController.INSTANCE.get(context).info.let { it.isLargeScreen(it.realBounds) }

    private const val NOTIFICATION_DOTS_KEY = "pref_icon_badging"
    private const val NOTIFICATION_BADGE_COUNTS_KEY = "pref_notification_badge_counts"
    const val ENABLE_TASKBAR_KEY = "enable_taskbar"
    const val WALLPAPER_STYLE_APP_KEY = "wallpaper_style_app"
}
