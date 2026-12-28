/*
 * Copyright (C) 2018 The Android Open Source Project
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
package com.android.quickstep

import android.annotation.TargetApi
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.database.Cursor
import android.database.MatrixCursor
import android.os.Build
import android.provider.SearchIndexablesContract
import android.provider.SearchIndexablesProvider
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.settings.SettingsAppDrawer
import com.android.launcher3.settings.SettingsDock
import com.android.launcher3.settings.SettingsEntries
import com.android.launcher3.settings.SettingsFolder
import com.android.launcher3.settings.SettingsGestures
import com.android.launcher3.settings.SettingsHomescreen
import com.android.launcher3.settings.SettingsIcons
import com.android.launcher3.settings.SettingsLayoutBackup
import com.android.launcher3.settings.SettingsLinks
import com.android.launcher3.settings.SettingsRecents
import com.android.launcher3.settings.SettingsRecentsButtons
import com.android.launcher3.settings.SettingsWallpaper
import com.android.launcher3.util.XmlElement.Companion.getRootElement

@TargetApi(Build.VERSION_CODES.O)
class LauncherSearchIndexablesProvider : SearchIndexablesProvider() {

    override fun onCreate(): Boolean = true

    override fun queryXmlResources(strings: Array<String>?): Cursor {
        val cursor = MatrixCursor(SearchIndexablesContract.INDEXABLES_XML_RES_COLUMNS)
        val context = context ?: return cursor
        PAGES.forEach { (xml, page) ->
            cursor.newRow().apply {
                add(SearchIndexablesContract.XmlResource.COLUMN_XML_RESID, xml)
                add(
                    SearchIndexablesContract.XmlResource.COLUMN_INTENT_ACTION,
                    Intent.ACTION_APPLICATION_PREFERENCES,
                )
                add(
                    SearchIndexablesContract.XmlResource.COLUMN_INTENT_TARGET_PACKAGE,
                    context.packageName,
                )
                add(SearchIndexablesContract.XmlResource.COLUMN_INTENT_TARGET_CLASS, page.name)
            }
        }
        return cursor
    }

    override fun queryRawData(projection: Array<String>?) =
        MatrixCursor(SearchIndexablesContract.INDEXABLES_RAW_COLUMNS)

    override fun queryNonIndexableKeys(projection: Array<String>?): Cursor {
        val cursor = MatrixCursor(SearchIndexablesContract.NON_INDEXABLES_KEYS_COLUMNS)
        val context = context ?: return cursor
        // Hide all entries while another app is the launcher.
        val isLauncher =
            context.getSystemService(LauncherApps::class.java)!!.hasShortcutHostPermission()
        PAGES.keys
            .flatMap { context.keysOf(it) }
            .filter {
                !isLauncher ||
                    it in NOT_SEARCHABLE || it in SettingsLinks.KEYS ||
                    !SettingsEntries.isAvailable(context, it) ||
                    !SettingsEntries.isRelevant(context, it)
            }
            .forEach { cursor.addRow(arrayOf(it)) }
        return cursor
    }

    private fun Context.keysOf(xml: Int): List<String> =
        resources.getXml(xml).use { parser ->
            val attrs = intArrayOf(android.R.attr.key)
            val root = parser.getRootElement()
            (sequenceOf(root) + root.children())
                .mapNotNull {
                    val values = it.obtainAttrs(this, attrs)
                    values.getString(0).also { values.recycle() }
                }
                .toList()
        }

    companion object {
        private val PAGES =
            mapOf(
                R.xml.launcher_home_screen_preferences to SettingsHomescreen::class.java,
                R.xml.launcher_dock_preferences to SettingsDock::class.java,
                R.xml.launcher_app_drawer_preferences to SettingsAppDrawer::class.java,
                R.xml.launcher_folder_preferences to SettingsFolder::class.java,
                R.xml.launcher_recents_preferences to SettingsRecents::class.java,
                R.xml.launcher_recents_buttons_preferences to SettingsRecentsButtons::class.java,
                R.xml.launcher_icon_preferences to SettingsIcons::class.java,
                R.xml.launcher_wallpaper_preferences to SettingsWallpaper::class.java,
                R.xml.launcher_gesture_preferences to SettingsGestures::class.java,
                R.xml.launcher_layout_backup_preferences to SettingsLayoutBackup::class.java,
            )

        /** Entries that delete something, open another page or say nothing without theirs. */
        private val NOT_SEARCHABLE =
            setOf(
                WorkspaceFreeMode.PREF_CLEAR_KEY,
                "recents_buttons",
                "icon_picture",
                "wallpaper_style_app",
                LauncherPrefs.RECENTS_ADD_DESK.sharedPrefKey,
            )
    }
}
