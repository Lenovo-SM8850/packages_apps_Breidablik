/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.folder

import android.annotation.SuppressLint
import android.app.ActivityThread
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.util.Pair
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.GridLayout
import android.widget.ImageView
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.allapps.folders.DrawerFolderStore
import com.android.launcher3.model.data.DrawerFolderInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.ArrowPopup
import com.android.launcher3.popup.PopupCategory
import com.android.launcher3.popup.PopupData
import com.android.launcher3.util.Themes
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.views.BaseDragLayer
import kotlin.math.roundToInt

/** The "Folder color" entry of the folder popup, and the colors it offers. */
object FolderColorShortcut {

    /** Indexed by [FolderInfo.getColorIndex]. The first entry stands for the theme color. */
    private val COLORS =
        intArrayOf(
            0,
            R.color.folder_color_red,
            R.color.folder_color_orange,
            R.color.folder_color_yellow,
            R.color.folder_color_green,
            R.color.folder_color_teal,
            R.color.folder_color_blue,
            R.color.folder_color_purple,
            R.color.folder_color_pink,
        )

    private val popupData =
        PopupData(
            iconResId = R.drawable.ic_palette,
            labelResId = R.string.folder_color,
            category = PopupCategory.SYSTEM_SHORTCUT_FIXED,
        ) { activityContext: ActivityContext, itemInfo: ItemInfo, view: View ->
            AbstractFloatingView.closeAllOpenViews(activityContext)
            if (view is FolderIcon && itemInfo is FolderInfo) {
                FolderColorPopup(activityContext.asContext(), view, itemInfo).show()
            }
        }

    /** Returns the popup entry, or null when the color of [itemInfo] cannot be changed. */
    fun getPopupData(itemInfo: ItemInfo): PopupData? =
        popupData.takeIf {
            // A folder of the app list is no part of the home layout, so the lock leaves it. The
            // color of a linked home folder is that of such a folder.
            itemInfo is DrawerFolderInfo ||
                (itemInfo is FolderInfo &&
                    (itemInfo.container == CONTAINER_DESKTOP ||
                        itemInfo.container == CONTAINER_HOTSEAT) &&
                    (itemInfo.sourceId != null ||
                        Utilities.isWorkspaceEditAllowed(ActivityThread.currentApplication())))
        }

    /**
     * Returns the background for a [FolderInfo.getColorIndex] value: [themeColor] for the default,
     * otherwise the chosen color with the opacity of [themeColor].
     */
    @JvmStatic
    @ColorInt
    fun getBackgroundColor(context: Context, colorIndex: Int, @ColorInt themeColor: Int): Int =
        if (colorIndex == FolderInfo.COLOR_DEFAULT) themeColor
        else
            ColorUtils.setAlphaComponent(
                context.getColor(COLORS[colorIndex]),
                Color.alpha(themeColor),
            )
}

/** Popup next to a folder icon with one round swatch per color. */
@SuppressLint("ViewConstructor")
private class FolderColorPopup(
    context: Context,
    private val folderIcon: FolderIcon,
    private val folderInfo: FolderInfo,
) : ArrowPopup<ActivityContext>(context) {

    private var selectedSwatch: View? = null

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        layoutParams = BaseDragLayer.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)

        val touchSize = resources.getDimensionPixelSize(R.dimen.folder_color_swatch_touch_size)
        val padding = resources.getDimensionPixelSize(R.dimen.folder_color_popup_padding)
        val names = resources.getStringArray(R.array.folder_color_names)
        val availableWidth = mActivityContext.deviceProfile.deviceProperties.availableWidthPx
        val fitsOneRow = names.size * touchSize + 4 * padding <= availableWidth

        val grid =
            GridLayout(context).apply {
                columnCount = if (fitsOneRow) names.size else (names.size + 1) / 2
                setPadding(padding, padding, padding, padding)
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
        val isCurrent = colorIndex == folderInfo.colorIndex
        val textColor = Themes.getAttrColor(context, R.attr.folderTextColor)
        val swatchSize = resources.getDimensionPixelSize(R.dimen.folder_color_swatch_size)
        val density = resources.displayMetrics.density
        val circle =
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setSize(swatchSize, swatchSize)
                setColor(
                    FolderColorShortcut.getBackgroundColor(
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
        val sourceId = folderInfo.sourceId
        // The layout may have been locked or reloaded while the popup was open. A list folder
        // is no part of the layout, and its store refuses a folder that is gone.
        if (sourceId != null) {
            DrawerFolderStore.INSTANCE.get(context).setColor(sourceId, colorIndex)
        } else if (
            folderInfo is DrawerFolderInfo ||
                (Utilities.isWorkspaceEditAllowed(context) && folderIcon.isAttachedToWindow)
        ) {
            folderInfo.setColorIndex(colorIndex, mActivityContext.modelWriter)
            folderIcon.folderBackground.updateBgColor()
        }
        close(true)
    }

    override fun getTargetObjectLocation(outPos: Rect) {
        val scale = popupContainer.getDescendantRectRelativeToSelf(folderIcon, outPos)
        val iconLeft = outPos.left
        val iconTop = outPos.top
        folderIcon.getFolderBackgroundBounds(outPos)
        outPos.set(
            iconLeft + (outPos.left * scale).roundToInt(),
            iconTop + (outPos.top * scale).roundToInt(),
            iconLeft + (outPos.right * scale).roundToInt(),
            iconTop + (outPos.bottom * scale).roundToInt(),
        )
    }

    override fun shouldAddArrow(): Boolean = false

    // PopupContainer.getOpen() expects every TYPE_ACTION_POPUP to be a PopupContainer.
    override fun isOfType(type: Int): Boolean = (type and TYPE_OPTIONS_POPUP) != 0

    override fun onControllerInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action != MotionEvent.ACTION_DOWN || popupContainer.isEventOverView(this, ev)) {
            return false
        }
        close(true)
        return true
    }

    override fun getAccessibilityTarget(): Pair<View, String> =
        Pair.create(this, context.getString(R.string.folder_color))

    override fun getAccessibilityInitialFocusView(): View = selectedSwatch ?: this
}
