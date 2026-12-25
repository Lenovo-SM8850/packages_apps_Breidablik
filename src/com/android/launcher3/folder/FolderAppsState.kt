/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.content.ComponentName
import android.os.Bundle
import android.os.UserHandle
import com.android.launcher3.search.StringMatcherUtility
import com.android.launcher3.util.ComponentKey
import java.util.Locale

/**
 * What the user did in [FolderAppsSheet]. Keeps keys instead of apps and views, so that it can
 * outlive the sheet. [store] names the database of a home folder, whose [folderId] is only unique
 * there.
 */
class FolderAppsState(val kind: Kind, val folderId: String, val store: String? = null) {

    enum class Kind {
        HOME,
        DRAWER,

        /** The app list folder that a home folder is linked to. */
        LINKED,
    }

    private val held = mutableSetOf<ComponentKey>()
    private val toggled = linkedSetOf<ComponentKey>()

    var query = ""

    /** The first visible row and its distance from the top of the list. */
    var scrollPosition = 0
    var scrollOffset = 0

    /** The apps of the folder without the changes of the user. */
    val atOpen: Set<ComponentKey>
        get() = held.toSet()

    /** The apps the folder shall have, the added ones last in the order they were ticked. */
    val ticked: List<ComponentKey>
        get() = (held - toggled).toList() + (toggled - held)

    /**
     * Saves what the user did, without the apps [refresh] takes from the folder again. [serials]
     * has the serial number of each profile; apps of a profile that is gone are left out.
     */
    fun save(serials: Map<UserHandle, Long>): Bundle {
        fun encode(keys: Set<ComponentKey>) =
            keys
                .mapNotNull { key ->
                    serials[key.user]?.let { "${key.componentName.flattenToString()}#$it" }
                }
                .toTypedArray()
        return Bundle().apply {
            putString(SAVED_KIND, kind.name)
            putString(SAVED_FOLDER_ID, folderId)
            putString(SAVED_STORE, store)
            putStringArray(SAVED_ADDED, encode(toggled - held))
            putStringArray(SAVED_REMOVED, encode(toggled.intersect(held)))
            putString(SAVED_QUERY, query)
            putInt(SAVED_SCROLL_POSITION, scrollPosition)
            putInt(SAVED_SCROLL_OFFSET, scrollOffset)
        }
    }

    /** Takes over the content of the folder, except for the apps the user toggled. */
    fun refresh(rows: List<FolderApps.Row>) {
        for (row in rows) {
            val key = row.app.key
            if (key in toggled) continue
            if (row.ticked) held.add(key) else held.remove(key)
        }
    }

    fun toggle(row: FolderApps.Row) {
        if (row.paused) return
        val key = row.app.key
        if (!toggled.remove(key)) toggled.add(key)
    }

    fun isTicked(row: FolderApps.Row): Boolean {
        val key = row.app.key
        // An app that was paused after the user unticked it stays in the folder.
        if (key in held) return row.paused || key !in toggled
        return key in toggled
    }

    fun tickedCount(rows: List<FolderApps.Row>): Int = rows.count { isTicked(it) }

    fun hasChanges(rows: List<FolderApps.Row>): Boolean =
        rows.any { isTicked(it) != (it.app.key in held) }

    /**
     * Whether saving removes the folder. [stored] is the number of apps in the app list folder,
     * with those that have no row now: they keep the folder.
     */
    fun removesFolder(rows: List<FolderApps.Row>, stored: Int): Boolean =
        kind != Kind.HOME && tickedCount(rows) == 0 && rows.count { it.ticked } >= stored

    /** The rows that match [query] the way the search of the app list does. */
    fun filter(rows: List<FolderApps.Row>): List<FolderApps.Row> {
        val text = query.trim().lowercase(Locale.getDefault())
        if (text.isEmpty()) return rows
        val matcher = StringMatcherUtility.StringMatcher.getInstance()
        return rows.filter {
            StringMatcherUtility.matches(text, it.app.title?.toString().orEmpty(), matcher)
        }
    }

    companion object {
        private const val SAVED_KIND = "kind"
        private const val SAVED_FOLDER_ID = "folder_id"
        private const val SAVED_STORE = "store"
        private const val SAVED_ADDED = "added"
        private const val SAVED_REMOVED = "removed"
        private const val SAVED_QUERY = "query"
        private const val SAVED_SCROLL_POSITION = "scroll_position"
        private const val SAVED_SCROLL_OFFSET = "scroll_offset"

        /** The state written by [save]. [serials] as there. */
        fun restore(saved: Bundle, serials: Map<UserHandle, Long>): FolderAppsState {
            val users = serials.entries.associate { it.value to it.key }
            fun decode(name: String) =
                requireNotNull(saved.getStringArray(name)).mapNotNull { text ->
                    val component =
                        requireNotNull(
                            ComponentName.unflattenFromString(text.substringBeforeLast('#'))
                        )
                    users[text.substringAfterLast('#').toLong()]?.let {
                        ComponentKey(component, it)
                    }
                }
            val state =
                FolderAppsState(
                    Kind.valueOf(requireNotNull(saved.getString(SAVED_KIND))),
                    requireNotNull(saved.getString(SAVED_FOLDER_ID)),
                    saved.getString(SAVED_STORE),
                )
            val removed = decode(SAVED_REMOVED)
            state.held.addAll(removed)
            state.toggled.addAll(removed)
            state.toggled.addAll(decode(SAVED_ADDED))
            state.query = requireNotNull(saved.getString(SAVED_QUERY))
            state.scrollPosition = saved.getInt(SAVED_SCROLL_POSITION)
            state.scrollOffset = saved.getInt(SAVED_SCROLL_OFFSET)
            return state
        }
    }
}
