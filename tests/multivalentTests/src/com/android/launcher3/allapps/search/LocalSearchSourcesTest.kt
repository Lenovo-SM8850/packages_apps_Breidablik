/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.search

import android.content.ComponentName
import android.content.Intent
import android.os.UserHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.R
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_APP_LOCK_ENABLED
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_DISABLED_SUSPENDED
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalSearchSourcesTest {

    private val owner = UserHandle.of(0)
    private val work = UserHandle.of(10)

    private fun entry(
        title: String,
        packageName: String = "app",
        user: UserHandle = owner,
        shortcutId: String? = null,
    ) =
        LocalSearchSources.Entry(title, packageName, user, shortcutId) {
            WorkspaceItemInfo().also { it.title = title }
        }

    private fun app(
        title: String,
        packageName: String = "app",
        user: UserHandle = owner,
        flags: Int = 0,
    ): AdapterItem {
        val info = AppInfo(ComponentName(packageName, "Main"), title, user, Intent())
        info.runtimeStatusFlags = flags
        return AdapterItem.asApp(info)
    }

    private fun published(count: Int) = (1..count).map { entry("Own $it", shortcutId = "$it") }

    private fun entries(prefix: String) = (1..6).map { entry("$prefix $it") }

    private fun sources(
        shortcuts: () -> List<LocalSearchSources.Entry> = { entries("Item shortcut") },
        settings: () -> List<LocalSearchSources.Entry> = { entries("Item setting") },
        appShortcuts: (ComponentName, UserHandle) -> List<LocalSearchSources.Entry> = { _, _ ->
            emptyList()
        },
    ) =
        LocalSearchSources(
            shortcuts,
            settings,
            { packageName, _ -> packageName == "hidden" },
            { it == work },
            appShortcuts,
        )

    /** Sources that find nothing by title. */
    private fun appSources(
        appShortcuts: (ComponentName, UserHandle) -> List<LocalSearchSources.Entry> = { _, _ ->
            published(2)
        }
    ) = sources({ emptyList() }, { emptyList() }, appShortcuts)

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
    fun theAppNamedByTheQueryShowsItsFirstThreeShortcuts() {
        val result =
            appSources { _, _ -> published(4) }
                .search("maps", listOf(app("Maps"), app("Maps Go", packageName = "go")))

        assertThat(result.describe()).containsExactly("Own 1", "Own 2", "Own 3").inOrder()
    }

    @Test
    fun hangulNameShowsShortcuts() {
        val result = appSources().search("카카오톡", listOf(app("카카오톡")))

        assertThat(result.describe()).containsExactly("Own 1", "Own 2").inOrder()
    }

    @Test
    fun twoAppsOfOneNameShowNoShortcuts() {
        val sources = appSources()

        assertThat(sources.search("maps", listOf(app("Maps"), app("MAPS", packageName = "other"))))
            .isEmpty()
        // A clone has the same component in another profile.
        val clone = app("Maps", user = UserHandle.of(11))
        assertThat(sources.search("maps", listOf(app("Maps"), clone))).isEmpty()
    }

    @Test
    fun hiddenPausedAndLockedAppsShowNoShortcuts() {
        val sources = appSources()

        listOf(
                app("Maps", packageName = "hidden"),
                app("Maps", user = work),
                app("Maps", flags = FLAG_APP_LOCK_ENABLED),
                app("Maps", flags = FLAG_DISABLED_SUSPENDED),
            )
            .forEach { assertThat(sources.search("maps", listOf(it))).isEmpty() }
    }

    @Test
    fun buttonThatInstallsPrivateAppsShowsNoShortcuts() {
        val button = AppInfo().apply { title = "Install" }
        assertThat(appSources().search("install", listOf(AdapterItem.asApp(button)))).isEmpty()
    }

    @Test
    fun partialAndInitialConsonantQueriesShowNoShortcuts() {
        val sources = appSources()

        assertThat(sources.search("map", listOf(app("Maps")))).isEmpty()
        assertThat(sources.search("ㅋㅋㅇㅌ", listOf(app("카카오톡")))).isEmpty()
    }

    @Test
    fun shortcutAlsoFoundByTitleIsShownOnce() {
        val result =
            sources(
                    settings = { emptyList() },
                    shortcuts = {
                        listOf(
                            entry("Maps home", shortcutId = "home"),
                            entry("Maps work", shortcutId = "work"),
                            entry("Maps other", packageName = "other", shortcutId = "home"),
                        )
                    },
                    appShortcuts = { _, _ -> listOf(entry("Maps home", shortcutId = "home")) },
                )
                .search("maps", listOf(app("Maps")))

        assertThat(result.describe())
            .containsExactly(
                "Maps home",
                R.string.shortcuts_popup_menu_button,
                "Maps work",
                "Maps other",
            )
            .inOrder()
    }

    @Test
    fun shortcutsOfAnAppAreLoadedOnceAndRowsAreKept() {
        var loads = 0
        val sources = appSources { _, _ ->
            loads++
            published(1)
        }

        val first = sources.search("maps", listOf(app("Maps")))
        val second = sources.search("maps", listOf(app("Maps")))

        assertThat(loads).isEqualTo(1)
        assertThat(second[0].isSameAs(first[0])).isTrue()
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
