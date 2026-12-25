/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.ComponentName
import android.content.Context
import android.os.UserHandle
import androidx.test.core.app.ApplicationProvider
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_DEEP_SHORTCUT
import com.android.launcher3.folder.FolderApps
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.LauncherMultivalentJUnit
import com.android.launcher3.util.UserIconInfo
import com.android.users.UserType as Profile
import com.google.common.truth.Truth.assertThat
import java.util.UUID
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(LauncherMultivalentJUnit::class)
class DrawerCategoryFolderTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = UUID.randomUUID().toString()
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val device = context.getSharedPreferences("$name-device", Context.MODE_PRIVATE)
    private val key = LauncherPrefs.DRAWER_FOLDERS.sharedPrefKey
    private val main = UserIconInfo(UserHandle.of(0), Profile.MAIN, 0)
    private val work = UserIconInfo(UserHandle.of(10), Profile.WORK, 10)
    private val users = UserLookup(listOf(main, work))

    private val a = app("game.a")
    private val b = app("game.b")
    private val c = app("game.c")
    private val d = app("tool.d")
    private val apps = listOf(a, b, c, d)
    private val games = DrawerFolder.automaticId("game", false)
    private val tools = DrawerFolder.automaticId("tool", false)

    /** The category of a package is the part of its name before the dot. */
    private val overrides = mutableMapOf<String, String>()
    private var language = "en"
    private val categories =
        object : CategorySource {
            override fun sort(apps: List<AppInfo>) =
                apps
                    .groupBy {
                        val pkg = it.componentName!!.packageName
                        overrides[pkg] ?: pkg.substringBefore('.')
                    }
                    .toSortedMap()

            override fun label(key: String) = "$language $key"
        }

    private fun app(pkg: String, profile: UserIconInfo = main) =
        AppInfo().apply {
            componentName = ComponentName(pkg, "Main")
            user = profile.user
        }

    private fun keyOf(app: AppInfo) = ComponentKey(app.componentName!!, app.user)

    private fun newStore(ui: Executor = Executor { it.run() }) =
        DrawerFolderStore(
            context,
            prefs,
            device,
            { users },
            false,
            Executor { it.run() },
            ui,
            categories,
        )

    private fun switch(on: Boolean) {
        LauncherPrefs.get(context).putSync(LauncherPrefs.DRAWER_CATEGORY_FOLDERS.to(on))
    }

    private fun DrawerFolderStore.contents(id: String, list: List<AppInfo> = apps) =
        resolve(list).folders.find { it.folder.id == id }?.apps

    @Before
    fun setUp() {
        switch(true)
    }

    @After
    fun cleanup() {
        LauncherPrefs.get(context).removeSync(LauncherPrefs.DRAWER_CATEGORY_FOLDERS)
        context.deleteSharedPreferences(name)
        context.deleteSharedPreferences("$name-device")
    }

    @Test
    fun jsonRoundTrip_oldTextUnchanged_newFieldsKept() {
        val old =
            """{"format":1,"folders":[{"id":"u","title":"T","manual":true,"color":0,""" +
                """"work":false,"apps":[{"c":"pkg/A","u":0,"t":"main"}]}]}"""
        val read = checkNotNull(FolderJson.decode(old) { throw AssertionError("skipped") })
        assertThat(read.single().category).isNull()
        assertThat(read.single().excluded).isEmpty()
        assertThat(FolderJson.encode(read)).doesNotContain("category")
        assertThat(FolderJson.encode(read)).doesNotContain("excluded")
        assertThat(FolderJson.decode(FolderJson.encode(read)) {}).isEqualTo(read)

        val removed = FolderApp(a.componentName!!, 0, UserType.MAIN)
        val entry = checkNotNull(DrawerFolder.unchanged(games)).copy(excluded = listOf(removed))
        val text = FolderJson.encode(read + entry)
        assertThat(FolderJson.decode(text) { throw AssertionError("skipped") })
            .isEqualTo(read + entry)
    }

    @Test
    fun unchangedFolderIsNotStored() {
        val store = newStore()
        assertThat(store.contents(games)).containsExactly(a, b, c).inOrder()
        assertThat(store.folder(games)?.title).isEqualTo("en game")
        store.setColor(games, 0)
        assertThat(store.folders).isEmpty()
        store.setColor(games, 2)
        assertThat(store.folders.single().id).isEqualTo(games)
        assertThat(store.folders.single().title).isNull()
        store.setColor(games, 0)
        assertThat(store.folders).isEmpty()
        assertThat(newStore().folders).isEmpty()
    }

    @Test
    fun categoryFolderKeepsAppsThatAreInOtherFolders() {
        val store = newStore()
        store.resolve(apps)
        store.addApp(tools, keyOf(a))
        assertThat(store.contents(tools)).containsExactly(d, a).inOrder()
        assertThat(store.contents(games)).containsExactly(a, b, c).inOrder()
        val user = checkNotNull(store.create(keyOf(b)))
        val result = store.resolve(apps)
        assertThat(result.folders.map { it.folder.id })
            .containsExactly(user.id, games, tools)
            .inOrder()
        assertThat(result.loose).isEmpty()
        assertThat(store.contents(games)).containsExactly(a, b, c).inOrder()
        store.addApp(user.id, keyOf(a))
        assertThat(store.folders.map { it.id }).containsExactly(tools, user.id).inOrder()
        assertThat(store.foldersOf(keyOf(a)).map { it.id }).containsExactly(tools, user.id, games)
        assertThat(store.foldersOf(keyOf(c)).map { it.title }).containsExactly("en game")
    }

    @Test
    fun removalChangesOnlyTheFolderMeant() {
        val store = newStore()
        store.resolve(apps)
        store.addApp(tools, keyOf(a))
        val user = checkNotNull(store.create(keyOf(a)))
        assertThat(store.removeApp(games, keyOf(a))).isNull()
        assertThat(store.contents(games)).containsExactly(b, c).inOrder()
        assertThat(store.contents(tools)).containsExactly(d, a).inOrder()
        assertThat(store.contents(user.id)).containsExactly(a)

        assertThat(store.removeApp(tools, keyOf(a))).isNull()
        // One app of the category is left in it, which makes no folder.
        assertThat(store.contents(tools)).isNull()
        assertThat(store.contents(user.id)).containsExactly(a)
        assertThat(store.foldersOf(keyOf(a)).map { it.id }).containsExactly(user.id)

        assertThat(store.removeApp(user.id, keyOf(a))?.folder?.id).isEqualTo(user.id)
        assertThat(store.resolve(apps).loose).containsExactly(a, d).inOrder()
    }

    @Test
    fun oneAutomaticAppStaysLoose_oneAddedAppShows() {
        val store = newStore()
        assertThat(store.contents(tools)).isNull()
        assertThat(store.resolve(apps).loose).containsExactly(d)
        val user = checkNotNull(store.create(keyOf(d)))
        assertThat(store.contents(tools)).isNull()
        assertThat(store.resolve(apps).loose).isEmpty()
        store.remove(user.id)
        store.addApp(tools, keyOf(a))
        assertThat(store.contents(tools)).containsExactly(d, a).inOrder()
    }

    @Test
    fun excludedAppAddedBack_leavesNoEntry() {
        val store = newStore()
        store.resolve(apps)
        assertThat(store.removeApp(games, keyOf(a))).isNull()
        assertThat(store.folders.single().excluded.map { it.component })
            .containsExactly(a.componentName)
        assertThat(store.contents(games)).containsExactly(b, c)
        assertThat(store.foldersOf(keyOf(a))).isEmpty()
        store.addApp(games, keyOf(a))
        assertThat(store.folders).isEmpty()
        assertThat(store.contents(games)).containsExactly(a, b, c)
    }

    @Test
    fun addedAppStaysWhenCategoriesChange_newInstallsJoin() {
        val store = newStore()
        store.resolve(apps)
        store.addApp(games, keyOf(d))
        overrides["tool.d"] = "other"
        assertThat(store.contents(games)).containsExactly(a, b, c, d).inOrder()
        val e = app("game.e")
        assertThat(store.contents(games, apps + e)).containsExactly(a, b, c, e, d)
        assertThat(store.removeApp(games, keyOf(d))).isNull()
        assertThat(store.folders).isEmpty()
    }

    @Test
    fun addedAppThatJoinsTheCategory_isShownOnce_andCanBeRemoved() {
        val store = newStore()
        store.resolve(apps)
        store.addApp(games, keyOf(d))
        overrides["tool.d"] = "game"
        assertThat(store.contents(games)).containsExactly(a, b, c, d).inOrder()
        assertThat(store.foldersOf(keyOf(d)).map { it.id }).containsExactly(games)
        assertThat(store.removeApp(games, keyOf(d))).isNull()
        assertThat(store.contents(games)).containsExactly(a, b, c).inOrder()
    }

    @Test
    fun resetNameBringsBackTheNameOfTheCategory() {
        val store = newStore()
        store.rename(games, "Mine", true)
        assertThat(newStore().folder(games)?.title).isEqualTo("Mine")
        language = "de"
        assertThat(store.folder(games)?.title).isEqualTo("Mine")
        store.rename(games, null, false)
        assertThat(store.folders).isEmpty()
        assertThat(store.folder(games)?.title).isEqualTo("de game")
        store.setColor(games, 1)
        store.rename(games, "Mine", true)
        store.rename(games, "", false)
        assertThat(store.folders.single().title).isNull()
        assertThat(store.folders.single().manualTitle).isFalse()
        store.rename(games, "Mine", true)
        store.rename(games, "de game", true)
        assertThat(store.folders.single().manualTitle).isFalse()
    }

    @Test
    fun workAppsHaveTheirOwnFolder() {
        val store = newStore()
        val w = app("game.w", work)
        val x = app("game.x", work)
        val id = DrawerFolder.automaticId("game", true)
        assertThat(id).isEqualTo("auto:game:work")
        assertThat(store.contents(id, apps + w + x)).containsExactly(w, x)
        assertThat(store.contents(games, apps + w + x)).containsExactly(a, b, c)
        store.addApp(games, keyOf(w))
        assertThat(store.folders).isEmpty()
        store.setColor(id, 1)
        assertThat(newStore().folders.single().work).isTrue()
    }

    @Test
    fun switchOffKeepsEntries_andResolvesOneById() {
        val store = newStore()
        store.resolve(apps)
        store.addApp(games, keyOf(d))
        val stored = prefs.getString(key, null)
        switch(false)
        val result = store.resolve(apps)
        assertThat(result.folders).isEmpty()
        assertThat(result.loose).containsExactlyElementsIn(apps)
        assertThat(store.foldersOf(keyOf(a))).isEmpty()
        assertThat(store.foldersOf(keyOf(d))).isEmpty()
        assertThat(store.resolveFolder(games, apps)?.apps).containsExactly(a, b, c, d)
        assertThat(store.resolveFolder(tools, apps)?.apps).containsExactly(d)
        assertThat(store.resolveFolder("user", apps)).isNull()
        val user = checkNotNull(store.create(keyOf(d)))
        store.addApp(user.id, keyOf(a))
        assertThat(store.resolveFolder(user.id, apps)?.apps).containsExactly(d, a).inOrder()
        assertThat(store.resolveFolder(user.id, listOf(a))?.apps).containsExactly(a)
        assertThat(store.resolveFolder(user.id, listOf(b))?.apps).isEmpty()
        store.remove(user.id)
        assertThat(store.resolveFolder(user.id, apps)).isNull()
        assertThat(prefs.getString(key, null)).isEqualTo(stored)
    }

    @Test
    fun untickingEverythingEmptiesTheFolder_undoRestoresTheEntry() {
        val store = newStore()
        store.resolve(apps)
        val shown = setOf(keyOf(a), keyOf(b), keyOf(c))
        val removed = checkNotNull(store.setApps(games, shown, emptyList()))
        assertThat(store.contents(games)).isNull()
        store.restore(removed)
        assertThat(store.folders).isEmpty()

        store.setColor(games, 3)
        store.addApp(games, keyOf(d))
        store.resolve(apps)
        val before = store.folders
        val again = checkNotNull(store.setApps(games, shown + keyOf(d), emptyList()))
        assertThat(store.folders.single().apps).isEmpty()
        assertThat(store.folders.single().color).isEqualTo(3)
        store.restore(again)
        assertThat(store.folders).isEqualTo(before)
        assertThat(newStore().folders).isEqualTo(before)
    }

    @Test
    fun sheetShowsAndChangesAnAutomaticFolder() {
        val store = newStore()
        val sheet =
            DrawerFolderApps(
                games,
                store,
                { apps.toTypedArray() },
                { if (it == work.user) work else main },
                compareBy { it.componentName?.packageName },
            )
        store.addApp(tools, keyOf(a))
        val user = checkNotNull(store.create(keyOf(a)))
        store.rename(user.id, "Mine", true)
        assertThat(sheet.title).isEqualTo("en game")
        val rows = sheet.rows()
        assertThat(rows.filter { it.ticked }.map { it.app }).containsExactly(a, b, c).inOrder()
        assertThat(rows.single { it.app === a }.otherFolders)
            .containsExactly("Mine", "en tool")
            .inOrder()
        assertThat(rows.single { it.app === b }.otherFolders).isEmpty()
        assertThat(rows.single { it.app === d }.otherFolders).containsExactly("en tool")

        var result: FolderApps.Result? = null
        sheet.apply(setOf(keyOf(a), keyOf(b), keyOf(c)), listOf(keyOf(a), keyOf(c), keyOf(d))) {
            result = it
        }
        assertThat(checkNotNull(result)).isEqualTo(FolderApps.Result.Updated)
        assertThat(store.contents(games)).containsExactly(a, c, d).inOrder()
        assertThat(store.contents(tools)).containsExactly(d, a).inOrder()
        assertThat(store.contents(user.id)).containsExactly(a)
        val entry = store.folders.single { it.id == games }
        assertThat(entry.apps.map { it.component }).containsExactly(d.componentName)
        assertThat(entry.excluded.map { it.component }).containsExactly(b.componentName)

        switch(false)
        assertThat(sheet.rows()).isEmpty()
    }

    @Test
    fun sheetOfALinkedFolder_worksWithoutCategoryFolders() {
        switch(false)
        // Results arrive after the call has returned.
        val results = ArrayDeque<Runnable>()
        val store = newStore { results.addLast(it) }
        fun drain() {
            while (results.isNotEmpty()) results.removeFirst().run()
        }
        val sheet =
            DrawerFolderApps(
                games,
                store,
                { apps.toTypedArray() },
                { if (it == work.user) work else main },
                compareBy { it.componentName?.packageName },
                linked = true,
            )
        assertThat(sheet.title).isEqualTo("en game")
        assertThat(sheet.rows().filter { it.ticked }.map { it.app }).containsExactly(a, b, c)

        var result: FolderApps.Result? = null
        sheet.apply(setOf(keyOf(a), keyOf(b), keyOf(c)), listOf(keyOf(c))) { result = it }
        drain()
        assertThat(result).isEqualTo(FolderApps.Result.Updated)
        assertThat(store.resolveFolder(games, apps)?.apps).containsExactly(c)

        sheet.apply(setOf(keyOf(c)), emptyList()) { result = it }
        drain()
        assertThat(result).isInstanceOf(FolderApps.Result.Removed::class.java)
        store.restore((result as FolderApps.Result.Removed).folder)
        assertThat(store.resolveFolder(games, apps)?.apps).containsExactly(c)
    }

    @Test
    fun accepts_onlyAppsOfTheSameKind() {
        switch(false)
        val store = newStore()
        assertThat(store.accepts(games, a)).isTrue()
        assertThat(store.accepts(games, d)).isTrue()
        assertThat(store.accepts(games, app("game.w", work))).isFalse()
        assertThat(store.accepts(DrawerFolder.automaticId("game", true), app("game.w", work)))
            .isTrue()
        assertThat(store.accepts("gone", a)).isFalse()
        val shortcut = app("game.s").apply { itemType = ITEM_TYPE_DEEP_SHORTCUT }
        assertThat(store.accepts(games, shortcut)).isFalse()

        prefs.edit().putString(key, "no json").commit()
        assertThat(newStore().accepts(games, a)).isFalse()
    }

    @Test
    fun emptiedFolderWithAnAbsentAddedApp_canBeRestored() {
        val store = newStore()
        store.resolve(apps)
        store.addApp(games, keyOf(d))
        val before = store.folders
        val left = listOf(a, b, c)
        store.resolve(left)
        val removed = store.setApps(games, left.map(::keyOf).toSet(), emptyList())
        assertThat(store.contents(games, left)).isNull()
        store.restore(checkNotNull(removed))
        assertThat(store.folders).isEqualTo(before)
    }

    @Test
    fun moveBetweenCategoryAndUserFolders() {
        val store = newStore()
        val user = checkNotNull(store.create(keyOf(d)))
        store.resolve(apps)

        assertThat(checkNotNull(store.moveApp(games, user.id, keyOf(a))).removed).isNull()
        assertThat(store.contents(games)).containsExactly(b, c)
        assertThat(store.contents(user.id)).containsExactly(d, a).inOrder()

        // Back in its category the app needs no entry.
        val back = checkNotNull(store.moveApp(user.id, games, keyOf(a)))
        assertThat(back.target.title).isEqualTo("en game")
        assertThat(store.folders.map { it.id }).containsExactly(user.id)
        assertThat(store.contents(games)).containsExactly(a, b, c)

        store.moveApp(games, tools, keyOf(a))
        assertThat(store.contents(games)).containsExactly(b, c)
        assertThat(store.contents(tools)).containsExactly(d, a).inOrder()
    }

    @Test
    fun moveOfTheLastAppOfACategoryFolder_isUndoneAsAWhole() {
        val store = newStore()
        store.resolve(apps)
        store.removeApp(games, keyOf(a))
        store.resolve(apps)
        store.removeApp(games, keyOf(b))
        store.resolve(apps)
        val before = store.folders
        val moved = checkNotNull(store.moveApp(games, null, keyOf(c)))
        assertThat(store.contents(games)).isNull()
        assertThat(store.contents(moved.target.id)).containsExactly(c)
        store.restore(checkNotNull(moved.removed))
        assertThat(store.folders).isEqualTo(before)
        assertThat(store.contents(games)).containsExactly(c)
    }

    @Test
    fun removingAnAddedAppKeepsTheOtherChanges() {
        val store = newStore()
        store.resolve(apps)
        assertThat(store.removeApp(games, keyOf(a))).isNull()
        store.resolve(apps)
        store.addApp(games, keyOf(d))
        store.resolve(apps)
        assertThat(store.removeApp(games, keyOf(d))).isNull()
        assertThat(store.folders.single().apps).isEmpty()
    }
}
