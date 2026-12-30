/*
 * Copyright (C) 2023 The Android Open Source Project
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
package com.android.launcher3

import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.content.SharedPreferences
import android.os.UserManager
import androidx.annotation.VisibleForTesting
import com.android.launcher3.GridType.Companion.GRID_TYPE_ANY
import com.android.launcher3.InvariantDeviceProfile.GRID_NAME_PREFS_KEY
import com.android.launcher3.InvariantDeviceProfile.NON_FIXED_LANDSCAPE_GRID_NAME_PREFS_KEY
import com.android.launcher3.LauncherFiles.DEVICE_PREFERENCES_KEY
import com.android.launcher3.LauncherFiles.SHARED_PREFERENCES_KEY
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.model.DeviceGridState
import com.android.launcher3.pm.InstallSessionHelper
import com.android.launcher3.popup.ui.ExpandedSection
import com.android.launcher3.provider.RestoreDbTask
import com.android.launcher3.provider.RestoreDbTask.Companion.FIRST_LOAD_AFTER_RESTORE_KEY
import com.android.launcher3.settings.SettingsActivity
import com.android.launcher3.util.DaggerSingletonObject
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import org.lineageos.internal.util.DeviceKeysConstants.Action

/**
 * Manages Launcher [SharedPreferences] through [Item] instances.
 *
 * TODO(b/262721340): Replace all direct SharedPreference refs with LauncherPrefs / Item methods.
 */
