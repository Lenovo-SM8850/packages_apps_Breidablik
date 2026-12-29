/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Process
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.model.WidgetStackRows.POSITION_MASK
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.util.LauncherModelHelper.ACTIVITY_LIST
import com.android.launcher3.util.LauncherModelHelper.TEST_PACKAGE
import com.android.launcher3.util.WidgetUtils

/**
 * A store with widget stacks as they will be stored. A member is a widget row whose container is
 * the _id of its anchor, an ordinary desktop widget row. Needs a grid of at least 5 x 5.
 */
object StackTestStore {
    const val HIDDEN_PACKAGE = "com.android.launcher3.stacktest.hidden"

    // The _id of each row.
    const val PLAIN_WIDGET = 10
    const val TWO_ANCHOR = 20
    const val TWO_MEMBER = 21
    const val FIVE_ANCHOR = 30
    /** Read before its anchor. */
    const val FIVE_EARLY_MEMBER = 15
    const val FIVE_MEMBER_A = 31
    const val FIVE_MEMBER_B = 32
    const val FIVE_PENDING_MEMBER = 33
    const val HIDDEN_ANCHOR = 40
    const val HIDDEN_ANCHOR_MEMBER = 41
    const val FOLDER = 50
    const val APP_PAIR = 60
    const val ICON = 70
    const val HOTSEAT_ICON = 71

    val MEMBERS =
        setOf(
            TWO_MEMBER,
            FIVE_EARLY_MEMBER,
            FIVE_MEMBER_A,
            FIVE_MEMBER_B,
            FIVE_PENDING_MEMBER,
            HIDDEN_ANCHOR_MEMBER,
        )
    val STACK_ROWS = MEMBERS + setOf(TWO_ANCHOR, FIVE_ANCHOR, HIDDEN_ANCHOR)

    /** Rows whose widget id is the same in the grid and the free layout store. */
    private val SHARED_WIDGETS = setOf(PLAIN_WIDGET, TWO_MEMBER)

    data class Row(
        val id: Int,
        val itemType: Int,
        val title: String?,
        val intent: String?,
        val widgetId: Int,
        val provider: String?,
        val profile: Long,
        val container: Int,
        val screen: Int,
        val cellX: Int,
        val cellY: Int,
        val spanX: Int,
        val spanY: Int,
        val rank: Int,
        val options: Int,
        val restored: Int,
        val freeX: Int,
        val freeY: Int,
        val freeScale: Float,
        val freeRotation: Float,
    )

    /** The widget id of [row] in the free layout store if [free], else in the grid store. */
    fun widgetId(row: Int, free: Boolean): Int =
        row + if (free && row !in SHARED_WIDGETS) 1100 else 100

