/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.widget

import android.app.Activity.RESULT_CANCELED
import android.app.Activity.RESULT_OK
import android.appwidget.AppWidgetProviderInfo.RESIZE_BOTH
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.os.UserHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherConstants.ActivityCodes.REQUEST_REPLACE_BIND
import com.android.launcher3.LauncherConstants.ActivityCodes.REQUEST_REPLACE_CONFIGURE
import com.android.launcher3.LauncherFiles.getGridDbFile
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.R
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.WorkspaceFreeMode.freeDbName
import com.android.launcher3.model.LayoutParserFactory
import com.android.launcher3.model.ModelDbController
import com.android.launcher3.model.WidgetSwap
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.util.ContentWriter
import com.android.launcher3.util.SandboxApplication
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock

/** Runs the controller on a real store with a fake launcher. */
@MediumTest
@RunWith(AndroidJUnit4::class)
class WidgetReplaceControllerTest {

    @get:Rule val context = SandboxApplication().withModelDependency()

    private lateinit var prefs: LauncherPrefs
    private lateinit var db: ModelDbController
    private lateinit var host: FakeHost
    private lateinit var controller: WidgetReplaceController

    private val old = widget(OLD_ITEM, OLD_WIDGET, Cells(0, 1, 1, 2, 2))

    @Before
    fun setUp() {
        prefs = LauncherPrefs.get(context)
        prefs.backedUpPrefs.edit().clear().commit()
        prefs.putSync(LauncherPrefs.DB_FILE.to(GRID))
        prefs.removeSync(LauncherPrefs.PENDING_WIDGET_ID)
        val idp: InvariantDeviceProfile = mock()
        db =
            ModelDbController(
                context,
                idp,
                prefs,
                UserCache.INSTANCE.get(context),
                LayoutParserFactory(context),
            ) {
                throw AssertionError("Unexpected legacy migration")
            }
        insert(old)
        host = FakeHost()
        controller = WidgetReplaceController(host)
    }

    @After
    fun tearDown() {
        prefs.removeSync(LauncherPrefs.PENDING_WIDGET_ID)
        prefs.backedUpPrefs.edit().clear().commit()
    }

    private fun widget(id: Int, widgetId: Int, cells: Cells) =
        LauncherAppWidgetInfo(widgetId, ComponentName("old", "old.Widget")).apply {
            this.id = id
            container = Favorites.CONTAINER_DESKTOP
            screenId = cells.page
            cellX = cells.x
            cellY = cells.y
            spanX = cells.spanX
            spanY = cells.spanY
            options = 3
        }

    private fun insert(info: LauncherAppWidgetInfo) {
        val writer = ContentWriter(context)
        info.onAddToDatabase(writer)
        writer.put(Favorites._ID, info.id)
        assertThat(db.insert(writer.getValues(context))).isEqualTo(info.id)
    }

    private fun provider(hasSetup: Boolean = false) =
        object : LauncherAppWidgetProviderInfo() {
            init {
                provider = NEW_PROVIDER
                if (hasSetup) configure = ComponentName("new", "new.Setup")
                spanX = 1
                spanY = 1
                minSpanX = 1
                minSpanY = 1
                maxSpanX = 5
                maxSpanY = 5
                resizeMode = RESIZE_BOTH
                providerInfo = ActivityInfo().apply { applicationInfo = ApplicationInfo() }
            }

            override fun getLabel(): String = "New"
        }

    private fun start(hasSetup: Boolean = false): Boolean {
        host.provider = provider(hasSetup)
        return controller.start(
            OLD_ITEM,
            PendingAddWidgetInfo(host.provider, Favorites.CONTAINER_WIDGETS_TRAY),
            Favorites.CONTAINER_WIDGETS_TRAY,
        )
    }

    /** The place of each widget, by its widget id. */
    private fun rows(): Map<Int, Cells> =
        db.query(
                arrayOf("appWidgetId", "screen", "cellX", "cellY", "spanX", "spanY"),
                null,
                null,
                null,
            )
            .use { c ->
                buildMap {
                    while (c.moveToNext()) {
                        put(
                            c.getInt(0),
                            Cells(c.getInt(1), c.getInt(2), c.getInt(3), c.getInt(4), c.getInt(5)),
                        )
                    }
                }
            }

