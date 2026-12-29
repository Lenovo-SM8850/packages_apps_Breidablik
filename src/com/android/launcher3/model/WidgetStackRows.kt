/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.content.ContentValues
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.android.launcher3.LauncherSettings.Favorites.*
import com.android.launcher3.LauncherSettings.Favorites._ID
import com.android.launcher3.model.data.LauncherAppWidgetInfo.FLAG_ID_ALLOCATED
import com.android.launcher3.model.data.LauncherAppWidgetInfo.FLAG_ID_NOT_VALID
import com.android.launcher3.util.SQLiteTable

/** A stack occupies only the desktop row. Member placement columns can be stale. */
object WidgetStackRows {
    /** Zero on the anchor, 1..7 on members. Lower bits belong to other item options. */
    const val POSITION_MASK = 0x00700000

    fun position(options: Int) =
        (options and POSITION_MASK) ushr POSITION_MASK.countTrailingZeroBits()

    class Groups(
        val members: Map<Int, List<Int>>,
        val invalid: Set<Int>,
        val brokenLinks: Set<Int> = emptySet(),
    ) {
        operator fun contains(id: Int) = id in members || members.values.any { id in it }
    }

    /** Follow stored links, including broken ones, without trusting the children's screens. */
    internal fun onScreen(table: SQLiteTable, screen: Int): Map<Int, Int> {
        val sql =
            """WITH RECURSIVE stack(id, parent) AS (
                   SELECT a.$_ID, a.$CONTAINER FROM $TABLE_NAME a
                   WHERE a.$ITEM_TYPE = $ITEM_TYPE_APPWIDGET
                     AND a.$CONTAINER = $CONTAINER_DESKTOP AND a.$SCREEN = $screen
                     AND EXISTS (SELECT 1 FROM $TABLE_NAME m
                                 WHERE m.$ITEM_TYPE = $ITEM_TYPE_APPWIDGET AND m.$CONTAINER = a.$_ID)
                   UNION ALL
                   SELECT m.$_ID, m.$CONTAINER FROM $TABLE_NAME m JOIN stack ON m.$CONTAINER = stack.id
                   WHERE m.$ITEM_TYPE = $ITEM_TYPE_APPWIDGET
               ) SELECT id, parent FROM stack"""
        return table.rawQuery(sql) { buildMap { while (moveToNext()) put(getInt(0), getInt(1)) } }
    }

    /** Select a member by its anchor's page, even if its own screen is stale. */
    @JvmStatic
    fun selectionForLoad(selection: String): String {
        if (selection.isEmpty()) return selection
        val child = "$ITEM_TYPE = $ITEM_TYPE_APPWIDGET AND $CONTAINER > 0"
        return "(($selection) AND NOT ($child)) OR ($child AND $CONTAINER IN " +
            "(SELECT $_ID FROM $TABLE_NAME WHERE $CONTAINER = $CONTAINER_DESKTOP AND ($selection)))"
    }

    /** Resolve parents against the whole store, independent of cursor or page load order. */
    fun read(table: SQLiteTable): Groups {
        val members = mutableMapOf<Int, MutableList<Int>>()
        val invalid = mutableSetOf<Int>()
        val broken = mutableSetOf<Int>()
        val sql =
            """SELECT m.$_ID, m.$CONTAINER,
                      a.$ITEM_TYPE = $ITEM_TYPE_APPWIDGET AND a.$CONTAINER = $CONTAINER_DESKTOP
                      AND a.$PROFILE_ID = m.$PROFILE_ID AND (a.$OPTIONS & $POSITION_MASK) = 0
                      AND (m.$OPTIONS & $POSITION_MASK) != 0,
                      a.$ITEM_TYPE
               FROM $TABLE_NAME m LEFT JOIN $TABLE_NAME a ON a.$_ID = m.$CONTAINER
               WHERE m.$ITEM_TYPE = $ITEM_TYPE_APPWIDGET AND m.$CONTAINER > 0
               ORDER BY (m.$OPTIONS & $POSITION_MASK), m.$_ID"""
        table.rawQuery(sql) {
            while (moveToNext()) {
                val id = getInt(0)
                val parent = getInt(1)
                if (getInt(2) == 1) {
                    members.getOrPut(parent) { mutableListOf() }.add(id)
                } else {
                    invalid.add(id)
                    if (getInt(3) == ITEM_TYPE_APPWIDGET) broken.add(id)
                }
            }
        }
        return Groups(members, invalid, broken)
    }