    /** Fills the empty store [name]. A free layout store gets free positions and its own ids. */
    fun write(context: Context, name: String) {
        val free = WorkspaceFreeMode.isFreeDb(name)
        val profile = UserCache.INSTANCE.get(context).getSerialNumberForUser(Process.myUserHandle())
        val provider = WidgetUtils.findWidgetProvider(false).provider
        val hidden = ComponentName(HIDDEN_PACKAGE, "$HIDDEN_PACKAGE.Widget")

        DatabaseHelper(context, name) {}
            .use { helper ->
                val db = helper.writableDatabase

                fun insert(
                    id: Int,
                    type: Int,
                    container: Int,
                    screen: Int,
                    cellX: Int,
                    cellY: Int,
                    spanX: Int = 1,
                    spanY: Int = 1,
                    extra: ContentValues.() -> Unit = {},
                ) {
                    val values = ContentValues()
                    values.put(Favorites._ID, id)
                    values.put(Favorites.ITEM_TYPE, type)
                    values.put(Favorites.PROFILE_ID, profile)
                    values.put(Favorites.CONTAINER, container)
                    values.put(Favorites.SCREEN, screen)
                    values.put(Favorites.CELLX, cellX)
                    values.put(Favorites.CELLY, cellY)
                    values.put(Favorites.SPANX, spanX)
                    values.put(Favorites.SPANY, spanY)
                    if (free && container == Favorites.CONTAINER_DESKTOP) {
                        values.put(Favorites.FREEX, cellX * 100 + 1)
                        values.put(Favorites.FREEY, cellY * 100 + 1)
                    }
                    values.extra()
                    db.insertOrThrow(Favorites.TABLE_NAME, null, values)
                }

                fun widget(
                    id: Int,
                    cellX: Int,
                    cellY: Int,
                    spanY: Int = 2,
                    component: ComponentName = provider,
                    anchor: Int = Favorites.CONTAINER_DESKTOP,
                    position: Int = 0,
                    restored: Int = 0,
                ) =
                    insert(id, Favorites.ITEM_TYPE_APPWIDGET, anchor, 0, cellX, cellY, 2, spanY) {
                        put(Favorites.APPWIDGET_ID, widgetId(id, free))
                        put(Favorites.APPWIDGET_PROVIDER, component.flattenToString())
                        put(Favorites.OPTIONS, position shl POSITION_MASK.countTrailingZeroBits())
                        put(Favorites.RESTORED, restored)
                    }

                fun app(id: Int, container: Int, screen: Int, cellX: Int, rank: Int = 0) =
                    insert(id, Favorites.ITEM_TYPE_APPLICATION, container, screen, cellX, 0) {
                        val component = ComponentName(TEST_PACKAGE, ACTIVITY_LIST[id % 10])
                        val intent =
                            Intent(Intent.ACTION_MAIN)
                                .addCategory(Intent.CATEGORY_LAUNCHER)
                                .setComponent(component)
                        put(Favorites.TITLE, "App $id")
                        put(Favorites.INTENT, intent.toUri(0))
                        put(Favorites.RANK, rank)
                    }

                widget(PLAIN_WIDGET, 0, 1)

                widget(TWO_ANCHOR, 2, 1)
                widget(TWO_MEMBER, 2, 1, anchor = TWO_ANCHOR, position = 1)

                widget(FIVE_ANCHOR, 0, 3)
                widget(FIVE_MEMBER_A, 0, 3, anchor = FIVE_ANCHOR, position = 1)
                widget(FIVE_MEMBER_B, 0, 3, anchor = FIVE_ANCHOR, position = 2)
                widget(
                    FIVE_PENDING_MEMBER,
                    0,
                    3,
                    anchor = FIVE_ANCHOR,
                    position = 3,
                    restored =
                        LauncherAppWidgetInfo.FLAG_PROVIDER_NOT_READY or
                            LauncherAppWidgetInfo.FLAG_RESTORE_STARTED,
                )
                widget(FIVE_EARLY_MEMBER, 0, 3, anchor = FIVE_ANCHOR, position = 4)

                widget(HIDDEN_ANCHOR, 2, 3, spanY = 1, component = hidden)
                widget(HIDDEN_ANCHOR_MEMBER, 2, 3, spanY = 1, anchor = HIDDEN_ANCHOR, position = 1)

                val desktop = Favorites.CONTAINER_DESKTOP
                insert(FOLDER, Favorites.ITEM_TYPE_FOLDER, desktop, 1, 0, 0) {
                    put(Favorites.TITLE, "Folder")
                }
                app(51, FOLDER, 0, 0, rank = 0)
                app(52, FOLDER, 0, 1, rank = 1)
                insert(APP_PAIR, Favorites.ITEM_TYPE_APP_GROUP, desktop, 1, 1, 0) {
                    put(Favorites.TITLE, "Pair")
                }
                app(61, APP_PAIR, 0, 0, rank = 0)
                app(62, APP_PAIR, 0, 1, rank = 1)
                app(ICON, desktop, 1, 2)
                app(HOTSEAT_ICON, Favorites.CONTAINER_HOTSEAT, 0, 0)
            }
    }

    /** The rows of the store [name] by _id. */
    fun rows(context: Context, name: String): Map<Int, Row> =
        DatabaseHelper(context, name) {}
            .use { helper ->
                helper.readableDatabase
                    .query(Favorites.TABLE_NAME, null, null, null, null, null, Favorites._ID)
                    .use { c ->
                        fun int(column: String) = c.getInt(c.getColumnIndexOrThrow(column))
                        fun float(column: String) = c.getFloat(c.getColumnIndexOrThrow(column))
                        fun string(column: String) = c.getString(c.getColumnIndexOrThrow(column))
                        buildMap {
                            while (c.moveToNext()) {
                                val row =
                                    Row(
                                        id = int(Favorites._ID),
                                        itemType = int(Favorites.ITEM_TYPE),
                                        title = string(Favorites.TITLE),
                                        intent = string(Favorites.INTENT),
                                        widgetId = int(Favorites.APPWIDGET_ID),
                                        provider = string(Favorites.APPWIDGET_PROVIDER),
                                        profile =
                                            c.getLong(
                                                c.getColumnIndexOrThrow(Favorites.PROFILE_ID)
                                            ),
                                        container = int(Favorites.CONTAINER),
                                        screen = int(Favorites.SCREEN),
                                        cellX = int(Favorites.CELLX),
                                        cellY = int(Favorites.CELLY),
                                        spanX = int(Favorites.SPANX),
                                        spanY = int(Favorites.SPANY),
                                        rank = int(Favorites.RANK),
                                        options = int(Favorites.OPTIONS),
                                        restored = int(Favorites.RESTORED),
                                        freeX = int(Favorites.FREEX),
                                        freeY = int(Favorites.FREEY),
                                        freeScale = float(Favorites.FREE_SCALE),
                                        freeRotation = float(Favorites.FREE_ROTATION),
                                    )
                                put(row.id, row)
                            }
                        }
                    }
            }
}
