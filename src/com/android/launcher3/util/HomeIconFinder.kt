/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.util

import android.content.ComponentName
import android.os.UserHandle
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT_PREDICTION
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_FOLDER
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import java.util.function.Predicate

/** Finds the icon of an app on the home screen. Shortcuts and app pairs do not count. */
object HomeIconFinder {

    /** [page] is the index of a home page, null in the dock. [folder] holds the icon, if any. */
    data class Found(val item: ItemInfo, val page: Int?, val folder: FolderInfo?)

    @JvmStatic
    fun isApp(app: ComponentName, user: UserHandle) =
        Predicate<ItemInfo> {
            it.itemType == ITEM_TYPE_APPLICATION &&
                it.user == user &&
                it.targetComponent == app
        }

    /**
     * Returns the first match. Icons by themselves come before those in folders, and both are taken
     * from the visible pages, the dock and then the other pages.
     *
     * @param pages the items of each home page, in screen order
     * @param visiblePages the indexes of the pages that are shown
     * @param dock the items of the dock, or null if it is not shown
     */
    @JvmStatic
    fun find(
        matcher: Predicate<ItemInfo>,
        pages: List<List<ItemInfo>>,
        visiblePages: IntRange,
        dock: List<ItemInfo>?,
    ): Found? {
        val (visible, others) = pages.indices.partition { it in visiblePages }
        val places = buildList<Pair<Int?, List<ItemInfo>>> {
            visible.forEach { add(it to readingOrder(pages[it])) }
            dock?.let { items -> add(null to items.sortedBy { it.screenId }) }
            others.forEach { add(it to readingOrder(pages[it])) }
        }
        return places.firstNotNullOfOrNull { (page, items) ->
            items
                .firstOrNull { it.container != CONTAINER_HOTSEAT_PREDICTION && matcher.test(it) }
                ?.let { Found(it, page, null) }
        }
            ?: places.firstNotNullOfOrNull { (page, items) ->
                items.firstNotNullOfOrNull { folder ->
                    if (folder is FolderInfo && folder.itemType == ITEM_TYPE_FOLDER) {
                        folder
                            .getContents()
                            .firstOrNull { matcher.test(it) }
                            ?.let { Found(it, page, folder) }
                    } else {
                        null
                    }
                }
            }
    }

    private fun readingOrder(items: List<ItemInfo>) =
        items.sortedWith(compareBy<ItemInfo> { it.cellY }.thenBy { it.cellX })
}
