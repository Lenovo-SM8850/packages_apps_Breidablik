/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps

import android.content.ComponentName
import android.content.Intent
import android.os.Process
import android.os.UserHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.util.SandboxApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class AppInfoComparatorTest {

    @get:Rule val context = SandboxApplication()

    private val user = Process.myUserHandle()
    // The same app ID in another user.
    private val otherUser = UserHandle.getUserHandleForUid(Process.myUid() + 1_000_000)

    private lateinit var comparator: AppInfoComparator

    @Before
    fun setUp() {
        LauncherPrefs.get(context).putSync(LauncherPrefs.APP_DRAWER_SORT_MODE.to("update_date"))
        comparator = AppInfoComparator(context)
        comparator.prepareForSort()
    }

    @Test
    fun updatedOldAppComesBeforeNewerUnchangedOne() {
        val updated = app("Zulu", installed = 100, updated = 300)
        val unchanged = app("Alpha", installed = 200, updated = 200)

        assertEquals(listOf(updated, unchanged), sorted(unchanged, updated))
        assertFalse(comparator.isAlphabetical)
    }

    @Test
    fun equalTimesAreSortedByName() {
        val alpha = app("Alpha", installed = 200, updated = 300)
        val zulu = app("Zulu", installed = 100, updated = 300)

        assertEquals(listOf(alpha, zulu), sorted(zulu, alpha))
    }

    @Test
    fun usersOfOnePackageKeepTheirOwnTimes() {
        val mine = app("Alpha", installed = 100, updated = 200)
        val between = app("Bravo", installed = 100, updated = 300)
        val theirs = app("Alpha", installed = 100, updated = 400, owner = otherUser)

        assertEquals(listOf(theirs, between, mine), sorted(mine, between, theirs))
    }

    @Test
    fun sortModeArraysHaveEqualLengths() {
        val resources = context.resources

        assertEquals(
            resources.getStringArray(R.array.app_drawer_sort_mode_values).size,
            resources.getStringArray(R.array.app_drawer_sort_mode_entries).size,
        )
    }

    private fun sorted(vararg apps: AppInfo) = apps.sortedWith(comparator)

    private fun app(
        name: String,
        installed: Long,
        updated: Long,
        owner: UserHandle = user,
    ) =
        AppInfo(ComponentName("test.$name", "Main"), name, owner, Intent()).apply {
            firstInstallTime = installed
            lastUpdateTime = updated
        }
}
