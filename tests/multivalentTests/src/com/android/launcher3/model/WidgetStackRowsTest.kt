/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.util.SparseArray
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import com.android.launcher3.LauncherModel
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.*
import com.android.launcher3.LauncherSettings.Favorites._ID
import com.android.launcher3.WorkspaceFreeMode.freeDbName
import com.android.launcher3.celllayout.CellPosMapper
import com.android.launcher3.logging.DumpManager
import com.android.launcher3.model.BgDataModel.ModificationSource.ModelTask
import com.android.launcher3.model.StackTestStore.APP_PAIR
import com.android.launcher3.model.StackTestStore.FIVE_ANCHOR
import com.android.launcher3.model.StackTestStore.FIVE_EARLY_MEMBER
import com.android.launcher3.model.StackTestStore.FIVE_MEMBER_A
import com.android.launcher3.model.StackTestStore.FIVE_MEMBER_B
import com.android.launcher3.model.StackTestStore.FIVE_PENDING_MEMBER
import com.android.launcher3.model.StackTestStore.FOLDER
import com.android.launcher3.model.StackTestStore.ICON
import com.android.launcher3.model.StackTestStore.PLAIN_WIDGET
import com.android.launcher3.model.StackTestStore.Row
import com.android.launcher3.model.StackTestStore.STACK_ROWS
import com.android.launcher3.model.StackTestStore.TWO_ANCHOR
import com.android.launcher3.model.StackTestStore.TWO_MEMBER
import com.android.launcher3.model.WidgetStackRows.POSITION_MASK
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.WorkspaceChangeEvent.FullRefresh
import com.android.launcher3.model.data.WorkspaceData.MutableWorkspaceData
import com.android.launcher3.model.repository.HomeScreenRepository
import com.android.launcher3.organizer.OrganizerTransactionContext
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.SQLiteTable
import com.android.launcher3.util.SandboxApplication
import com.android.launcher3.util.TestUtil
import com.android.launcher3.util.WidgetUtils
import com.android.launcher3.util.WriteProtectedSQLiteTable
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock

@MediumTest
@RunWith(AndroidJUnit4::class)
class WidgetStackRowsTest {
    @get:Rule val context = SandboxApplication().withModelDependency()

    private val state
        get() = context.appComponent.testableModelState

    private val controller
        get() = state.dbController

    private val prefs
        get() = LauncherPrefs.get(context)

    @After
    fun tearDown() {
        prefs.removeSync(LauncherPrefs.WORKSPACE_FREE_MODE)
    }

