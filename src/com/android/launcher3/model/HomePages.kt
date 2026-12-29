/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.HOME_PAGES
import com.android.launcher3.logging.FileLog
import com.android.launcher3.util.IntSet
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The home pages that stay when they are empty, the main page and the order of the pages, for each
 * launcher store.
 *
 * Usable from any thread. It only records screen ids and never touches the items of a store.
 */
class HomePages(private val prefs: LauncherPrefs, private val openStore: () -> String) {

    enum class MoveResult {
        STORED,
        UNCHANGED,
        REFUSED,
        FAILED,
    }

    /** Works on the store that is open for [context], which the preferences may not name. */
    constructor(
        context: Context
    ) : this(
        LauncherPrefs.get(context),
        { LauncherAppState.getInstance(context).model.modelDbController.openStoreName },
    )

    @JvmOverloads fun kept(db: String = openStore()): IntSet = read(db).keep

    /**
     * The screen ids that are kept or have a place in the order, the main page included. A new page
     * must not get one, or it would take over the mark or the place of a page that is gone.
     */
    @JvmOverloads
    fun reserved(db: String = openStore()): IntSet =
        read(db).let { pages ->
            val ids = IntSet.wrap(pages.order).addAll(pages.keep)
            if (pages.main >= 0) ids.add(pages.main)
            ids
        }

    /** The highest [reserved] id, or -1. A new page needs a higher one. */
    @JvmOverloads fun lastKept(db: String = openStore()): Int = reserved(db).maxOrNull() ?: -1

    /** Whether anything is stored for [db]. A damaged entry counts as nothing. */
    fun hasEntry(db: String): Boolean = !read(db).isEmpty

    /** Whether the pages have a stored order. */
    @JvmOverloads fun hasOrder(db: String = openStore()): Boolean = read(db).order.isNotEmpty()

    /** The screen id of the main page, or -1. */
    fun main(): Int = read(openStore()).main

    /**
     * [ids] in the stored order, those without a place in it after them by id. With [pairs], as for
     * two panels, the ids 2n and 2n+1 stay together at the place of the one that is listed first.
     */
    @JvmOverloads
    fun sorted(ids: IntSet, pairs: Boolean, db: String = openStore()): List<Int> {
        val places = HashMap<Int, Int>()
        read(db).order.forEachIndexed { place, id -> places.putIfAbsent(unit(id, pairs), place) }
        // The sort is stable, so ids with the same place stay in id order.
        return ids.sortedBy { places[unit(it, pairs)] ?: Int.MAX_VALUE }
    }

    /**
     * Gives the pages of [moved] the place [index], counted in pages, or in pairs with [pairs].
     *
     * @param shown the stored ids of all pages, in the order shown
     * @param withRows the ids with items; one that is not [shown] keeps its place in the order
     */
    fun move(
        shown: List<Int>,
        moved: Set<Int>,
        index: Int,
        withRows: IntSet,
        pairs: Boolean,
        db: String,
    ): MoveResult {
        val invalid =
            moved.isEmpty() ||
                !shown.containsAll(moved) ||
                shown.size > MAX_ORDER ||
                shown.toSet().size < shown.size ||
                !shown.all(::isId) ||
                !withRows.all(::isId)
        if (invalid) return MoveResult.REFUSED
        synchronized(LOCK) {
            if (movesBlocked || replaced) return MoveResult.REFUSED
            val storage = storage()
            val before = storage.getString(HOME_PAGES.sharedPrefKey, null)
            // No text is nothing stored. Other text that cannot be read is left alone.
            val root =
                if (before.isNullOrEmpty()) JSONObject()
                else rootOrNull(before) ?: return MoveResult.REFUSED
            val old = parseOrNull(root, db) ?: return MoveResult.REFUSED
            val pages =
                reorder(old, shown, moved, index, withRows, pairs) ?: return MoveResult.REFUSED
            return when {
                pages.main == old.main && pages.order == old.order -> MoveResult.UNCHANGED
                save(storage, before, root, db, pages) -> MoveResult.STORED
                else -> MoveResult.FAILED
            }
        }
    }

