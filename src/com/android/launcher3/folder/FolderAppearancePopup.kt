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
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.graphics.ShapeDelegate
import com.android.launcher3.graphics.ThemeManager
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.util.Themes
import com.google.android.material.materialswitch.MaterialSwitch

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

    private val sections =
        LinearLayout(context).apply {
            orientation = VERTICAL
            clipChildren = false
        }

    /** The window can be too low for all [sections]. */
    private val scroller =
        ScrollView(context).apply {
            clipChildren = false
            addView(sections)
        }

    init {
        addView(scroller, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        addSection(R.string.folder_color, colorNames.mapIndexed(::createColor))
        val isEnabled = FolderShapes.fits(folder.info)
        val shapes =
            listOf(createShape(FolderInfo.SHAPE_DEFAULT, R.string.folder_color_default)) +
                FolderShapes.choices.map { (index, shape) -> createShape(index, shape.titleId) }
        addSection(R.string.folder_shape, shapes.onEach { it.isEnabled = isEnabled }).alpha =
            if (isEnabled) 1f else DISABLED_ALPHA
        // A folder of one cell has no space to scroll. Unlike the color and shape of a linked
        // folder, this always belongs to the home layout.
        if (
            folder.mFolderIcon.usesWorkspacePreviewLayout() &&
                Utilities.isWorkspaceEditAllowed(context)
        ) {
            addScrollOptions()
        }
    }

    override fun assignMarginsAndBackgrounds(viewGroup: ViewGroup) =
        super.assignMarginsAndBackgrounds(if (viewGroup === this) sections else viewGroup)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // The shadows are outside of the bounds, so only when the sections scroll.
        clipChildren = sections.height > scroller.height
    }

    private fun addRows(): ViewGroup =
        inflateAndAdd<ViewGroup>(R.layout.system_shortcut_rows_container, sections).apply {
            // From the start, so that the place of the popup is found with its full height.
            updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = mChildContainerMargin
            }
        }

    private fun addScrollOptions() {
        val rows = addRows()
        rows.updateLayoutParams { width = ViewGroup.LayoutParams.MATCH_PARENT }
        val scroll = addOption(rows, R.string.folder_scroll, FolderInfo.FLAG_SCROLL_APPS)
        val names = addOption(rows, R.string.folder_show_app_names, FolderInfo.FLAG_SHOW_APP_NAMES)
        names.isVisible = scroll.isChecked
        scroll.setOnCheckedChangeListener { _, isChecked ->
            setOption(FolderInfo.FLAG_SCROLL_APPS, isChecked)
            names.isVisible = isChecked
            if (isOpen) orientAboutObject()
        }
    }

    private fun addOption(rows: ViewGroup, @StringRes label: Int, option: Int): MaterialSwitch {
        val view: MaterialSwitch = inflateAndAdd(R.layout.folder_option_switch, rows)
        view.setText(label)
        view.isChecked = folder.info.hasOption(option)
        view.setOnCheckedChangeListener { _, isChecked -> setOption(option, isChecked) }
        return view
    }

    private fun setOption(option: Int, isEnabled: Boolean) {
        // The layout may have been locked while the popup was open.
        if (!Utilities.isWorkspaceEditAllowed(context)) {
            close(true)
            return
        }
        folder.info.setOption(option, isEnabled, mActivityContext.modelWriter)
        folder.onScrollOptionsChanged()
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
        addRows().addView(grid)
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