    private fun bothStores(test: () -> Unit) {
        val idp = context.appComponent.idp
        idp.numColumns = 5
        idp.numRows = 6
        DeviceGridState(idp).writeToPrefs(context)
        val grid = idp.dbFile
        StackTestStore.write(context, grid)
        StackTestStore.write(context, freeDbName(grid))
        for (free in listOf(false, true)) {
            prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(free))
            TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {
                controller.switchActiveStore()
                assertThat(controller.databaseName).isEqualTo(if (free) freeDbName(grid) else grid)
                test()
            }
        }
    }

    private fun rows() = StackTestStore.rows(context, controller.databaseName)

    private fun sql(statement: String) = controller.getTable().execSQL(statement)

    private fun selection(ids: Collection<Int>) = "$_ID IN (${ids.joinToString()})"

    private fun Row.promoted(anchor: Row) =
        copy(
            container = CONTAINER_DESKTOP,
            screen = anchor.screen,
            cellX = anchor.cellX,
            cellY = anchor.cellY,
            spanX = anchor.spanX,
            spanY = anchor.spanY,
            rank = anchor.rank,
            freeX = anchor.freeX,
            freeY = anchor.freeY,
            freeScale = anchor.freeScale,
            freeRotation = anchor.freeRotation,
            options = options and POSITION_MASK.inv(),
        )

    @Test
    fun deleteMemberKeepsGapsAndAllOtherRows() = bothStores {
        val before = rows()
        assertThat(controller.delete("$_ID = ?", arrayOf(FIVE_MEMBER_B.toString()))).isEqualTo(1)
        assertThat(rows()).isEqualTo(before - FIVE_MEMBER_B)
        assertThat(controller.delete("$_ID = $TWO_MEMBER", null)).isEqualTo(1)
        assertThat(rows()).isEqualTo(before - FIVE_MEMBER_B - TWO_MEMBER)
        assertThat(TWO_ANCHOR in WidgetStackRows.read(controller.getTable())).isFalse()
    }

    @Test
    fun deleteAnchorTakesOnlyPlacementAndClearsOnlyPosition() = bothStores {
        sql(
            """UPDATE $TABLE_NAME SET $SCREEN=9, $CELLX=3, $CELLY=1, $SPANX=3, $SPANY=4,
               $RANK=18, $FREEX=321, $FREEY=111, $FREE_SCALE=1.25, $FREE_ROTATION=-22.5
               WHERE $_ID=$FIVE_ANCHOR"""
        )
        sql("UPDATE $TABLE_NAME SET $OPTIONS=$OPTIONS | 0x10000001 WHERE $_ID=$FIVE_MEMBER_A")
        val before = rows()
        val members = WidgetStackRows.read(controller.getTable()).members.getValue(FIVE_ANCHOR)
        assertThat(members)
            .containsExactly(FIVE_MEMBER_A, FIVE_MEMBER_B, FIVE_PENDING_MEMBER, FIVE_EARLY_MEMBER)
            .inOrder()
        assertThat(controller.delete("$_ID=$FIVE_ANCHOR", null)).isEqualTo(1)
        val expected = before.toMutableMap()
        val anchor = expected.remove(FIVE_ANCHOR)!!
        expected[FIVE_MEMBER_A] = before.getValue(FIVE_MEMBER_A).promoted(anchor)
        for (id in members.drop(1)) expected[id] =
            before.getValue(id).copy(container = FIVE_MEMBER_A)
        assertThat(rows()).isEqualTo(expected)
    }

    @Test
    fun deleteTwoAnchorsAndFirstMemberTogether() = bothStores {
        val before = rows()
        val ids = listOf(FIVE_ANCHOR, TWO_ANCHOR, FIVE_MEMBER_A)
        assertThat(controller.delete(selection(ids), null)).isEqualTo(3)
        val expected = (before - ids).toMutableMap()
        expected[TWO_MEMBER] = before.getValue(TWO_MEMBER).promoted(before.getValue(TWO_ANCHOR))
        expected[FIVE_MEMBER_B] =
            before.getValue(FIVE_MEMBER_B).promoted(before.getValue(FIVE_ANCHOR))
        for (id in listOf(FIVE_EARLY_MEMBER, FIVE_PENDING_MEMBER)) {
            expected[id] = before.getValue(id).copy(container = FIVE_MEMBER_B)
        }
        assertThat(rows()).isEqualTo(expected)
    }

    @Test
    fun tiesUseIdEvenWhenMemberPrecedesAnchor() = bothStores {
        sql("UPDATE $TABLE_NAME SET $OPTIONS=$POSITION_MASK WHERE $CONTAINER=$FIVE_ANCHOR")
        val before = rows()
        val member = before.getValue(FIVE_EARLY_MEMBER)
        assertThat(WidgetStackRows.position(member.options)).isEqualTo(7)
        controller.newTransaction().use { t ->
            assertThat(WidgetStackRows.delete(t.db, listOf(FIVE_ANCHOR, FIVE_ANCHOR))).isEqualTo(1)
            t.commit()
        }
        assertThat(rows()[FIVE_EARLY_MEMBER])
            .isEqualTo(member.promoted(before.getValue(FIVE_ANCHOR)))
    }

    @Test
    fun brokenLinksFollowPromotionAndStayInvalid() = bothStores {
        val invalid =
            mapOf(
                81 to FOLDER,
                82 to 82,
                83 to FIVE_MEMBER_B,
                84 to 999,
                85 to FIVE_ANCHOR,
                86 to APP_PAIR,
                87 to FIVE_ANCHOR,
            )
        val profile = rows().getValue(FIVE_ANCHOR).profile
        for ((id, parent) in invalid) {
            val serial = if (id == 85) profile + 1 else profile
            val options = if (id == 87) 0 else POSITION_MASK
            sql(
                """INSERT INTO $TABLE_NAME ($_ID,$ITEM_TYPE,$CONTAINER,$PROFILE_ID,$OPTIONS)
                   VALUES ($id,$ITEM_TYPE_APPWIDGET,$parent,$serial,$options)"""
            )
        }
        val before = rows()
        assertThat(WidgetStackRows.read(controller.getTable()).invalid).isEqualTo(invalid.keys)
        assertThat(controller.delete("$_ID=$FIVE_ANCHOR", null)).isEqualTo(1)
        val expected = before.filterKeys { it in invalid }.toMutableMap()
        expected[83] = before.getValue(83).copy(container = FIVE_MEMBER_A, options = 0)
        for (id in listOf(85, 87)) expected[id] =
            before.getValue(id).copy(container = FIVE_MEMBER_A)
        assertThat(rows().filterKeys { it in invalid }).isEqualTo(expected)
        assertThat(WidgetStackRows.read(controller.getTable()).invalid).isEqualTo(invalid.keys)
    }

    private fun forbidPromotion() {
        sql(
            """CREATE TRIGGER no_promotion BEFORE UPDATE OF $CONTAINER ON $TABLE_NAME
               BEGIN SELECT RAISE(ABORT, 'unexpected promotion'); END"""
        )
    }

    @Test
    fun deleteAllAndEmptyStoreNeverPromote() = bothStores {
        forbidPromotion()
        val before = rows()
        controller.newTransaction().use {
            assertThat(controller.delete(null, null)).isEqualTo(before.size)
        }
        assertThat(rows()).isEqualTo(before)
        assertThat(controller.delete(selection(STACK_ROWS), null)).isEqualTo(STACK_ROWS.size)
        val remaining = before - STACK_ROWS
        assertThat(rows()).isEqualTo(remaining)
        assertThat(controller.delete(null, null)).isEqualTo(remaining.size)
        assertThat(rows()).isEmpty()
    }

    @Test
    fun failureReparentingRollsBackPromotionAndDeletion() = bothStores {
        sql(
            """CREATE TRIGGER fail_reparent BEFORE UPDATE OF $CONTAINER ON $TABLE_NAME
               WHEN NEW.$CONTAINER = $FIVE_MEMBER_A
               BEGIN SELECT RAISE(ABORT, 'failed reparent'); END"""
        )
        val before = rows()
        val where = selection(listOf(TWO_ANCHOR, FIVE_ANCHOR))
        assertThat(controller.delete(where, null)).isEqualTo(0)
        assertThat(rows()).isEqualTo(before)
        assertThrows(SQLiteException::class.java) {
            controller.newTransaction().use {
                controller.delete(where, null)
                it.commit()
            }
        }
        assertThat(rows()).isEqualTo(before)
    }

    private fun writer() =
        ModelWriter(
                context,
                state.model,
                state.dataModel,
                CellPosMapper.DEFAULT,
                BgDataModel.ModificationSource.ModelTask,
                mock(),
                null,
            )
            .createTransactionContext(IModelWriter.ChangeLog())

    @Test
    fun writerDeletesOverAThousandIdsWithoutIntermediatePromotion() = bothStores {
        forbidPromotion()
        val expected = rows() - STACK_ROWS
        controller.newTransaction().use { t ->
            val ids = STACK_ROWS + (1000..2050)
            for (id in 1000..2050) {
                sql("INSERT INTO $TABLE_NAME ($_ID,$ITEM_TYPE) VALUES ($id,$ITEM_TYPE_APPLICATION)")
            }
            val items = ids.map { rowId -> ItemInfo().apply { id = rowId } }
            writer().deleteItemsFromDatabase(items, "batch")
            t.commit()
        }
        assertThat(rows()).isEqualTo(expected)
    }

    @Test
    fun organizerRequiresEveryStoredStackRowBeforeRemovingPage() = bothStores {
        sql("UPDATE $TABLE_NAME SET $SCREEN=8 WHERE $CONTAINER=$FIVE_ANCHOR")
        forbidPromotion()
        val before = rows()
        val items = SparseArray<ItemInfo>()
        for (row in before.values) {
            if (row.id !in STACK_ROWS && row.id != PLAIN_WIDGET) continue
            items.put(
                row.id,
                ItemInfo().apply {
                    id = row.id
                    container = row.container
                    screenId = row.screen
                    itemType = row.itemType
                },
            )
        }
        val repo = HomeScreenRepository()
        for (missing in listOf(FIVE_PENDING_MEMBER, FIVE_ANCHOR)) {
            val partial = items.clone().apply { remove(missing) }
            state.dataModel.dataLoadComplete(partial, "partial")
            repo.dispatchWorkspaceDataChange(state.dataModel.itemsIdMap.copy(), FullRefresh("page"))
            val organizer =
                OrganizerTransactionContext(
                    writer(),
                    context,
                    state.dataModel,
                    mock(),
                    repo,
                    controller,
                )
            assertThrows(IllegalStateException::class.java) { organizer.deleteScreen(0) }
            assertThat(rows()).isEqualTo(before)
        }
        state.dataModel.dataLoadComplete(items, "page")
        repo.dispatchWorkspaceDataChange(state.dataModel.itemsIdMap.copy(), FullRefresh("page"))
        controller.newTransaction().use { t ->
            OrganizerTransactionContext(
                    writer(),
                    context,
                    state.dataModel,
                    mock(),
                    repo,
                    controller,
                )
                .deleteScreen(0)
            t.commit()
        }
        assertThat(rows()).isEqualTo(before - STACK_ROWS - PLAIN_WIDGET)
    }

    @Test
    fun swapRejectsAnchorAndMemberEvenWhenMissingRowWouldBeAllowed() = bothStores {
        val before = rows()
        val provider = WidgetUtils.findWidgetProvider(false).provider
        for (id in listOf(TWO_ANCHOR, TWO_MEMBER)) {
            val removed = LauncherAppWidgetInfo(before.getValue(id).widgetId, provider)
            removed.id = id
            val added = LauncherAppWidgetInfo(9000, provider)
            val swap =
                WidgetSwap(controller.databaseName, removed, false, added) { _, _ ->
                    error("Stack swap reached placement")
                }
            assertThat(controller.swapWidget(swap)).isFalse()
            val plain = LauncherAppWidgetInfo(before.getValue(PLAIN_WIDGET).widgetId, provider)
            plain.id = PLAIN_WIDGET
            val reverse =
                WidgetSwap(controller.databaseName, plain, true, removed) { _, _ ->
                    error("Stack swap reached placement")
                }
            assertThat(controller.swapWidget(reverse)).isFalse()
        }
        assertThat(rows()).isEqualTo(before)
    }

    @Test
    fun providerRefusesNewLinksAndStructuralUpdatesAtomically() = bothStores {
        val provider = ModelProxyProvider(context, state.model, controller, mock(), mock())
        val before = rows()
        val insert =
            ContentValues().apply {
                put(_ID, 9000)
                put(ITEM_TYPE, ITEM_TYPE_APPWIDGET)
                put(APPWIDGET_ID, 9010)
                put(CONTAINER, PLAIN_WIDGET)
                put(OPTIONS, POSITION_MASK)
            }
        val uri = Uri.parse("content://launcher/favorites")
        assertThat(provider.insertItem(uri, insert)).isNull()
        val alternate = ContentValues(insert)
        alternate.remove(CONTAINER)
        alternate.put(CONTAINER.uppercase(), TWO_ANCHOR.toString())
        assertThat(provider.insertItem(uri, alternate)).isNull()

        fun update(id: Int, column: String, value: Int): Int {
            val values = ContentValues().apply { put(column, value) }
            return provider.updateItems(values, "$_ID = ?", arrayOf(id.toString()))
        }
        assertThat(update(ICON, CONTAINER, PLAIN_WIDGET)).isEqualTo(0)
        assertThat(update(PLAIN_WIDGET, CONTAINER, TWO_ANCHOR)).isEqualTo(0)
        assertThat(update(FOLDER, ITEM_TYPE, ITEM_TYPE_APPWIDGET)).isEqualTo(0)
        for (id in listOf(TWO_ANCHOR, TWO_MEMBER)) {
            assertThat(update(id, _ID, 8000)).isEqualTo(0)
            assertThat(update(id, CONTAINER, FOLDER)).isEqualTo(0)
            assertThat(update(id, PROFILE_ID, -9)).isEqualTo(0)
            assertThat(update(id, ITEM_TYPE, ITEM_TYPE_APPLICATION)).isEqualTo(0)
            assertThat(update(id, OPTIONS, POSITION_MASK)).isEqualTo(0)
        }
        val changes = ContentValues().apply { put(OPTIONS, 1) }
        assertThat(provider.updateItems(changes, selection(listOf(TWO_MEMBER, ICON)), null))
            .isEqualTo(0)
        assertThat(rows()).isEqualTo(before)
        for (id in listOf(TWO_ANCHOR, TWO_MEMBER)) {
            val options = before.getValue(id).options or 1
            assertThat(update(id, OPTIONS, options)).isEqualTo(1)
            assertThat(rows().getValue(id).options).isEqualTo(options)
            assertThat(update(id, RESTORED, 7)).isEqualTo(1)
        }
        assertThat(update(ICON, CONTAINER, FOLDER)).isEqualTo(1)
        insert.put(ITEM_TYPE, ITEM_TYPE_APPLICATION)
        insert.put(CONTAINER, FOLDER)
        val inserted = provider.insertItem(uri, insert)!!
        assertThat(rows().getValue(inserted.lastPathSegment!!.toInt()).container).isEqualTo(FOLDER)
    }

    @Test
    fun withoutStacksMatchesDirectDelete() = bothStores {
        sql("DELETE FROM $TABLE_NAME WHERE ${selection(STACK_ROWS)}")
        val before = rows()
        val where = "$CONTAINER = ? OR $_ID = ?"
        val args = arrayOf(FOLDER.toString(), PLAIN_WIDGET.toString())
        // Roll back the old delete so the controller gets the identical store.
        val remaining =
            controller.newTransaction().use { t ->
                t.db.delete(TABLE_NAME, where, args)
                controller.getTable().query(arrayOf(_ID)) {
                    buildSet { while (moveToNext()) add(getInt(0)) }
                }
            }
        assertThat(controller.delete(where, args)).isEqualTo(before.size - remaining.size)
        assertThat(rows()).isEqualTo(before.filterKeys { it in remaining })
        assertThat(controller.delete(where, args)).isEqualTo(0)
    }
}

