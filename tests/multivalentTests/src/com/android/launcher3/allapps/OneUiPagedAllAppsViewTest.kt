/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.allapps

import android.content.ComponentName
import android.content.Intent
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem
import com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_BOTTOM_VIEW_TO_SCROLL_TO
import com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_PRIVATE_SPACE_HEADER
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.FolderInfo
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class OneUiPagedAllAppsViewTest {

    private fun app(name: String): AdapterItem =
        AdapterItem.asApp(
            AppInfo(ComponentName("pkg.$name", name), name, Process.myUserHandle(), Intent())
        )

    private fun folder(): AdapterItem = AdapterItem.asFolder(FolderInfo())

    @Test
    fun shownItems_areFoldersAndApps_inListOrder() {
        val folder = folder()
        val app = app("A")
        val list =
            listOf(
                folder,
                app,
                AdapterItem(VIEW_TYPE_PRIVATE_SPACE_HEADER),
                AdapterItem(VIEW_TYPE_BOTTOM_VIEW_TO_SCROLL_TO),
            )

        assertThat(OneUiPagedAllAppsView.getShownItems(list)).containsExactly(folder, app).inOrder()
    }

    @Test
    fun pages_foldersTakeOneCellEach_andRunOverToTheNextPage() {
        val folders = List(5) { folder() }
        val apps = List(4) { app("A$it") }

        val pages = OneUiPagedAllAppsView.cutIntoPages(folders + apps, 4)

        assertThat(pages)
            .containsExactly(
                folders.take(4),
                listOf(folders[4], apps[0], apps[1], apps[2]),
                listOf(apps[3]),
            )
            .inOrder()
    }

    @Test
    fun pages_appsMovedIntoAFolder_leaveFewerPages() {
        val apps = List(9) { app("A$it") }

        assertThat(OneUiPagedAllAppsView.cutIntoPages(apps, 4)).hasSize(3)
        assertThat(OneUiPagedAllAppsView.cutIntoPages(listOf(folder()) + apps.drop(2), 4))
            .hasSize(2)
    }

    @Test
    fun pages_fullLastPage_hasNoEmptyPageBehindIt() {
        assertThat(OneUiPagedAllAppsView.cutIntoPages(List(8) { app("A$it") }, 4)).hasSize(2)
    }

    @Test
    fun pages_withoutItems_isOneEmptyPage() {
        assertThat(OneUiPagedAllAppsView.cutIntoPages(emptyList(), 4))
            .containsExactly(emptyList<AdapterItem>())
    }

    @Test
    fun sameItems_needTheSameKindAndOrder() {
        val items = listOf(app("A"), app("B"))

        assertThat(OneUiPagedAllAppsView.areSameItems(items, listOf(app("A"), app("B")))).isTrue()
        assertThat(OneUiPagedAllAppsView.areSameItems(items, listOf(app("B"), app("A")))).isFalse()
        assertThat(OneUiPagedAllAppsView.areSameItems(items, listOf(folder(), app("B")))).isFalse()
        assertThat(OneUiPagedAllAppsView.areSameItems(items, items.take(1))).isFalse()
    }
}
