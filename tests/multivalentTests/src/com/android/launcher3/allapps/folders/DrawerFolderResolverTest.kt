/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.ComponentName
import android.os.UserHandle
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.util.LauncherMultivalentJUnit
import com.android.launcher3.util.UserIconInfo
import com.android.users.UserType as Profile
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(LauncherMultivalentJUnit::class)
class DrawerFolderResolverTest {
    private val main = UserIconInfo(UserHandle.of(0), Profile.MAIN, 20)
    private val clone = UserIconInfo(UserHandle.of(10), Profile.CLONED, 21)
    private val work = UserIconInfo(UserHandle.of(11), Profile.WORK, 22)
    private val users = UserLookup(listOf(main, clone, work))

    private fun app(name: String, profile: UserIconInfo = main) =
        AppInfo().apply {
            componentName = ComponentName("pkg", name)
            user = profile.user
        }

    private fun folder(name: String, vararg apps: FolderApp) =
        DrawerFolder(name, name, false, 0, apps.first().type == UserType.WORK, apps.toList())

    private fun stored(name: String, type: UserType = UserType.MAIN, serial: Long = 1) =
        FolderApp(ComponentName("pkg", name), serial, type)

    @Test
    fun mainSerialChanged_preservesOrderInEveryFolder() {
        val a = app("A")
        val b = app("B")
        val c = app("C")
        val d = app("D")
        val e = app("E")
        val folders =
            listOf(
                folder("Z", stored("B"), stored("A")),
                folder("A", stored("A"), stored("C")),
                folder("Missing", stored("Gone")),
            )
        val result = DrawerFolderResolver.resolve(folders, listOf(e, a, b, d, c), users)
        assertThat(result.folders.map { it.folder.id }).containsExactly("A", "Z").inOrder()
        assertThat(result.folders.first().apps).containsExactly(a, c).inOrder()
        assertThat(result.folders.last().apps).containsExactly(b, a).inOrder()
        assertThat(result.loose).containsExactly(e, d).inOrder()
    }

    @Test
    fun renamedActivity_requiresSingleCandidate_andResolvesInEveryFolder() {
        val a = app("A")
        val b = app("B")
        val old = folder("Old", stored("Gone"), stored("Gone2"))
        val exact = folder("Exact", stored("A"))
        val both = folder("Both", stored("Gone"), stored("A"))
        val result = DrawerFolderResolver.resolve(listOf(old, exact, both), listOf(a), users)
        assertThat(result.folders.map { it.folder }).containsExactly(both, exact, old).inOrder()
        result.folders.forEach { assertThat(it.apps).containsExactly(a) }
        assertThat(result.loose).isEmpty()
        assertThat(DrawerFolderResolver.resolve(listOf(old), listOf(a, b), users).folders).isEmpty()
    }

    @Test
    fun renamedActivity_keepsThePlaceOfTheExactMatch() {
        val a = app("A")
        val other = app("Other").apply { componentName = ComponentName("other", "Other") }
        val mixed =
            folder(
                "Mixed",
                stored("Gone"),
                FolderApp(ComponentName("other", "Other"), 1, UserType.MAIN),
                stored("A"),
            )
        val result = DrawerFolderResolver.resolve(listOf(mixed), listOf(a, other), users)
        assertThat(result.folders.single().apps).containsExactly(other, a).inOrder()
    }

    @Test
    fun cloneFallbackRequiresOneClone_workNeverFallsBackDuringResolution() {
        val a = app("A", clone)
        val b = app("B", work)
        val folders =
            listOf(
                // The only clone stands in for the absent one, but is one app.
                folder("Clone", stored("A", UserType.CLONE), stored("A", UserType.CLONE, 21)),
                folder("Work", stored("B", UserType.WORK)),
            )
        val result = DrawerFolderResolver.resolve(folders, listOf(a, b), users)
        assertThat(result.folders.single().apps).containsExactly(a)
        assertThat(result.loose).containsExactly(b)
        val two = UserLookup(listOf(clone, UserIconInfo(UserHandle.of(12), Profile.CLONED, 23)))
        val absent = folder("Absent", stored("A", UserType.CLONE))
        assertThat(DrawerFolderResolver.resolve(listOf(absent), listOf(a), two).folders).isEmpty()
        assertThat(two.key(stored("A", UserType.CLONE, 21))?.user).isEqualTo(clone.user)
        assertThat(users.key(stored("B", UserType.WORK, 22))?.user).isEqualTo(work.user)
    }
}
