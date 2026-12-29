/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.pm.LauncherApps
import android.os.Process
import android.os.UserManager
import android.util.LongSparseArray
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.*
import com.android.launcher3.LauncherSettings.Favorites._ID
import com.android.launcher3.WorkspaceFreeMode.freeDbName
import com.android.launcher3.backuprestore.LauncherRestoreEventLogger.RestoreError
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.model.StackTestStore.FIVE_ANCHOR
import com.android.launcher3.model.StackTestStore.FIVE_EARLY_MEMBER
import com.android.launcher3.model.StackTestStore.FIVE_MEMBER_A
import com.android.launcher3.model.StackTestStore.FIVE_MEMBER_B
import com.android.launcher3.model.StackTestStore.FIVE_PENDING_MEMBER
import com.android.launcher3.model.StackTestStore.HIDDEN_ANCHOR
import com.android.launcher3.model.StackTestStore.HIDDEN_ANCHOR_MEMBER
import com.android.launcher3.model.StackTestStore.HIDDEN_PACKAGE
import com.android.launcher3.model.StackTestStore.PLAIN_WIDGET
import com.android.launcher3.model.StackTestStore.Row
import com.android.launcher3.model.StackTestStore.STACK_ROWS
import com.android.launcher3.model.StackTestStore.TWO_ANCHOR
import com.android.launcher3.model.StackTestStore.TWO_MEMBER
import com.android.launcher3.model.WidgetStackRows.POSITION_MASK
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.LoaderParams
import com.android.launcher3.pm.UserCache
import com.android.launcher3.pm.UserCache.UserChangeEvent
import com.android.launcher3.preview.PreviewContext
import com.android.launcher3.provider.LauncherDbUtils.selectionForWorkspaceScreen
import com.android.launcher3.provider.RestoreDbTask
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.IntSet
import com.android.launcher3.util.LauncherLayoutBuilder
import com.android.launcher3.util.ModelTestExtensions.loadModelSync
import com.android.launcher3.util.SafeCloseable
import com.android.launcher3.util.SandboxApplication
import com.android.launcher3.util.TestUtil
import com.android.launcher3.util.WidgetUtils
import com.android.launcher3.util.rule.MockUsersRule
import com.android.launcher3.util.rule.MockUsersRule.MockUser
import com.android.launcher3.widget.LauncherWidgetHolder
import com.android.launcher3.widget.LauncherWidgetHolder.WidgetHolderFactory
import com.android.launcher3.widget.WidgetInflater
import com.android.tools.dagger.mutation.annotations.BindValue
import com.android.tools.dagger.mutation.annotations.MutatedComponent
import com.android.users.UserType
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mock
import org.mockito.junit.MockitoJUnit
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@MediumTest
@RunWith(AndroidJUnit4::class)
@MutatedComponent(target = LauncherAppComponent::class)
class StackLoaderTest {
    @get:Rule val mockitoRule = MockitoJUnit.rule()
    @get:Rule(order = 1) val context = SandboxApplication().withModelDependency()
    @get:Rule(order = 2) val users = MockUsersRule(context)

    @BindValue @Mock lateinit var widgetHolderFactory: WidgetHolderFactory
    @BindValue @Mock lateinit var hiddenApps: HiddenApps
    @BindValue @Mock lateinit var params: LoaderParams
    @Mock lateinit var holder: LauncherWidgetHolder

    private lateinit var widgetManager: AppWidgetManager
    private val items
        get() = context.appComponent.testableModelState.dataModel.itemsIdMap

    /** Ids that the loader gave back to the widget host. */
    private val releasedIds = mutableSetOf<Int>()

    private lateinit var grid: String
    private lateinit var free: String
    private lateinit var gridBefore: Map<Int, StackTestStore.Row>
    private lateinit var freeBefore: Map<Int, StackTestStore.Row>

    private val prefs
        get() = LauncherPrefs.get(context)

    @Before
    fun setUp() {
        whenever(params.workspaceSelection).thenReturn("")
        whenever(params.sanitizeData).thenReturn(true)
        whenever(params.loadNonWorkspaceItems).thenReturn(true)
        whenever(hiddenApps.isHidden(eq(HIDDEN_PACKAGE), any())).thenReturn(true)
        whenever(hiddenApps.observe(any())).thenReturn(SafeCloseable {})
        context.initDaggerComponent(mutatedComponentBuilder())

        widgetManager = context.spyService(AppWidgetManager::class.java)
        doReturn(WidgetUtils.findWidgetProvider(false))
            .whenever(widgetManager)
            .getAppWidgetInfo(any())

        val idp = context.appComponent.idp
        idp.numColumns = 5
        idp.numRows = 6
        idp.numDatabaseHotseatIcons = 5
        grid = idp.dbFile
        free = freeDbName(grid)
        DeviceGridState(idp).writeToPrefs(context)
        clearPrefs()

        StackTestStore.write(context, grid)
        StackTestStore.write(context, free)
        gridBefore = StackTestStore.rows(context, grid)
        freeBefore = StackTestStore.rows(context, free)

        val hostIds =
            (gridBefore.values + freeBefore.values).map { it.widgetId }.filter { it > 0 }.toSet()
        whenever(widgetHolderFactory.newInstance(any())).thenReturn(holder)
        doAnswer { hostIds.minus(releasedIds).toIntArray() }.whenever(holder).appWidgetIds
        doAnswer<Unit> {
                releasedIds.add(it.getArgument(0))
                Unit
            }
            .whenever(holder)
            .deleteAppWidgetId(any())
    }

    @After fun tearDown() = clearPrefs()

    private fun clearPrefs() {
        prefs.removeSync(LauncherPrefs.WORKSPACE_FREE_MODE)
        prefs.removeSync(LauncherPrefs.PENDING_WIDGET_ID)
        // A flag left by another test would replace the store with the default layout.
        prefs.backedUpPrefs
            .edit()
            .remove("EMPTY_DATABASE_CREATED")
            .remove("EMPTY_DATABASE_CREATED@$grid")
            .remove("EMPTY_DATABASE_CREATED@$free")
            .commit()
    }

