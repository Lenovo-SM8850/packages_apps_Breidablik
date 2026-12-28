/*
 * SPDX-FileCopyrightText: Evolution X
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.DeviceConfig
import android.security.applock.AppLockManager
import androidx.preference.Preference
import com.android.internal.R as AndroidInternalR
import com.android.launcher3.Utilities
import com.android.launcher3.popup.WorkspaceLongPressOptions
import com.android.settingslib.R as SettingsLibR
import com.android.systemui.Flags as SystemUiFlags

/** The links at the end of the pages to settings that are on other pages. */
object SettingsLinks {

    private const val SETTINGS_PACKAGE = "com.android.settings"

    private const val APP_DRAWER_FROM_HOME_SCREEN = "app_drawer_from_home_screen"
    private const val WALLPAPER_STYLE_FROM_HOME_SCREEN = "wallpaper_style_from_home_screen"
    private const val HOME_SCREEN_FROM_APP_DRAWER = "home_screen_from_app_drawer"
    private const val APP_LOCK_FROM_APP_DRAWER = "app_lock_from_app_drawer"
    private const val NAVIGATION_MODE_FROM_DOCK = "navigation_mode_from_dock"
    private const val MULTI_WINDOW_FROM_DOCK = "multi_window_from_dock"
    private const val MULTI_WINDOW_FROM_RECENTS = "multi_window_from_recents"
    private const val ASPECT_RATIO_FROM_RECENTS = "aspect_ratio_from_recents"
    private const val NAVIGATION_MODE_FROM_GESTURES = "navigation_mode_from_gestures"
    private const val SHADE_PANELS_FROM_GESTURES = "shade_panels_from_gestures"

    val KEYS =
        setOf(
            APP_DRAWER_FROM_HOME_SCREEN,
            WALLPAPER_STYLE_FROM_HOME_SCREEN,
            HOME_SCREEN_FROM_APP_DRAWER,
            APP_LOCK_FROM_APP_DRAWER,
            NAVIGATION_MODE_FROM_DOCK,
            MULTI_WINDOW_FROM_DOCK,
            MULTI_WINDOW_FROM_RECENTS,
            ASPECT_RATIO_FROM_RECENTS,
            NAVIGATION_MODE_FROM_GESTURES,
            SHADE_PANELS_FROM_GESTURES,
        )

    /** Whether the device has the target of the link, on the same terms as where it belongs. */
    fun isAvailable(context: Context, key: String?): Boolean {
        val isSupported =
            when (key) {
                WALLPAPER_STYLE_FROM_HOME_SCREEN -> Utilities.isWallpaperAllowed(context)
                APP_LOCK_FROM_APP_DRAWER -> isAppLockSupported(context)
                NAVIGATION_MODE_FROM_DOCK,
                NAVIGATION_MODE_FROM_GESTURES -> isNavigationModeAvailable(context)
                ASPECT_RATIO_FROM_RECENTS -> isAspectRatioAvailable(context)
                SHADE_PANELS_FROM_GESTURES -> isDualShadeAvailable(context)
                else -> true
            }
        // Intent.resolveActivity() takes a named component on trust.
        return isSupported &&
            getIntent(context, key)?.let { context.packageManager.resolveActivity(it, 0) } != null
    }

    /** Sets what a link opens. Does nothing with other entries. */
    @JvmStatic
    fun bind(activity: SettingsPaneActivity, preference: Preference) {
        val intent = getIntent(activity, preference.key) ?: return
        if (intent.component?.packageName == activity.packageName) {
            preference.setOnPreferenceClickListener {
                activity.openPage(intent)
                true
            }
        } else {
            preference.intent = intent
        }
    }

    private fun getIntent(context: Context, key: String?): Intent? =
        when (key) {
            APP_DRAWER_FROM_HOME_SCREEN -> Intent(context, SettingsAppDrawer::class.java)
            HOME_SCREEN_FROM_APP_DRAWER -> Intent(context, SettingsHomescreen::class.java)
            WALLPAPER_STYLE_FROM_HOME_SCREEN ->
                WorkspaceLongPressOptions.getWallpaperPickerIntent(context)
            APP_LOCK_FROM_APP_DRAWER -> settingsIntent("android.settings.APP_LOCK_SETTINGS")
            NAVIGATION_MODE_FROM_DOCK,
            NAVIGATION_MODE_FROM_GESTURES ->
                settingsIntent("com.android.settings.NAVIGATION_MODE_SETTINGS")
            MULTI_WINDOW_FROM_DOCK,
            MULTI_WINDOW_FROM_RECENTS -> settingsIntent("android.settings.MULTI_WINDOW_SETTINGS")
            ASPECT_RATIO_FROM_RECENTS ->
                settingsIntent("android.settings.MANAGE_USER_ASPECT_RATIO_SETTINGS")
            SHADE_PANELS_FROM_GESTURES -> settingsIntent("com.android.settings.SHADE_SETTINGS")
            else -> null
        }

    private fun settingsIntent(action: String) = Intent(action).setPackage(SETTINGS_PACKAGE)

    // The conditions below are those of the entries in the Settings app.

    private fun isAppLockSupported(context: Context): Boolean {
        if (!android.security.Flags.appLockApis() || !android.security.Flags.appLockCore()) {
            return false
        }
        val manager = context.getSystemService(AppLockManager::class.java) ?: return false
        return manager.isAppLockSupportedForDevice() &&
            manager.isAppLockSupportedForUser(context.userId)
    }

    private fun isNavigationModeAvailable(context: Context): Boolean {
        if (
            !context.resources.getBoolean(
                AndroidInternalR.bool.config_swipe_up_gesture_setting_available
            )
        ) {
            return false
        }
        val recents =
            ComponentName.unflattenFromString(
                context.getString(AndroidInternalR.string.config_recentsComponentName)
            ) ?: return false
        return context.packageManager.resolveService(
            Intent("android.intent.action.QUICKSTEP_SERVICE").setPackage(recents.packageName),
            PackageManager.MATCH_SYSTEM_ONLY,
        ) != null
    }

    private fun isAspectRatioAvailable(context: Context): Boolean =
        context.resources.getBoolean(
            AndroidInternalR.bool.config_appCompatUserAppAspectRatioSettingsIsEnabled
        ) &&
            DeviceConfig.getBoolean(
                DeviceConfig.NAMESPACE_WINDOW_MANAGER,
                "enable_app_compat_aspect_ratio_user_settings",
                true,
            )

    private fun isDualShadeAvailable(context: Context): Boolean =
        SystemUiFlags.sceneContainer() &&
            SystemUiFlags.dualShade() &&
            context.resources.getBoolean(SettingsLibR.bool.config_useDualShadeSetting)
}
