/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.HOME_PAGES
import com.android.launcher3.util.IntSet
import com.android.launcher3.util.SandboxApplication
import com.google.common.truth.Truth.assertThat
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

    private fun assertNothingStored() {
        assertThat(pages.kept().isEmpty).isTrue()
        assertThat(pages.main()).isEqualTo(-1)
        assertThat(pages.lastKept()).isEqualTo(-1)
    }

    private companion object {
        const val FIRST = "launcher.db"
        const val SECOND = "launcher_free.db"
    }
}