    private fun pending() = prefs.get(LauncherPrefs.PENDING_WIDGET_ID)

    private fun assertOldWidgetStays() {
        assertThat(rows()).containsExactly(OLD_WIDGET, Cells(0, 1, 1, 2, 2))
        assertThat(host.deleted).containsExactly(NEW_WIDGET)
        assertThat(pending()).isEqualTo(-1)
        assertThat(controller.isOpen).isFalse()
    }

    private fun assertReplaced() {
        assertThat(rows()).containsExactly(NEW_WIDGET, Cells(0, 1, 1, 2, 2))
        assertThat(host.deleted).isEmpty()
        assertThat(pending()).isEqualTo(OLD_WIDGET)
        assertThat(controller.isOpen).isFalse()
    }

    /** What the next process has. */
    private fun newProcess(state: Bundle?) {
        controller = WidgetReplaceController(host)
        controller.restore(state)
    }

    @Test
    fun replacesInOneStepAndKeepsTheOldId() {
        assertThat(start()).isTrue()
        assertReplaced()
        assertThat(host.message).isEqualTo(R.string.replace_widget_done)
        assertThat(host.boundSize).isEqualTo(Pair(2, 2))
    }

    @Test
    fun nextReplacementCanAllocateBeforeDismissedIdIsReleased() {
        assertThat(start()).isTrue()
        val staleUndo = host.onUndo
        host.deferReleases = true
        assertThat(startAgain()).isTrue()
        staleUndo()
        assertThat(pending()).isEqualTo(NEW_WIDGET)
        host.releaseQueued()
        assertThat(host.deleted).containsExactly(OLD_WIDGET)
        assertThat(pending()).isEqualTo(NEW_WIDGET)
        assertThat(rows().keys).containsExactly(SECOND_WIDGET)
        host.dismiss()
        host.releaseQueued()
        assertThat(host.deleted).containsExactly(OLD_WIDGET, NEW_WIDGET)
        assertThat(pending()).isEqualTo(-1)
    }

    @Test
    fun supersededIdInTheOtherStoreIsKept() {
        WorkspaceFreeMode.copyStore(context, db.db, freeDbName(GRID))
        assertThat(start()).isTrue()
        host.deferReleases = true
        assertThat(startAgain()).isTrue()
        host.releaseQueued()
        assertThat(host.deleted).isEmpty()
        assertThat(pending()).isEqualTo(NEW_WIDGET)
    }

    @Test
    fun secondReplacementSurvivesRecreationWhileOldReleaseIsQueued() {
        assertThat(start()).isTrue()
        val staleUndo = host.onUndo
        host.deferReleases = true
        assertThat(startAgain(hasSetup = true)).isTrue()
        val saved = Bundle().also(controller::save)
        controller.onDestroy()
        newProcess(saved)
        staleUndo()
        host.releaseQueued()
        assertThat(host.deleted).containsExactly(OLD_WIDGET)
        assertThat(pending()).isEqualTo(SECOND_WIDGET)
        controller.onActivityResult(REQUEST_REPLACE_CONFIGURE, RESULT_OK)
        assertThat(rows().keys).containsExactly(SECOND_WIDGET)
        assertThat(pending()).isEqualTo(NEW_WIDGET)
    }

    @Test
    fun secondReplacementAfterRecreationCanTakeDismissedSlot() {
        assertThat(start()).isTrue()
        host.deferReleases = true
        controller.onDestroy()
        newProcess(null)
        assertThat(startAgain()).isTrue()
        host.releaseQueued()
        assertThat(host.deleted).containsExactly(OLD_WIDGET)
        assertThat(rows().keys).containsExactly(SECOND_WIDGET)
        assertThat(pending()).isEqualTo(NEW_WIDGET)
    }

    @Test
    fun undoInFlightRefusesSecondReplacement() {
        assertThat(start()).isTrue()
        host.deferSwap = true
        host.undo()
        assertThat(startAgain()).isFalse()
        assertThat(pending()).isEqualTo(OLD_WIDGET)
        // Recreation queues orphan cleanup behind the undo transaction on the model thread.
        host.deferReleases = true
        controller.onDestroy()
        newProcess(null)
        assertThat(startAgain()).isFalse()
        host.writeQueued()
        host.releaseQueued()
        assertOldWidgetStays()
    }

