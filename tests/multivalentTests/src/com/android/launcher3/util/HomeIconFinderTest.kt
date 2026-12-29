/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.util

import android.content.ComponentName
import android.content.Intent
import android.os.Process
import android.os.UserHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT_PREDICTION
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class HomeIconFinderTest {

    private val component = ComponentName("com.example", "com.example.Main")
    private val user = Process.myUserHandle()
    private var nextId = 1

    @Test
    fun visiblePageComesFirst() {
        val hidden = app()
        val shown = app(cellX = 3, cellY = 3)

        val pages = listOf(listOf(hidden), listOf(shown))

        val found = find(pages, visible = 1..1, dock = listOf(dock()))

        assertThat(found).isEqualTo(HomeIconFinder.Found(shown, 1, null))
    }

    @Test
    fun bothPagesOfAPairAreVisible() {
        val first = app()
        val right = app()

        val found = find(listOf(listOf(first), emptyList(), emptyList(), listOf(right)), 2..3)

        assertThat(found?.item).isSameInstanceAs(right)
    }

    @Test
    fun shownDockComesBeforeOtherPages() {
        val page = app()
        val docked = dock()

        val found = find(listOf(listOf(page), emptyList()), visible = 1..1, dock = listOf(docked))

        assertThat(found).isEqualTo(HomeIconFinder.Found(docked, null, null))
    }

    @Test
    fun dockThatIsNotShownDoesNotCount() {
        assertThat(find(listOf(emptyList()), dock = null)).isNull()
    }

    @Test
    fun predictionInTheDockDoesNotCount() {
        val predicted = dock().apply { container = CONTAINER_HOTSEAT_PREDICTION }

        assertThat(find(listOf(emptyList()), dock = listOf(predicted))).isNull()
    }

    @Test
    fun otherPagesGoByScreenAndThenReadingOrder() {
        val lower = app(cellX = 0, cellY = 1)
        val upper = app(cellX = 2, cellY = 0)
        val later = app()

        val found = find(listOf(emptyList(), listOf(lower, upper), listOf(later)), 0..0)

        assertThat(found).isEqualTo(HomeIconFinder.Found(upper, 1, null))
    }

    @Test
    fun iconByItselfComesBeforeAFolder() {
        val folder = folder(app())
        val loose = app()

        val found = find(listOf(listOf<ItemInfo>(folder), listOf(loose)), 0..0)

        assertThat(found).isEqualTo(HomeIconFinder.Found(loose, 1, null))
    }

    @Test
    fun foldersGoInTheSameOrder() {
        val other = folder(app())
        val inside = app()
        val shown = folder(app(component = ComponentName("com.other", "com.other.Main")), inside)

        val found = find(listOf(listOf<ItemInfo>(other), listOf(shown)), 1..1)

        assertThat(found).isEqualTo(HomeIconFinder.Found(inside, 1, shown))
    }

    @Test
    fun folderInTheDock() {
        val inside = app()
        val folder = folder(inside).apply { container = CONTAINER_HOTSEAT }

        val found = find(listOf(emptyList()), dock = listOf(folder))

        assertThat(found).isEqualTo(HomeIconFinder.Found(inside, null, folder))
    }

    @Test
    fun cloneUserIsAnotherApp() {
        val clone = UserHandle.of(10)
        val own = app()
        val cloned = app().apply { this.user = clone }
        val pages = listOf(listOf(own), listOf(cloned))

        val found =
            HomeIconFinder.find(HomeIconFinder.isApp(component, clone), pages, 0..0, null)

        assertThat(found?.item).isSameInstanceAs(cloned)
        assertThat(find(listOf(listOf(cloned)))).isNull()
    }

    @Test
    fun otherActivityOfTheSamePackageIsNotTheApp() {
        val other = app(component = ComponentName("com.example", "com.example.Other"))

        assertThat(find(listOf(listOf(other), listOf<ItemInfo>(folder(other))))).isNull()
    }

    @Test
    fun absentApp() {
        assertThat(find(listOf(emptyList()), dock = emptyList())).isNull()
    }

    private fun find(
        pages: List<List<ItemInfo>>,
        visible: IntRange = 0..0,
        dock: List<ItemInfo>? = null,
    ) = HomeIconFinder.find(HomeIconFinder.isApp(component, user), pages, visible, dock)

    private fun app(
        cellX: Int = 0,
        cellY: Int = 0,
        component: ComponentName = this.component,
    ) =
        WorkspaceItemInfo().also {
            it.id = nextId++
            it.intent = Intent().setComponent(component)
            it.container = CONTAINER_DESKTOP
            it.cellX = cellX
            it.cellY = cellY
        }

    private fun dock() = app().apply { container = CONTAINER_HOTSEAT }

    private fun folder(vararg items: ItemInfo) =
        FolderInfo().also { folder ->
            folder.id = nextId++
            folder.container = CONTAINER_DESKTOP
            items.forEach { folder.add(it) }
        }
}