    fun keep(ids: IntSet): Boolean {
        require(ids.all(::isId)) { "Invalid screen ids $ids" }
        return edit(openStore()) { pages, _ ->
            val keep = IntSet().addAll(pages.keep).addAll(ids)
            // A longer list would read as nothing stored.
            require(keep.size() <= MAX_IDS) { "Too many kept pages" }
            Pages(pages.main, keep, pages.order)
        }
    }

    fun forget(ids: IntSet): Boolean =
        edit(openStore()) { pages, _ ->
            val keep = IntSet.wrap(pages.keep.filterNot(ids::contains))
            val main = if (ids.contains(pages.main)) -1 else pages.main
            Pages(main, keep, pages.order.filterNot(ids::contains))
        }

    /** Stores the main page; -1 removes the mark. */
    fun setMain(id: Int): Boolean {
        require(id == -1 || isId(id)) { "Invalid screen id $id" }
        return edit(openStore()) { pages, _ -> Pages(id, pages.keep, pages.order) }
    }

    /** What is stored for the open store, to be given back to [restore]. */
    fun snapshot(): String {
        val db = openStore()
        return JSONObject().put(db, read(db).toJson()).toString()
    }

    /** Puts back a [snapshot] of one store and leaves the other stores as they are now. */
    fun restore(snapshot: String): Boolean {
        val saved = root(snapshot)
        val db = saved.keys().asSequence().singleOrNull()
        if (db == null) {
            FileLog.e(TAG, "Unreadable home page snapshot")
            return false
        }
        return edit(db) { _, _ -> parse(saved, db) }
    }

    /** Gives [toDb], which now holds the layout of [fromDb], the same pages. */
    fun copy(fromDb: String, toDb: String): Boolean = edit(toDb) { _, root -> parse(root, fromDb) }

    fun clear(db: String) {
        edit(db) { _, _ -> Pages() }
    }

    /**
     * Runs [commit], which stores the pages of a restored layout together with other preferences,
     * with no other write in between. Later writes are refused, as they would be about the layout
     * that was replaced, so the process has to end.
     */
    fun commitLayoutRestore(commit: () -> Unit) {
        synchronized(LOCK) {
            try {
                commit()
            } finally {
                // Also a failed commit is in memory.
                replaced = true
            }
        }
    }

    /** Lets moves and writes be made again, as in a new process. */
    @VisibleForTesting
    fun allowMoves() {
        synchronized(LOCK) {
            movesBlocked = false
            replaced = false
        }
    }

    private fun read(db: String): Pages = parse(root(prefs.get(HOME_PAGES)), db)

    // Read and written in the same storage, even if the user unlocks in between.
    @Suppress("DEPRECATION") private fun storage(): SharedPreferences = prefs.backedUpPrefs

    // The store name is resolved by the caller: it can wait for ModelDbController, which calls
    // into this class while it is locked.
    private fun edit(db: String, change: (Pages, JSONObject) -> Pages): Boolean {
        synchronized(LOCK) {
            if (replaced) return false
            val storage = storage()
            val before = storage.getString(HOME_PAGES.sharedPrefKey, null)
            val root = root(before.orEmpty())
            return save(storage, before, root, db, change(parse(root, db), root))
        }
    }

    // Under LOCK.
    private fun save(
        storage: SharedPreferences,
        before: String?,
        root: JSONObject,
        db: String,
        pages: Pages,
    ): Boolean {
        if (!pages.isEmpty) {
            root.put(db, pages.toJson())
        } else if (root.remove(db) == null) {
            return true
        }
        // Synchronous, so that a new page is not lost when the process dies.
        if (write(storage, root.toString())) return true
        FileLog.e(TAG, "Failed to store the home pages of $db")
        // The map in memory has changed even so.
        if (!write(storage, before)) {
            FileLog.e(TAG, "Failed to put the old home pages back, no more moves")
            movesBlocked = true
        }
        return false
    }

    private fun write(storage: SharedPreferences, text: String?): Boolean =
        try {
            storage.edit().putString(HOME_PAGES.sharedPrefKey, text).commit()
        } catch (e: RuntimeException) {
            FileLog.e(TAG, "Failed to write the home pages", e)
            false
        }