    private fun startAgain(hasSetup: Boolean = false): Boolean {
        host.provider = provider(hasSetup)
        host.nextId = SECOND_WIDGET
        return controller.start(
            host.current.id,
            PendingAddWidgetInfo(host.provider, Favorites.CONTAINER_WIDGETS_TRAY),
            Favorites.CONTAINER_WIDGETS_TRAY,
        )
    }

    @Test
    fun closedMessageReleasesTheOldId() {
        start()
        host.dismiss()
        assertThat(rows().keys).containsExactly(NEW_WIDGET)
        assertThat(host.deleted).containsExactly(OLD_WIDGET)
        assertThat(pending()).isEqualTo(-1)
    }

    @Test
    fun refusedPermissionKeepsTheOldWidget() {
        host.isBindAllowed = false
        start()
        assertThat(controller.isOpen).isTrue()
        assertThat(pending()).isEqualTo(NEW_WIDGET)
        assertThat(rows().keys).containsExactly(OLD_WIDGET)
        assertThat(controller.onActivityResult(REQUEST_REPLACE_BIND, RESULT_CANCELED)).isTrue()
        assertOldWidgetStays()
    }

    @Test
    fun allowedWidgetGetsItsSizeBeforeSetup() {
        host.isBindAllowed = false
        start(hasSetup = true)
        controller.onActivityResult(REQUEST_REPLACE_BIND, RESULT_OK)
        assertThat(host.calls)
            .containsExactly("startBind", "updateSize", "startConfigure")
            .inOrder()
        controller.onActivityResult(REQUEST_REPLACE_CONFIGURE, RESULT_OK)
        assertReplaced()
    }

    @Test
    fun cancelledSetupKeepsTheOldWidget() {
        start(hasSetup = true)
        assertThat(rows().keys).containsExactly(OLD_WIDGET)
        controller.onActivityResult(REQUEST_REPLACE_CONFIGURE, RESULT_CANCELED)
        assertOldWidgetStays()
    }

    @Test
    fun resultOfAnotherStepOrRequestIsIgnored() {
        assertThat(controller.onActivityResult(REQUEST_REPLACE_CONFIGURE, RESULT_OK)).isTrue()
        assertThat(controller.onActivityResult(1, RESULT_OK)).isFalse()
        start(hasSetup = true)
        controller.onActivityResult(REQUEST_REPLACE_BIND, RESULT_CANCELED)
        assertThat(controller.isOpen).isTrue()
        assertThat(host.deleted).isEmpty()
    }

    @Test
    fun secondStartIsIgnored() {
        start(hasSetup = true)
        assertThat(start()).isFalse()
        assertThat(pending()).isEqualTo(NEW_WIDGET)
    }

    @Test
    fun pausedProfileDoesNotStart() {
        host.isProfilePaused = true
        assertThat(start()).isFalse()
        assertThat(host.failures).isEqualTo(1)
        assertThat(pending()).isEqualTo(-1)
    }

    @Test
    fun restoredRequestContinuesAfterProcessDeath() {
        start(hasSetup = true)
        val state = Bundle().also(controller::save)
        newProcess(state)
        assertThat(controller.isOpen).isTrue()
        assertThat(host.deleted).isEmpty()
        controller.onActivityResult(REQUEST_REPLACE_CONFIGURE, RESULT_OK)
        assertReplaced()
    }

    @Test
    fun processDeathWithoutStateReleasesTheNewId() {
        start(hasSetup = true)
        newProcess(null)
        assertOldWidgetStays()
    }

    @Test
    fun processDeathWithOpenMessageReleasesTheOldId() {
        start()
        newProcess(Bundle().also(controller::save))
        assertThat(rows().keys).containsExactly(NEW_WIDGET)
        assertThat(host.deleted).containsExactly(OLD_WIDGET)
        assertThat(pending()).isEqualTo(-1)
    }

