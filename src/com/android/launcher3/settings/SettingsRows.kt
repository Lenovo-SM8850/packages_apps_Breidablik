/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.text.format.DateUtils
import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.android.launcher3.ConstantItem
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.InvariantDeviceProfile.OnIDPChangeListener
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.model.LayoutBackup
import com.android.launcher3.model.LayoutBackupManager
import com.android.launcher3.util.Executors.THREAD_POOL_EXECUTOR
import com.android.launcher3.util.GestureActions
import org.lineageos.internal.util.DeviceKeysConstants.Action

/** Shows below the names on the first settings page what is chosen on the other pages. */
class SettingsRows(private val fragment: PreferenceFragmentCompat) :
    DefaultLifecycleObserver, OnSharedPreferenceChangeListener {

    private val context = fragment.requireContext()
    private val idp = InvariantDeviceProfile.INSTANCE.get(context)
    private val gridListener = OnIDPChangeListener { updateSummaries() }

    init {
        fragment.lifecycle.addObserver(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        shown = this
        prefs().registerOnSharedPreferenceChangeListener(this)
        idp.addOnChangeListener(gridListener)
        row(KEY_DOCK)
            ?.setTitle(
                if (SettingsEntries.isTaskbarSupported(context)) R.string.dock_and_taskbar_title
                else R.string.dock_category_title
            )
        updateSummaries()
        LayoutBackupManager.run(
            context,
            THREAD_POOL_EXECUTOR,
            { it.list() },
            { backups, _ -> if (backups != null) setLastBackup(backups) },
        )
    }

    override fun onStop(owner: LifecycleOwner) {
        if (shown === this) shown = null
        prefs().unregisterOnSharedPreferenceChangeListener(this)
        idp.removeOnChangeListener(gridListener)
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) =
        updateSummaries()

    @Suppress("DEPRECATION") private fun prefs() = LauncherPrefs.getPrefs(context)

    private fun row(key: String): Preference? = fragment.findPreference(key)

    private fun updateSummaries() {
        val grid = context.getString(R.string.grid_size_value, idp.numColumns, idp.numRows)
        setSummary(KEY_HOME, context.getString(R.string.settings_grid_state, grid))
        setSummary(
            KEY_APP_DRAWER,
            findEntry(
                R.array.app_drawer_style_values,
                R.array.app_drawer_style_entries,
                LauncherPrefs.APP_DRAWER_STYLE.get(context),
            ),
        )
        setSummary(
            KEY_RECENTS,
            if (SettingsEntries.isLargeScreen(context)) {
                findEntry(
                    R.array.recents_styles_large_values,
                    R.array.recents_styles_large_entries,
                    LauncherPrefs.RECENTS_STYLE_LARGE.get(context),
                )
            } else {
                findEntry(
                    R.array.recents_styles_values,
                    R.array.recents_styles_entries,
                    LauncherPrefs.RECENTS_STYLE.get(context),
                )
            },
        )
        val gestures =
            listOfNotNull(
                getGestureState(
                    R.string.settings_swipe_down_state,
                    GestureActions.getSwipeDownAction(context),
                    LauncherPrefs.SWIPE_DOWN_APP,
                ),
                getGestureState(
                    R.string.settings_two_finger_double_tap_state,
                    GestureActions.getTwoFingerDoubleTapAction(context),
                    LauncherPrefs.TWO_FINGER_DOUBLE_TAP_APP,
                ),
            )
        setSummary(
            KEY_GESTURES,
            if (gestures.isEmpty()) context.getString(R.string.settings_gestures_summary)
            else gestures.joinToString("\n"),
        )
    }

    private fun getGestureState(
        @StringRes text: Int,
        action: Action,
        app: ConstantItem<String>,
    ): String? =
        if (action == Action.NOTHING) null
        else context.getString(text, GestureActions.getLabel(context, action, app))

    private fun setLastBackup(backups: List<LayoutBackup>) {
        val time = backups.mapNotNull { it.manifest?.time }.maxOrNull()
        setSummary(
            KEY_BACKUP,
            if (time == null) context.getString(R.string.layout_backup_empty)
            else {
                val date =
                    DateUtils.formatDateTime(
                        context,
                        time,
                        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH,
                    )
                context.getString(R.string.settings_backup_state, date)
            },
        )
    }

    /** Keeps the text of the resource if there is nothing to show. */
    private fun setSummary(key: String, summary: String?) {
        if (summary != null) row(key)?.summary = summary
    }

    private fun findEntry(@ArrayRes values: Int, @ArrayRes entries: Int, value: String): String? {
        val resources = context.resources
        return resources
            .getStringArray(entries)
            .getOrNull(resources.getStringArray(values).indexOf(value))
    }

    companion object {
        private const val KEY_HOME = "home_screen"
        private const val KEY_APP_DRAWER = "app_drawer"
        private const val KEY_DOCK = "dock"
        private const val KEY_RECENTS = "recents"
        private const val KEY_GESTURES = "gestures"
        private const val KEY_BACKUP = "layout_backup"

        // Only used on the main thread.
        private var shown: SettingsRows? = null

        /** Tells the first page, which can be beside that of the backups, about their list. */
        fun onBackupsListed(backups: List<LayoutBackup>) {
            shown?.setLastBackup(backups)
        }
    }
}
