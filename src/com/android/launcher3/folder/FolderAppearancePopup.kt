/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ImageView
import androidx.annotation.StringRes
import com.android.launcher3.R
import com.android.launcher3.graphics.ShapeDelegate
import com.android.launcher3.graphics.ThemeManager
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.util.Themes

/** The look of an open folder: one swatch per color and per shape. */
@SuppressLint("ViewConstructor")
class FolderAppearancePopup(context: Context, folder: Folder) : FolderPopup(context, folder) {

    override val titleResId: Int
        get() = R.string.folder_appearance

    private var selectedSwatch: View? = null

    private val swatchSize = resources.getDimensionPixelSize(R.dimen.folder_color_swatch_size)
    private val touchSize = resources.getDimensionPixelSize(R.dimen.folder_color_swatch_touch_size)
    private val textColor = Themes.getAttrColor(context, R.attr.folderTextColor)
    private val colorNames = resources.getStringArray(R.array.folder_color_names)

    init {
        addSection(R.string.folder_color, colorNames.mapIndexed(::createColor))
        val isEnabled = FolderShapes.fits(folder.info)
        val shapes =
            listOf(createShape(FolderInfo.SHAPE_DEFAULT, R.string.folder_color_default)) +
                FolderShapes.choices.map { (index, shape) -> createShape(index, shape.titleId) }
        addSection(R.string.folder_shape, shapes.onEach { it.isEnabled = isEnabled }).alpha =
            if (isEnabled) 1f else DISABLED_ALPHA
    }

    private fun addSection(@StringRes titleResId: Int, swatches: List<View>): View {
        val padding = resources.getDimensionPixelSize(R.dimen.folder_color_popup_padding)
        val availableWidth = mActivityContext.deviceProfile.deviceProperties.availableWidthPx
        val fitsOneRow = colorNames.size * touchSize + 4 * padding <= availableWidth
        val grid =
            GridLayout(context).apply {
                columnCount = if (fitsOneRow) colorNames.size else (colorNames.size + 1) / 2
                setPadding(padding, padding, padding, padding)
                contentDescription = context.getString(titleResId)
            }
        for (swatch in swatches) {
            grid.addView(
                swatch,
                GridLayout.LayoutParams().apply {
                    width = touchSize
                    height = touchSize
                },
            )
        }
        inflateAndAdd<ViewGroup>(R.layout.system_shortcut_rows_container, this).addView(grid)
        return grid
    }

    private fun createColor(colorIndex: Int, name: String): View {
        val color =
            FolderColors.getBackgroundColor(
                context,
                colorIndex,
                Themes.getAttrColor(context, R.attr.folderPreviewColor),
            )
        val isCurrent = colorIndex == folder.info.colorIndex
        val swatch =
            createSwatch(ShapeDelegate.Circle(), color, name, isCurrent) {
                val info = folder.info
                if (info.sourceId != null) {
                    LinkedFolderActions.setColor(mActivityContext, info, colorIndex)
                } else {
                    info.setColorIndex(colorIndex, mActivityContext.modelWriter)
                }
                folder.onColorChanged()
            }
        if (isCurrent) selectedSwatch = swatch
        return swatch
    }

    private fun createShape(shapeIndex: Int, @StringRes name: Int): View =
        createSwatch(
            FolderShapes.getShape(shapeIndex) ?: ThemeManager.INSTANCE[context].folderShape,
            folder.closedBackgroundColor,
            context.getString(name),
            shapeIndex == folder.info.shapeIndex,
            isDefault = shapeIndex == FolderInfo.SHAPE_DEFAULT,
        ) {
            val info = folder.info
            if (info.sourceId != null) {
                LinkedFolderActions.setShape(mActivityContext, info, shapeIndex)
            } else {
                info.setShapeIndex(shapeIndex, mActivityContext.modelWriter)
            }
            folder.onShapeChanged()
        }

    /** The [isDefault] swatch can look like another one, so it always has a mark of its own. */
    private fun createSwatch(
        shape: ShapeDelegate,
        color: Int,
        name: String,
        isCurrent: Boolean,
        isDefault: Boolean = false,
        onSelected: () -> Unit,
    ): View =
        ImageView(context).apply {
            setImageDrawable(SwatchDrawable(shape, color, isCurrent))
            scaleType = ImageView.ScaleType.CENTER
            background =
                Themes.getAttrDrawable(context, android.R.attr.selectableItemBackgroundBorderless)
            if (isCurrent || isDefault) {
                val mark =
                    if (isDefault) R.drawable.ic_folder_default else R.drawable.ic_wallpaper_selected
                foregroundGravity = Gravity.CENTER
                foreground = context.getDrawable(mark)?.mutate()?.apply { setTint(textColor) }
            }
            isSelected = isCurrent
            isFocusable = true
            contentDescription = name
            setOnClickListener {
                // The layout may have been locked while the popup was open.
                if (FolderColors.canEdit(folder.info)) onSelected()
                close(true)
            }
        }

    /** A folder icon without apps, with a thicker outline if it [isCurrent]. */
    private inner class SwatchDrawable(
        private val shape: ShapeDelegate,
        private val color: Int,
        isCurrent: Boolean,
    ) : Drawable() {
        private val outlineColor =
            if (isCurrent) textColor else context.getColor(R.color.materialColorOutlineVariant)
        private val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                strokeWidth = resources.displayMetrics.density * if (isCurrent) 2 else 1
            }

        override fun draw(canvas: Canvas) {
            val rect = RectF(bounds)
            rect.inset(paint.strokeWidth / 2, paint.strokeWidth / 2)
            paint.style = Paint.Style.FILL
            paint.color = color
            shape.drawShapeInBounds(canvas, rect, paint)
            paint.style = Paint.Style.STROKE
            paint.color = outlineColor
            shape.drawShapeInBounds(canvas, rect, paint)
        }

        override fun getIntrinsicWidth(): Int = swatchSize

        override fun getIntrinsicHeight(): Int = swatchSize

        override fun setAlpha(alpha: Int) {}

        override fun setColorFilter(colorFilter: ColorFilter?) {}

        @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    override fun getAccessibilityInitialFocusView(): View = selectedSwatch ?: this

    private companion object {
        const val DISABLED_ALPHA = 0.38f
    }
}
