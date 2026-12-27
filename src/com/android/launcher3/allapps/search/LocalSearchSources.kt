/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.search

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem
import com.android.launcher3.icons.cache.CacheLookupFlag.Companion.DEFAULT_LOOKUP_FLAG
import com.android.launcher3.model.HiddenApps
import com.android.launcher3.model.data.PackageItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.search.StringMatcherUtility
import com.android.launcher3.shortcuts.ShortcutRequest
import java.text.Collator
import java.util.Locale

/**
 * App shortcuts and system settings screens found by app list search. One instance lasts for one
 * search session. Its lists are loaded once and it is used on the model thread only.
 */
class LocalSearchSources
@VisibleForTesting
constructor(
    loadShortcuts: () -> List<Entry>,
    loadSettings: () -> List<Entry>,
    private val isHidden: (String, UserHandle) -> Boolean,
    private val isPaused: (UserHandle) -> Boolean,
) {

    /** Something that can be found. [item] is only built once it is shown. */
    class Entry(
        val title: String,
        val packageName: String,
        val user: UserHandle,
        buildItem: () -> WorkspaceItemInfo,
    ) {
        val item by lazy(buildItem)
    }

    private val shortcuts by lazy(loadShortcuts)
    private val settings by lazy(loadSettings)

    constructor(
        context: Context
    ) : this(
        { loadShortcuts(context) },
        { loadSettings(context) },
        HiddenApps.INSTANCE.get(context)::isHidden,
        context.getSystemService(UserManager::class.java)!!::isQuietModeEnabled,
    )

    /** Loads the lists, so that they are ready when the query is long enough. */
    fun preload() {
        shortcuts.size
        settings.size
    }

    /** Returns the titled groups to show below the apps matching [query]. */
    fun search(query: String): List<AdapterItem> {
        if (query.length < MIN_QUERY_LENGTH) return emptyList()
        val queryLower = query.lowercase(Locale.getDefault())
        val matcher = StringMatcherUtility.StringMatcher.getInstance()
        val result = ArrayList<AdapterItem>()

        fun addGroup(titleRes: Int, entries: List<Entry>) {
            val matches =
                entries
                    .asSequence()
                    .filter { StringMatcherUtility.matches(queryLower, it.title, matcher) }
                    // Checked for each query, as both can change during a search.
                    .filterNot { isHidden(it.packageName, it.user) || isPaused(it.user) }
                    .take(MAX_PER_GROUP)
                    .toList()
            if (matches.isEmpty()) return
            result.add(AdapterItem.asSearchSectionTitle(titleRes))
            matches.forEach { result.add(AdapterItem.asSearchRow(it.item)) }
        }

        addGroup(R.string.shortcuts_popup_menu_button, shortcuts)
        addGroup(R.string.search_section_settings, settings)
        return result
    }

    fun calculation(query: String): AdapterItem? =
        DrawerCalculator.evaluate(query, Locale.getDefault())?.let { answer ->
            AdapterItem(com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_CALCULATION).apply {
                expression = query
                calculation = answer
            }
        }

    companion object {
        @JvmStatic
        fun copyResult(context: Context, answer: String) {
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText("", answer))
        }

        private const val TAG = "LocalSearchSources"
        private const val MIN_QUERY_LENGTH = 2
        private const val MAX_PER_GROUP = 4

        /** Public settings screens, the more common first. */
        private val SETTINGS_ACTIONS =
            listOf(
                Settings.ACTION_SETTINGS,
                Settings.ACTION_WIFI_SETTINGS,
                Settings.ACTION_BLUETOOTH_SETTINGS,
                Settings.ACTION_WIRELESS_SETTINGS,
                Settings.ACTION_AIRPLANE_MODE_SETTINGS,
                Settings.ACTION_DATA_USAGE_SETTINGS,
                Settings.ACTION_DATA_ROAMING_SETTINGS,
                Settings.ACTION_NETWORK_OPERATOR_SETTINGS,
                Settings.ACTION_APN_SETTINGS,
                Settings.ACTION_VPN_SETTINGS,
                Settings.ACTION_NFC_SETTINGS,
                Settings.ACTION_CAST_SETTINGS,
                Settings.ACTION_DISPLAY_SETTINGS,
                Settings.ACTION_NIGHT_DISPLAY_SETTINGS,
                Settings.ACTION_DREAM_SETTINGS,
                Settings.ACTION_SOUND_SETTINGS,
                Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS,
                Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS,
                Settings.ACTION_APPLICATION_SETTINGS,
                Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
                Settings.ACTION_HOME_SETTINGS,
                Settings.ACTION_BATTERY_SAVER_SETTINGS,
                Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
                Settings.ACTION_SECURITY_SETTINGS,
                Settings.ACTION_PRIVACY_SETTINGS,
                Settings.ACTION_LOCATION_SOURCE_SETTINGS,
                Settings.ACTION_SYNC_SETTINGS,
                Settings.ACTION_ACCESSIBILITY_SETTINGS,
                Settings.ACTION_CAPTIONING_SETTINGS,
                Settings.ACTION_DATE_SETTINGS,
                Settings.ACTION_LOCALE_SETTINGS,
                Settings.ACTION_INPUT_METHOD_SETTINGS,
                Settings.ACTION_HARD_KEYBOARD_SETTINGS,
                Settings.ACTION_PRINT_SETTINGS,
                Settings.ACTION_SEARCH_SETTINGS,
                Settings.ACTION_DEVICE_INFO_SETTINGS,
            )

        /** Enabled shortcuts of all profiles, by title. */
        private fun loadShortcuts(context: Context): List<Entry> {
            val start = SystemClock.elapsedRealtime()
            val iconCache = LauncherAppState.getInstance(context).iconCache
            val shortcuts =
                UserCache.INSTANCE.get(context).userProfiles.flatMap { user ->
                    ShortcutRequest(context, user).query(ShortcutRequest.ALL)
                }
            val entries =
                shortcuts
                    .filter { it.isEnabled }
                    .mapNotNull { shortcut ->
                        val title = Utilities.trim(shortcut.shortLabel)
                        if (title.isEmpty()) return@mapNotNull null
                        Entry(title, shortcut.getPackage(), shortcut.userHandle) {
                            WorkspaceItemInfo(shortcut, context).also {
                                it.container = Favorites.CONTAINER_ALL_APPS
                                // Kept when the shortcut has no icon of its own.
                                it.bitmap = iconCache.getDefaultIcon(shortcut.userHandle)
                                iconCache.getShortcutIcon(it, shortcut)
                            }
                        }
                    }
                    .sortedWith(compareBy(Collator.getInstance()) { it.title })
            Log.d(
                TAG,
                "Loaded ${entries.size} shortcuts of " +
                    "${entries.distinctBy { it.packageName to it.user }.size} apps in " +
                    "${SystemClock.elapsedRealtime() - start} ms",
            )
            return entries
        }

        /** The listed screens that the system settings app has, titled by their own labels. */
        private fun loadSettings(context: Context): List<Entry> {
            val packageManager = context.packageManager
            val settingsPackage =
                packageManager
                    .resolveActivity(
                        Intent(Settings.ACTION_SETTINGS),
                        PackageManager.MATCH_SYSTEM_ONLY,
                    )
                    ?.activityInfo
                    ?.packageName
            if (settingsPackage == null) {
                Log.w(TAG, "No system settings app, settings are not searched")
                return emptyList()
            }
            val user = Process.myUserHandle()
            val icon by lazy {
                val app = PackageItemInfo(settingsPackage, user)
                LauncherAppState.getInstance(context)
                    .iconCache
                    .getTitleAndIconForApp(app, DEFAULT_LOOKUP_FLAG.withThemeIcon())
                app.bitmap
            }
            /** Bluetooth is on the screen for connected devices, which is not named after it. */
            fun otherTitle(action: String): CharSequence? {
                if (action != Settings.ACTION_BLUETOOTH_SETTINGS) return null
                val name = "$settingsPackage:string/bluetooth_settings_title"
                return runCatching {
                        val resources = packageManager.getResourcesForApplication(settingsPackage)
                        resources.getText(resources.getIdentifier(name, null, null))
                    }
                    .getOrNull()
            }
            return SETTINGS_ACTIONS.flatMap { action ->
                    val activity =
                        packageManager
                            .resolveActivity(Intent(action), PackageManager.MATCH_DEFAULT_ONLY)
                            ?.activityInfo
                    if (
                        activity == null ||
                            activity.packageName != settingsPackage ||
                            !activity.exported ||
                            // It would only be named after the app.
                            (activity.labelRes == 0 && activity.nonLocalizedLabel == null)
                    ) {
                        return@flatMap emptyList()
                    }
                    val titles = listOf(activity.loadLabel(packageManager), otherTitle(action))
                    titles
                        .map(Utilities::trim)
                        .filter { it.isNotEmpty() }
                        .map { title ->
                            Entry(title, settingsPackage, user) {
                                WorkspaceItemInfo().also {
                                    it.title = title
                                    it.contentDescription = title
                                    val screen = ComponentName(activity.packageName, activity.name)
                                    it.intent = Intent(action).setComponent(screen)
                                    it.container = Favorites.CONTAINER_ALL_APPS
                                    it.bitmap = icon
                                }
                            }
                        }
                }
                // Several actions can lead to one screen.
                .distinctBy { it.title }
        }
    }
}
