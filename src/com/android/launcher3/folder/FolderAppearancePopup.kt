/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.folder

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ImageView
import com.android.launcher3.R
import com.android.launcher3.util.Themes
import kotlin.math.roundToInt

/** The look of an open folder: one round swatch per color. */
@SuppressLint("ViewConstructor")
class FolderAppearancePopup(context: Context, folder: Folder) : FolderPopup(context, folder) {

    override val titleResId: Int
        get() = R.string.folder_appearance

    private var selectedSwatch: View? = null

    init {
        addColors()
    }

    private fun addColors() {
        val touchSize = resources.getDimensionPixelSize(R.dimen.folder_color_swatch_touch_size)
        val padding = resources.getDimensionPixelSize(R.dimen.folder_color_popup_padding)
        val names = resources.getStringArray(R.array.folder_color_names)
        val availableWidth = mActivityContext.deviceProfile.deviceProperties.availableWidthPx
        val fitsOneRow = names.size * touchSize + 4 * padding <= availableWidth

        val grid =
            GridLayout(context).apply {
                columnCount = if (fitsOneRow) names.size else (names.size + 1) / 2
                setPadding(padding, padding, padding, padding)
                contentDescription = context.getString(R.string.folder_color)
            }
        names.forEachIndexed { index, name ->
            val swatch = createSwatch(index, name)
            if (swatch.isSelected) selectedSwatch = swatch
            grid.addView(
                swatch,
                GridLayout.LayoutParams().apply {
                    width = touchSize
                    height = touchSize
                },
            )
        }
        inflateAndAdd<ViewGroup>(R.layout.system_shortcut_rows_container, this).addView(grid)
    }

    private fun createSwatch(colorIndex: Int, name: String): View {
        val isCurrent = colorIndex == folder.info.colorIndex
        val textColor = Themes.getAttrColor(context, R.attr.folderTextColor)
        val swatchSize = resources.getDimensionPixelSize(R.dimen.folder_color_swatch_size)
        val density = resources.displayMetrics.density
        val circle =
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setSize(swatchSize, swatchSize)
                setColor(
                    FolderColors.getBackgroundColor(
                        context,
                        colorIndex,
                        Themes.getAttrColor(context, R.attr.folderPreviewColor),
                    )
                )
                if (isCurrent) {
                    setStroke((2 * density).roundToInt(), textColor)
                } else {
                    setStroke(
                        density.roundToInt(),
                        context.getColor(R.color.materialColorOutlineVariant),
                    )
                }
            }
        return ImageView(context).apply {
            setImageDrawable(circle)
            scaleType = ImageView.ScaleType.CENTER
            background =
                Themes.getAttrDrawable(context, android.R.attr.selectableItemBackgroundBorderless)
            if (isCurrent) {
                foregroundGravity = Gravity.CENTER
                foreground =
                    context.getDrawable(R.drawable.ic_wallpaper_selected)?.mutate()?.apply {
                        setTint(textColor)
                    }
            }
            isSelected = isCurrent
            isFocusable = true
            contentDescription = name
            setOnClickListener { onColorSelected(colorIndex) }
        }
    }

    private fun onColorSelected(colorIndex: Int) {
        val info = folder.info
        // The layout may have been locked while the popup was open.
        if (FolderColors.canEdit(info)) {
            if (info.sourceId != null) {
                LinkedFolderActions.setColor(mActivityContext, info, colorIndex)
            } else {
                info.setColorIndex(colorIndex, mActivityContext.modelWriter)
            }
            folder.onColorChanged()
        }
        close(true)
    }

    override fun getAccessibilityInitialFocusView(): View = selectedSwatch ?: this
}
