/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.split

import android.content.ComponentName
import android.os.UserHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.AppPairInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.ItemInfoWithIcon
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.util.ComponentKey
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SplitPartnerFinderTest {
    private val owner = UserHandle.of(0)
    private val work = UserHandle.of(10)
    private var nextId = 1

    private fun component(name: String) = ComponentName("app.$name", "app.$name.Main")

    private fun app(name: String, user: UserHandle = owner, several: Boolean = false) =
        WorkspaceItemInfo().also {
            it.id = nextId++
            it.intent = AppInfo.makeLaunchIntent(component(name))
            it.user = user
            if (several) it.runtimeStatusFlags = ItemInfoWithIcon.FLAG_SUPPORTS_MULTI_INSTANCE
        }

    private fun pair(
        vararg apps: WorkspaceItemInfo,
        screen: Int = 0,
        x: Int = 0,
        y: Int = 0,
        container: Int = CONTAINER_DESKTOP,
    ) =
        AppPairInfo(apps.toList()).also {
            it.id = nextId++
            it.container = container
            it.screenId = screen
            it.cellX = x
            it.cellY = y
        }

    private fun find(
        vararg items: ItemInfo,
        usable: (WorkspaceItemInfo) -> Boolean = { true },
    ): List<String> =
        SplitPartnerFinder.find(items.toList(), ComponentKey(component("a"), owner), usable).map {
            it.targetPackage!!.removePrefix("app.")
        }

    @Test
    fun firstThreeInPageAndCellOrder() {
        val items =
            arrayOf<ItemInfo>(
                pair(app("a"), app("e"), screen = 1),
                pair(app("a"), app("d"), y = 1),
                pair(app("c"), app("a"), x = 1),
                pair(app("a"), app("b")),
            )

        assertEquals(listOf("b", "c", "d"), find(*items))
    }

    @Test
    fun hotseatAfterPagesAndFolderAtItsPlace() {
        val folder =
            FolderInfo().also {
                it.id = 100
                it.container = CONTAINER_DESKTOP
                it.screenId = 0
            }

        assertEquals(
            listOf("b", "c", "d"),
            find(
                pair(app("a"), app("d"), container = CONTAINER_HOTSEAT),
                pair(app("a"), app("c"), screen = 1),
                pair(app("a"), app("b"), container = folder.id),
                folder,
            ),
        )
    }

    @Test
    fun otherUserDoesNotMatch() {
        assertEquals(emptyList<String>(), find(pair(app("a", work), app("b"))))
    }

    @Test
    fun groupOfThreeIsIgnored() {
        assertEquals(emptyList<String>(), find(pair(app("a"), app("b"), app("c"))))
    }

    @Test
    fun unusableAppIsLeftOutAndTheNextTakesItsPlace() {
        val items =
            arrayOf<ItemInfo>(
                pair(app("a"), app("b")),
                pair(app("a"), app("c"), x = 1),
                pair(app("a"), app("d"), x = 2),
                pair(app("a"), app("e"), x = 3),
            )

        assertEquals(
            listOf("c", "d", "e"),
            find(*items) { it.targetPackage != "app.b" },
        )
    }

    @Test
    fun duplicatePairGivesOnePartner() {
        assertEquals(
            listOf("b"),
            find(pair(app("a"), app("b")), pair(app("b"), app("a"), x = 1)),
        )
    }

    @Test
    fun sameAppTwiceNeedsSeveralInstances() {
        assertEquals(emptyList<String>(), find(pair(app("a"), app("a"))))
        assertEquals(
            listOf("a"),
            find(pair(app("a", several = true), app("a", several = true))),
        )
    }
}
