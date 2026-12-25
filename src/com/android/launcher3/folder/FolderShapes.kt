/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.content.Context
import com.android.launcher3.graphics.ShapeDelegate
import com.android.launcher3.graphics.ThemeManager
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.shapes.IconShapeModel
import com.android.launcher3.shapes.ShapesProvider

/** The shapes that a folder can have in place of the one that all folders share. */
object FolderShapes {

    /** Indexed by [FolderInfo.getShapeIndex] - 1. The index is stored, so only append to this. */
    private val KEYS =
        arrayOf(
            ShapesProvider.CIRCLE_KEY,
            ShapesProvider.SQUARE_KEY,
            ShapesProvider.SUPERELLIPSE_KEY,
            ShapesProvider.FOUR_SIDED_COOKIE_KEY,
            ShapesProvider.SEVEN_SIDED_COOKIE_KEY,
            ShapesProvider.ARCH_KEY,
            ShapesProvider.IOS_ROUNDED_SQUARE_KEY,
            ShapesProvider.MEOW_KEY,
            ShapesProvider.FLOWER_KEY,
            ShapesProvider.HEART_KEY,
            ShapesProvider.HEXAGON_KEY,
            ShapesProvider.LEAF_KEY,
            ShapesProvider.CLOUDY_KEY,
            ShapesProvider.CYLINDRICAL_KEY,
            ShapesProvider.STRETCHED_KEY,
            ShapesProvider.PEBBLE_KEY,
            ShapesProvider.PURE_SQUARE_KEY,
            ShapesProvider.RICE_BALLS_KEY,
            ShapesProvider.ROUNDED_RECT_KEY,
            ShapesProvider.SQUIRCLE_KEY,
            ShapesProvider.TAPERED_RECT_KEY,
            ShapesProvider.TEARDROP_KEY,
            ShapesProvider.VESSEL_KEY,
            ShapesProvider.ROUNDED_HEXAGON_KEY,
            ShapesProvider.DIAMOND_KEY,
            ShapesProvider.EGG_KEY,
            ShapesProvider.VERY_SUNNY_KEY,
            ShapesProvider.COMPLEX_CLOVER_KEY,
        )

    private val shapes = mutableMapOf<Int, ShapeDelegate?>()

    /** The shapes to choose from with their index, in the order of the icon shape setting. */
    val choices: List<Pair<Int, IconShapeModel>> by lazy {
        ShapesProvider.iconShapes.mapNotNull { model ->
            KEYS.indexOf(model.key).takeIf { it >= 0 }?.let { it + 1 to model }
        }
    }

    /** Whether the size of [info] allows a shape of its own, which must not be stretched. */
    @JvmStatic fun fits(info: FolderInfo): Boolean = info.spanX == info.spanY

    /** The shape of [info] itself, or null if it has the shared one. */
    @JvmStatic
    fun getOwnShape(info: FolderInfo): ShapeDelegate? =
        if (fits(info)) getOwnShape(info.shapeIndex) else null

    /** The shape of [index], or null if it stands for the shared one. */
    @JvmStatic
    fun getOwnShape(index: Int): ShapeDelegate? =
        if (index == FolderInfo.SHAPE_DEFAULT) null else getShape(index)

    @JvmStatic
    fun getShape(context: Context, info: FolderInfo): ShapeDelegate =
        getOwnShape(info) ?: ThemeManager.INSTANCE[context].folderShape

    /** The shape of a [choices] index, or null if there is none. */
    fun getShape(index: Int): ShapeDelegate? =
        synchronized(shapes) {
            shapes.getOrPut(index) {
                choices
                    .firstOrNull { it.first == index }
                    ?.let { ShapeDelegate.pickBestShape(it.second.pathString) }
            }
        }
}