    @Test
    fun undoRestoresTheOldWidget() {
        start()
        host.undo()
        assertOldWidgetStays()
        assertThat(host.reloads).isEqualTo(1)
        db.query(arrayOf("_id", "options"), null, null, null).use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getInt(0)).isEqualTo(OLD_ITEM)
            assertThat(c.getInt(1)).isEqualTo(3)
        }
    }

    @Test
    fun undoUsesTheNextPlaceIfTheOldOneIsTaken() {
        start()
        db.delete("appWidgetId=$NEW_WIDGET", null)
        insert(widget(50, 60, Cells(0, 0, 0, 5, 5)))
        host.undo()
        assertThat(rows())
            .containsExactly(60, Cells(0, 0, 0, 5, 5), OLD_WIDGET, Cells(1, 0, 0, 2, 2))
    }

    @Test
    fun failedInsertKeepsTheOldRow() {
        db.db.execSQL(
            "CREATE TRIGGER fail BEFORE INSERT ON favorites BEGIN SELECT RAISE(ABORT, 'no'); END"
        )
        start()
        assertOldWidgetStays()
        assertThat(host.failures).isEqualTo(1)
    }

    @Test
    fun failedDeleteTakesTheNewRowBack() {
        db.db.execSQL(
            "CREATE TRIGGER fail BEFORE DELETE ON favorites BEGIN SELECT RAISE(ABORT, 'no'); END"
        )
        start()
        assertOldWidgetStays()
        assertThat(host.failures).isEqualTo(1)
    }

    @Test
    fun failedUndoIsOfferedAgain() {
        start()
        db.db.execSQL(
            "CREATE TRIGGER fail BEFORE INSERT ON favorites BEGIN SELECT RAISE(ABORT, 'no'); END"
        )
        host.undo()
        assertReplaced()
        assertThat(host.message).isEqualTo(R.string.replace_widget_failed)
        db.db.execSQL("DROP TRIGGER fail")
        host.undo()
        assertOldWidgetStays()
    }

    @Test
    fun changedOldWidgetCancels() {
        start(hasSetup = true)
        db.db.execSQL("UPDATE favorites SET appWidgetId=99")
        controller.onActivityResult(REQUEST_REPLACE_CONFIGURE, RESULT_OK)
        assertThat(rows().keys).containsExactly(99)
        assertThat(host.deleted).containsExactly(NEW_WIDGET)
        assertThat(host.failures).isEqualTo(1)
    }

    @Test
    fun changedStoreCancels() {
        start(hasSetup = true)
        host.otherStore = "other.db"
        controller.onActivityResult(REQUEST_REPLACE_CONFIGURE, RESULT_OK)
        assertOldWidgetStays()
        assertThat(host.failures).isEqualTo(1)
    }

    @Test
    fun lockedLayoutCancels() {
        start(hasSetup = true)
        host.isEditAllowed = false
        controller.onActivityResult(REQUEST_REPLACE_CONFIGURE, RESULT_OK)
        assertOldWidgetStays()
    }

    @Test
    fun idInTheOtherStoreIsKept() {
        WorkspaceFreeMode.copyStore(context, db.db, freeDbName(GRID))
        start()
        host.dismiss()
        assertThat(rows().keys).containsExactly(NEW_WIDGET)
        assertThat(host.deleted).isEmpty()
        assertThat(pending()).isEqualTo(-1)
    }

    @Test
    fun nothingIsReleasedIfTheOtherStoreCannotBeRead() {
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(freeDbName(GRID)), null).use {
            it.execSQL("CREATE TABLE other (a)")
        }
        start()
        host.dismiss()
        assertThat(host.deleted).isEmpty()
        assertThat(pending()).isEqualTo(OLD_WIDGET)
    }

    @Test
    fun reloadKeepsTheOffer() {
        start()
        val dismissedByReload = host.onDismissed
        controller.onBindingStarted()
        dismissedByReload()
        assertThat(host.deleted).isEmpty()
        controller.onBindingFinished()
        host.undo()
        assertOldWidgetStays()
    }

    @Test
    fun destroyedActivityReleasesTheOldId() {
        start()
        controller.onDestroy()
        assertThat(host.deleted).containsExactly(OLD_WIDGET)
        assertThat(pending()).isEqualTo(-1)
    }

    private inner class FakeHost : WidgetReplaceController.Host {
        lateinit var provider: LauncherAppWidgetProviderInfo
        var isBindAllowed = true
        var isProfilePaused = false
        var otherStore: String? = null
        var boundSize: Pair<Int, Int>? = null
        val calls = mutableListOf<String>()
        val deleted = mutableListOf<Int>()
        var reloads = 0
        var failures = 0
        var message = 0
        var onDismissed = {}
        var onUndo = {}
        var nextId = NEW_WIDGET
        var current = old
        var deferReleases = false
        var deferSwap = false
        private val releases = ArrayDeque<() -> Unit>()
        private var write: (() -> Unit)? = null

        fun releaseQueued() {
            while (releases.isNotEmpty()) releases.removeFirst()()
        }

        fun writeQueued() {
            deferSwap = false
            checkNotNull(write).invoke()
            write = null
        }

        fun dismiss() = onDismissed()

        fun undo() = onUndo()

        override val store
            get() = otherStore ?: db.openStoreName

        override val isDestroyed = false
        override var isEditAllowed = true
        override val isTwoPanels = false
        override val shownPages = setOf(0)
        override val pendingId
            get() = db.activePendingWidgetId

        override fun canStart() = isEditAllowed

        override fun isPaused(user: UserHandle) = isProfilePaused

        override fun findWidget(itemId: Int) = current.takeIf { it.id == itemId }

        override fun placement(store: String) =
            WidgetReplacePlacement(5, 5, isFirstRowPinned = false, isFreeLayout = false)

        override fun allocateId(provider: LauncherAppWidgetProviderInfo) =
            db.allocatePendingWidgetId { nextId }

        override fun setPendingId(id: Int) = db.setPendingWidgetId(id)

        override fun retire(id: Int) = db.retirePendingWidgetId(id)

        override fun release(id: Int) {
            if (id <= 0) return
            val release = { db.releaseWidgetId(id) { deleted.add(id) } }
            if (deferReleases) releases.add(release) else release()
        }

        override fun bind(
            id: Int,
            provider: LauncherAppWidgetProviderInfo,
            spanX: Int,
            spanY: Int,
        ): Boolean {
            boundSize = Pair(spanX, spanY)
            return isBindAllowed
        }

        override fun startBind(id: Int, provider: LauncherAppWidgetProviderInfo) {
            calls.add("startBind")
        }

        override fun startConfigure(id: Int) {
            calls.add("startConfigure")
        }

        override fun updateSize(id: Int, spanX: Int, spanY: Int) {
            calls.add("updateSize")
        }

        override fun boundProvider(id: Int, provider: ComponentName) = this.provider

        override fun finishOtherUndo() {}

        override fun swap(swap: WidgetSwap, onComplete: (WidgetSwap.Result) -> Unit) {
            if (deferSwap) {
                write = { this.swap(swap, onComplete) }
                return
            }
            val result =
                try {
                    if (db.swapWidget(swap)) WidgetSwap.Result.DONE else WidgetSwap.Result.REJECTED
                } catch (e: Exception) {
                    WidgetSwap.Result.FAILED
                }
            onComplete(result)
        }

        override fun runOnMain(action: () -> Unit) = action()

        override fun runWhenBackHome(action: () -> Unit) = action()

        override fun show(old: LauncherAppWidgetInfo, new: LauncherAppWidgetInfo): Boolean {
            current = new
            return true
        }

        override fun reload(page: Int) {
            reloads++
        }

        override fun removeEmptyPages() {}

        override fun showUndo(text: Int, onDismissed: () -> Unit, onUndo: () -> Unit) {
            message = text
            this.onDismissed = onDismissed
            this.onUndo = onUndo
        }

        override fun showFailure() {
            failures++
        }
    }

    private companion object {
        val GRID: String = getGridDbFile(5, 5)
        val NEW_PROVIDER = ComponentName("new", "new.Widget")
        const val OLD_ITEM = 7
        const val OLD_WIDGET = 21
        const val NEW_WIDGET = 22
        const val SECOND_WIDGET = 23
    }
}
