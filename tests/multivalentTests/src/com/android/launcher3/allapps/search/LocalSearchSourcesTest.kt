/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.search

import android.os.UserHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.R
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalSearchSourcesTest {

    private val owner = UserHandle.of(0)
    private val work = UserHandle.of(10)

    private fun entry(title: String, packageName: String = "app", user: UserHandle = owner) =
        LocalSearchSources.Entry(title, packageName, user) {
            WorkspaceItemInfo().also { it.title = title }
        }

    private fun entries(prefix: String) = (1..6).map { entry("$prefix $it") }

    private fun sources(
        shortcuts: () -> List<LocalSearchSources.Entry> = { entries("Item shortcut") },
        settings: () -> List<LocalSearchSources.Entry> = { entries("Item setting") },
    ) =
        LocalSearchSources(
            shortcuts,
            settings,
            { packageName, _ -> packageName == "hidden" },
            { it == work },
        )

    /** Section titles as their resource id, rows as their title. */
    private fun List<AdapterItem>.describe(): List<Any> = map {
        it.searchRowInfo?.title?.toString() ?: it.titleRes
    }

    @Test
    fun shortcutsComeFirstAndEachGroupIsLimited() {
        assertThat(sources().search("it").describe())
            .containsExactly(
                R.string.shortcuts_popup_menu_button,
                "Item shortcut 1",
                "Item shortcut 2",
                "Item shortcut 3",
                "Item shortcut 4",
                R.string.search_section_settings,
                "Item setting 1",
                "Item setting 2",
                "Item setting 3",
                "Item setting 4",
            )
            .inOrder()
    }

    @Test
    fun hiddenAppsAndPausedProfilesAreLeftOut() {
        val result =
            sources(
                    settings = { emptyList() },
                    shortcuts = {
                        listOf(
                            entry("Item hidden", packageName = "hidden"),
                            entry("Item paused", user = work),
                            entry("Item shown"),
                        )
                    },
                )
                .search("item")

        assertThat(result.describe())
            .containsExactly(R.string.shortcuts_popup_menu_button, "Item shown")
            .inOrder()
    }

    @Test
    fun oneCharacterFindsNothing() {
        assertThat(sources().search("i")).isEmpty()
    }

    @Test
    fun listsAreLoadedOnceAndRowsAreKept() {
        var loads = 0
        val sources =
            sources(
                settings = { emptyList() },
                shortcuts = {
                    loads++
                    listOf(entry("Item"))
                },
            )

        sources.preload()
        val first = sources.search("it")
        val second = sources.search("ite")

        assertThat(loads).isEqualTo(1)
        assertThat(second[1].searchRowInfo).isSameInstanceAs(first[1].searchRowInfo)
        assertThat(second[1].isSameAs(first[1])).isTrue()
    }
}