@RunWith(AndroidJUnit4::class)
class WidgetStackStorageTest {
    private fun inStore(test: (SQLiteTable) -> Unit) {
        SQLiteDatabase.create(null).use { db ->
            addTableToDb(db, 0, false)
            val table = WriteProtectedSQLiteTable(db, TABLE_NAME)
            val slot = 1 shl POSITION_MASK.countTrailingZeroBits()
            table.execSQL(
                """INSERT INTO $TABLE_NAME
                   ($_ID,$ITEM_TYPE,$CONTAINER,$SCREEN,$APPWIDGET_ID,$OPTIONS) VALUES
                   (1,4,$CONTAINER_DESKTOP,0,101,0),
                   (2,4,$CONTAINER_DESKTOP,1,102,0),
                   (3,4,2,9,101,$slot),
                   (4,4,2,9,104,$slot),
                   (5,4,2,9,105,0),
                   (6,4,4,9,106,$slot)"""
            )
            test(table)
        }
    }

    @Test
    fun ordinaryDeleteSkipsDuplicateAndCarriesBrokenLinks() = inStore { table ->
        assertThat(WidgetStackRows.read(table).members[2]).isEqualTo(listOf(3, 4))
        assertThat(WidgetStackRows.delete(table, "$_ID=2", null)).isEqualTo(1)
        val after = WidgetStackRows.read(table)
        assertThat(after.members).containsExactly(4, listOf(3))
        assertThat(after.brokenLinks).containsExactly(5, 6)
        table.query(arrayOf(_ID), "$CONTAINER=4") {
            assertThat(buildSet { while (moveToNext()) add(getInt(0)) }).containsExactly(3, 5, 6)
        }
    }

