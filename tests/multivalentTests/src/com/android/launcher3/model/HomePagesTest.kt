/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.HOME_PAGES
import com.android.launcher3.ProxyPrefs
import com.android.launcher3.model.HomePages.MoveResult.FAILED
import com.android.launcher3.model.HomePages.MoveResult.REFUSED
import com.android.launcher3.model.HomePages.MoveResult.STORED
import com.android.launcher3.model.HomePages.MoveResult.UNCHANGED
import com.android.launcher3.util.IntSet
import com.android.launcher3.util.SandboxApplication
import com.google.common.truth.Truth.assertThat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class HomePagesTest {

    @get:Rule val context = SandboxApplication()

    private var openStore = FIRST
    private lateinit var prefs: LauncherPrefs
    private lateinit var pages: HomePages

    @Before
    fun setUp() {
        prefs = LauncherPrefs.get(context)
        prefs.removeSync(HOME_PAGES)
        pages = HomePages(prefs) { openStore }
        pages.allowMoves()
    }

    @After
    fun tearDown() {
        pages.allowMoves()
    }

    @Test
    fun roundTripForTheOpenStore() {
        pages.keep(IntSet.wrap(5, 3))
        pages.setMain(3)

        val read = HomePages(prefs) { openStore }
        assertThat(read.kept()).isEqualTo(IntSet.wrap(3, 5))
        assertThat(read.main()).isEqualTo(3)
        assertThat(read.lastKept()).isEqualTo(5)

        openStore = SECOND
        assertNothingStored()
    }

    @Test
    fun damagedTextReadsAsNothingStored() {
        val tooMany = (0..100).joinToString(",")
        val damaged =
            listOf(
                "",
                "{",
                "[1]",
                """{"$FIRST":5}""",
                """{"$FIRST":{"main":"3","keep":[3]}}""",
                """{"$FIRST":{"main":-2,"keep":[3]}}""",
                """{"$FIRST":{"keep":3}}""",
                """{"$FIRST":{"keep":[1,"2"]}}""",
                """{"$FIRST":{"keep":[1.5]}}""",
                """{"$FIRST":{"keep":[-1]}}""",
                """{"$FIRST":{"keep":[$tooMany]}}""",
            )
        for (text in damaged) {
            prefs.putSync(HOME_PAGES.to(text))
            assertNothingStored()
        }

        pages.keep(IntSet.wrap(2))
        assertThat(pages.kept()).isEqualTo(IntSet.wrap(2))
    }

    @Test
    fun damagedEntryLeavesOtherStores() {
        prefs.putSync(HOME_PAGES.to("""{"$FIRST":{"keep":"x"},"$SECOND":{"keep":[4]}}"""))

        assertNothingStored()
        assertThat(pages.kept(SECOND)).isEqualTo(IntSet.wrap(4))
    }

    @Test
    fun forgetClearsMain() {
        pages.keep(IntSet.wrap(1, 2))
        pages.setMain(2)

        pages.forget(IntSet.wrap(2))

        assertThat(pages.kept()).isEqualTo(IntSet.wrap(1))
        assertThat(pages.main()).isEqualTo(-1)
    }

    @Test
    fun copyReplacesTheTarget() {
        pages.keep(IntSet.wrap(3))
        pages.setMain(3)
        openStore = SECOND
        pages.keep(IntSet.wrap(7))

        pages.copy(FIRST, SECOND)
        assertThat(pages.kept()).isEqualTo(IntSet.wrap(3))
        assertThat(pages.main()).isEqualTo(3)
        assertThat(pages.kept(FIRST)).isEqualTo(IntSet.wrap(3))

        pages.copy("empty.db", SECOND)
        assertNothingStored()
    }

    @Test
    fun clearRemovesOneStore() {
        pages.keep(IntSet.wrap(3))
        pages.copy(FIRST, SECOND)

        pages.clear(FIRST)

        assertNothingStored()
        assertThat(pages.kept(SECOND)).isEqualTo(IntSet.wrap(3))
    }

    @Test
    fun restoreBringsBackOnlyTheStoreOfTheSnapshot() {
        pages.keep(IntSet.wrap(3, 5))
        pages.setMain(5)
        val snapshot = pages.snapshot()
        pages.forget(IntSet.wrap(5))
        openStore = SECOND
        pages.keep(IntSet.wrap(9))

        pages.restore(snapshot)

        assertThat(pages.kept(FIRST)).isEqualTo(IntSet.wrap(3, 5))
        assertThat(pages.kept()).isEqualTo(IntSet.wrap(9))
        openStore = FIRST
        assertThat(pages.main()).isEqualTo(5)
    }

    @Test
    fun restoreOfAnEmptySnapshotRemovesThePages() {
        val snapshot = pages.snapshot()
        pages.keep(IntSet.wrap(3))

        pages.restore(snapshot)

        assertNothingStored()
    }

    @Test
    fun orderRoundTrip() {
        assertThat(move(listOf(0, 2, 5), 5, 0)).isEqualTo(STORED)

        assertThat(stored()).isEqualTo("""{"$FIRST":{"main":0,"order":[5,0,2]}}""")
        val read = HomePages(prefs) { openStore }
        assertThat(read.sorted(IntSet.wrap(0, 2, 5), false)).containsExactly(5, 0, 2).inOrder()
        assertThat(read.sorted(IntSet.wrap(0, 7, 5, 6), false))
            .containsExactly(5, 0, 6, 7)
            .inOrder()
        openStore = SECOND
        assertThat(read.sorted(IntSet.wrap(0, 2, 5), false)).containsExactly(0, 2, 5).inOrder()
    }

    @Test
    fun textWithoutOrderIsUnchanged() {
        pages.keep(IntSet.wrap(5, 3))
        pages.setMain(3)
        val text = """{"$FIRST":{"main":3,"keep":[3,5]}}"""
        assertThat(stored()).isEqualTo(text)
        assertThat(pages.sorted(IntSet.wrap(5, 0, 3), false)).containsExactly(0, 3, 5).inOrder()

        assertThat(move(listOf(0, 3, 5), 3, 1)).isEqualTo(UNCHANGED)
        assertThat(stored()).isEqualTo(text)

        assertThat(move(listOf(0, 3, 5), 5, 0)).isEqualTo(STORED)
        assertThat(move(listOf(5, 0, 3), 5, 2)).isEqualTo(STORED)
        assertThat(stored()).isEqualTo(text)
    }

    @Test
    fun moveToAnyPlace() {
        val moves =
            listOf(
                Triple(5, 0, listOf(5, 0, 2, 8)),
                Triple(8, 1, listOf(0, 8, 2, 5)),
                Triple(2, 3, listOf(0, 5, 8, 2)),
                Triple(0, 2, listOf(2, 5, 0, 8)),
                Triple(8, 2, listOf(0, 2, 8, 5)),
            )
        for ((id, index, expected) in moves) {
            prefs.removeSync(HOME_PAGES)

            assertThat(move(listOf(0, 2, 5, 8), id, index)).isEqualTo(STORED)

            assertThat(sorted(0, 2, 5, 8)).isEqualTo(expected)
        }
    }

    @Test
    fun mainStaysWithItsPage() {
        // Without a mark, the page that was first is marked when another one takes its place.
        assertThat(move(listOf(0, 2, 5), 2, 2)).isEqualTo(STORED)
        assertThat(pages.main()).isEqualTo(-1)
        assertThat(move(listOf(0, 5, 2), 0, 2)).isEqualTo(STORED)
        assertThat(pages.main()).isEqualTo(0)

        // The mark stays when its page is first again.
        assertThat(move(listOf(5, 2, 0), 0, 0)).isEqualTo(STORED)
        assertThat(pages.main()).isEqualTo(0)

        pages.setMain(5)
        assertThat(move(listOf(0, 5, 2), 2, 0)).isEqualTo(STORED)
        assertThat(pages.main()).isEqualTo(5)
    }

    @Test
    fun pageNotShownIsDroppedOrStaysBehindItsNeighbour() {
        putOrder(9, 0, 4, 6, 2)

        assertThat(move(listOf(0, 2), 2, 0, withRows = IntSet.wrap(0, 2, 9, 6))).isEqualTo(STORED)

        // 4 has no items. 6 was behind it, and so is behind 0, which was before 4.
        assertThat(order()).containsExactly(9, 2, 0, 6).inOrder()
    }

    @Test
    fun movesPairs() {
        val shown = listOf(0, 1, 2, 4, 5)
        assertThat(move(shown, 2, 0, pairs = true)).isEqualTo(STORED)
        assertThat(order()).containsExactly(2, 0, 1, 4, 5).inOrder()
        assertThat(pages.main()).isEqualTo(0)

        assertThat(move(listOf(2, 0, 1, 4, 5), 5, 0, pairs = true)).isEqualTo(STORED)
        assertThat(order()).containsExactly(4, 5, 2, 0, 1).inOrder()
        assertThat(pages.sorted(IntSet.wrap(0, 1, 2, 4, 5), true))
            .containsExactly(4, 5, 2, 0, 1)
            .inOrder()

        assertThat(move(listOf(4, 5, 2, 0, 1), 4, 3, pairs = true)).isEqualTo(REFUSED)
    }

    @Test
    fun hiddenPageMovesWithItsPair() {
        putOrder(3, 0, 1, 2)

        assertThat(move(listOf(2, 0, 1), 2, 1, IntSet.wrap(0, 1, 2, 3), pairs = true))
            .isEqualTo(STORED)

        // Back in id order.
        assertThat(order()).isEmpty()
    }

    @Test
    fun sortsPairs() {
        putOrder(0, 2, 1, 3)
        assertThat(sorted(0, 1, 2, 3)).containsExactly(0, 2, 1, 3).inOrder()
        assertThat(pages.sorted(IntSet.wrap(0, 1, 2, 3), true))
            .containsExactly(0, 1, 2, 3)
            .inOrder()

        // A pair takes the place of the first of it that is listed, with one id or two.
        putOrder(5, 2)
        assertThat(pages.sorted(IntSet.wrap(0, 1, 2, 3, 4), true))
            .containsExactly(4, 2, 3, 0, 1)
            .inOrder()
    }

    @Test
    fun damagedOrderReadsAsNone() {
        val tooLong = (1000 downTo 0).joinToString(",")
        val damaged = listOf("5", "{}", "[1,\"0\"]", "[1.5,0]", "[-1,0]", "[1,0,1]", "[$tooLong]")
        for (order in damaged) {
            prefs.putSync(HOME_PAGES.to("""{"$FIRST":{"main":1,"keep":[1],"order":$order}}"""))

            assertThat(pages.main()).isEqualTo(1)
            assertThat(pages.kept()).isEqualTo(IntSet.wrap(1))
            assertThat(pages.lastKept()).isEqualTo(1)
            assertThat(sorted(0, 1)).containsExactly(0, 1).inOrder()

            assertThat(move(listOf(0, 1), 1, 0)).isEqualTo(STORED)
            assertThat(order()).containsExactly(1, 0).inOrder()
        }
    }

    @Test
    fun damagedTextIsNotMovedOver() {
        val tooMany = (0..100).joinToString(",")
        val damaged =
            listOf(
                "{",
                "[1]",
                """{"$FIRST":5}""",
                """{"$FIRST":null}""",
                """{"$FIRST":{"main":"3"}}""",
                """{"$FIRST":{"main":-2}}""",
                """{"$FIRST":{"keep":3}}""",
                """{"$FIRST":{"keep":[1.5]}}""",
                """{"$FIRST":{"keep":[-1]}}""",
                """{"$FIRST":{"keep":[$tooMany]}}""",
            )
        for (text in damaged) {
            prefs.putSync(HOME_PAGES.to(text))

            assertThat(move(listOf(0, 1), 1, 0)).isEqualTo(REFUSED)

            assertThat(stored()).isEqualTo(text)
        }

        // An entry of another store does not matter.
        prefs.putSync(HOME_PAGES.to("""{"$SECOND":5}"""))
        assertThat(move(listOf(0, 1), 1, 0)).isEqualTo(STORED)
    }

    @Test
    fun badMoveIsRefused() {
        putOrder(2, 0, 1)
        val text = stored()
        val all = IntSet.wrap(0, 1, 2)
        val long = (0..1000).toList()
        val results =
            listOf(
                pages.move(listOf(2, 0, 1), setOf(7), 0, all, false, FIRST),
                pages.move(listOf(2, 0, 1), emptySet(), 0, all, false, FIRST),
                pages.move(listOf(2, 0, 0), setOf(0), 0, all, false, FIRST),
                pages.move(listOf(2, 0, -1), setOf(0), 0, all, false, FIRST),
                pages.move(listOf(2, 0, 1), setOf(0), 0, IntSet.wrap(-1), false, FIRST),
                pages.move(listOf(2, 0, 1), setOf(0), -1, all, false, FIRST),
                pages.move(listOf(2, 0, 1), setOf(0), 3, all, false, FIRST),
                pages.move(long, setOf(1000), 0, all, false, FIRST),
            )

        assertThat(results.toSet()).containsExactly(REFUSED)
        assertThat(stored()).isEqualTo(text)
    }

    @Test
    fun idsAboveTheBoundAreDamaged() {
        for (id in listOf(MAX_ID + 1, Int.MAX_VALUE)) {
            val damaged =
                listOf("""{"$FIRST":{"main":$id,"keep":[3]}}""", """{"$FIRST":{"keep":[3,$id]}}""")
            for (text in damaged) {
                prefs.putSync(HOME_PAGES.to(text))
                assertNothingStored()
                assertThat(move(listOf(0, 1), 1, 0)).isEqualTo(REFUSED)
                assertThat(stored()).isEqualTo(text)
            }

            prefs.putSync(HOME_PAGES.to("""{"$FIRST":{"keep":[3],"order":[$id,0]}}"""))
            assertThat(pages.kept()).isEqualTo(IntSet.wrap(3))
            assertThat(pages.lastKept()).isEqualTo(3)
            assertThat(pages.hasOrder()).isFalse()

            val text = stored()
            assertThat(move(listOf(0, id), 0, 1)).isEqualTo(REFUSED)
            assertThat(move(listOf(1, 0), 0, 0, withRows = IntSet.wrap(id))).isEqualTo(REFUSED)
            assertThrows(IllegalArgumentException::class.java) { pages.keep(IntSet.wrap(id)) }
            assertThrows(IllegalArgumentException::class.java) { pages.setMain(id) }
            assertThat(stored()).isEqualTo(text)
        }
    }

    @Test
    fun theBoundIsAnId() {
        prefs.putSync(
            HOME_PAGES.to("""{"$FIRST":{"main":$MAX_ID,"keep":[$MAX_ID],"order":[$MAX_ID,0]}}""")
        )
        assertThat(pages.main()).isEqualTo(MAX_ID)
        assertThat(pages.kept()).isEqualTo(IntSet.wrap(MAX_ID))
        assertThat(order()).isEqualTo(listOf(MAX_ID, 0))
        assertThat(pages.lastKept()).isEqualTo(MAX_ID)

        assertThat(move(listOf(MAX_ID, 0), 0, 0, withRows = IntSet.wrap(MAX_ID))).isEqualTo(STORED)
        assertThat(pages.keep(IntSet.wrap(MAX_ID))).isTrue()
        assertThat(pages.setMain(MAX_ID)).isTrue()
    }

    @Test
    fun hasOrderOnlyWithAStoredList() {
        pages.keep(IntSet.wrap(1))
        assertThat(pages.hasOrder()).isFalse()

        putOrder(2, 0)

        assertThat(pages.hasOrder()).isTrue()
        assertThat(pages.hasOrder(SECOND)).isFalse()
    }

    @Test
    fun lastKeptCountsTheOrder() {
        pages.keep(IntSet.wrap(1))
        putOrder(8, 0)

        assertThat(pages.lastKept()).isEqualTo(8)
    }

    @Test
    fun otherChangesCarryTheOrder() {
        putOrder(8, 0, 3)
        assertThat(pages.lastKept()).isEqualTo(8)

        assertThat(pages.keep(IntSet.wrap(3))).isTrue()
        assertThat(pages.setMain(3)).isTrue()
        assertThat(order()).containsExactly(8, 0, 3).inOrder()

        val snapshot = pages.snapshot()
        assertThat(pages.forget(IntSet.wrap(8, 3))).isTrue()
        assertThat(order()).containsExactly(0)
        assertThat(pages.lastKept()).isEqualTo(0)

        assertThat(pages.restore(snapshot)).isTrue()
        assertThat(order()).containsExactly(8, 0, 3).inOrder()

        assertThat(pages.copy(FIRST, SECOND)).isTrue()
        pages.clear(FIRST)
        assertNothingStored()
        assertThat(pages.sorted(IntSet.wrap(0, 3, 8), false, SECOND))
            .containsExactly(8, 0, 3)
            .inOrder()
    }

    @Test
    fun unreadableSnapshotIsReported() {
        assertThat(pages.restore("{")).isFalse()
    }

    @Test
    fun failedCommitPutsTheOldTextBack() {
        for (throws in listOf(false, true)) {
            for (before in listOf(null, """{"$SECOND":{"keep":[4]}}""")) {
                prefs.removeSync(HOME_PAGES)
                if (before != null) prefs.putSync(HOME_PAGES.to(before))
                val storage = FailingStorage(backedUp())
                val failing = failingPages(storage)

                storage.failures = 1
                storage.throws = throws
                assertThat(failing.move(listOf(0, 1), setOf(1), 0, IntSet(), false, FIRST))
                    .isEqualTo(FAILED)
                assertThat(backedUp().getString(HOME_PAGES.sharedPrefKey, null)).isEqualTo(before)

                storage.failures = 1
                assertThat(failing.keep(IntSet.wrap(2))).isFalse()
                assertThat(backedUp().getString(HOME_PAGES.sharedPrefKey, null)).isEqualTo(before)

                // Both were put back, so moves go on.
                assertThat(failing.move(listOf(0, 1), setOf(1), 0, IntSet(), false, FIRST))
                    .isEqualTo(STORED)
            }
        }
    }

    @Test
    fun noMoreMovesWhenTheOldTextCannotBePutBack() {
        val storage = FailingStorage(backedUp())
        val failing = failingPages(storage)
        storage.failures = 2

        assertThat(failing.move(listOf(0, 1), setOf(1), 0, IntSet(), false, FIRST))
            .isEqualTo(FAILED)
        assertThat(move(listOf(0, 1), 1, 0)).isEqualTo(REFUSED)
    }

    @Test
    fun damagedEntryIsNoEntry() {
        assertThat(pages.hasEntry(FIRST)).isFalse()
        prefs.putSync(HOME_PAGES.to("""{"$FIRST":{"main":"6"},"$SECOND":{"main":6}}"""))
        assertThat(pages.hasEntry(FIRST)).isFalse()
        assertThat(pages.hasEntry(SECOND)).isTrue()
    }

    @Test
    fun nothingIsStoredAfterARestoreCommit() {
        pages.keep(IntSet.wrap(1))
        var restored = ""

        pages.commitLayoutRestore {
            restored = """{"$FIRST":{"keep":[4]}}"""
            prefs.putSync(HOME_PAGES.to(restored))
        }

        assertThat(pages.keep(IntSet.wrap(2))).isFalse()
        assertThat(pages.setMain(4)).isFalse()
        assertThat(move(listOf(0, 4), 4, 0)).isEqualTo(REFUSED)
        assertThat(stored()).isEqualTo(restored)
    }

    @Test
    fun olderParseReadsTheSameMainAndKeep() {
        pages.keep(IntSet.wrap(2, 5))
        move(listOf(0, 2, 5), 5, 0)
        assertThat(order()).isNotEmpty()

        val (main, keep) = olderParse(stored())

        assertThat(main).isEqualTo(0)
        assertThat(keep).isEqualTo(IntSet.wrap(2, 5))
    }

    private fun move(
        shown: List<Int>,
        id: Int,
        index: Int,
        withRows: IntSet = IntSet(),
        pairs: Boolean = false,
    ) = pages.move(shown, setOf(id), index, withRows, pairs, openStore)

    private fun sorted(vararg ids: Int) = pages.sorted(IntSet.wrap(*ids), false)

    private fun stored() = prefs.get(HOME_PAGES)

    private fun putOrder(vararg ids: Int) {
        val entry = JSONObject().put("order", JSONArray(ids.toList()))
        prefs.putSync(HOME_PAGES.to(JSONObject().put(openStore, entry).toString()))
    }

    private fun order(): List<Int> {
        val order =
            JSONObject(stored()).optJSONObject(openStore)?.optJSONArray("order")
                ?: return emptyList()
        return List(order.length()) { order.getInt(it) }
    }

    @Suppress("DEPRECATION") private fun backedUp() = prefs.backedUpPrefs

    private fun failingPages(storage: FailingStorage) =
        HomePages(ProxyPrefs(context, storage)) { openStore }
            // The first use commits a copy of the preferences.
            .also { it.kept() }

    /** The reading of an entry before it had an order. */
    private fun olderParse(text: String): Pair<Int, IntSet> {
        val nothing = -1 to IntSet()
        val entry = JSONObject(text).optJSONObject(FIRST) ?: return nothing
        var main = -1
        if (entry.has("main")) {
            main = (entry.opt("main") as? Int)?.takeIf { it >= 0 } ?: return nothing
        }
        val keep = IntSet()
        if (entry.has("keep")) {
            val ids = entry.opt("keep") as? JSONArray ?: return nothing
            if (ids.length() > 100) return nothing
            for (i in 0 until ids.length()) {
                keep.add((ids.opt(i) as? Int)?.takeIf { it >= 0 } ?: return nothing)
            }
        }
        return main to keep
    }

    /**
     * Fails the next [failures] commits of the home pages, after the change in memory like the real
     * storage.
     */
    internal class FailingStorage(private val real: SharedPreferences) : SharedPreferences by real {
        var failures = 0
        var throws = false

        override fun edit(): SharedPreferences.Editor = FailingEditor(real.edit())

        private inner class FailingEditor(private val editor: SharedPreferences.Editor) :
            SharedPreferences.Editor by editor {
            private var hasPages = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                if (key == HOME_PAGES.sharedPrefKey) hasPages = true
                editor.putString(key, value)
                return this
            }

            override fun commit(): Boolean {
                editor.commit()
                if (!hasPages || failures == 0) return true
                failures--
                check(!throws) { "Failed commit" }
                return false
            }
        }
    }

    private fun assertNothingStored() {
        assertThat(pages.kept().isEmpty).isTrue()
        assertThat(pages.main()).isEqualTo(-1)
        assertThat(pages.lastKept()).isEqualTo(-1)
    }

    private companion object {
        const val FIRST = "launcher.db"
        const val SECOND = "launcher_free.db"
        const val MAX_ID = 1_000_000
    }
}