    /** Prefer a desktop owner, then stack order. Unallocated ids do not identify a widget. */
    internal fun duplicateIds(
        table: SQLiteTable,
        groups: Groups,
        removed: Set<Int> = emptySet(),
    ): Set<Int> {
        if (groups.members.isEmpty()) return emptySet()
        val seen = mutableSetOf<Int>()
        return table.query(
            arrayOf(_ID, APPWIDGET_ID, CONTAINER),
            "$ITEM_TYPE = $ITEM_TYPE_APPWIDGET AND $APPWIDGET_ID > 0 AND " +
                "($RESTORED & ${FLAG_ID_NOT_VALID or FLAG_ID_ALLOCATED}) != $FLAG_ID_NOT_VALID",
            sortOrder = "($CONTAINER > 0), ($OPTIONS & $POSITION_MASK), $_ID",
        ) {
            buildSet {
                while (moveToNext()) {
                    val id = getInt(0)
                    if (id in groups.invalid || id in removed) continue
                    if (!seen.add(getInt(1)) && getInt(2) > 0) add(id)
                }
            }
        }
    }

    fun delete(db: SQLiteDatabase, ids: Collection<Int>): Int =
        delete(SQLiteTable(db, TABLE_NAME), match(ids), null)

    fun delete(table: SQLiteTable, selection: String?, args: Array<String>?): Int =
        deleteWithResult(table, selection, args).count

    internal fun deleteWithResult(
        table: SQLiteTable,
        selection: String?,
        args: Array<String>?,
    ): Deletion {
        val nested = table.inTransaction()
        return try {
            deleteAndPromote(table, selection, args)
        } catch (e: RuntimeException) {
            if (nested) throw e
            Log.e("WidgetStackRows", "Failed to delete workspace rows", e)
            Deletion(0)
        }
    }

    internal class Deletion(val count: Int, val promotions: Map<Int, Int> = emptyMap())

    internal fun deleteAndPromote(
        table: SQLiteTable,
        selection: String?,
        args: Array<String>?,
    ): Deletion {
        val groups = read(table)
        if (groups.members.isEmpty()) return Deletion(table.delete(selection, args))
        return table.newTransaction().use { transaction ->
            val db = transaction.db
            val result =
                if (selection.isNullOrEmpty()) Deletion(db.delete(TABLE_NAME, selection, args))
                else groups.deleteSelected(db, table, selection, args)
            transaction.commit()
            result
        }
    }

    private fun Groups.deleteSelected(
        db: SQLiteDatabase,
        table: SQLiteTable,
        selection: String,
        args: Array<String>?,
    ): Deletion {
        val ids =
            table.query(arrayOf(_ID), selection, args) {
                buildSet { while (moveToNext()) add(getInt(0)) }
            }
        val promotions = promotions(table, this, ids)
        for ((anchor, next) in promotions) promote(db, anchor, next, ids)
        val count = db.delete(TABLE_NAME, match(ids), null)
        check(count == ids.size)
        return Deletion(count, promotions)
    }

    internal fun promotions(table: SQLiteTable, groups: Groups, ids: Set<Int>): Map<Int, Int> =
        buildMap {
            val duplicates by lazy { duplicateIds(table, groups, ids) }
            for ((anchor, children) in groups.members) {
                if (anchor !in ids) continue
                val survivors = children.filterNot(ids::contains)
                if (survivors.isEmpty()) continue
                put(anchor, survivors.firstOrNull { it !in duplicates } ?: survivors.first())
            }
        }