@LauncherAppSingleton
open class LauncherPrefs
@Inject
constructor(@ApplicationContext private val encryptedContext: Context) {

    private val deviceProtectedSharedPrefs: SharedPreferences by lazy {
        encryptedContext
            .createDeviceProtectedStorageContext()
            .getSharedPreferences(BOOT_AWARE_PREFS_KEY, MODE_PRIVATE)
    }

    protected open fun getSharedPrefs(item: Item): SharedPreferences =
        item.run {
            if (encryptionType == EncryptionType.DEVICE_PROTECTED) {
                deviceProtectedSharedPrefs
            } else {
                val um = encryptedContext.getSystemService(UserManager::class.java)
                val isUnlocked = um?.isUserUnlocked == true

                val ctx = if (isUnlocked) {
                    encryptedContext
                } else {
                    encryptedContext.createDeviceProtectedStorageContext()
                }

                ctx.getSharedPreferences(sharedPrefFile, MODE_PRIVATE)
            }
        }

    @Deprecated("Don't use shared preferences directly. Use other LauncherPref methods.")
    val backedUpPrefs: SharedPreferences
        get() = getSharedPrefs(GRID_NAME)

    @Deprecated("Don't use shared preferences directly. Use other LauncherPref methods.")
    val devicePrefs: SharedPreferences
        get() = getSharedPrefs(IS_FIRST_LOAD_AFTER_RESTORE)

    /** Returns the value with type [T] for [item]. */
    fun <T> get(item: ContextualItem<T>): T =
        getInner(item, item.defaultValueFromContext(encryptedContext))

    /** Returns the value with type [T] for [item]. */
    fun <T> get(item: ConstantItem<T>): T = getInner(item, item.defaultValue)

    /**
     * Retrieves the value for an [Item] from [SharedPreferences]. It handles method typing via the
     * default value type, and will throw an error if the type of the item provided is not a
     * `String`, `Boolean`, `Float`, `Int`, `Long`, or `Set<String>`.
     */
    @Suppress("IMPLICIT_CAST_TO_ANY", "UNCHECKED_CAST")
    private fun <T> getInner(item: Item, default: T): T {
        val sp = getSharedPrefs(item)
        return when {
            item.type == String::class.java -> sp.getString(item.sharedPrefKey, default as? String)
            item.type == Boolean::class.java || item.type == java.lang.Boolean::class.java ->
                sp.getBoolean(item.sharedPrefKey, default as Boolean)
            item.type == Int::class.java || item.type == java.lang.Integer::class.java ->
                sp.getInt(item.sharedPrefKey, default as Int)
            item.type == Float::class.java || item.type == java.lang.Float::class.java ->
                sp.getFloat(item.sharedPrefKey, default as Float)
            item.type == Long::class.java || item.type == java.lang.Long::class.java ->
                sp.getLong(item.sharedPrefKey, default as Long)
            Set::class.java.isAssignableFrom(item.type) ->
                sp.getStringSet(item.sharedPrefKey, default as? Set<String>)
            item.type.isEnum -> {
                val name = sp.getString(item.sharedPrefKey, (default as Enum<*>).name)
                item.type.enumConstants?.find { (it as Enum<*>).name == name } ?: default
            }
            else ->
                throw IllegalArgumentException(
                    "item type: ${item.type}" + " is not compatible with sharedPref methods"
                )
        }
            as T
    }

    /**
     * Stores each of the values provided in `SharedPreferences` according to the configuration
     * contained within the associated items provided. Internally, it uses apply, so the caller
     * cannot assume that the values that have been put are immediately available for use.
     *
     * The forEach loop is necessary here since there is 1 `SharedPreference.Editor` returned from
     * prepareToPutValue(itemsToValues) for every distinct `SharedPreferences` file present in the
     * provided item configurations.
     */
    fun put(vararg itemsToValues: Pair<Item, Any>): Unit =
        prepareToPutValues(itemsToValues).forEach { it.apply() }

    /** See referenced `put` method above. */
    fun <T : Any> put(item: Item, value: T): Unit = put(item.to(value))

    /**
     * Synchronously stores all the values provided according to their associated Item
     * configuration.
     */
    fun putSync(vararg itemsToValues: Pair<Item, Any>): Unit =
        prepareToPutValues(itemsToValues).forEach { it.commit() }

    /**
     * Updates the values stored in `SharedPreferences` for each corresponding Item-value pair. If
     * the item is boot aware, this method updates both the boot aware and the encrypted files. This
     * is done because: 1) It allows for easy roll-back if the data is already in encrypted prefs
     * and we need to turn off the boot aware data feature & 2) It simplifies Backup/Restore, which
     * already points to encrypted storage.
     *
     * Returns a list of editors with all transactions added so that the caller can determine to use
     * .apply() or .commit()
     */
    private fun prepareToPutValues(
        updates: Array<out Pair<Item, Any>>
    ): List<SharedPreferences.Editor> {
        val updatesPerPrefFile = updates.groupBy { getSharedPrefs(it.first) }.toMap()

        return updatesPerPrefFile.map { (sharedPref, itemList) ->
            sharedPref.edit().apply { itemList.forEach { (item, value) -> putValue(item, value) } }
        }
    }

    /**
     * Handles adding values to `SharedPreferences` regardless of type. This method is especially
     * helpful for updating `SharedPreferences` values for `List<<Item>Any>` that have multiple
     * types of Item values.
     */
    @Suppress("UNCHECKED_CAST")
    internal fun SharedPreferences.Editor.putValue(
        item: Item,
        value: Any?,
    ): SharedPreferences.Editor =
        when {
            item.type == String::class.java -> putString(item.sharedPrefKey, value as? String)
            item.type == Boolean::class.java || item.type == java.lang.Boolean::class.java ->
                putBoolean(item.sharedPrefKey, value as Boolean)
            item.type == Int::class.java || item.type == java.lang.Integer::class.java ->
                putInt(item.sharedPrefKey, value as Int)
            item.type == Float::class.java || item.type == java.lang.Float::class.java ->
                putFloat(item.sharedPrefKey, value as Float)
            item.type == Long::class.java || item.type == java.lang.Long::class.java ->
                putLong(item.sharedPrefKey, value as Long)
            Set::class.java.isAssignableFrom(item.type) ->
                putStringSet(item.sharedPrefKey, value as? Set<String>)
            item.type.isEnum -> putString(item.sharedPrefKey, (value as Enum<*>).name)
            else ->
                throw IllegalArgumentException(
                    "item type: ${item.type} is not compatible with sharedPref methods"
                )
        }

    /**
     * After calling this method, the listener will be notified of any future updates to the
     * `SharedPreferences` files associated with the provided list of items. The listener will need
     * to filter update notifications so they don't activate for non-relevant updates.
     */
    fun addListener(listener: LauncherPrefChangeListener, vararg items: Item) {
        items
            .map { getSharedPrefs(it) }
            .distinct()
            .forEach { it.registerOnSharedPreferenceChangeListener(listener) }
    }

    /**
     * Stops the listener from getting notified of any more updates to any of the
     * `SharedPreferences` files associated with any of the provided list of [Item].
     */
    fun removeListener(listener: LauncherPrefChangeListener, vararg items: Item) {
        // If a listener is not registered to a SharedPreference, unregistering it does nothing
        items
            .map { getSharedPrefs(it) }
            .distinct()
            .forEach { it.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    /**
     * Checks if all the provided [Item] have values stored in their corresponding
     * `SharedPreferences` files.
     */
    fun has(vararg items: Item): Boolean {
        items
            .groupBy { getSharedPrefs(it) }
            .forEach { (prefs, itemsSublist) ->
                if (!itemsSublist.none { !prefs.contains(it.sharedPrefKey) }) return false
            }
        return true
    }

    /**
     * Asynchronously removes the [Item]'s value from its corresponding `SharedPreferences` file.
     */
    fun remove(vararg items: Item) = prepareToRemove(items).forEach { it.apply() }

    /** Synchronously removes the [Item]'s value from its corresponding `SharedPreferences` file. */
    fun removeSync(vararg items: Item) = prepareToRemove(items).forEach { it.commit() }

    /**
     * Removes the key value pairs stored in `SharedPreferences` for each corresponding Item. If the
     * item is boot aware, this method removes the data from both the boot aware and encrypted
     * files.
     *
     * @return a list of editors with all transactions added so that the caller can determine to use
     *   .apply() or .commit()
     */
    private fun prepareToRemove(items: Array<out Item>): List<SharedPreferences.Editor> {
        val itemsPerFile = items.groupBy { getSharedPrefs(it) }.toMap()

        return itemsPerFile.map { (prefs, items) ->
            prefs.edit().also { editor ->
                items.forEach { item -> editor.remove(item.sharedPrefKey) }
            }
        }
    }

    companion object {
        @VisibleForTesting const val BOOT_AWARE_PREFS_KEY = "boot_aware_prefs"

        const val COMPOSITION_TRACING_PREF_KEY = "pref_enableCompositionTracing"

        @JvmField val INSTANCE = DaggerSingletonObject(LauncherAppComponent::getLauncherPrefs)

        @JvmStatic fun get(context: Context): LauncherPrefs = INSTANCE.get(context)

        const val TASKBAR_PINNING_KEY = "TASKBAR_PINNING_KEY"
        const val TASKBAR_PINNING_DESKTOP_MODE_KEY = "TASKBAR_PINNING_DESKTOP_MODE_KEY"

        @JvmField val WORKSPACE_LOCK = backedUpItem("pref_workspace_lock", false)
        @JvmField val LOOP_PAGES = backedUpItem("pref_loop_pages", false)
        @JvmField val WIDGET_STACKS = backedUpItem("pref_widget_stacks", false)
        @JvmField val FOLDER_POPUP = backedUpItem("pref_folder_popup", false)
        /** Columns and rows of open folders, "default" for those of the grid. */
        @JvmField val FOLDER_SIZE = backedUpItem("pref_folder_size", "default")
        /** Values of the setting for how a folder shows the notifications of its apps. */
        const val FOLDER_BADGE_NONE = "none"
        const val FOLDER_BADGE_NUMBER = "number"
        const val FOLDER_BADGE_NAME_DOT = "name_dot"
        @JvmField
        val FOLDER_BADGE_STYLE = backedUpItem("pref_folder_badge_style", FOLDER_BADGE_NUMBER)
        @JvmField val FILL_EMPTY_CELLS = backedUpItem("pref_fill_empty_cells", false)
        @JvmField val HOTSEAT_ICONS = backedUpItem("pref_hotseat_icons", "0")
        @JvmField
        val DOCK_ALL_APPS_BUTTON = backedUpItem("pref_dock_all_apps_button", false)
        /** Home screen grid size, 0 to follow the grid chosen in Wallpaper & style. */
        @JvmField val GRID_COLUMNS = backedUpItem("pref_grid_columns", 0)
        @JvmField val GRID_ROWS = backedUpItem("pref_grid_rows", 0)
        /** Values of the setting for the rotation of the home screen on tablets. */
        const val HOME_ROTATION_SYSTEM = "system"
        const val HOME_ROTATION_PORTRAIT = "portrait"
        const val HOME_ROTATION_LANDSCAPE = "landscape"
        @JvmField val HOME_ROTATION = backedUpItem("pref_home_rotation", HOME_ROTATION_SYSTEM)
        @JvmField val PENDING_WIDGET_ID = nonRestorableItem("pending_replace_widget_id", -1)
        @JvmField val HOME_PAGES = backedUpItem("pref_home_pages", "")
        @JvmField
        val TASKBAR_SHOW_RECENTS = backedUpItem("pref_taskbar_show_recents", true)
        @JvmField val TASKBAR_START_ALIGN = backedUpItem("pref_taskbar_start_align", false)
        @JvmField val AUTO_LAYOUT_BACKUP = backedUpItem("pref_auto_layout_backup", "off")
        @JvmField val LAST_LAYOUT_BACKUP = nonRestorableItem("last_layout_backup", 0L)
        @JvmField val ENABLE_MINUS_ONE = backedUpItem("pref_enable_minus_one", true)
        @JvmField val AUTO_HIDE_DOTS = backedUpItem("pref_auto_hide_dots", true)
        @JvmField val NOTIFICATION_BADGE_COUNTS =
            backedUpItem("pref_notification_badge_counts", true)
        @JvmField val DOCK_AI_MUSIC_SEARCH = backedUpItem("pref_dock_ai_music_search", false)
        @JvmField val QSB_OUTER_OPACITY = backedUpItem("pref_qsb_outer_opacity", 70)
        @JvmField val DRAWER_SEARCH = backedUpItem("pref_drawer_search", true)
        @JvmField val FONT_SIZE = backedUpItem("pref_custom_font_size", 100)
        @JvmField val ICON_SIZE = backedUpItem("pref_custom_icon_size", 100)
        @JvmField val RECENTS_CHIPS = backedUpItem("pref_recents_chips", true)
        @JvmField val RECENTS_CLEAR_ALL = backedUpItem("pref_recents_clear_all", true)
        @JvmField val RECENTS_LENS = backedUpItem("pref_recents_lens", false)
        @JvmField val RECENTS_SELECT = backedUpItem("pref_recents_select", false)
        @JvmField val RECENTS_MEMINFO = backedUpItem("pref_recents_meminfo", false)
        @JvmField val RECENTS_STYLE_LARGE = backedUpItem("pref_recents_style_large", "default")
        @JvmField val RECENTS_STYLE = backedUpItem("pref_recents_style", "default")
        @JvmField val RECENTS_SCREENSHOT = backedUpItem("pref_recents_screenshot", true)
        @JvmField val RECENTS_SPLIT_SCREEN = backedUpItem("pref_recents_split_screen", false)
        @JvmField val RECENTS_ADD_DESK = backedUpItem("pref_recents_add_desk", false)
        /** Replaced by [SWIPE_DOWN_ACTION]. Still in older backups, see GestureActions. */
        @JvmField
        val HOMESCREEN_SWIPE_DOWN_GESTURES = backedUpItem("pref_homescreen_swipe_down_gestures", "0")

        /** The value of an [Action], as for [TWO_FINGER_DOUBLE_TAP_ACTION]. */
        @JvmField
        val SWIPE_DOWN_ACTION =
            backedUpItem("pref_swipe_down_action", Action.NOTIFICATIONS.value.toString())
        @JvmField
        val TWO_FINGER_DOUBLE_TAP_ACTION =
            backedUpItem("pref_two_finger_double_tap_action", Action.NOTHING.value.toString())
        @JvmField val SWIPE_DOWN_SIDE = backedUpItem("pref_swipe_down_side", "0")
        /** What pressing Home on the main page does. */
        @JvmField
        val HOME_BUTTON_ACTION =
            backedUpItem("pref_home_button_action", Action.NOTHING.value.toString())

        /** What the gesture opens if its action is to open an app, see GestureApp. */
        @JvmField val SWIPE_DOWN_APP = backedUpItem("pref_homescreen_swipe_down_app", "")
        @JvmField
        val TWO_FINGER_DOUBLE_TAP_APP = backedUpItem("pref_two_finger_double_tap_app", "")
        @JvmField val HOME_BUTTON_APP = backedUpItem("pref_home_button_app", "")

        @JvmField val RECENTS_SHAKE_CLEAR_ALL = backedUpItem("pref_recents_shake_clear_all", false)
        @JvmField val SHORT_PARALLAX = backedUpItem("pref_short_parallax", false)
        @JvmField val SHOW_HOTSEAT_BG = backedUpItem("pref_show_hotseat_bg", false)
        @JvmField val DOCK_BG_OPACITY = backedUpItem("pref_dock_bg_opacity", 100)
        @JvmField val SHOW_STATUS_BAR = backedUpItem("pref_show_statusbar", true)
        @JvmField val SINGLE_PAGE_CENTER = backedUpItem("pref_single_page_center", false)
        @JvmField val WALLPAPER_SCROLLING = backedUpItem("pref_allow_wallpaper_scrolling", true)
        @JvmField val DRAWER_OPEN_KEYBOARD = backedUpItem("pref_drawer_open_keyboard", false)
        @JvmField val BLUR_DEPTH = backedUpItem("pref_blur_depth", 34)
        @JvmField val APP_DRAWER_OPACITY = backedUpItem("pref_app_drawer_opacity", 80)
        /** Values of the setting for the background color of the app drawer. */
        const val DRAWER_BACKGROUND_DEFAULT = "default"
        const val DRAWER_BACKGROUND_WALLPAPER = "wallpaper"
        const val DRAWER_BACKGROUND_CUSTOM = "custom"
        /** Not stored until it is chosen, see AppDrawerStyle.getBackgroundMode. */
        @JvmField
        val APP_DRAWER_BACKGROUND =
            backedUpItem("pref_app_drawer_background", DRAWER_BACKGROUND_DEFAULT)
        /** The former switch for custom colors. */
        @JvmField val APP_DRAWER_CUSTOM_COLOR_ENABLED =
            backedUpItem("pref_app_drawer_custom_color_enabled", false)
        @JvmField val APP_DRAWER_CUSTOM_COLOR_LIGHT =
            backedUpItem("pref_app_drawer_custom_color_light", -1) // #FFFFFFFF
        @JvmField val APP_DRAWER_CUSTOM_COLOR_DARK =
            backedUpItem("pref_app_drawer_custom_color_dark", -16777216) // #FF000000
        @JvmField val RECENTS_OPACITY = backedUpItem("pref_recents_opacity", 40)
        @JvmField
        val PROMISE_ICON_IDS = nonRestorableItem(InstallSessionHelper.PROMISE_ICON_IDS, "")
        @JvmField val WORK_EDU_STEP = backedUpItem("showed_work_profile_edu", 0)
        @JvmField
        val WORKSPACE_SIZE =
            backedUpItem(DeviceGridState.KEY_WORKSPACE_SIZE, "", EncryptionType.ENCRYPTED)
        @JvmField
        val HOTSEAT_COUNT =
            backedUpItem(DeviceGridState.KEY_HOTSEAT_COUNT, -1, EncryptionType.ENCRYPTED)
        /** Values of the settings for the color of icons and labels. */
        const val CONTENT_COLOR_AUTO = "auto"
        const val CONTENT_COLOR_DARK = "dark"
        const val CONTENT_COLOR_LIGHT = "light"
        @JvmField
        val STATUS_BAR_ICON_COLOR =
            backedUpItem("pref_status_bar_icon_color", CONTENT_COLOR_AUTO)
        @JvmField
        val ALL_APPS_LABEL_COLOR = backedUpItem("pref_all_apps_label_color", CONTENT_COLOR_AUTO)
        @JvmField val APP_DRAWER_SORT_MODE = backedUpItem("pref_app_drawer_sorting_mode", "alphabetical")
        @JvmField val APP_DRAWER_STYLE = backedUpItem("pref_app_drawer_style", "normal")
        /** Columns and rows of the app drawer, 0 for those of the grid. */
        @JvmField val DRAWER_COLUMNS = backedUpItem("pref_drawer_columns", 0)
        @JvmField val DRAWER_ROWS = backedUpItem("pref_drawer_rows", 0)
        /** Whether the app drawer has the columns and rows of the home screen instead. */
        @JvmField
        val DRAWER_GRID_FOLLOWS_HOME = backedUpItem("pref_drawer_grid_follows_home", true)
        @JvmField val DRAWER_FOLDERS = backedUpItem("pref_drawer_folders", "")
        @JvmField
        val DRAWER_CATEGORY_FOLDERS = backedUpItem("pref_drawer_category_folders", false)
        @JvmField val SHOW_NEW_APPS_FIRST = backedUpItem("pref_show_new_apps_first", true)
        @JvmField val OPENED_NEW_APPS = nonRestorableItem("opened_new_apps", emptySet<String>())
        @JvmField
        val UNREADABLE_DRAWER_FOLDERS =
            nonRestorableItem("pref_unreadable_drawer_folders", "")
        @JvmField
        val TASKBAR_PINNING =
            backedUpItem(TASKBAR_PINNING_KEY, false, EncryptionType.DEVICE_PROTECTED)
        @JvmField
        val TASKBAR_PINNING_IN_DESKTOP_MODE =
            backedUpItem(TASKBAR_PINNING_DESKTOP_MODE_KEY, true, EncryptionType.DEVICE_PROTECTED)

        @JvmField
        val DEVICE_TYPE =
            backedUpItem(
                DeviceGridState.KEY_DEVICE_TYPE,
                InvariantDeviceProfile.TYPE_PHONE,
                EncryptionType.ENCRYPTED,
            )
        @JvmField
        val DB_FILE = backedUpItem(DeviceGridState.KEY_DB_FILE, "", EncryptionType.ENCRYPTED)
        @JvmField
        val GRID_TYPE =
            backedUpItem(DeviceGridState.KEY_GRID_TYPE, GRID_TYPE_ANY, EncryptionType.ENCRYPTED)
        @JvmField
        val RESTORE_DEVICE =
            backedUpItem(
                RestoreDbTask.RESTORED_DEVICE_TYPE,
                InvariantDeviceProfile.TYPE_PHONE,
                EncryptionType.ENCRYPTED,
            )
        @JvmField
        val NO_DB_FILES_RESTORED =
            nonRestorableItem("no_db_files_restored", false, EncryptionType.DEVICE_PROTECTED)
        @JvmField
        val IS_FIRST_LOAD_AFTER_RESTORE =
            nonRestorableItem(FIRST_LOAD_AFTER_RESTORE_KEY, false, EncryptionType.ENCRYPTED)
        @JvmField val APP_WIDGET_IDS = backedUpItem(RestoreDbTask.APPWIDGET_IDS, "")
        @JvmField val OLD_APP_WIDGET_IDS = backedUpItem(RestoreDbTask.APPWIDGET_OLD_IDS, "")

        @JvmField
        val GRID_NAME =
            ConstantItem(
                GRID_NAME_PREFS_KEY,
                isBackedUp = true,
                defaultValue = null,
                encryptionType = EncryptionType.ENCRYPTED,
                type = String::class.java,
            )

        @JvmField val ENABLE_COMPOSITION_TRACING = backedUpItem(COMPOSITION_TRACING_PREF_KEY, false)

        @JvmField
        val FIXED_LANDSCAPE_MODE = backedUpItem(SettingsActivity.FIXED_LANDSCAPE_MODE, false)

        const val WORKSPACE_FREE_MODE_KEY: String = "pref_workspace_free_mode"

        @JvmField
        val WORKSPACE_FREE_MODE = backedUpItem(WORKSPACE_FREE_MODE_KEY, false)

        @JvmField
        val SMARTSPACER_ENABLED =
            backedUpItem(SettingsActivity.SMARTSPACER_PREFERENCE_KEY, false)

        @JvmField
        val SHOW_AT_A_GLANCE =
            backedUpItem(SettingsActivity.SHOW_AT_A_GLANCE_PREFERENCE_KEY, true)

        @JvmField
        val SHOW_SEARCH_BAR =
            backedUpItem(SettingsActivity.SHOW_SEARCH_BAR_PREFERENCE_KEY, true)
        /** Whether the search bar is above the dock in landscape too, and not beside the icons. */
        @JvmField
        val SEARCH_BAR_ABOVE_DOCK = backedUpItem("pref_search_bar_above_dock", false)

        @JvmField
        val WORKSPACE_ITEMS_LABEL_HIDDEN = backedUpItem("pref_workspace_items_label_hidden", false)

        @JvmField val SHOW_ALL_APPS_ITEM_LABELS = backedUpItem("pref_drawer_show_labels", true)

        @JvmField
        val EXPANDED_POPUP_MENU_SECTION =
            backedUpItem("pref_expanded_popup_menu", ExpandedSection.SYSTEM)

        @JvmField
        val NON_FIXED_LANDSCAPE_GRID_NAME =
            ConstantItem(
                NON_FIXED_LANDSCAPE_GRID_NAME_PREFS_KEY,
                isBackedUp = true,
                defaultValue = null,
                encryptionType = EncryptionType.ENCRYPTED,
                type = String::class.java,
            )

        // Preferences for widget configurations
        @JvmField
        val RECONFIGURABLE_WIDGET_EDUCATION_TIP_SEEN =
            backedUpItem("launcher.reconfigurable_widget_education_tip_seen", false)

        // Preferences for Launcher statistics
        /* Format: a string converted from List<Long>. Sorted descendingly (latest to earliest). */
        @JvmField
        val ALL_APPS_TIP_SHOWN_TIMESTAMPS =
            backedUpItem("launcher.all_apps_tip_shown_timestamps", "")

        @JvmField val ALL_APPS_OPEN_UP_COUNT = backedUpItem("launcher.all_apps_open_up_count", 0)

        @JvmField val INITIAL_TIMESTAMP = backedUpItem("launcher.initial_timestamp", 0L)

        @JvmField val SELECT_TIP_SEEN = backedUpItem("launcher.select_tip_seen", false)

        @JvmStatic
        fun <T> backedUpItem(
            sharedPrefKey: String,
            defaultValue: T,
            encryptionType: EncryptionType = EncryptionType.ENCRYPTED,
        ): ConstantItem<T> =
            ConstantItem(sharedPrefKey, isBackedUp = true, defaultValue, encryptionType)

        @JvmStatic
        fun <T> backedUpItem(
            sharedPrefKey: String,
            type: Class<out T>,
            encryptionType: EncryptionType = EncryptionType.ENCRYPTED,
            defaultValueFromContext: (c: Context) -> T,
        ): ContextualItem<T> =
            ContextualItem(
                sharedPrefKey,
                isBackedUp = true,
                defaultValueFromContext,
                encryptionType,
                type,
            )

        @JvmStatic
        fun <T> nonRestorableItem(
            sharedPrefKey: String,
            defaultValue: T,
            encryptionType: EncryptionType = EncryptionType.ENCRYPTED,
        ): ConstantItem<T> =
            ConstantItem(sharedPrefKey, isBackedUp = false, defaultValue, encryptionType)

        @Deprecated("Don't use shared preferences directly. Use other LauncherPref methods.")
        @JvmStatic
        fun getPrefs(context: Context) = INSTANCE[context].backedUpPrefs
    }
}

abstract class Item {
    abstract val sharedPrefKey: String
    abstract val isBackedUp: Boolean
    abstract val type: Class<*>
    abstract val encryptionType: EncryptionType
    val sharedPrefFile: String
        get() = if (isBackedUp) SHARED_PREFERENCES_KEY else DEVICE_PREFERENCES_KEY

    fun <T> to(value: T): Pair<Item, T> = Pair(this, value)
}

data class ConstantItem<T>(
    override val sharedPrefKey: String,
    override val isBackedUp: Boolean,
    val defaultValue: T,
    override val encryptionType: EncryptionType,
    // The default value can be null. If so, the type needs to be explicitly stated, or else NPE
    override val type: Class<out T> = defaultValue!!::class.java,
) : Item() {

    fun get(c: Context): T = LauncherPrefs.get(c).get(this)
}

data class ContextualItem<T>(
    override val sharedPrefKey: String,
    override val isBackedUp: Boolean,
    private val defaultSupplier: (c: Context) -> T,
    override val encryptionType: EncryptionType,
    override val type: Class<out T>,
) : Item() {
    private var default: T? = null

    fun defaultValueFromContext(context: Context): T {
        if (default == null) {
            default = defaultSupplier(context)
        }
        return default!!
    }

    fun get(c: Context): T = LauncherPrefs.get(c).get(this)
}

enum class EncryptionType {
    ENCRYPTED,
    DEVICE_PROTECTED,
}

/**
 * LauncherPrefs which delegates all lookup to [prefs] but uses the real prefs for initial values
 */
class ProxyPrefs(context: Context, private val prefs: SharedPreferences) : LauncherPrefs(context) {

    private val copiedPrefs = ConcurrentHashMap<SharedPreferences, Boolean>()

    override fun getSharedPrefs(item: Item): SharedPreferences {
        val originalPrefs = super.getSharedPrefs(item)
        // Copy all existing values, when the pref is accessed for the first time
        copiedPrefs.computeIfAbsent(originalPrefs) { op ->
            val editor = prefs.edit()
            op.all.forEach { (key, value) ->
                if (value != null) {
                    editor.putValue(backedUpItem(key, value), value)
                }
            }
            editor.commit()
        }
        return prefs
    }
}