    @Test
    fun deletedOwnerDoesNotMakeFirstMemberADuplicate() = inStore { table ->
        WidgetStackRows.delete(table, "$_ID IN (1,2)", null)
        assertThat(WidgetStackRows.read(table).members).containsExactly(3, listOf(4))
    }

    @Test
    fun allDuplicatesStillGetAParent() = inStore { table ->
        table.execSQL("UPDATE $TABLE_NAME SET $APPWIDGET_ID=101 WHERE $_ID=4")
        WidgetStackRows.delete(table, "$_ID=2", null)
        val after = WidgetStackRows.read(table)
        assertThat(after.members).containsExactly(3, listOf(4))
    }

    @Test
    fun oldDeviceNumbersOnlyCountAfterAllocation() {
        for (row in listOf(1, 3)) {
            val invalid = LauncherAppWidgetInfo.FLAG_ID_NOT_VALID
            val allocated = invalid or LauncherAppWidgetInfo.FLAG_ID_ALLOCATED
            for (flags in listOf(invalid, allocated)) {
                inStore { table ->
                    table.execSQL("UPDATE $TABLE_NAME SET $RESTORED=$flags WHERE $_ID=$row")
                    WidgetStackRows.delete(table, "$_ID=2", null)
                    val next = if (flags == allocated) 4 else 3
                    assertThat(WidgetStackRows.read(table).members.keys).containsExactly(next)
                }
            }
        }
    }

