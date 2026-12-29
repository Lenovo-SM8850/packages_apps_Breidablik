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
import android.content.pm.ShortcutInfo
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
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_DISABLED_SUSPENDED
import com.android.launcher3.model.data.PackageItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.popup.PopupPopulator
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
    /** Published shortcuts of one app, in the order of the app menu. */
    private val appShortcutsOf: (ComponentName, UserHandle) -> List<Entry>,
) {

    /** Something that can be found. [item] is only built once it is shown. */
    class Entry(
        val title: String,
        val packageName: String,
        val user: UserHandle,
        /** Of an app shortcut, null for anything else. */
        val shortcutId: String? = null,
        buildItem: () -> WorkspaceItemInfo,
    ) {
        val item by lazy(buildItem)
    }

    private val shortcuts by lazy(loadShortcuts)
    private val settings by lazy(loadSettings)
    private val appShortcuts = HashMap<Pair<ComponentName, UserHandle>, List<Entry>>()

    constructor(
        context: Context
    ) : this(
        { loadShortcuts(context) },
        { loadSettings(context) },
        HiddenApps.INSTANCE.get(context)::isHidden,
        context.getSystemService(UserManager::class.java)!!::isQuietModeEnabled,
        { app, user -> loadAppShortcuts(context, app, user) },
    )

    /** Loads the lists, so that they are ready when the query is long enough. */
    fun preload() {
        shortcuts.size
        settings.size
    }

    /**
     * Returns what to show below [apps], the app results for [query]: the shortcuts of the app that
     * [query] names, then the titled groups.
     */
    fun search(query: String, apps: List<AdapterItem> = emptyList()): List<AdapterItem> {
        val result = ArrayList<AdapterItem>()
        val named =
            namedApp(query, apps)
                ?.let { app ->
                    val component = app.componentName ?: return@let null
                    appShortcuts.getOrPut(component to app.user) {
                        appShortcutsOf(component, app.user)
                    }
                }
                .orEmpty()
                .take(MAX_APP_SHORTCUTS)
        named.forEach { result.add(AdapterItem.asSearchRow(it.item)) }
        if (query.length < MIN_QUERY_LENGTH) return result
        val queryLower = query.lowercase(Locale.getDefault())
        val matcher = StringMatcherUtility.StringMatcher.getInstance()

        fun isShown(entry: Entry) =
            entry.shortcutId != null &&
                named.any {
                    it.shortcutId == entry.shortcutId &&
                        it.packageName == entry.packageName &&
                        it.user == entry.user
                }

        fun addGroup(titleRes: Int, entries: List<Entry>) {
            val matches =
                entries
                    .asSequence()
                    .filter { StringMatcherUtility.matches(queryLower, it.title, matcher) }
                    // Checked for each query, as both can change during a search.
                    .filterNot { isHidden(it.packageName, it.user) || isPaused(it.user) }
                    .filterNot(::isShown)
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

    /** The only app titled exactly [query], unless its shortcuts must not be offered. */
    private fun namedApp(query: String, apps: List<AdapterItem>): AppInfo? {
        // Compared as the app results are.
        val queryLower = query.lowercase(Locale.ROOT)
        return apps
            .mapNotNull { it.itemInfo }
            .filter { it.title.toString().lowercase(Locale.ROOT) == queryLower }
            .singleOrNull()
            ?.takeUnless {
                // The button that installs private apps has no component.
                val component = it.componentName ?: return@takeUnless true
                isHidden(component.packageName, it.user) ||
                    isPaused(it.user) ||
                    it.isAppLockEnabled ||
                    it.runtimeStatusFlags and FLAG_DISABLED_SUSPENDED != 0
            }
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
        private const val MAX_APP_SHORTCUTS = 3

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

        private fun shortcutEntry(context: Context, shortcut: ShortcutInfo): Entry? {
            val title = Utilities.trim(shortcut.shortLabel)
            if (title.isEmpty()) return null
            return Entry(title, shortcut.getPackage(), shortcut.userHandle, shortcut.id) {
                WorkspaceItemInfo(shortcut, context).also {
                    val iconCache = LauncherAppState.getInstance(context).iconCache
                    it.container = Favorites.CONTAINER_ALL_APPS
                    // Kept when the shortcut has no icon of its own.
                    it.bitmap = iconCache.getDefaultIcon(shortcut.userHandle)
                    iconCache.getShortcutIcon(it, shortcut)
                }
            }
        }

        private fun loadAppShortcuts(
            context: Context,
            app: ComponentName,
            user: UserHandle,
        ): List<Entry> {
            val published =
                ShortcutRequest(context, user)
                    .withContainer(app)
                    .query(ShortcutRequest.PUBLISHED)
                    .filter { it.isEnabled }
            return PopupPopulator.sortAndFilterShortcuts(published).mapNotNull {
                shortcutEntry(context, it)
            }
        }

        /** Enabled shortcuts of all profiles, by title. */
        private fun loadShortcuts(context: Context): List<Entry> {
            val start = SystemClock.elapsedRealtime()
            val shortcuts =
                UserCache.INSTANCE.get(context).userProfiles.flatMap { user ->
                    ShortcutRequest(context, user).query(ShortcutRequest.ALL)
                }
            val entries =
                shortcuts
                    .filter { it.isEnabled }
                    .mapNotNull { shortcutEntry(context, it) }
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