    private fun load(freeLayout: Boolean) {
        prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(freeLayout))
        val state = context.appComponent.testableModelState
        TestUtil.runOnExecutorSync(MODEL_EXECUTOR) { state.dbController.switchActiveStore() }
        state.model.loadModelSync()
    }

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

    private fun Map<Int, Row>.withHiddenRemoved() =
        this - HIDDEN_ANCHOR +
            (HIDDEN_ANCHOR_MEMBER to
                getValue(HIDDEN_ANCHOR_MEMBER).promoted(getValue(HIDDEN_ANCHOR)))

    private fun checkWidget(row: Row) {
        val item = items[row.id] as LauncherAppWidgetInfo
        assertThat(item.container).isEqualTo(row.container)
        assertThat(item.appWidgetId).isEqualTo(row.widgetId)
        assertThat(item.providerName.flattenToString()).isEqualTo(row.provider)
        assertThat(item.options).isEqualTo(row.options)
        assertThat(item.restoreStatus).isEqualTo(row.restored)
        assertThat(item.screenId).isEqualTo(row.screen)
        assertThat(item.cellX).isEqualTo(row.cellX)
        assertThat(item.cellY).isEqualTo(row.cellY)
        assertThat(item.spanX).isEqualTo(row.spanX)
        assertThat(item.spanY).isEqualTo(row.spanY)
        assertThat(item.rank).isEqualTo(row.rank)
        assertThat(item.freeX).isEqualTo(row.freeX)
        assertThat(item.freeY).isEqualTo(row.freeY)
        assertThat(item.freeScale).isEqualTo(row.freeScale)
        assertThat(item.freeRotation).isEqualTo(row.freeRotation)
    }

    private fun bothStores(vararg statements: String, check: (Map<Int, Row>) -> Unit) {
        for (freeLayout in listOf(false, true)) {
            val name = if (freeLayout) free else grid
            DatabaseHelper(context, name) {}
                .use { helper -> statements.forEach { helper.writableDatabase.execSQL(it) } }
            val before = StackTestStore.rows(context, name)
            load(freeLayout)
            check(before)
            val after = StackTestStore.rows(context, name)
            val snapshot = items.copy()
            load(freeLayout)
            assertThat(StackTestStore.rows(context, name)).isEqualTo(after)
            assertThat(items.widgetStacks).isEqualTo(snapshot.widgetStacks)
            assertThat(items.map { it.id }).isEqualTo(snapshot.map { it.id })
        }
    }

    private fun rows() =
        StackTestStore.rows(
            context,
            context.appComponent.testableModelState.dbController.databaseName,
        )

    private val ordered =
        listOf(FIVE_MEMBER_A, FIVE_MEMBER_B, FIVE_PENDING_MEMBER, FIVE_EARLY_MEMBER)

    private fun verifyNoBind() {
        verify(holder, never()).allocateAppWidgetId()
        verify(widgetManager, never()).bindAppWidgetIdIfAllowed(any(), any(), any(), anyOrNull())
    }

    @Test
    fun bothLayoutsKeepRowsAndPublishOnlyNonEmptyGroups() =
        bothStores(
            """UPDATE $TABLE_NAME SET $RANK=17, $FREEX=321, $FREEY=172, $FREE_SCALE=1.25,
           $FREE_ROTATION=12 WHERE $_ID=$HIDDEN_ANCHOR""",
            """UPDATE $TABLE_NAME SET $RANK=9, $SCREEN=7, $CELLX=4, $CELLY=5, $SPANX=1,
           $FREEX=212, $FREEY=16, $FREE_SCALE=1.2, $FREE_ROTATION=-10,
           $OPTIONS=$OPTIONS | 1 WHERE $_ID IN ($HIDDEN_ANCHOR_MEMBER,$FIVE_EARLY_MEMBER)""",
        ) { before ->
            val expected = before.withHiddenRemoved()
            assertThat(rows()).isEqualTo(expected)
            assertThat(items.map { it.id }).containsAtLeastElementsIn(expected.keys)
            assertThat(items[HIDDEN_ANCHOR]).isNull()
            assertThat(items.widgetStacks)
                .containsExactly(TWO_ANCHOR, listOf(TWO_MEMBER), FIVE_ANCHOR, ordered)
            assertThat(items.copy().widgetStacks).isEqualTo(items.widgetStacks)
            val model = context.appComponent.testableModelState.model
            assertThat(model.isWidgetStackAnchor(items[TWO_ANCHOR]!!)).isTrue()
            assertThat(model.isWidgetStackAnchor(items[TWO_MEMBER]!!)).isFalse()
            assertThat(model.isWidgetStackAnchor(items[PLAIN_WIDGET]!!)).isFalse()
            val onPage = ModelUtils.currentScreenContentFilter(IntSet.wrap(0))
            assertThat(
                    items.filterIsInstance<LauncherAppWidgetInfo>().filter(onPage::test).map {
                        it.id
                    }
                )
                .containsExactly(PLAIN_WIDGET, TWO_ANCHOR, FIVE_ANCHOR, HIDDEN_ANCHOR_MEMBER)
            expected.values.filter { it.itemType == ITEM_TYPE_APPWIDGET }.forEach(::checkWidget)
            assertThat(items.collectWorkspaceScreens(context).contains(7)).isFalse()
            val removed =
                setOf(
                    gridBefore.getValue(HIDDEN_ANCHOR).widgetId,
                    before.getValue(HIDDEN_ANCHOR).widgetId,
                )
            assertThat(releasedIds).containsExactlyElementsIn(removed)
            verifyNoBind()
        }

    @Test
    fun freeThenGridReleasesOnlyRejectedAnchors() {
        load(true)
        assertThat(StackTestStore.rows(context, grid)).isEqualTo(gridBefore)
        assertThat(StackTestStore.rows(context, free)).isEqualTo(freeBefore.withHiddenRemoved())
        assertThat(releasedIds).containsExactly(freeBefore.getValue(HIDDEN_ANCHOR).widgetId)
        load(true)
        assertThat(StackTestStore.rows(context, free)).isEqualTo(freeBefore.withHiddenRemoved())
        load(false)
        val after = rows()
        load(false)
        assertThat(rows()).isEqualTo(after)
        assertThat(releasedIds)
            .containsExactly(
                gridBefore.getValue(HIDDEN_ANCHOR).widgetId,
                freeBefore.getValue(HIDDEN_ANCHOR).widgetId,
            )
    }

    @Test
    fun missingMemberLeavesTheSharedHostIdInTheOtherStore() {
        DatabaseHelper(context, grid) {}
            .use { it.writableDatabase.execSQL("DELETE FROM $TABLE_NAME WHERE $_ID=$TWO_MEMBER") }
        load(false)
        assertThat(items.widgetStacks).doesNotContainKey(TWO_ANCHOR)
        val after = rows()
        load(false)
        assertThat(rows()).isEqualTo(after)
        assertThat(releasedIds).containsExactly(gridBefore.getValue(HIDDEN_ANCHOR).widgetId)
        assertThat(StackTestStore.rows(context, free)).isEqualTo(freeBefore)
    }

    @Test
    fun freeLayoutOnlyCleansUnusedIdsOnAFullLoad() {
        val gridId = gridBefore.getValue(FIVE_MEMBER_A).widgetId
        val freeId = freeBefore.getValue(FIVE_MEMBER_A).widgetId
        doReturn(intArrayOf(gridId, freeId, 9998, 9999)).whenever(holder).appWidgetIds
        prefs.putSync(LauncherPrefs.PENDING_WIDGET_ID.to(9998))
        whenever(params.sanitizeData).thenReturn(false)
        load(true)
        assertThat(releasedIds).isEmpty()
        whenever(params.sanitizeData).thenReturn(true)
        whenever(params.workspaceSelection).thenReturn(selectionForWorkspaceScreen(0))
        load(true)
        assertThat(releasedIds).isEmpty()
        whenever(params.workspaceSelection).thenReturn("")
        load(true)
        assertThat(releasedIds).containsExactly(9999)
    }

    @Test
    fun unreadableOtherStorePreventsHostCleanup() {
        val controller = context.appComponent.testableModelState.dbController
        doReturn(intArrayOf(9999)).whenever(holder).appWidgetIds
        TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {
            controller.switchActiveStore()
            DatabaseHelper(context, free) {}
                .use {
                    val db = it.writableDatabase
                    db.execSQL("ALTER TABLE $TABLE_NAME RENAME TO unavailable")
                    try {
                        controller.removeGhostWidgets()
                        assertThat(releasedIds).isEmpty()
                    } finally {
                        db.execSQL("ALTER TABLE unavailable RENAME TO $TABLE_NAME")
                    }
                }
        }
    }

    @Test
    fun missingProvidersAndInvalidRowAreRejectedTogetherBeforePromotion() {
        for (before in listOf(gridBefore, freeBefore)) {
            for (id in listOf(FIVE_ANCHOR, FIVE_MEMBER_A)) {
                doReturn(null)
                    .whenever(widgetManager)
                    .getAppWidgetInfo(before.getValue(id).widgetId)
            }
        }
        bothStores(
            "UPDATE $TABLE_NAME SET $APPWIDGET_PROVIDER=NULL WHERE $_ID=$TWO_ANCHOR",
            "UPDATE $TABLE_NAME SET $RANK=5 WHERE $_ID=$FIVE_ANCHOR",
            "UPDATE $TABLE_NAME SET $SCREEN=9, $SPANX=1 WHERE $_ID=$FIVE_MEMBER_B",
        ) { before ->
            val expected = before.withHiddenRemoved().toMutableMap()
            expected.remove(FIVE_MEMBER_A)
            for ((anchor, next) in mapOf(TWO_ANCHOR to TWO_MEMBER, FIVE_ANCHOR to FIVE_MEMBER_B)) {
                expected[next] = before.getValue(next).promoted(expected.remove(anchor)!!)
                checkWidget(expected.getValue(next))
            }
            for (id in ordered.drop(2)) {
                expected[id] = before.getValue(id).copy(container = FIVE_MEMBER_B)
                checkWidget(expected.getValue(id))
            }
            assertThat(rows()).isEqualTo(expected)
            assertThat(items.widgetStacks).containsExactly(FIVE_MEMBER_B, ordered.drop(2))
        }
    }

    @Test
    fun hiddenMemberAloneIsDeleted() =
        bothStores(
            """UPDATE $TABLE_NAME SET $APPWIDGET_PROVIDER='$HIDDEN_PACKAGE/.Widget'
           WHERE $_ID=$FIVE_MEMBER_B"""
        ) { before ->
            assertThat(rows()).isEqualTo(before.withHiddenRemoved() - FIVE_MEMBER_B)
            assertThat(items.widgetStacks[FIVE_ANCHOR]).isEqualTo(ordered - FIVE_MEMBER_B)
            assertThat(items[FIVE_MEMBER_B]).isNull()
        }

    @Test
    fun overlappingGridStackStaysOnDiskButFreeLayoutAllowsIt() =
        bothStores("UPDATE $TABLE_NAME SET $CELLX=0 WHERE $_ID=$TWO_ANCHOR") { before ->
            assertThat(rows()).isEqualTo(before.withHiddenRemoved())
            if (before.getValue(TWO_ANCHOR).widgetId == gridBefore.getValue(TWO_ANCHOR).widgetId) {
                assertThat(items[TWO_ANCHOR]).isNull()
                assertThat(items[TWO_MEMBER]).isNull()
            } else {
                assertThat(items.widgetStacks[TWO_ANCHOR]).containsExactly(TWO_MEMBER)
            }
        }

    @Test
    fun overlappingStacksUseTheSurvivingOwnersInIdOrder() =
        bothStores(
            "UPDATE $TABLE_NAME SET $CELLX=0,$CELLY=3 WHERE $_ID=$TWO_ANCHOR",
            "UPDATE $TABLE_NAME SET $_ID=80 WHERE $_ID=$TWO_MEMBER",
            extra(81, TWO_ANCHOR, 2),
            "UPDATE $TABLE_NAME SET $APPWIDGET_PROVIDER=NULL WHERE $_ID=$TWO_ANCHOR",
        ) { before ->
            assertThat(items.widgetStacks[FIVE_ANCHOR]).isEqualTo(ordered)
            assertThat(items[TWO_ANCHOR]).isNull()
            if (before.getValue(TWO_ANCHOR).widgetId == gridBefore.getValue(TWO_ANCHOR).widgetId) {
                assertThat(rows()).isEqualTo(before.withHiddenRemoved())
                assertThat(items[80]).isNull()
                assertThat(items[81]).isNull()
            } else {
                checkWidget(before.getValue(80).promoted(before.getValue(TWO_ANCHOR)))
                assertThat(items.widgetStacks[80]).containsExactly(81)
            }
        }

    @Test
    fun entirelyRejectedStackDoesNotBlockTheNextStack() =
        bothStores(
            "UPDATE $TABLE_NAME SET $CELLX=0,$CELLY=3 WHERE $_ID=$TWO_ANCHOR",
            """UPDATE $TABLE_NAME SET $APPWIDGET_PROVIDER=NULL
           WHERE $_ID IN ($TWO_ANCHOR,$TWO_MEMBER)""",
        ) { before ->
            assertThat(rows()).isEqualTo(before.withHiddenRemoved() - TWO_ANCHOR - TWO_MEMBER)
            assertThat(items.widgetStacks[FIVE_ANCHOR]).isEqualTo(ordered)
        }

    @Test
    fun higherIdIconClaimsCellsBeforeStackAndBeforePromotion() =
        bothStores(
            """UPDATE $TABLE_NAME SET $SCREEN=0,$CELLX=2,$CELLY=1
           WHERE $_ID=${StackTestStore.ICON}""",
            """UPDATE $TABLE_NAME SET $CELLX=0,$CELLY=1 WHERE $_ID=$HIDDEN_ANCHOR""",
        ) { before ->
            val isGrid =
                before.getValue(TWO_ANCHOR).widgetId == gridBefore.getValue(TWO_ANCHOR).widgetId
            assertThat(items[StackTestStore.ICON]).isNotNull()
            assertThat(items[PLAIN_WIDGET]).isNotNull()
            if (isGrid) {
                assertThat(rows()).isEqualTo(before)
                for (id in listOf(TWO_ANCHOR, TWO_MEMBER, HIDDEN_ANCHOR, HIDDEN_ANCHOR_MEMBER)) {
                    assertThat(items[id]).isNull()
                }
            } else {
                assertThat(rows()).isEqualTo(before.withHiddenRemoved())
                assertThat(items.widgetStacks[TWO_ANCHOR]).containsExactly(TWO_MEMBER)
            }
        }

    private fun extra(id: Int, parent: Int, slot: Int) =
        """INSERT INTO $TABLE_NAME ($_ID,$ITEM_TYPE,$APPWIDGET_ID,$APPWIDGET_PROVIDER,
           $PROFILE_ID,$CONTAINER,$OPTIONS,$SCREEN,$CELLX,$CELLY,$SPANX,$SPANY)
           SELECT $id,$ITEM_TYPE,2000+$id,$APPWIDGET_PROVIDER,$PROFILE_ID,
           $parent,${slot shl POSITION_MASK.countTrailingZeroBits()},8,0,0,1,1
           FROM $TABLE_NAME WHERE $_ID=$PLAIN_WIDGET"""

    @Test
    @MockUser
    @MockUser(userType = UserType.WORK, userSerial = 999)
    fun malformedLinksAreKeptOnlyForWidgetParents() = withWorkProfile {
        bothStores(
            extra(81, StackTestStore.FOLDER, 1),
            extra(82, 999, 1),
            extra(83, FIVE_MEMBER_B, 1),
            extra(84, FIVE_ANCHOR, 5),
            "UPDATE $TABLE_NAME SET $PROFILE_ID=999 WHERE $_ID=84",
            extra(85, FIVE_ANCHOR, 0),
            extra(86, FIVE_ANCHOR, 1),
            extra(87, 87, 1),
            extra(88, 89, 1),
            extra(89, 88, 1),
        ) { before ->
            assertThat(rows()).isEqualTo(before.withHiddenRemoved() - 81 - 82)
            for (id in 81..89) if (id != 86) assertThat(items[id]).isNull()
            checkWidget(before.getValue(86))
            assertThat(items.widgetStacks[FIVE_ANCHOR])
                .isEqualTo(listOf(FIVE_MEMBER_A, 86) + ordered.drop(1))
        }
    }

    @Test
    fun moreThanFiveAndDuplicateHostIds() =
        bothStores(
            extra(81, FIVE_ANCHOR, 6),
            extra(82, FIVE_ANCHOR, 5),
            extra(83, FIVE_ANCHOR, 7),
            """UPDATE $TABLE_NAME SET $APPWIDGET_ID=(SELECT $APPWIDGET_ID FROM $TABLE_NAME
           WHERE $_ID=82) WHERE $_ID=83""",
        ) { before ->
            assertThat(rows()).isEqualTo(before.withHiddenRemoved())
            assertThat(items.widgetStacks[FIVE_ANCHOR]).isEqualTo(ordered + listOf(82, 81))
            assertThat(items[83]).isNull()
            assertThat(items.collectWorkspaceScreens(context).contains(8)).isFalse()
        }

    @Test
    fun onlyMembersWithAnotherSurvivingOwnerAreDuplicates() =
        bothStores(
            shareId(FIVE_MEMBER_A, TWO_ANCHOR),
            shareId(FIVE_MEMBER_B, PLAIN_WIDGET),
            shareId(FIVE_EARLY_MEMBER, HIDDEN_ANCHOR),
            shareId(TWO_MEMBER, FIVE_ANCHOR),
        ) { before ->
            assertThat(rows()).isEqualTo(before.withHiddenRemoved())
            assertThat(items[FIVE_MEMBER_A]).isNull()
            assertThat(items[FIVE_MEMBER_B]).isNull()
            assertThat(items[TWO_MEMBER]).isNull()
            assertThat(items[TWO_ANCHOR]).isNotNull()
            assertThat(items[PLAIN_WIDGET]).isNotNull()
            assertThat(items.widgetStacks[FIVE_ANCHOR])
                .isEqualTo(listOf(FIVE_PENDING_MEMBER, FIVE_EARLY_MEMBER))
        }

    private fun shareId(target: Int, source: Int) =
        """UPDATE $TABLE_NAME SET $APPWIDGET_ID=(SELECT $APPWIDGET_ID FROM $TABLE_NAME
           WHERE $_ID=$source) WHERE $_ID=$target"""

    @Test
    fun promotionSkipsDuplicateOfPlainWidgetAndKeepsBrokenLinks() =
        bothStores(
            shareId(FIVE_MEMBER_A, PLAIN_WIDGET),
            "UPDATE $TABLE_NAME SET $APPWIDGET_PROVIDER=NULL WHERE $_ID=$FIVE_ANCHOR",
            extra(81, FIVE_ANCHOR, 0),
            extra(82, FIVE_MEMBER_B, 1),
        ) { before ->
            val expected = before.withHiddenRemoved().toMutableMap()
            expected[FIVE_MEMBER_B] =
                before.getValue(FIVE_MEMBER_B).promoted(expected.remove(FIVE_ANCHOR)!!)
            for (id in ordered - FIVE_MEMBER_B + 81) {
                expected[id] = before.getValue(id).copy(container = FIVE_MEMBER_B)
            }
            expected[82] = before.getValue(82).copy(container = FIVE_MEMBER_B, options = 0)
            assertThat(rows()).isEqualTo(expected)
            assertThat(items.widgetStacks[FIVE_MEMBER_B]).isEqualTo(ordered.drop(2))
            for (id in listOf(81, 82, FIVE_MEMBER_A)) assertThat(items[id]).isNull()
        }

    @Test
    fun ordinaryPromotionKeepsBrokenLinksAcrossLoads() {
        for (name in listOf(grid, free)) {
            DatabaseHelper(context, name) {}
                .use { helper ->
                    val db = helper.writableDatabase
                    db.execSQL(extra(81, FIVE_ANCHOR, 0))
                    db.execSQL(extra(82, FIVE_MEMBER_A, 1))
                    assertThat(WidgetStackRows.delete(db, listOf(FIVE_ANCHOR))).isEqualTo(1)
                }
        }
        bothStores { before ->
            assertThat(rows()).isEqualTo(before.withHiddenRemoved())
            assertThat(items.widgetStacks[FIVE_MEMBER_A]).isEqualTo(ordered.drop(1))
            for (id in listOf(81, 82)) {
                assertThat(before.getValue(id).container).isEqualTo(FIVE_MEMBER_A)
                assertThat(items[id]).isNull()
            }
        }
    }

    @Test
    fun brokenLinksWithoutSurvivorsAreRemovedImmediately() =
        bothStores(
            extra(81, TWO_ANCHOR, 0),
            extra(82, TWO_MEMBER, 1),
            extra(83, 82, 1),
            """UPDATE $TABLE_NAME SET $APPWIDGET_PROVIDER=NULL
           WHERE $_ID IN ($TWO_ANCHOR,$TWO_MEMBER)""",
        ) { before ->
            assertThat(rows())
                .isEqualTo(before.withHiddenRemoved() - TWO_ANCHOR - TWO_MEMBER - 81 - 82 - 83)
        }

    @Test
    fun failedPromotionPublishesNeitherRow() =
        bothStores(
            """CREATE TRIGGER fail_promotion BEFORE UPDATE OF $CONTAINER ON $TABLE_NAME
           WHEN NEW.$_ID=$HIDDEN_ANCHOR_MEMBER
           BEGIN SELECT RAISE(ABORT, 'failed promotion'); END"""
        ) { before ->
            assertThat(rows()).isEqualTo(before)
            assertThat(items[HIDDEN_ANCHOR]).isNull()
            assertThat(items[HIDDEN_ANCHOR_MEMBER]).isNull()
            assertThat(items.widgetStacks[FIVE_ANCHOR]).isEqualTo(ordered)
        }

    @Test
    fun previewUsesAnchorScreenAndKeepsPendingRowsWithoutBinding() {
        whenever(params.workspaceSelection).thenReturn(selectionForWorkspaceScreen(0))
        whenever(params.sanitizeData).thenReturn(false)
        whenever(params.loadNonWorkspaceItems).thenReturn(false)
        bothStores(
            "UPDATE $TABLE_NAME SET $SCREEN=8 WHERE $_ID IN ($FIVE_MEMBER_A,$TWO_ANCHOR)",
            """UPDATE $TABLE_NAME SET $RESTORED=${LauncherAppWidgetInfo.FLAG_ID_NOT_VALID}
               WHERE $_ID IN ($PLAIN_WIDGET,$FIVE_ANCHOR,$FIVE_PENDING_MEMBER)""",
        ) { before ->
            assertThat(rows()).isEqualTo(before.withHiddenRemoved())
            assertThat(items[TWO_MEMBER]).isNull()
            assertThat(items[TWO_ANCHOR]).isNull()
            assertThat(items.widgetStacks).containsExactly(FIVE_ANCHOR, ordered)
            checkWidget(before.getValue(FIVE_PENDING_MEMBER))
            for (id in listOf(PLAIN_WIDGET, FIVE_ANCHOR)) {
                checkWidget(before.getValue(id))
                val widget = items[id] as LauncherAppWidgetInfo
                val result = WidgetInflater(context, false).inflateAppWidget(widget)
                assertThat(result.type).isEqualTo(WidgetInflater.TYPE_PENDING)
            }
            verifyNoBind()
            assertThat(releasedIds).isEmpty()
        }
    }

    @Test
    fun previewWithoutStacksDropsBrokenPairAndEmptyFolder() {
        whenever(params.workspaceSelection).thenReturn(selectionForWorkspaceScreen(1))
        whenever(params.sanitizeData).thenReturn(false)
        whenever(params.loadNonWorkspaceItems).thenReturn(false)
        bothStores(
            "DELETE FROM $TABLE_NAME WHERE $_ID IN (${STACK_ROWS.joinToString()},51,52,62)"
        ) { before ->
            assertThat(rows())
                .isEqualTo(before - StackTestStore.APP_PAIR - 61 - StackTestStore.FOLDER)
            assertThat(items[StackTestStore.APP_PAIR]).isNull()
            assertThat(items[StackTestStore.FOLDER]).isNull()
            assertThat(items[StackTestStore.ICON]).isNotNull()
            verifyNoBind()
            assertThat(releasedIds).isEmpty()
        }
    }

    @Test
    fun previewWithOnlyAnEmptyFolderKeepsIt() {
        whenever(params.workspaceSelection).thenReturn(selectionForWorkspaceScreen(1))
        whenever(params.sanitizeData).thenReturn(false)
        whenever(params.loadNonWorkspaceItems).thenReturn(false)
        bothStores("DELETE FROM $TABLE_NAME WHERE $_ID != ${StackTestStore.FOLDER}") { before ->
            assertThat(rows()).isEqualTo(before)
            assertThat(items[StackTestStore.FOLDER]).isNotNull()
        }
    }

    @Test
    fun layoutXmlPreviewRestoresWidgetOnItsOwnHost() {
        val provider = WidgetUtils.findWidgetProvider(false)
        val component = provider.provider
        doReturn(listOf(provider))
            .whenever(widgetManager)
            .getInstalledProvidersForPackage(component.packageName, Process.myUserHandle())
        doReturn(false)
            .whenever(widgetManager)
            .bindAppWidgetIdIfAllowed(any(), any(), any(), anyOrNull())
        val xml =
            LauncherLayoutBuilder()
                .atWorkspace(0, 1, 0)
                .putWidget(component.packageName, component.className, 2, 2)
                .build()
        val hostId = LauncherWidgetHolder.APPWIDGET_HOST_ID + Process.myPid()
        val preview = PreviewContext(context, null, hostId, xml)
        try {
            val state = preview.appComponent.testableModelState
            fun loadPreview(): List<List<String?>> {
                state.model.loadModelSync()
                val widget =
                    state.dataModel.itemsIdMap.filterIsInstance<LauncherAppWidgetInfo>().single()
                assertThat(widget.providerName).isEqualTo(component)
                assertThat(widget.isWidgetIdAllocated).isTrue()
                return MODEL_EXECUTOR.submit<List<List<String?>>> {
                        state.dbController.getTable().query(null) {
                            buildList {
                                while (moveToNext()) add(List(columnCount) { getString(it) })
                            }
                        }
                    }
                    .get()
            }
            val first = loadPreview()
            assertThat(loadPreview()).isEqualTo(first)
            verify(holder, never()).allocateAppWidgetId()
            assertThat(releasedIds).isEmpty()
        } finally {
            preview.onDestroy()
            AppWidgetHost(context, hostId).deleteHost()
        }
    }

    @Test
    fun failedRestoreRebindsAnchorAndKeepsMembersWithoutLookingUpOldIds() {
        val provider = WidgetUtils.findWidgetProvider(false)
        doReturn(null).whenever(widgetManager).getAppWidgetInfo(any())
        doReturn(listOf(provider))
            .whenever(widgetManager)
            .getInstalledProvidersForPackage(provider.provider.packageName, Process.myUserHandle())
        doReturn(false)
            .whenever(widgetManager)
            .bindAppWidgetIdIfAllowed(any(), any(), any(), anyOrNull())
        var next = 9000
        doAnswer { next++ }.whenever(holder).allocateAppWidgetId()
        TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {
            RestoreDbTask.recoverFailedRestore(context.appComponent.testableModelState.dbController)
        }
        load(false)
        assertThat(items.widgetStacks[FIVE_ANCHOR]).isEqualTo(ordered)
        assertThat((items[FIVE_ANCHOR] as LauncherAppWidgetInfo).appWidgetId).isAtLeast(9000)
        for (id in ordered) {
            val member = items[id] as LauncherAppWidgetInfo
            assertThat(member.isWidgetIdAllocated).isFalse()
            assertThat(member.appWidgetId).isEqualTo(gridBefore.getValue(id).widgetId)
            verify(widgetManager, never()).getAppWidgetInfo(member.appWidgetId)
        }
    }

    @Test
    fun restoringMembersKeepUnallocatedIdsAndFlags() =
        bothStores(
            """UPDATE $TABLE_NAME SET $RESTORED=${LauncherAppWidgetInfo.FLAG_ID_NOT_VALID},
           $APPWIDGET_ID=-1 WHERE $_ID IN ($FIVE_PENDING_MEMBER,$TWO_MEMBER)"""
        ) { before ->
            assertThat(rows()).isEqualTo(before.withHiddenRemoved())
            checkWidget(before.getValue(FIVE_PENDING_MEMBER))
            checkWidget(before.getValue(TWO_MEMBER))
            verifyNoBind()
        }

    @Test
    @MockUser
    @MockUser(userType = UserType.WORK, userSerial = 999, isUserUnlocked = false)
    fun lockedProfileLoadsItsWholeStack() = checkUnavailableProfile()

    @Test
    @MockUser
    @MockUser(userType = UserType.WORK, userSerial = 999, isQuietModeEnabled = true)
    fun quietProfileLoadsItsWholeStack() = checkUnavailableProfile()

    private fun withWorkProfile(test: () -> Unit) {
        val manager = context.spyService(UserManager::class.java)
        val work = users.findUser { it.userSerial == 999L }
        doReturn(999L).whenever(manager).getSerialNumberForUser(work)
        doReturn(gridBefore.getValue(PLAIN_WIDGET).profile)
            .whenever(manager)
            .getSerialNumberForUser(Process.myUserHandle())
        test()
    }

    private fun checkUnavailableProfile() = withWorkProfile {
        for (before in listOf(gridBefore, freeBefore)) {
            for (id in listOf(TWO_ANCHOR, TWO_MEMBER)) {
                doReturn(null)
                    .whenever(widgetManager)
                    .getAppWidgetInfo(before.getValue(id).widgetId)
            }
        }
        bothStores(
            "UPDATE $TABLE_NAME SET $PROFILE_ID=999 WHERE $_ID IN ($TWO_ANCHOR,$TWO_MEMBER)"
        ) { before ->
            assertThat(rows()).isEqualTo(before.withHiddenRemoved())
            assertThat(items.widgetStacks[TWO_ANCHOR]).containsExactly(TWO_MEMBER)
            for (id in listOf(TWO_ANCHOR, TWO_MEMBER)) {
                checkWidget(before.getValue(id))
                assertThat(items[id]!!.user).isEqualTo(users.findUser { it.userSerial == 999L })
                assertThat(releasedIds).doesNotContain(before.getValue(id).widgetId)
            }
        }
    }

    @Test
    @MockUser
    @MockUser(userType = UserType.WORK, userSerial = 999, isUserUnlocked = false)
    fun unlockingReloadsOnlyForDeferredWidgetsOfThatUser() = checkProfileReload()

    @Test
    @MockUser
    @MockUser(userType = UserType.WORK, userSerial = 999, isQuietModeEnabled = true)
    fun unpausingReloadsOnlyForDeferredWidgetsOfThatUser() = checkProfileReload()

    @Test
    @MockUser
    @MockUser(userType = UserType.WORK, userSerial = 999, isUserUnlocked = false)
    fun unlockAheadOfPostedLoaderRetriesOnce() = checkProfileReload(beforeLoad = true)

    // Refresh the actual snapshot without dispatching an asynchronous broadcast.
    private fun refreshUserCache() {
        UserCache::class.java.getDeclaredMethod("rebuildUserCache").apply {
            isAccessible = true
            invoke(context.appComponent.userCache)
        }
    }

    @Test
    @MockUser
    @MockUser(userType = UserType.WORK, userSerial = 999)
    fun uncachedProfileDoesNotInheritMainUsersHiddenApps() = withWorkProfile {
        val work = users.findUser { it.userSerial == 999L }
        doReturn(null)
            .whenever(context.spyService(LauncherApps::class.java))
            .getLauncherUserInfo(work)
        TestUtil.runOnExecutorSync(MODEL_EXECUTOR) { refreshUserCache() }
        assertThat(context.appComponent.userCache.userManagerState.getCachedInfoOrNull(work))
            .isNull()
        doReturn(false).whenever(hiddenApps).isHidden(HIDDEN_PACKAGE, work)
        bothStores(
            """UPDATE $TABLE_NAME SET $PROFILE_ID=999, $APPWIDGET_PROVIDER='$HIDDEN_PACKAGE/.Widget'
               WHERE $_ID IN ($HIDDEN_ANCHOR,$HIDDEN_ANCHOR_MEMBER)"""
        ) { before ->
            assertThat(rows()).isEqualTo(before)
            assertThat(items.widgetStacks[HIDDEN_ANCHOR]).containsExactly(HIDDEN_ANCHOR_MEMBER)
            for (id in listOf(HIDDEN_ANCHOR, HIDDEN_ANCHOR_MEMBER)) {
                assertThat(items[id]!!.user).isEqualTo(work)
            }
        }
    }

    private fun checkProfileReload(beforeLoad: Boolean = false) = withWorkProfile {
        val component = context.appComponent
        val state = component.testableModelState
        val model = state.model
        val initializer =
            ModelInitializer(
                context = context,
                iconPool = mock(),
                iconCache = state.iconCache,
                idp = component.idp,
                themeManager = mock(),
                userCache = component.userCache,
                settingsCache = mock(),
                customWidgetManager = mock(),
                installSessionHelper = mock(),
                homeScreenFilesProvider = mock(),
                hiddenApps = hiddenApps,
                lifeCycle = mock(),
                homeScreenFilesUpdateTask = mock(),
                iconChangeTracker = mock(),
                prefs = prefs,
                automationRepo = component.automationRepository,
                updateDispatcher = mock(),
            )
        val usersState = component.userCache.userManagerState
        val work = usersState.getCachedInfo(users.findUser { it.userSerial == 999L })
        val available = work.copy(isUnlocked = true, isQuietModeEnabled = false)
        val main = usersState.getCachedInfo(Process.myUserHandle())
        val other = work.copy(iconInfo = main.iconInfo)

        fun checkChange(event: UserChangeEvent, reloads: Int) {
            val before = model.lastLoadId
            TestUtil.runOnExecutorSync(MODEL_EXECUTOR) { initializer.handleUserEvent(model, event) }
            TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {}
            assertThat(model.lastLoadId).isEqualTo(before + reloads)
        }

        load(false)
        // A pause also consumes the launcher's first-time work profile exception.
        checkChange(UserChangeEvent(available, work), 0)
        checkChange(UserChangeEvent(work, available), 0)
        TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {
            state.dbController
                .getTable()
                .execSQL(
                    "UPDATE $TABLE_NAME SET $PROFILE_ID=999 WHERE $_ID IN ($TWO_ANCHOR,$TWO_MEMBER)"
                )
        }
        val ids = listOf(TWO_ANCHOR, TWO_MEMBER)
        fun checkDeferred(expected: Boolean) {
            for (id in ids) {
                assertThat((items[id] as LauncherAppWidgetInfo).deferWidgetRestore)
                    .isEqualTo(expected)
            }
        }

        load(false)
        checkDeferred(false) // Both ids already have providers.
        val snapshot = rows()
        val provider = WidgetUtils.findWidgetProvider(false)
        val missingProviderLoad = model.lastLoadId + 1
        for (id in ids) {
            doAnswer { if (model.lastLoadId == missingProviderLoad) null else provider }
                .whenever(widgetManager)
                .getAppWidgetInfo(gridBefore.getValue(id).widgetId)
        }
        if (!beforeLoad) {
            load(false)
            checkDeferred(true)
            checkChange(UserChangeEvent(available, work), 0)
            checkChange(UserChangeEvent(other, main), 0)
        }

        val before = model.lastLoadId
        val event = UserChangeEvent(work, available)
        TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {
            // Capture the old state, then deliver the event before the posted loader can run.
            if (beforeLoad) model.forceReload("locked-profile")
            val manager = context.spyService(UserManager::class.java)
            doReturn(true).whenever(manager).isUserUnlocked(work.iconInfo.user)
            doReturn(false).whenever(manager).isQuietModeEnabled(work.iconInfo.user)
            refreshUserCache()
            val current =
                component.userCache.userManagerState.getCachedInfoOrNull(work.iconInfo.user)
            assertThat(current?.isUnlocked).isTrue()
            assertThat(current?.isQuietModeEnabled).isFalse()
            initializer.handleUserEvent(model, event)
        }
        // The stale load posts its retry behind the first barrier.
        if (beforeLoad) TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {}
        TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {}
        assertThat(model.isModelLoaded()).isTrue()
        assertThat(model.lastLoadId).isEqualTo(before + if (beforeLoad) 2 else 1)
        checkDeferred(false)
        checkChange(event, 0)
        assertThat(rows()).isEqualTo(snapshot)
    }

    @Test
    @MockUser
    fun removedProfileLosesAnchorAndMembers() =
        bothStores(
            "UPDATE $TABLE_NAME SET $PROFILE_ID=999 WHERE $_ID IN ($TWO_ANCHOR,$TWO_MEMBER)"
        ) { before ->
            assertThat(rows()).isEqualTo(before.withHiddenRemoved() - TWO_ANCHOR - TWO_MEMBER)
            assertThat(items[TWO_ANCHOR]).isNull()
            assertThat(items[TWO_MEMBER]).isNull()
            assertThat(releasedIds).contains(gridBefore.getValue(TWO_ANCHOR).widgetId)
        }

    @Test
    fun cancelledLoadCannotCommitRejections() {
        val component = context.appComponent
        val controller = component.testableModelState.dbController
        val task = mock<LoaderTask>()
        val bounds = GridFit.Grid(5, 6, false)
        doThrow(CancellationException()).whenever(task).verifyWorkspaceCurrent(bounds)
        for (freeLayout in listOf(false, true)) {
            prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(freeLayout))
            TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {
                controller.switchActiveStore()
                val before = rows()
                val cursor = controller.query(null, "$_ID=$HIDDEN_ANCHOR", null, null)
                component.loaderCursorFactory
                    .createLoaderCursor(cursor, component.userCache.userManagerState, null)
                    .use {
                        it.setWorkspaceGrid(bounds, task)
                        assertThat(it.moveToNext()).isTrue()
                        it.markDeleted("Hidden", RestoreError.APP_NO_LAUNCH_INTENT)
                        assertThrows(CancellationException::class.java) { it.commitDeleted() }
                    }
                assertThat(rows()).isEqualTo(before)
            }
        }
    }

    @Test
    fun staleLoadAfterDeletionCannotWriteRestoredFlagsOrCleanUpGroups() {
        val component = context.appComponent
        val state = component.testableModelState
        val controller = state.dbController
        val bounds = GridFit.Grid(5, 6, false)
        val usersState = component.userCache.userManagerState
        for (freeLayout in listOf(false, true)) {
            prefs.putSync(LauncherPrefs.WORKSPACE_FREE_MODE.to(freeLayout))
            TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {
                controller.switchActiveStore()
                val table = controller.getTable()
                table.execSQL("DELETE FROM $TABLE_NAME WHERE $_ID=62")
                table.execSQL("UPDATE $TABLE_NAME SET $RESTORED=1 WHERE $_ID=$PLAIN_WIDGET")
                val before = rows()
                val task = mock<LoaderTask>()
                doNothing()
                    .doThrow(CancellationException())
                    .whenever(task)
                    .verifyWorkspaceCurrent(bounds)
                val cursor =
                    controller.query(null, "$_ID IN ($HIDDEN_ANCHOR,$PLAIN_WIDGET)", null, null)
                component.loaderCursorFactory.createLoaderCursor(cursor, usersState, null).use { c
                    ->
                    c.setWorkspaceGrid(bounds, task)
                    while (c.moveToNext()) {
                        if (c.id == PLAIN_WIDGET) c.markRestored()
                        else c.markDeleted("Hidden", RestoreError.APP_NO_LAUNCH_INTENT)
                    }
                    val processor =
                        WorkspaceItemProcessor(
                            c = c,
                            memoryLogger = null,
                            userManagerState = usersState,
                            launcherApps = mock(),
                            pendingPackages = mutableSetOf(),
                            shortcutKeyToPinnedShortcuts = emptyMap(),
                            context = context,
                            idp = component.idp,
                            iconCache = state.iconCache,
                            isSafeMode = false,
                            installingPkgs = hashMapOf(),
                            isSdCardReady = true,
                            widgetInflater = WidgetInflater(context, false),
                            pmHelper = component.packageManagerHelper,
                            iconRequestInfos = mutableListOf(),
                            unlockedUsers = LongSparseArray(),
                            allDeepShortcuts = mutableListOf(),
                            widgetSizeHandler = component.widgetSizeHandler,
                            workspaceItemSpaceFinder = mock(),
                            homeScreenFiles = CompletableFuture.completedFuture(emptyMap()),
                            automationRepo = component.automationRepository,
                        )
                    assertThrows(CancellationException::class.java) {
                        processor.finalizeData(mock(), controller)
                    }
                }
                assertThat(rows()).isEqualTo(before.withHiddenRemoved())
            }
        }
    }

    @Test
    fun nullProviderInFolderStaysOnDisk() =
        bothStores(
            "DELETE FROM $TABLE_NAME WHERE $_ID IN (${STACK_ROWS.joinToString()})",
            """UPDATE $TABLE_NAME SET $CONTAINER=${StackTestStore.FOLDER},$APPWIDGET_PROVIDER=NULL
           WHERE $_ID=$PLAIN_WIDGET""",
        ) { before ->
            assertThat(rows()).isEqualTo(before)
            assertThat(items[PLAIN_WIDGET]).isNull()
            assertThat(items[StackTestStore.FOLDER]).isNotNull()
        }

    @Test
    fun plainWidgetsWithInvalidProvidersAreKeptButNotLoaded() =
        bothStores(
            "DELETE FROM $TABLE_NAME WHERE $_ID IN (${(STACK_ROWS - TWO_ANCHOR).joinToString()})",
            "UPDATE $TABLE_NAME SET $APPWIDGET_PROVIDER=NULL WHERE $_ID=$PLAIN_WIDGET",
            "UPDATE $TABLE_NAME SET $APPWIDGET_PROVIDER='bad' WHERE $_ID=$TWO_ANCHOR",
        ) { before ->
            assertThat(rows()).isEqualTo(before)
            assertThat(items[PLAIN_WIDGET]).isNull()
            assertThat(items[TWO_ANCHOR]).isNull()
        }

    @Test
    fun plainWidgetsWithTheSameIdRemainInPreview() {
        whenever(params.sanitizeData).thenReturn(false)
        whenever(params.loadNonWorkspaceItems).thenReturn(false)
        bothStores(
            "DELETE FROM $TABLE_NAME WHERE $_ID IN (${(STACK_ROWS - TWO_ANCHOR).joinToString()})",
            shareId(TWO_ANCHOR, PLAIN_WIDGET),
            """UPDATE $TABLE_NAME SET $RESTORED=${LauncherAppWidgetInfo.FLAG_ID_NOT_VALID}
               WHERE $_ID=$PLAIN_WIDGET""",
        ) { before ->
            assertThat(rows()).isEqualTo(before)
            checkWidget(before.getValue(PLAIN_WIDGET))
            checkWidget(before.getValue(TWO_ANCHOR))
            verifyNoBind()
        }
    }

    @Test
    fun noStacksLeavesOrdinaryRowsUnchanged() =
        bothStores("DELETE FROM $TABLE_NAME WHERE $_ID IN (${STACK_ROWS.joinToString()})") { before
            ->
            assertThat(rows()).isEqualTo(before)
            assertThat(items.widgetStacks).isEmpty()
            assertThat(items.map { it.id }).containsAtLeastElementsIn(before.keys)
            checkWidget(before.getValue(PLAIN_WIDGET))
        }
}
