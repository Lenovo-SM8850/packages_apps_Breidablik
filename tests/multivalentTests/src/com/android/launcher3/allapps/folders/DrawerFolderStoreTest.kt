/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.UserHandle
import androidx.test.core.app.ApplicationProvider
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.flowerpot.Flowerpot
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.FolderInfo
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
class DrawerFolderStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = UUID.randomUUID().toString()
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val device = context.getSharedPreferences("$name-device", Context.MODE_PRIVATE)
    private val key = LauncherPrefs.DRAWER_FOLDERS.sharedPrefKey
    private val main = UserIconInfo(UserHandle.of(0), Profile.MAIN, 0)
    private val work = UserIconInfo(UserHandle.of(10), Profile.WORK, 10)
    private val privateUser = UserIconInfo(UserHandle.of(11), Profile.PRIVATE, 11)
    private var profiles = listOf(main, work, privateUser)
    private val model = ArrayDeque<Runnable>()
    private val ui = ArrayDeque<Runnable>()
    private val a = ComponentKey(ComponentName("pkg", "A"), main.user)
    private val b = ComponentKey(ComponentName("pkg", "B"), main.user)
    private val c = ComponentKey(ComponentName("pkg", "C"), main.user)

    private fun newStore(restore: Boolean = false, source: SharedPreferences = prefs) =
        DrawerFolderStore(
            context,
            source,
            device,
            { UserLookup(profiles) },
            restore,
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

    @Test
    fun roundTrip_keepsUnseenAppsAndOtherFolders_noWriteForNoChange() {
        val store = newStore()
        val results = mutableListOf<Boolean>()
        val first = checkNotNull(store.create(a) { results.add(it) })
        val second = checkNotNull(store.create(b) { results.add(it) })
        store.addApp(first.id, c)
        store.setApps(first.id, setOf(a), listOf(b))
        assertThat(store.folders.map { it.id }).containsExactly(first.id, second.id).inOrder()
        assertThat(store.folders.last()).isEqualTo(second)
        assertThat(store.folders.first().apps.map { it.component })
            .containsExactly(c.componentName, b.componentName)
            .inOrder()
        assertThat(store.setApps(first.id, setOf(b), emptyList())).isNull()
        assertThat(store.foldersOf(b)).containsExactly(second)
        assertThat(store.foldersOf(c).map { it.id }).containsExactly(first.id)
        store.rename(first.id, "Custom", true)
        store.setColor(first.id, 2)
        model.removeFirst().run()
        assertThat(results).isEmpty()
        drain()
        assertThat(results).containsExactly(true, true)
        assertThat(newStore().folders).isEqualTo(store.folders)
        var calls = 0
        store.addListener { calls++ }
        store.addApp(first.id, c)
        store.setColor(first.id, 2)
        assertThat(model).isEmpty()
        assertThat(calls).isEqualTo(0)
    }

    @Test
    fun undoRestoresPositionAndAllApps() {
        val store = newStore()
        val first = checkNotNull(store.create(a))
        store.addApp(first.id, b)
        val second = checkNotNull(store.create(c))
        val original = store.folders
        store.restore(checkNotNull(store.remove(first.id)))
        assertThat(store.folders).isEqualTo(original)
        val removed = checkNotNull(store.setApps(first.id, setOf(a, b), emptyList()))
        store.addApp(second.id, a)
        store.restore(removed)
        assertThat(store.folders.first()).isEqualTo(original.first())
        assertThat(store.foldersOf(a).map { it.id }).containsExactly(first.id, second.id)
        assertThat(store.removeApp(first.id, a)).isNull()
        assertThat(store.removeApp(first.id, b)?.folder?.id).isEqualTo(first.id)
        assertThat(store.folders.single().apps.map { it.component })
            .containsExactly(c.componentName, a.componentName)
            .inOrder()
        drain()
        assertThat(newStore().folders).isEqualTo(store.folders)
    }

    @Test
    fun removedFolderIsGoneOnceUndoIsNoLongerOffered() {
        val store = newStore()
        val id = checkNotNull(store.create(a)).id
        drain()
        fun isGone() = store.snapshot().isGone(id)
        var calls = 0
        store.addListener { calls++ }

        store.restore(checkNotNull(store.remove(id)))
        assertThat(isGone()).isFalse()
        val removed = checkNotNull(store.removeApp(id, a))
        drain()
        assertThat(isGone()).isFalse()
        assertThat(calls).isEqualTo(3)
        store.forget(removed)
        assertThat(isGone()).isTrue()
        store.forget(removed)
        assertThat(calls).isEqualTo(4)

        val other = checkNotNull(store.create(b)).id
        store.remove(other)
        assertThat(store.snapshot().isGone(other)).isFalse()
        store.forgetAll()
        assertThat(store.snapshot().isGone(other)).isTrue()
        assertThat(store.snapshot().isGone("auto:game")).isFalse()

        // Nothing is offered after a restart.
        drain()
        assertThat(newStore().snapshot().isGone(id)).isTrue()
    }

    @Test
    fun moveChangesBothFoldersInOneWrite() {
        val store = newStore()
        val first = checkNotNull(store.create(a))
        store.addApp(first.id, b)
        val second = checkNotNull(store.create(c))
        drain()
        fun apps(id: String) = store.folder(id)?.apps?.map { it.component }
        val results = mutableListOf<Boolean>()

        val moved = checkNotNull(store.moveApp(first.id, second.id, a) { results.add(it) })
        assertThat(model).hasSize(1)
        assertThat(moved.target.id).isEqualTo(second.id)
        assertThat(moved.removed).isNull()
        assertThat(apps(first.id)).containsExactly(b.componentName)
        assertThat(apps(second.id)).containsExactly(c.componentName, a.componentName).inOrder()

        // Neither the same folder nor one without the app.
        assertThat(store.moveApp(first.id, first.id, b) { results.add(it) }).isNull()
        assertThat(store.moveApp(first.id, second.id, c) { results.add(it) }).isNull()
        assertThat(store.moveApp(first.id, "gone", b) { results.add(it) }).isNull()
        assertThat(results).containsExactly(false, false, false)
        assertThat(apps(first.id)).containsExactly(b.componentName)

        // The target keeps an app that it has already.
        store.addApp(first.id, a)
        store.moveApp(first.id, second.id, a)
        assertThat(apps(first.id)).containsExactly(b.componentName)
        assertThat(apps(second.id)).containsExactly(c.componentName, a.componentName).inOrder()
        drain()
        assertThat(newStore().folders).isEqualTo(store.folders)
    }

    @Test
    fun undoOfAMoveOfTheLastAppRestoresBothFolders() {
        val store = newStore()
        val first = checkNotNull(store.create(a))
        val second = checkNotNull(store.create(b))
        val original = store.folders

        for (target in listOf(second.id, null)) {
            val moved = checkNotNull(store.moveApp(first.id, target, a))
            assertThat(store.folders.map { it.id })
                .containsExactlyElementsIn(setOf(second.id, moved.target.id))
            val removed = checkNotNull(moved.removed)
            assertThat(store.snapshot().isGone(first.id)).isFalse()
            store.restore(removed)
            assertThat(store.folders).isEqualTo(original)
        }

        val moved = checkNotNull(store.moveApp(first.id, second.id, a))
        store.setColor(second.id, 2)
        store.restore(checkNotNull(moved.removed))
        assertThat(store.folders.map { it.id }).containsExactly(first.id, second.id).inOrder()
        assertThat(store.folders.first()).isEqualTo(first)
        assertThat(store.folders.last().color).isEqualTo(2)
        assertThat(store.folders.last().apps).hasSize(2)
        drain()
        assertThat(newStore().folders).isEqualTo(store.folders)
    }

    @Test
    fun noFolderIsGoneWhileTheTextIsUnreadable() {
        prefs.edit().putString(key, "{broken").commit()
        assertThat(newStore().snapshot().isGone("any")).isFalse()
    }

    @Test
    fun failedRemovalLeavesNoOffer() {
        val store = newStore()
        val id = checkNotNull(store.create(a)).id
        drain()
        // Another writer makes the store refuse its own change.
        val text = prefs.getString(key, null)
        val removed = checkNotNull(store.remove(id))
        prefs.edit().putString(key, "$text ").commit()
        drain()
        assertThat(store.folders.map { it.id }).containsExactly(id)
        var calls = 0
        store.addListener { calls++ }
        store.forget(removed)
        assertThat(calls).isEqualTo(0)
        assertThat(store.snapshot().isGone(id)).isFalse()
    }

    @Test
    fun appInTwoFolders_isReadBack_andRemovedFromTheOneMeant() {
        val store = newStore()
        val first = checkNotNull(store.create(a))
        val second = checkNotNull(store.create(a))
        store.addApp(first.id, a)
        assertThat(store.folders).containsExactly(first, second).inOrder()
        drain()
        assertThat(newStore().folders).isEqualTo(store.folders)
        drain()
        assertThat(device.contains(LauncherPrefs.UNREADABLE_DRAWER_FOLDERS.sharedPrefKey)).isFalse()

        assertThat(store.removeApp(second.id, a)?.folder).isEqualTo(second)
        assertThat(store.folders).containsExactly(first)
        var result: Boolean? = null
        assertThat(store.removeApp(first.id, b) { result = it }).isNull()
        assertThat(result).isFalse()
        assertThat(store.folders).containsExactly(first)
    }

    @Test
    fun unreadableTextIsPreservedUntilRepaired_brokenEntriesSkipped() {
        val raw = "{broken"
        val store = newStore()
        prefs.edit().putString(key, raw).commit()
        assertThat(store.create(a)).isNull()
        drain()
        assertThat(prefs.getString(key, null)).isEqualTo(raw)
        assertThat(device.getString(LauncherPrefs.UNREADABLE_DRAWER_FOLDERS.sharedPrefKey, null))
            .isEqualTo(raw)
        prefs.edit().putString(key, """{"format":1,"folders":[{},3]}""").commit()
        assertThat(store.create(a)).isNotNull()
        drain()
        assertThat(newStore().folders).isEqualTo(store.folders)
    }

    @Test
    fun renamedActivityCanBeRemovedByItsCurrentComponent() {
        val store = newStore()
        val folder = checkNotNull(store.create(a))
        val renamed =
            AppInfo().apply {
                componentName = b.componentName
                user = b.user
            }
        store.resolve(listOf(renamed))
        assertThat(store.foldersOf(b)).containsExactly(folder)
        assertThat(store.removeApp(folder.id, b)?.folder).isEqualTo(folder)
        drain()
        assertThat(newStore().folders).isEmpty()
    }

    @Test
    fun renamedActivityIsOneAppInEveryFolder() {
        val store = newStore()
        val first = checkNotNull(store.create(a))
        val second = checkNotNull(store.create(b))
        store.addApp(second.id, a)
        val renamed =
            AppInfo().apply {
                componentName = b.componentName
                user = b.user
            }
        val result = store.resolve(listOf(renamed))
        assertThat(result.folders.map { it.folder.id }).containsExactly(first.id, second.id)
        result.folders.forEach { assertThat(it.apps).containsExactly(renamed) }
        assertThat(store.foldersOf(b).map { it.id }).containsExactly(first.id, second.id)

        // The old name would bring the app back.
        assertThat(store.removeApp(second.id, b)?.folder?.id).isEqualTo(second.id)
        assertThat(store.folders).containsExactly(first)
    }

    @Test
    fun refusesPrivateAndMixedProfiles() {
        val store = newStore()
        val app =
            AppInfo().apply {
                componentName = a.componentName
                user = privateUser.user
            }
        assertThat(store.canHold(app)).isFalse()
        assertThat(store.create(ComponentKey(a.componentName, privateUser.user))).isNull()
        val first = checkNotNull(store.create(a))
        store.addApp(first.id, ComponentKey(b.componentName, work.user))
        assertThat(store.folders.single()).isEqualTo(first)
    }

    @Test
    fun restoreOnlyRelinksUnknownSerialToUniqueWorkAndPersistsOnce() {
        fun entry(id: String, serial: Int) =
            """{"id":"$id","work":true,"manual":false,"color":0,"apps":[{"c":"pkg/A","u":$serial,"t":"work"}]}"""
        val entries = listOf(entry("a", 1), entry("b", 2), entry("known", 11))
        prefs
            .edit()
            .putString(key, """{"format":1,"folders":[${entries.joinToString()}]}""")
            .commit()
        val original = newStore().folders
        assertThat(original).hasSize(3)
        val other = UserIconInfo(UserHandle.of(12), Profile.WORK, 12)
        profiles = profiles + other
        assertThat(newStore(true).folders).isEqualTo(original)
        profiles = profiles - other
        val restored = newStore(true)
        drain()
        assertThat(restored.folders.map { it.id }).containsExactly("a", "b", "known").inOrder()
        assertThat(restored.folders.map { it.apps.single().serial })
            .containsExactly(10L, 10L, 11L)
            .inOrder()
        profiles = profiles - work + other
        assertThat(newStore().folders).isEqualTo(restored.folders)
    }

    @Test
    fun commitsInOrderAndWaitsForMainBeforeReportingSuccess() {
        val store = newStore()
        val results = mutableListOf<String>()
        val folder = checkNotNull(store.create(a) { if (it) results.add("first") })
        store.rename(folder.id, "Changed", true) { if (it) results.add("second") }
        assertThat(model).hasSize(1)
        model.removeFirst().run()
        assertThat(newStore().folders.single()).isEqualTo(folder)
        assertThat(results).isEmpty()
        ui.removeFirst().run()
        assertThat(results).containsExactly("first")
        drain()
        assertThat(results).containsExactly("first", "second").inOrder()
        assertThat(newStore().folders.single().title).isEqualTo("Changed")
    }

    @Test
    fun failedCommitRollsBackAndRejectsDependentEdits() {
        val failing =
            object : SharedPreferences by prefs {
                override fun edit(): SharedPreferences.Editor {
                    val editor = prefs.edit()
                    return object : SharedPreferences.Editor by editor {
                        override fun putString(
                            key: String,
                            value: String?,
                        ): SharedPreferences.Editor {
                            editor.putString(key, value)
                            return this
                        }

                        override fun commit(): Boolean {
                            editor.commit()
                            return false
                        }
                    }
                }
            }
        val store = newStore(source = failing)
        val results = mutableListOf<Boolean>()
        var calls = 0
        store.addListener { calls++ }
        store.create(a) { results.add(it) }
        store.create(b) { results.add(it) }
        drain()
        assertThat(results).containsExactly(false, false)
        assertThat(calls).isEqualTo(3)
        assertThat(store.folders).isEmpty()
        assertThat(newStore().folders).isEmpty()
    }

    @Test
    fun skippedAppAndFolderBackedUpBeforeEditing_unknownColorDefaults() {
        val raw =
            """{"format":1,"folders":[{},{"id":"a","work":false,"manual":false,
            "color":999,"apps":[{},{"c":"pkg/A","u":0,"t":"main"}]}]}"""
        prefs.edit().putString(key, raw).commit()
        val store = newStore()
        assertThat(store.folders.single().color).isEqualTo(FolderInfo.COLOR_DEFAULT)
        store.rename("a", "Edited", true)
        drain()
        assertThat(device.getString(LauncherPrefs.UNREADABLE_DRAWER_FOLDERS.sharedPrefKey, null))
            .isEqualTo(raw)
        assertThat(newStore().folders.single().title).isEqualTo("Edited")
    }

    @Test
    fun pendingRelinkSurvivesFirstLoadFlagAndIsConsumedOnce() {
        val raw =
            """{"format":1,"folders":[{"id":"a","work":true,"manual":false,
            "color":0,"apps":[{"c":"pkg/A","u":1,"t":"work"}]}]}"""
        prefs.edit().putString(key, raw).commit()
        val pending = DrawerFolderStore.RELINK_PENDING.sharedPrefKey
        device.edit().putBoolean(pending, true).commit()
        val store = newStore()
        drain()
        assertThat(store.folders.single().apps.single().serial).isEqualTo(10L)
        assertThat(device.contains(pending)).isFalse()
        profiles = listOf(main, UserIconInfo(UserHandle.of(12), Profile.WORK, 12))
        assertThat(newStore().folders).isEqualTo(store.folders)
    }

    @Test
    fun preloadRunsOnModelBeforeAutomaticNaming() {
        var loaded = false
        val store =
            DrawerFolderStore(
                context,
                { prefs },
                { device },
                { UserLookup(profiles) },
                Executor { model.addLast(it) },
                Executor { ui.addLast(it) },
                loadCategories = {
                    loaded = true
                    Flowerpot.Manager.getInstance(context)
                },
            )
        store.create(a)
        assertThat(loaded).isFalse()
        model.removeFirst().run()
        assertThat(loaded).isTrue()
        store.create(b)
        drain()
    }

    @Test
    fun unlockReloadsFoldersAndRejectsQueuedWriteToDifferentFile() {
        val first = checkNotNull(newStore().create(a))
        drain()
        var active = device
        val store =
            DrawerFolderStore(
                context,
                { active },
                { device },
                { UserLookup(profiles) },
                Executor { model.addLast(it) },
                Executor { ui.addLast(it) },
            )
        var result: Boolean? = null
        store.create(b) { result = it }
        active = prefs
        drain()
        assertThat(result).isFalse()
        assertThat(store.folders.single()).isEqualTo(first)
        store.rename(first.id, "Unlocked", true)
        drain()
        assertThat(newStore().folders.single().title).isEqualTo("Unlocked")
        assertThat(device.contains(key)).isFalse()
    }

    @Test
    fun fallbackKeepsDistinctSerialsAcrossEdits() {
        profiles = profiles + UserIconInfo(UserHandle.of(12), Profile.CLONED, 12)
        val raw =
            """{"format":1,"folders":[{"id":"a","work":false,"manual":false,
            "color":0,"apps":[{"c":"pkg/A","u":1,"t":"main"},{"c":"pkg/A","u":0,"t":"main"},
            {"c":"pkg/B","u":2,"t":"clone"},{"c":"pkg/B","u":12,"t":"clone"},
            {"c":"pkg/B","u":12,"t":"clone"}]}]}"""
        prefs.edit().putString(key, raw).commit()
        newStore().rename("a", "Changed", true)
        drain()
        assertThat(newStore().folders.single().apps.map { it.serial })
            .containsExactly(1L, 0L, 2L, 12L)
            .inOrder()
    }
}