    private fun Groups.promote(db: SQLiteDatabase, anchor: Int, next: Int, ids: Set<Int>) {
        val placement =
            "$CONTAINER, $SCREEN, $CELLX, $CELLY, $SPANX, $SPANY, $RANK, " +
                "$FREEX, $FREEY, $FREE_SCALE, $FREE_ROTATION"
        // Copy in SQLite to preserve NULLs and the exact stored free-layout coordinates.
        db.compileStatement(
                """UPDATE $TABLE_NAME SET ($placement) =
                   (SELECT $placement FROM $TABLE_NAME WHERE $_ID = $anchor),
                   $OPTIONS = $OPTIONS & ~$POSITION_MASK WHERE $_ID = $next"""
            )
            .use { check(it.executeUpdateDelete() == 1) }
        val children = members.getValue(anchor)
        val others = children.filter { it != next && it !in ids }
        val values = ContentValues().apply { put(CONTAINER, next) }
        if (others.isNotEmpty()) {
            check(db.update(TABLE_NAME, values, match(others), null) == others.size)
        }
        val broken = brokenLinks - ids
        if (broken.isNotEmpty()) {
            // A nested child must not become valid when its parent moves to the desktop.
            db.execSQL(
                """UPDATE $TABLE_NAME SET $CONTAINER = $next,
                   $OPTIONS = CASE WHEN $CONTAINER = $anchor THEN $OPTIONS
                                   ELSE $OPTIONS & ~$POSITION_MASK END
                   WHERE ${match(broken)} AND $CONTAINER IN ($anchor, ${children.joinToString()})"""
            )
        }
    }

    // Only integer ids are interpolated, so even a whole workspace needs no bind variables.
    private fun match(ids: Collection<Int>) = "$_ID IN (${ids.joinToString()})"

    /** Check before allocating a widget id. A new parent can also adopt a dangling child. */
    internal fun permitsInsert(db: SQLiteDatabase, values: ContentValues): Boolean {
        val id = values.getAsInteger(_ID)
        val widget = values.getAsInteger(ITEM_TYPE) == ITEM_TYPE_APPWIDGET
        for (key in values.keySet()) {
            if (!key.equals(CONTAINER, ignoreCase = true)) continue
            val parent = values.getAsString(key) ?: continue
            val where = "$_ID = ? AND $_ID > 0 AND $ITEM_TYPE = $ITEM_TYPE_APPWIDGET"
            if (DatabaseUtils.queryNumEntries(db, TABLE_NAME, where, arrayOf(parent)) > 0)
                return false
            if (widget && id != null && parent.toDoubleOrNull() == id.toDouble()) return false
        }
        return !widget ||
            id == null ||
            DatabaseUtils.queryNumEntries(db, TABLE_NAME, "$CONTAINER = $id") == 0L
    }

    /**
     * Compare the actual links on both sides of a provider update. This also catches a change to a
     * parent id or type that would turn existing children into members.
     */
    internal fun widgetLinks(db: SQLiteDatabase): Set<List<String?>> {
        val sql =
            """SELECT c.$_ID, c.$ITEM_TYPE, c.$CONTAINER, c.$PROFILE_ID, c.$OPTIONS & $POSITION_MASK,
                      p.$CONTAINER, p.$PROFILE_ID, p.$OPTIONS & $POSITION_MASK
               FROM $TABLE_NAME c JOIN $TABLE_NAME p ON p.$_ID = c.$CONTAINER
               WHERE c.$CONTAINER > 0 AND p.$ITEM_TYPE = $ITEM_TYPE_APPWIDGET"""
        return db.rawQuery(sql, null).use { c ->
            buildSet { while (c.moveToNext()) add(List(c.columnCount) { c.getString(it) }) }
        }
    }
}