    private fun SQLiteTable.preventCommitOfDelete(id: Int) {
        execSQL("PRAGMA foreign_keys=ON")
        execSQL(
            """CREATE TABLE child (owner INTEGER REFERENCES $TABLE_NAME($_ID)
               DEFERRABLE INITIALLY DEFERRED)"""
        )
        execSQL("INSERT INTO child VALUES ($id)")
    }

    @Test
    fun withoutStacksFailedImplicitCommitLeavesTheRow() = inStore { table ->
        table.execSQL("DELETE FROM $TABLE_NAME WHERE $_ID > 1")
        table.preventCommitOfDelete(1)
        val where = "$_ID=?"
        val args = arrayOf("1")
        assertThat(WidgetStackRows.delete(table, where, args)).isEqualTo(0)
        assertThat(table.query(arrayOf(_ID)) { count }).isEqualTo(1)
        table.execSQL("DELETE FROM child")
        assertThat(WidgetStackRows.delete(table, where, args)).isEqualTo(1)
    }

    @Test
    fun failedMemberUpdateRollsBackPromotionAndAllowsRetry() = inStore { table ->
        fun rows() =
            table.query(null, sortOrder = _ID) {
                buildList { while (moveToNext()) add(List(columnCount) { getString(it) }) }
            }
        val before = rows()
        table.execSQL(
            """CREATE TRIGGER fail_member BEFORE UPDATE OF $CONTAINER ON $TABLE_NAME
               WHEN OLD.$_ID=3 AND NEW.$CONTAINER=4
               BEGIN SELECT RAISE(ABORT, 'failed member update'); END"""
        )
        assertThat(WidgetStackRows.delete(table, "$_ID=2", null)).isEqualTo(0)
        assertThat(rows()).isEqualTo(before)
        table.execSQL("DROP TRIGGER fail_member")
        assertThat(WidgetStackRows.delete(table, "$_ID=2", null)).isEqualTo(1)
        assertThat(WidgetStackRows.read(table).members).containsExactly(4, listOf(3))
    }

