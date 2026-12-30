/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.launcher3.accessibility

import android.appwidget.AppWidgetHostView
import android.view.View
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.AbstractFloatingView.TYPE_ACTION_POPUP
import com.android.launcher3.BubbleTextView
import com.android.launcher3.CellLayout
import com.android.launcher3.Launcher
import com.android.launcher3.LockedDragNotice
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.WorkspaceFreeMode
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.PopupCategory.SYSTEM_SHORTCUT
import com.android.launcher3.popup.PopupData
import com.android.launcher3.util.CellAndSpan
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.widget.StackSize
import com.android.launcher3.widget.WidgetStackView
import com.android.launcher3.widget.util.WidgetSizeHandler.Companion.updateSizeRanges

/** Various popup actions for widget resizing */
object WidgetResizePopupDataSource {

    @JvmStatic
    fun increaseWidthAction() =
        resizeAction(R.drawable.ic_widget_width_increase, R.string.action_increase_width)

    @JvmStatic
    fun decreaseWidthAction() =
        resizeAction(R.drawable.ic_widget_width_decrease, R.string.action_decrease_width)

    @JvmStatic
    fun increaseHeightAction() =
        resizeAction(R.drawable.ic_widget_height_increase, R.string.action_increase_height)

    @JvmStatic
    fun decreaseHeightAction() =
        resizeAction(R.drawable.ic_widget_height_decrease, R.string.action_decrease_height)

    @JvmStatic
    fun increaseSizeAction() =
        iconResizeAction(R.drawable.ic_widget_width_increase, R.string.action_increase_size, 1)

    @JvmStatic
    fun decreaseSizeAction() =
        iconResizeAction(R.drawable.ic_widget_width_decrease, R.string.action_decrease_size, -1)

    private fun canResize(activity: ActivityContext): Boolean {
        if (Utilities.isWorkspaceEditAllowed(activity.asContext())) return true
        AbstractFloatingView.closeOpenViews(activity, true, TYPE_ACTION_POPUP)
        LockedDragNotice.show(activity)
        return false
    }

    private fun iconResizeAction(iconResId: Int, labelResId: Int, change: Int) =
        PopupData(iconResId = iconResId, labelResId = labelResId, category = SYSTEM_SHORTCUT) {
            activity,
            info,
            view ->
            if (!canResize(activity)) return@PopupData
            val lp = view.layoutParams as CellLayoutLayoutParams
            val resized =
                (activity as Launcher)
                    .workspace
                    .resizeHomeIcon(
                        view as BubbleTextView,
                        info.spanX + change,
                        CellAndSpan(lp.cellX, lp.cellY, lp.cellHSpan, lp.cellVSpan),
                        /* others= */ null,
                    )
            if (resized) {
                view.announceForAccessibility(
                    view.context.getString(R.string.icon_resized, info.spanX, info.spanY)
                )
            }
            // It only offers what was possible with the old size.
            AbstractFloatingView.closeOpenViews(activity, true, TYPE_ACTION_POPUP)
        }

    private fun resizeAction(iconResId: Int, labelResId: Int) =
        PopupData(iconResId = iconResId, labelResId = labelResId, category = SYSTEM_SHORTCUT) {
            activity,
            info,
            view ->
            performResizeAction(labelResId, activity, info, view)
        }

    @JvmStatic
    fun stackActions(host: WidgetStackView, layout: CellLayout, limits: StackSize) =
        listOf(
                increaseWidthAction(),
                decreaseWidthAction(),
                increaseHeightAction(),
                decreaseHeightAction(),
            )
            .filter { resizeTarget(it.labelResId, host, layout, limits) != null }

