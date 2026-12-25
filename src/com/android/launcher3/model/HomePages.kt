/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.content.Context
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.HOME_PAGES
import com.android.launcher3.logging.FileLog
import com.android.launcher3.util.IntSet
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The home pages that stay when they are empty, and the main page, for each launcher store.
 *
 * Usable from any thread. It only records screen ids and never touches the items of a store.
 */
class HomePages(private val prefs: LauncherPrefs, private val openStore: () -> String) {

    /** Works on the store that is open for [context], which the preferences may not name. */
    constructor(
        context: Context
    ) : this(
        LauncherPrefs.get(context),
        { LauncherAppState.getInstance(context).model.modelDbController.openStoreName },
    )

    @JvmOverloads fun kept(db: String = openStore()): IntSet = read(db).keep

    /**
     * The highest screen id that is kept, the main page included, or -1. A new page needs a higher
     * one, or it would take over the mark of a main page that is gone.
     */
    @JvmOverloads
    fun lastKept(db: String = openStore()): Int =
        read(db).let { pages -> maxOf(pages.main, pages.keep.maxOrNull() ?: -1) }

    /** The screen id of the main page, or -1. */
    fun main(): Int = read(openStore()).main

    fun keep(ids: IntSet) {
        require(ids.all { it >= 0 }) { "Invalid screen ids $ids" }
        edit(openStore()) { pages, _ ->
            val keep = IntSet().addAll(pages.keep).addAll(ids)
            // A longer list would read as nothing stored.
            require(keep.size() <= MAX_IDS) { "Too many kept pages" }
            Pages(pages.main, keep)
        }
    }

    fun forget(ids: IntSet) =
        edit(openStore()) { pages, _ ->
            val keep = IntSet.wrap(pages.keep.filterNot(ids::contains))
            Pages(if (ids.contains(pages.main)) -1 else pages.main, keep)
        }

    /** Stores the main page; -1 removes the mark. */
    fun setMain(id: Int) {
        require(id >= -1) { "Invalid screen id $id" }
        edit(openStore()) { pages, _ -> Pages(id, pages.keep) }
    }

    /** What is stored for the open store, to be given back to [restore]. */
    fun snapshot(): String {
        val db = openStore()
        return JSONObject().put(db, read(db).toJson()).toString()
    }

    /** Puts back a [snapshot] of one store and leaves the other stores as they are now. */
    fun restore(snapshot: String) {
        val saved = root(snapshot)
        val db = saved.keys().asSequence().singleOrNull()
        if (db == null) {
            FileLog.e(TAG, "Unreadable home page snapshot")
            return
        }
        edit(db) { _, _ -> parse(saved, db) }
    }

    /** Gives [toDb], which now holds the layout of [fromDb], the same pages. */
    fun copy(fromDb: String, toDb: String) = edit(toDb) { _, root -> parse(root, fromDb) }

    fun clear(db: String) = edit(db) { _, _ -> Pages() }

    private fun read(db: String): Pages = parse(root(prefs.get(HOME_PAGES)), db)

    // The store name is resolved by the caller: it can wait for ModelDbController, which calls
    // into this class while it is locked.
    private fun edit(db: String, change: (Pages, JSONObject) -> Pages) {
        synchronized(LOCK) {
            // Read and written in the same storage, even if the user unlocks in between.
            @Suppress("DEPRECATION") val storage = prefs.backedUpPrefs
            val key = HOME_PAGES.sharedPrefKey
            val before = storage.getString(key, null)
            val root = root(before.orEmpty())
            val pages = change(parse(root, db), root)
            if (!pages.isEmpty) {
                root.put(db, pages.toJson())
            } else if (root.remove(db) == null) {
                return
            }
            // Synchronous, so that a new page is not lost when the process dies.
            if (!storage.edit().putString(key, root.toString()).commit()) {
                FileLog.e(TAG, "Failed to store the home pages of $db")
                // The map in memory has changed even so.
                storage.edit().putString(key, before).apply()
            }
        }
    }

    private class Pages(val main: Int = -1, val keep: IntSet = IntSet()) {
        val isEmpty
            get() = main < 0 && keep.isEmpty

        fun toJson(): JSONObject {
            val json = JSONObject()
            if (main >= 0) json.put(KEY_MAIN, main)
            if (!keep.isEmpty) json.put(KEY_KEEP, JSONArray(keep.toList()))
            return json
        }
    }

    private companion object {
        const val TAG = "HomePages"
        const val KEY_MAIN = "main"
        const val KEY_KEEP = "keep"
        const val MAX_IDS = 100
        val LOCK = Any()

        fun root(text: String): JSONObject =
            try {
                JSONObject(text)
            } catch (e: JSONException) {
                JSONObject()
            }

        /** Anything that is not a valid entry reads as nothing stored. */
        fun parse(root: JSONObject, db: String): Pages {
            val entry = root.optJSONObject(db) ?: return Pages()
            var main = -1
            if (entry.has(KEY_MAIN)) {
                main = (entry.opt(KEY_MAIN) as? Int)?.takeIf { it >= 0 } ?: return Pages()
            }
            val keep = IntSet()
            if (entry.has(KEY_KEEP)) {
                val ids = entry.opt(KEY_KEEP) as? JSONArray ?: return Pages()
                if (ids.length() > MAX_IDS) return Pages()
                for (i in 0 until ids.length()) {
                    keep.add((ids.opt(i) as? Int)?.takeIf { it >= 0 } ?: return Pages())
                }
            }
            return Pages(main, keep)
        }
    }
}
