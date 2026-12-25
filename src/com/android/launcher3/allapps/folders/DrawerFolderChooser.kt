/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.util.Pair
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.android.launcher3.R
import com.android.launcher3.allapps.AllAppsStore
import com.android.launcher3.popup.ArrowPopup
import com.android.launcher3.popup.IconViewController
import com.android.launcher3.shortcuts.DeepShortcutView
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.Themes
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.views.BaseDragLayer

/**
 * Popup next to an app with a row for a new folder and one for each of [folders]. Those in
 * [holders] are marked and cannot be chosen. [onChosen] receives null for a new folder.
 */
@SuppressLint("ViewConstructor")
internal class DrawerFolderChooser(
    context: Context,
    private val originalView: View,
    private val app: ComponentKey,
    @StringRes private val title: Int,
    folders: List<DrawerFolder>,
    holders: List<String> = emptyList(),
    onChosen: (DrawerFolder?) -> Unit,
) : ArrowPopup<ActivityContext>(context), AllAppsStore.OnUpdateListener {

    private val newFolderRow: View

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        layoutParams = BaseDragLayer.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)

        val rows = LinearLayout(context).apply { orientation = VERTICAL }
        newFolderRow =
            addRow(
                rows,
                R.drawable.ic_create_new_folder,
                context.getText(R.string.create_new_folder_button_text),
            )
        newFolderRow.setOnClickListener { if (isOpen) onChosen(null) }

        for (folder in folders) {
            val row = addRow(rows, R.drawable.ic_folder, folder.displayName(context))
            if (folder.id in holders) {
                markHolder(row)
            } else {
                row.setOnClickListener { if (isOpen) onChosen(folder) }
            }
        }

        rows.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val scrollerHeight =
            minOf(
                rows.measuredHeight,
                resources.getDimensionPixelSize(R.dimen.drawer_folder_chooser_max_height),
                mActivityContext.deviceProfile.deviceProperties.availableHeightPx,
            )
        val scroller = ScrollView(context).apply { addView(rows) }
        inflateAndAdd<ViewGroup>(R.layout.system_shortcut_rows_container, this).apply {
            // Scrolled rows and their ripples would cover the round corners.
            clipToOutline = true
            addView(scroller, LinearLayout.LayoutParams(WRAP_CONTENT, scrollerHeight))
        }
    }

    private fun addRow(
        rows: ViewGroup,
        @DrawableRes icon: Int,
        label: CharSequence,
    ): DeepShortcutView =
        inflateAndAdd<DeepShortcutView>(R.layout.system_shortcut, rows).apply {
            // The popup only clears the color of rows that are direct children of the container.
            background = null
            iconView.setBackgroundResource(icon)
            bubbleText.text = label
        }

    private fun markHolder(row: DeepShortcutView) {
        val size = resources.getDimensionPixelSize(R.dimen.system_shortcut_icon_size)
        val margin = resources.getDimensionPixelSize(R.dimen.popup_padding_end)
        val check =
            ImageView(context).apply {
                setImageResource(R.drawable.ic_wallpaper_selected)
                imageTintList =
                    ColorStateList.valueOf(Themes.getAttrColor(context, R.attr.popupTextColor))
            }
        row.addView(
            check,
            FrameLayout.LayoutParams(size, size, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                marginEnd = margin
            },
        )
        row.bubbleText.apply {
            setPaddingRelative(paddingStart, paddingTop, size + 2 * margin, paddingBottom)
        }
        row.isScreenReaderFocusable = true
        // The selected state of the view itself would draw the highlight of home screen icons.
        row.accessibilityDelegate =
            object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfo,
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.isSelected = true
                }
            }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        mActivityContext.appsView.appsStore.addUpdateListener(this)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        mActivityContext.appsView.appsStore.removeUpdateListener(this)
    }

    override fun onAppsUpdated() {
        if (mActivityContext.appsView.appsStore.getApp(app) == null) close(true)
    }

    // The place of the app menu that this popup follows.
    override fun getTargetObjectLocation(outPos: Rect) {
        popupContainer.getDescendantRectRelativeToSelf(originalView, outPos)
        outPos.top += originalView.paddingTop
        outPos.left += originalView.paddingLeft
        outPos.right -= originalView.paddingRight
        val iconHeight = (originalView as? IconViewController)?.getIconHeight() ?: 0
        outPos.bottom = outPos.top + if (iconHeight > 0) iconHeight else originalView.height
    }

    // PopupContainer.getOpen() expects every TYPE_ACTION_POPUP to be a PopupContainer.
    override fun isOfType(type: Int): Boolean = (type and TYPE_OPTIONS_POPUP) != 0

    override fun onControllerInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action != MotionEvent.ACTION_DOWN || popupContainer.isEventOverView(this, ev)) {
            return false
        }
        close(true)
        return true
    }

    override fun handleClose(animate: Boolean) {
        super.handleClose(animate)
        if (hasFocus() && originalView.isAttachedToWindow) originalView.requestFocus()
    }

    override fun requestFocusOnOpened(): Boolean = true

    override fun getAccessibilityTarget(): Pair<View, String> =
        Pair.create(this, context.getString(title))

    override fun getAccessibilityInitialFocusView(): View = newFolderRow
}
