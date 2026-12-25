/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.content.ComponentName
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.folder.FolderAppsState.Kind
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.util.ComponentKey
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FolderAppsStateTest {
    private val state = FolderAppsState(Kind.DRAWER, "id")

    private fun key(label: String) =
        ComponentKey(ComponentName("pkg", label), Process.myUserHandle())

    private fun row(label: String, ticked: Boolean = false, paused: Boolean = false) =
        FolderApps.Row(
            AppInfo().apply {
                componentName = ComponentName("pkg", label)
                user = Process.myUserHandle()
                title = label
            },
            ticked,
            emptyList(),
            paused,
        )

    private val mail = row("Mail", ticked = true)
    private val maps = row("Maps", ticked = true)
    private val clock = row("Clock")
    private val music = row("Music")
    private val rows = listOf(mail, maps, clock, music)

    private fun tickedRows(rows: List<FolderApps.Row>) = rows.filter { state.isTicked(it) }

    @Test
    fun opensWithTheAppsOfTheFolder() {
        state.refresh(rows)

        assertThat(tickedRows(rows)).containsExactly(mail, maps)
        assertThat(state.tickedCount(rows)).isEqualTo(2)
        assertThat(state.atOpen).containsExactly(key("Mail"), key("Maps"))
        assertThat(state.ticked).containsExactly(key("Mail"), key("Maps")).inOrder()
        assertThat(state.hasChanges(rows)).isFalse()
    }

    @Test
    fun toggleAddsAndRemoves() {
        state.refresh(rows)
        state.toggle(music)
        state.toggle(clock)
        state.toggle(mail)

        assertThat(tickedRows(rows)).containsExactly(maps, clock, music)
        assertThat(state.atOpen).containsExactly(key("Mail"), key("Maps"))
        assertThat(state.ticked).containsExactly(key("Maps"), key("Music"), key("Clock")).inOrder()
        assertThat(state.hasChanges(rows)).isTrue()
    }

    @Test
    fun togglingTwiceIsNoChange() {
        state.refresh(rows)
        for (row in listOf(mail, clock)) {
            state.toggle(row)
            assertThat(state.hasChanges(rows)).isTrue()
            state.toggle(row)
            assertThat(state.hasChanges(rows)).isFalse()
        }
    }

    @Test
    fun searchKeepsTicks() {
        state.refresh(rows)
        state.toggle(clock)

        state.query = " ma "
        assertThat(state.filter(rows)).containsExactly(mail, maps).inOrder()
        state.toggle(mail)
        state.query = "nothing"
        assertThat(state.filter(rows)).isEmpty()
        state.query = ""
        assertThat(state.filter(rows)).isEqualTo(rows)

        assertThat(tickedRows(rows)).containsExactly(maps, clock)
    }

    @Test
    fun refreshKeepsTicks() {
        state.refresh(rows)
        state.toggle(mail)
        state.toggle(clock)

        // Music is gone, and Notes was put into the folder elsewhere.
        val notes = row("Notes", ticked = true)
        val next = listOf(mail, maps, notes, clock)
        state.refresh(next)

        assertThat(tickedRows(next).map { it.app.title }).containsExactly("Maps", "Notes", "Clock")
        assertThat(state.atOpen).containsExactly(key("Mail"), key("Maps"), key("Notes"))
        assertThat(state.ticked).containsExactly(key("Maps"), key("Notes"), key("Clock"))
    }

    @Test
    fun appThatIsGoneIsNoChange() {
        state.refresh(rows)
        state.toggle(clock)
        val next = rows - clock
        state.refresh(next)
        assertThat(state.hasChanges(next)).isFalse()

        state.refresh(rows)
        assertThat(state.isTicked(clock)).isTrue()
        assertThat(state.hasChanges(rows)).isTrue()
    }

    @Test
    fun pausedAppKeepsItsTick() {
        val paused = row("Mail", ticked = true, paused = true)
        state.refresh(listOf(paused, clock))
        state.toggle(paused)
        assertThat(state.isTicked(paused)).isTrue()
        assertThat(state.hasChanges(listOf(paused, clock))).isFalse()
    }

    @Test
    fun appPausedAfterUntickingStays() {
        state.refresh(rows)
        state.toggle(mail)
        val next = listOf(row("Mail", ticked = true, paused = true), maps)
        state.refresh(next)
        assertThat(tickedRows(next)).isEqualTo(next)
        assertThat(state.hasChanges(next)).isFalse()
    }

    @Test
    fun noneLeftRemovesTheFolder() {
        state.refresh(rows)
        assertThat(state.removesFolder(rows, stored = 2)).isFalse()
        state.toggle(mail)
        assertThat(state.removesFolder(rows, stored = 2)).isFalse()
        state.toggle(maps)
        assertThat(state.tickedCount(rows)).isEqualTo(0)
        assertThat(state.hasChanges(rows)).isTrue()
        assertThat(state.removesFolder(rows, stored = 2)).isTrue()
        // An app that is not shown now keeps the folder.
        assertThat(state.removesFolder(rows, stored = 3)).isFalse()
    }

    private val serials = mapOf(Process.myUserHandle() to 0L)

    private fun recreated(state: FolderAppsState) =
        FolderAppsState.restore(state.save(serials), serials)

    @Test
    fun savedStateKeepsWhatTheUserDid() {
        state.refresh(rows)
        state.toggle(music)
        state.toggle(clock)
        state.toggle(mail)
        state.query = "m"
        state.scrollPosition = 2
        state.scrollOffset = -5

        val next = recreated(state)
        assertThat(next.kind).isEqualTo(Kind.DRAWER)
        assertThat(next.folderId).isEqualTo("id")
        assertThat(next.store).isNull()
        assertThat(next.query).isEqualTo("m")
        assertThat(next.scrollPosition).isEqualTo(2)
        assertThat(next.scrollOffset).isEqualTo(-5)
        next.refresh(rows)
        assertThat(next.atOpen).isEqualTo(state.atOpen)
        assertThat(next.ticked).containsExactlyElementsIn(state.ticked).inOrder()

        // The apps that were not toggled follow the folder, also if it changed meanwhile.
        val changed = listOf(mail, row("Maps"), row("Notes", ticked = true), clock, music)
        val later = recreated(state)
        later.refresh(changed)
        assertThat(later.ticked).containsExactly(key("Notes"), key("Music"), key("Clock"))
    }

    @Test
    fun appUninstalledWhileSelected() {
        state.refresh(rows)
        state.toggle(clock)
        state.toggle(mail)

        val next = recreated(state)
        val left = listOf(maps, music)
        next.refresh(left)
        assertThat(next.hasChanges(left)).isFalse()
        assertThat(next.tickedCount(left)).isEqualTo(1)

        next.refresh(rows)
        assertThat(next.isTicked(clock)).isTrue()
        assertThat(next.isTicked(mail)).isFalse()
    }

    @Test
    fun appsOfAGoneProfileAreLeftOut() {
        state.refresh(rows)
        state.toggle(clock)
        val others = mapOf(UserHandle.of(10) to 10L)

        for (saved in
            listOf(
                FolderAppsState.restore(state.save(others), serials),
                FolderAppsState.restore(state.save(serials), others),
            )) {
            saved.refresh(rows)
            assertThat(saved.isTicked(clock)).isFalse()
        }
    }

    @Test
    fun opensAgainOnceWhenLoaded() {
        var open: FolderAppsState? = FolderAppsState(Kind.HOME, "1", "a.db")
        var loaded = false
        val shown = mutableListOf<FolderAppsState>()
        val restore =
            FolderAppsRestore({ open }, { loaded }, { "a.db" }, { serials }, { shown.add(it) })
        val saved = Bundle().also { restore.save(it) }
        open = null

        restore.restore(saved)
        restore.onWorkspaceBound()
        assertThat(shown).isEmpty()
        // Saved again before it could be opened.
        val again = Bundle().also { restore.save(it) }
        restore.restore(again)
        loaded = true
        restore.onAppsUpdated()
        assertThat(shown).isEmpty()
        restore.onWorkspaceBound()
        restore.onAppsUpdated()
        restore.onWorkspaceBound()

        assertThat(shown.map { it.folderId }).containsExactly("1")
        assertThat(Bundle().also { restore.save(it) }.isEmpty).isTrue()
    }

    @Test
    fun otherStoreOrClearDropsTheSheet() {
        var store = "b.db"
        val shown = mutableListOf<FolderAppsState>()
        val open = FolderAppsState(Kind.HOME, "1", "a.db")
        val saved =
            Bundle().also {
                FolderAppsRestore({ open }, { true }, { store }, { serials }, {}).save(it)
            }
        val restore =
            FolderAppsRestore({ null }, { true }, { store }, { serials }, { shown.add(it) })

        restore.restore(saved)
        restore.onWorkspaceBound()
        store = "a.db"
        restore.onWorkspaceBound()
        assertThat(shown).isEmpty()

        restore.restore(saved)
        restore.clear()
        restore.onWorkspaceBound()
        assertThat(shown).isEmpty()
    }

    @Test
    fun homeFolderHasNoNote() {
        val home = FolderAppsState(Kind.HOME, "1")
        home.refresh(listOf(mail))
        home.toggle(mail)
        assertThat(home.removesFolder(listOf(mail), stored = 0)).isFalse()

        val linked = FolderAppsState(Kind.LINKED, "auto:game")
        linked.refresh(listOf(mail))
        linked.toggle(mail)
        assertThat(linked.removesFolder(listOf(mail), stored = 1)).isTrue()
    }
}
