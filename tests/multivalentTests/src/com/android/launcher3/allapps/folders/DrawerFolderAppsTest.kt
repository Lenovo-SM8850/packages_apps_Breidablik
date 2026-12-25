/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.ComponentName
import android.content.Context
import android.os.UserHandle
import androidx.test.core.app.ApplicationProvider
import com.android.launcher3.folder.FolderApps
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_DISABLED_QUIET_USER
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.LauncherMultivalentJUnit
import com.android.launcher3.util.UserIconInfo
import com.android.users.UserType as Profile
import com.google.common.truth.Truth.assertThat
import java.util.UUID
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(LauncherMultivalentJUnit::class)
class DrawerFolderAppsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = UUID.randomUUID().toString()
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val device = context.getSharedPreferences("$name-device", Context.MODE_PRIVATE)
    private val main = UserIconInfo(UserHandle.of(0), Profile.MAIN, 0)
    private val work = UserIconInfo(UserHandle.of(10), Profile.WORK, 10)
    private val privateUser = UserIconInfo(UserHandle.of(11), Profile.PRIVATE, 11)
    private val profiles = listOf(main, work, privateUser)
    private val model = ArrayDeque<Runnable>()
    private val ui = ArrayDeque<Runnable>()
    private val installed = mutableListOf<AppInfo>()
    private var editable = true
    private val store =
        DrawerFolderStore(
            context,
            prefs,
            device,
            { UserLookup(profiles) },
            false,
            Executor { model.addLast(it) },
            Executor { ui.addLast(it) },
        )

    private fun drain() {
        while (model.isNotEmpty() || ui.isNotEmpty()) {
            model.removeFirstOrNull()?.run()
            ui.removeFirstOrNull()?.run()
        }
    }

    @After
    fun cleanup() {
        context.deleteSharedPreferences(name)
        context.deleteSharedPreferences("$name-device")
    }

    private fun app(label: String, user: UserIconInfo = main) =
        AppInfo()
            .apply {
                componentName = ComponentName("pkg.$label", label)
                this.user = user.user
                title = label
            }
            .also { installed.add(it) }

    private fun key(label: String, user: UserIconInfo = main) =
        ComponentKey(ComponentName("pkg.$label", label), user.user)

    private fun folder(title: String, vararg apps: ComponentKey): String {
        val id = checkNotNull(store.create(apps.first())).id
        apps.drop(1).forEach { store.addApp(id, it) }
        store.rename(id, title, true)
        drain()
        return id
    }

    private fun appsOf(id: String) =
        DrawerFolderApps(
            id,
            store,
            { installed.toTypedArray() },
            { user -> profiles.single { it.user == user } },
            compareBy { it.title.toString() },
            { editable },
        )

    private fun ticked(id: String) =
        appsOf(id)
            .rows()
            .filter { it.ticked }
            .map { ComponentKey(it.app.componentName, it.app.user) }

    private fun apply(
        id: String,
        atOpen: List<ComponentKey>,
        now: List<ComponentKey>,
    ): FolderApps.Result {
        var result: FolderApps.Result? = null
        appsOf(id).apply(atOpen.toSet(), now) { result = it }
        drain()
        return checkNotNull(result)
    }

    private fun names(id: String) =
        store.folders.single { it.id == id }.apps.map { it.component.className }

    @Test
    fun rows_ownKindOnly_withNamesOfOtherFolders() {
        listOf("A", "B", "C", "D").forEach { app(it) }
        app("W", work)
        app("V", work)
        app("P", privateUser)
        val games = folder("Games", key("C"), key("A"))
        folder("Tools", key("B"), key("A"))
        folder("More", key("B"))
        val office = folder("Office", key("W", work))

        val rows = appsOf(games).rows()

        assertThat(rows.map { Triple(it.app.title.toString(), it.ticked, it.otherFolders) })
            .containsExactly(
                Triple("C", true, emptyList<String>()),
                Triple("A", true, listOf("Tools")),
                Triple("B", false, listOf("More", "Tools")),
                Triple("D", false, emptyList<String>()),
            )
            .inOrder()
        assertThat(appsOf(office).rows().map { it.app.title.toString() to it.ticked })
            .containsExactly("W" to true, "V" to false)
            .inOrder()
    }

    @Test
    fun onlyToggledAppsAreAddedAndRemoved() {
        listOf("A", "B", "C", "D").forEach { app(it) }
        val id = folder("Games", key("A"), key("B"))
        val atOpen = ticked(id)
        store.addApp(id, key("C"))
        store.removeApp(id, key("B"))
        drain()

        val result = apply(id, atOpen, listOf(key("B"), key("D")))

        assertThat(result).isEqualTo(FolderApps.Result.Updated)
        assertThat(names(id)).containsExactly("C", "D").inOrder()
    }

    @Test
    fun appsNotShownAreKept() {
        app("A")
        val shown = app("B")
        val id = folder("Games", key("A"), key("B"))
        installed.removeAll { it !== shown }

        assertThat(apply(id, ticked(id), emptyList())).isEqualTo(FolderApps.Result.Updated)

        assertThat(names(id)).containsExactly("A")
    }

    @Test
    fun allUntickedRemovesTheFolder_snapshotRestoresIt() {
        app("A")
        app("B")
        val id = folder("Games", key("A"), key("B"))
        val original = store.folders

        val result = apply(id, ticked(id), emptyList())

        assertThat(result).isInstanceOf(FolderApps.Result.Removed::class.java)
        assertThat(store.folders).isEmpty()
        store.restore((result as FolderApps.Result.Removed).folder)
        drain()
        assertThat(store.folders).isEqualTo(original)
    }

    @Test
    fun pausedWorkAppIsNotRemoved() {
        app("W", work).runtimeStatusFlags = FLAG_DISABLED_QUIET_USER
        app("V", work)
        val id = folder("Office", key("W", work), key("V", work))

        apply(id, ticked(id), emptyList())

        assertThat(names(id)).containsExactly("W")
    }

    @Test
    fun lockedLayoutOrFolderGoneChangesNothing() {
        app("A")
        val id = folder("Games", key("A"))
        val atOpen = ticked(id)
        val original = store.folders

        editable = false
        assertThat(apply(id, atOpen, emptyList())).isEqualTo(FolderApps.Result.Failed)
        assertThat(store.folders).isEqualTo(original)

        editable = true
        store.remove(id)
        drain()
        assertThat(apply(id, atOpen, emptyList())).isEqualTo(FolderApps.Result.Failed)
        assertThat(store.folders).isEmpty()
    }
}
