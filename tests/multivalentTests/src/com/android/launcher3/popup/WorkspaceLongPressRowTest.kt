/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.popup

import android.platform.test.annotations.DisableFlags
import android.platform.test.annotations.EnableFlags
import android.platform.test.flag.junit.SetFlagsRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.Flags.FLAG_CONDO_PLANNER
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.WORKSPACE_LOCK
import com.android.launcher3.R
import com.android.launcher3.util.SandboxApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Unlike [WorkspaceLongPressOptionsTest], this needs no launcher activity. */
@SmallTest
@RunWith(AndroidJUnit4::class)
class WorkspaceLongPressRowTest {

    @get:Rule val app = SandboxApplication()
    @get:Rule val flags = SetFlagsRule()

    private var previousLock: Boolean? = null

    @Before
    fun setUp() {
        val prefs = LauncherPrefs.get(app)
        if (prefs.has(WORKSPACE_LOCK)) previousLock = prefs.get(WORKSPACE_LOCK)
        prefs.putSync(WORKSPACE_LOCK.to(false))
    }

    @After
    fun restoreLock() {
        val prefs = LauncherPrefs.get(app)
        val lock = previousLock
        if (lock == null) prefs.removeSync(WORKSPACE_LOCK)
        else prefs.putSync(WORKSPACE_LOCK.to(lock))
    }

    // "New folder" depends on the device and not on a flag that a test can set.
    private fun List<PopupData>.labels() =
        map { it.labelResId }.filter { it != R.string.create_new_folder_button_text }

    private fun getForRow() = WorkspaceLongPressOptions.getForRow(app)

    @Test
    @DisableFlags(FLAG_CONDO_PLANNER)
    fun rowHasTheUsualEntriesInOrder() {
        val options = getForRow()
        assertEquals(
            listOf(
                R.string.styles_wallpaper_button_text,
                R.string.widget_button_text,
                R.string.settings_button_text,
            ),
            options.row.labels(),
        )
        assertTrue(options.more.labels().isEmpty())
    }

    @Test
    @DisableFlags(FLAG_CONDO_PLANNER)
    fun lockedLayoutLeavesWallpaperAndSettings() {
        LauncherPrefs.get(app).putSync(WORKSPACE_LOCK.to(true))
        assertEquals(
            listOf(R.string.styles_wallpaper_button_text, R.string.settings_button_text),
            getForRow().row.labels(),
        )
    }

    @Test
    fun rowWithoutWidgetsKeepsTheOthers() {
        val all =
            WorkspaceLongPressOptions.getAll(app).filter {
                it.labelResId != R.string.widget_button_text
            }
        assertEquals(
            listOf(R.string.styles_wallpaper_button_text, R.string.settings_button_text),
            WorkspaceLongPressOptions.toRow(all).row.labels(),
        )
    }

    @Test
    @EnableFlags(FLAG_CONDO_PLANNER)
    fun flaggedEntriesStandBehindMore() {
        val options = getForRow()
        assertEquals(3, options.row.size)
        assertEquals(
            listOf(R.string.settings_folder_creation, R.string.settings_home_organizer),
            options.more.labels(),
        )
    }

    @Test
    @DisableFlags(FLAG_CONDO_PLANNER)
    fun popupKeepsAllItsEntries() {
        assertEquals(
            listOf(
                R.string.styles_wallpaper_button_text,
                R.string.widget_button_text,
                R.string.all_apps_button_label,
                R.string.settings_button_text,
            ),
            WorkspaceLongPressOptions.getAll(app).labels(),
        )
    }
}
