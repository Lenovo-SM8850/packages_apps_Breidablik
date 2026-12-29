/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.split

import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.model.data.AppPairInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.util.ComponentKey
import java.util.function.Predicate

/** Finds the apps that an app is saved with in the app pairs of the home screen. */
object SplitPartnerFinder {
    const val MAX_PARTNERS = 3

    /**
     * Returns the partners of [first] in page and cell order, the hotseat after the pages.
     *
     * @param items the items of the loaded home layout
     * @param isUsable whether a partner can be opened now
     */
    @JvmStatic
    fun find(
        items: Iterable<ItemInfo>,
        first: ComponentKey,
        isUsable: Predicate<WorkspaceItemInfo>,
    ): List<WorkspaceItemInfo> {
        val byId = items.associateBy { it.id }
        return byId.values
            .filterIsInstance<AppPairInfo>()
            .filter { it.getAppContents().size == 2 }
            .mapNotNull { pair -> placeOf(pair, byId)?.let { it to pair } }
            .sortedWith(compareBy(PLACE_ORDER) { it.first })
            .asSequence()
            .mapNotNull { partnerOf(it.second, first) }
            .filter { isUsable.test(it) }
            .distinctBy { it.componentKey }
            .take(MAX_PARTNERS)
            .toList()
    }

    private fun partnerOf(pair: AppPairInfo, first: ComponentKey): WorkspaceItemInfo? {
        val (one, other) = pair.getAppContents()
        val partner =
            when (first) {
                one.componentKey -> other
                other.componentKey -> one
                else -> return null
            }
        // An app beside itself needs several instances, whichever of its activities was saved.
        val isSameApp =
            partner.user == first.user && partner.targetPackage == first.componentName.packageName
        return partner.takeIf { !isSameApp || it.supportsMultiInstance() }
    }

    /** Where a pair is on the home screen; a pair in a folder is where the folder is. */
    private fun placeOf(item: ItemInfo, byId: Map<Int, ItemInfo>): Place? =
        when (item.container) {
            CONTAINER_DESKTOP -> Place(0, item.screenId, item.cellY, item.cellX)
            CONTAINER_HOTSEAT -> Place(1, item.screenId, 0, 0)
            else ->
                (byId[item.container] as? FolderInfo)
                    ?.let { placeOf(it, byId) }
                    ?.copy(rank = item.rank)
        }

    private data class Place(
        val area: Int,
        val screen: Int,
        val row: Int,
        val column: Int,
        val rank: Int = 0,
    )

    private val PLACE_ORDER =
        compareBy<Place>({ it.area }, { it.screen }, { it.row }, { it.column }, { it.rank })
}
