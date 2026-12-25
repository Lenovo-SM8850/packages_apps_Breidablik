/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.model

import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_DEEP_SHORTCUT
import com.android.launcher3.Utilities
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.util.GridOccupancy

/** The size of an app icon or a deep shortcut on a home page, always a square of cells. */
object HomeIconSpan {
    const val MAX = 4

    @JvmStatic
    fun isIconType(itemType: Int) =
        itemType == ITEM_TYPE_APPLICATION || itemType == ITEM_TYPE_DEEP_SHORTCUT

    @JvmStatic fun supports(item: Any?) = item is WorkspaceItemInfo && isIconType(item.itemType)

    @JvmStatic
    fun isLarge(item: Any?) =
        supports(item) &&
            (item as ItemInfo).container == CONTAINER_DESKTOP &&
            (item.spanX > 1 || item.spanY > 1)

    /** Whether the user can give the item another size. */
    @JvmStatic
    fun canResize(context: Context, item: Any?) =
        supports(item) &&
            (item as ItemInfo).container == CONTAINER_DESKTOP &&
            !WorkspaceFreeMode.isEnabled(context) &&
            Utilities.isWorkspaceEditAllowed(context)

    /** The largest size within the stored span and the available cells. */
    @JvmStatic
    fun largest(spanX: Int, spanY: Int, columns: Int, rows: Int) =
        minOf(minOf(spanX, spanY, MAX), columns, rows).coerceAtLeast(1)

    @JvmStatic
    fun setSpan(item: ItemInfo, size: Int) {
        item.spanX = size
        item.spanY = size
    }

    /**
     * Finds the top left cell for a new [size] of the icon that has [span] cells at ([cellX],
     * [cellY]). The new area always shares cells with the old one, and moves as little as possible.
     * [occupied] has the cells of the other items.
     */
    @JvmStatic
    fun place(
        cellX: Int,
        cellY: Int,
        span: Int,
        size: Int,
        occupied: GridOccupancy,
        bounds: Rect,
    ): Point? {
        if (size !in 1..MAX) return null
        val shift = maxOf(size - span, 0)
        var best: Point? = null
        var bestDistance = Int.MAX_VALUE
        for (dy in 0..shift) {
            for (dx in 0..shift) {
                val x = cellX - dx
                val y = cellY - dy
                if (dx + dy >= bestDistance) continue
                if (x < bounds.left || x + size > bounds.right) continue
                if (y < bounds.top || y + size > bounds.bottom) continue
                if (!occupied.isRegionVacant(x, y, size, size)) continue
                best = Point(x, y)
                bestDistance = dx + dy
            }
        }
        return best
    }

    /**
     * Gives a home icon [size] x [size] cells and saves it. Does not move other items.
     *
     * @param screenId the page of the icon, with [cellX] and [cellY] as the page shows them
     * @param occupied the cells of the other items on the page
     * @param bounds the cells that the icon may use
     * @param span the size that the icon has at ([cellX], [cellY])
     * @return the top left cell, or null when nothing was changed
     */
    @JvmStatic
    @JvmOverloads
    fun resize(
        context: Context,
        writer: IModelWriter,
        item: ItemInfo,
        size: Int,
        screenId: Int,
        cellX: Int,
        cellY: Int,
        occupied: GridOccupancy,
        bounds: Rect,
        span: Int = item.spanX,
    ): Point? {
        if (!canResize(context, item)) return null
        val cell = place(cellX, cellY, span, size, occupied, bounds) ?: return null
        writer.modifyItemInDatabase(item, item.container, screenId, cell.x, cell.y, size, size)
        return cell
    }
}