    private fun resizeTarget(
        action: Int,
        host: View,
        layout: CellLayout,
        limits: StackSize?,
    ): CellAndSpan? {
        val lp = host.layoutParams as? CellLayoutLayoutParams ?: return null
        val target = CellAndSpan(lp.cellX, lp.cellY, lp.cellHSpan, lp.cellVSpan)
        with(target) {
            when (action) {
                R.string.action_increase_width -> {
                    val right = layout.isRegionVacant(cellX + spanX, cellY, 1, spanY)
                    val left = layout.isRegionVacant(cellX - 1, cellY, 1, spanY)
                    if (!right && !left) return null
                    if (!right || (left && host.layoutDirection == View.LAYOUT_DIRECTION_RTL))
                        cellX--
                    spanX++
                }
                R.string.action_decrease_width -> spanX--
                R.string.action_increase_height -> {
                    if (!layout.isRegionVacant(cellX, cellY + spanY, spanX, 1)) {
                        if (!layout.isRegionVacant(cellX, cellY - 1, spanX, 1)) return null
                        cellY--
                    }
                    spanY++
                }
                R.string.action_decrease_height -> spanY--
                else -> return null
            }
            return target.takeIf { limits?.allows(spanX, spanY) != false }
        }
    }

    private fun resizeTo(target: CellAndSpan, host: View, layout: CellLayout): Boolean {
        val lp = host.layoutParams as CellLayoutLayoutParams
        layout.markCellsAsUnoccupiedForView(host)
        val resized =
            with(target) {
                layout.createAreaForResize(cellX, cellY, spanX, spanY, host, intArrayOf(0, 0), true)
            }
        if (resized) {
            lp.cellX = target.cellX
            lp.cellY = target.cellY
            lp.tmpCellX = target.cellX
            lp.tmpCellY = target.cellY
            lp.cellHSpan = target.spanX
            lp.cellVSpan = target.spanY
            host.requestLayout()
        }
        layout.markCellsAsOccupiedForView(host)
        return resized
    }

    private fun performResizeAction(
        action: Int,
        context: ActivityContext,
        info: ItemInfo,
        host: View,
    ) {
        if (!canResize(context)) return
        if ((context as? Launcher)?.isStackEditing == true) return
        if (host is WidgetStackView) {
            if (context !is Launcher || host.tag !== info) return
            val layout = host.parent?.parent as? CellLayout ?: return
            val limits = host.sizeLimits()
            val target = resizeTarget(action, host, layout, limits) ?: return
            host.beginResize(context.model, limits)
            resizeTo(target, host, layout)
            return
        }
        if ((context as? Launcher)?.model?.isWidgetStackAnchor(info) == true) return
        val lp = host.layoutParams as CellLayoutLayoutParams
        val layout = host.parent.parent as CellLayout
        if (WorkspaceFreeMode.isActive(layout)) {
            val target = resizeTarget(action, host, layout, limits = null) ?: return
            if (resizeTo(target, host, layout)) {
                (host as AppWidgetHostView).updateSizeRanges(target.spanX, target.spanY)
            }
            return
        }
        layout.markCellsAsUnoccupiedForView(host)

        if (action == R.string.action_increase_width) {
            if (
                ((host.layoutDirection == View.LAYOUT_DIRECTION_RTL) &&
                    layout.isRegionVacant(info.cellX - 1, info.cellY, 1, info.spanY)) ||
                    !layout.isRegionVacant(info.cellX + info.spanX, info.cellY, 1, info.spanY)
            ) {
                lp.cellX -= 1
                info.cellX--
            }
            lp.cellHSpan++
            info.spanX++
        } else if (action == R.string.action_decrease_width) {
            lp.cellHSpan--
            info.spanX--
        } else if (action == R.string.action_increase_height) {
            if (!layout.isRegionVacant(info.cellX, info.cellY + info.spanY, info.spanX, 1)) {
                lp.cellY -= 1
                info.cellY--
            }
            lp.cellVSpan++
            info.spanY++
        } else if (action == R.string.action_decrease_height) {
            lp.cellVSpan--
            info.spanY--
        }

        layout.markCellsAsOccupiedForView(host)
        (host as AppWidgetHostView).updateSizeRanges(info.spanX, info.spanY)
        host.requestLayout()
        context.modelWriter.updateItemInDatabase(info)
    }
}