    private class Pages(
        val main: Int = -1,
        val keep: IntSet = IntSet(),
        val order: List<Int> = emptyList(),
    ) {
        val isEmpty
            get() = main < 0 && keep.isEmpty && order.isEmpty()

        fun toJson(): JSONObject {
            val json = JSONObject()
            if (main >= 0) json.put(KEY_MAIN, main)
            if (!keep.isEmpty) json.put(KEY_KEEP, JSONArray(keep.toList()))
            if (order.isNotEmpty()) json.put(KEY_ORDER, JSONArray(order))
            return json
        }
    }

    private companion object {
        const val TAG = "HomePages"
        const val KEY_MAIN = "main"
        const val KEY_KEEP = "keep"
        const val KEY_ORDER = "order"
        const val MAX_IDS = 100
        const val MAX_ORDER = 1000
        // A higher id is damage, so that the id after the highest one does not overflow.
        const val MAX_ID = 1_000_000
        val LOCK = Any()
        // Guarded by LOCK.
        var movesBlocked = false
        // Guarded by LOCK.
        var replaced = false

        fun isId(id: Int): Boolean = id in 0..MAX_ID

        /** What moves as one: a page, or with [pairs] the two that are shown side by side. */
        fun unit(id: Int, pairs: Boolean): Int = if (pairs) id - id % 2 else id

        /** [old] after a move, see [HomePages.move], or null if it cannot be made. */
        fun reorder(
            old: Pages,
            shown: List<Int>,
            moved: Set<Int>,
            index: Int,
            withRows: IntSet,
            pairs: Boolean,
        ): Pages? {
            val units = shown.groupByTo(LinkedHashMap()) { unit(it, pairs) }
            // A listed page that is not shown goes with the other one of its pair.
            for (id in old.order) {
                if (id !in shown && id in withRows) {
                    units[unit(id, pairs)]?.run {
                        add(id)
                        sort()
                    }
                }
            }
            val (chosen, others) = units.values.partition { it.any(moved::contains) }
            if (index !in 0..others.size) return null
            val order =
                others.toMutableList().apply { addAll(index, chosen) }.flatten().toMutableList()
            val first = order.first { it in shown }
            // Any other listed page with items stays behind the one it was behind.
            var behind: Int? = null
            for (id in old.order) {
                if (id !in order) {
                    if (id !in withRows) continue
                    order.add(behind?.let { order.indexOf(it) + 1 } ?: 0, id)
                }
                behind = id
            }
            if (order.size > MAX_ORDER) return null
            // Without a mark the first page is the main one, so the mark stays with that page.
            val main = if (old.main < 0 && first != shown.first()) shown.first() else old.main
            return Pages(main, old.keep, if (order == order.sorted()) emptyList() else order)
        }

        fun rootOrNull(text: String): JSONObject? =
            try {
                JSONObject(text)
            } catch (e: JSONException) {
                null
            }

        fun root(text: String): JSONObject = rootOrNull(text) ?: JSONObject()

        /** Anything that is not a valid entry reads as nothing stored. */
        fun parse(root: JSONObject, db: String): Pages = parseOrNull(root, db) ?: Pages()

        /** Like [parse], but null for an entry with damaged pages. */
        fun parseOrNull(root: JSONObject, db: String): Pages? {
            val value = root.opt(db) ?: return Pages()
            val entry = value as? JSONObject ?: return null
            var main = -1
            if (entry.has(KEY_MAIN)) {
                main = (entry.opt(KEY_MAIN) as? Int)?.takeIf(::isId) ?: return null
            }
            val keep = IntSet()
            if (entry.has(KEY_KEEP)) {
                val ids = entry.opt(KEY_KEEP) as? JSONArray ?: return null
                if (ids.length() > MAX_IDS) return null
                for (i in 0 until ids.length()) {
                    keep.add((ids.opt(i) as? Int)?.takeIf(::isId) ?: return null)
                }
            }
            return Pages(main, keep, parseOrder(entry))
        }

        /** A damaged order reads as none, which leaves the main and the kept pages. */
        fun parseOrder(entry: JSONObject): List<Int> {
            val ids = entry.opt(KEY_ORDER) as? JSONArray ?: return emptyList()
            if (ids.length() > MAX_ORDER) return emptyList()
            val order = LinkedHashSet<Int>()
            for (i in 0 until ids.length()) {
                val id = (ids.opt(i) as? Int)?.takeIf(::isId) ?: return emptyList()
                if (!order.add(id)) return emptyList()
            }
            return order.toList()
        }
    }
}