    @Test
    fun failedReparentRollsBackAnchorAndBrokenLinks() = inStore { table ->
        table.execSQL(
            """CREATE TRIGGER fail BEFORE UPDATE OF $CONTAINER ON $TABLE_NAME
               WHEN NEW.$_ID=5 BEGIN SELECT RAISE(ABORT, 'broken link'); END"""
        )
        assertThat(WidgetStackRows.delete(table, "$_ID=2", null)).isEqualTo(0)
        assertThat(WidgetStackRows.read(table).members).containsExactly(2, listOf(3, 4))
        assertThrows(SQLiteException::class.java) {
            table.newTransaction().use {
                table.execSQL("DELETE FROM $TABLE_NAME WHERE $_ID=1")
                WidgetStackRows.delete(table, "$_ID=2", null)
                it.commit()
            }
        }
        assertThat(table.query(arrayOf(_ID)) { count }).isEqualTo(6)
        assertThat(WidgetStackRows.read(table).members).containsExactly(2, listOf(3, 4))
    }

    @Test
    fun resizeUsesLastCompletedLoadUntilReplacementOrDeleteAll() {
        val dump = DumpManager()
        val bg = BgDataModel(mock(), { mock() }, dump, mock())
        val model =
            LauncherModel(
                mock(),
                mock(),
                mock(),
                mock(),
                null,
                mock(),
                mock(),
                mock(),
                mock(),
                bg,
                mock(),
                mock(),
                mock(),
                mock(),
                dump,
            )
        val anchor =
            LauncherAppWidgetInfo().apply {
                id = 1
                container = CONTAINER_DESKTOP
            }
        val member =
            LauncherAppWidgetInfo().apply {
                id = 2
                container = anchor.id
                options = POSITION_MASK
            }
        val stack =
            SparseArray<ItemInfo>().apply {
                put(anchor.id, anchor)
                put(member.id, member)
            }
        bg.dataLoadComplete(stack, "initial")
        assertThat(model.widgetStackMembers(anchor)).containsExactly(member)
        bg.clear(forReload = true)
        assertThat(model.widgetStackMembers(anchor)).isNull()
        assertThat(bg.itemsIdMap.count()).isEqualTo(0)
        assertThat(model.isWidgetStackAnchor(anchor)).isTrue()
        bg.updateItems(listOf(anchor), ModelTask)
        assertThat(model.isWidgetStackAnchor(anchor)).isTrue()
        bg.clear(forReload = true) // Stopped load.
        bg.updateAndDispatchItem(anchor, ModelTask)
        assertThat(model.isWidgetStackAnchor(anchor)).isTrue()
        bg.dataLoadComplete(SparseArray<ItemInfo>().apply { put(anchor.id, anchor) }, "plain")
        assertThat(model.isWidgetStackAnchor(anchor)).isFalse()
        bg.addItems(mock(), listOf(member), ModelTask)
        assertThat(model.isWidgetStackAnchor(anchor)).isTrue()
        (bg.itemsIdMap as MutableWorkspaceData).modifyItems { remove(member.id) }
        assertThat(model.isWidgetStackAnchor(anchor)).isFalse()

        bg.dataLoadComplete(stack, "again")
        bg.clear(forReload = true)
        ModelWriter(
                mock(),
                model,
                bg,
                CellPosMapper.DEFAULT,
                ModelTask,
                mock(),
                null,
                Runnable::run,
            )
            .createTransactionContext(IModelWriter.ChangeLog())
            .deleteAllItems()
        assertThat(model.isWidgetStackAnchor(anchor)).isFalse()
        bg.addItems(mock(), listOf(anchor, member), ModelTask)
        assertThat(model.isWidgetStackAnchor(anchor)).isTrue()
        bg.dataLoadComplete(SparseArray(), "empty")
        assertThat(model.isWidgetStackAnchor(anchor)).isFalse()
    }

    @Test
    fun modifyItemsPublishesNewImmutableGroups() {
        val data = MutableWorkspaceData()
        val anchor =
            LauncherAppWidgetInfo().apply {
                id = 1
                container = CONTAINER_DESKTOP
            }
        val child =
            LauncherAppWidgetInfo().apply {
                id = 2
                container = 1
                options = POSITION_MASK
            }
        data.modifyItems {
            put(1, anchor)
            put(2, child)
        }
        val first = data.widgetStacks
        val copy = data.copy()
        data.modifyItems { remove(2) }
        assertThat(data.widgetStacks).isEmpty()
        assertThat(first).containsExactly(1, listOf(2))
        assertThat(copy.widgetStacks).isEqualTo(first)
        assertThrows(UnsupportedOperationException::class.java) { (first as MutableMap).clear() }
        assertThrows(UnsupportedOperationException::class.java) {
            (first.getValue(1) as MutableList).clear()
        }
    }
}
