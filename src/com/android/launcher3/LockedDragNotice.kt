/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3

import android.content.Intent
import android.view.MotionEvent
import android.view.ViewConfiguration
import com.android.launcher3.settings.SettingsActivity
import com.android.launcher3.settings.SettingsHomescreen
import com.android.launcher3.views.ActivityContext
import com.android.launcher3.views.Snackbar
import kotlin.math.hypot

/**
 * Says that the layout is locked once a finger moves on from a long press that could not start a
 * drag. At most once a gesture.
 */
class LockedDragNotice(private val activity: ActivityContext) {

    private val slop by lazy { ViewConfiguration.get(activity.asContext()).scaledTouchSlop }
    private var pointerId = MotionEvent.INVALID_POINTER_ID
    private var lastX = 0f
    private var lastY = 0f
    private var heldX = 0f
    private var heldY = 0f
    private var refused = false

    /** Call when a long press would have dragged, before passing on the event that moved. */
    fun onDragRefused() {
        refused = true
        heldX = lastX
        heldY = lastY
    }

    fun onTouchEvent(ev: MotionEvent) {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            pointerId = ev.getPointerId(0)
            refused = false
        }
        val index = ev.findPointerIndex(pointerId)
        if (index < 0) return
        // Raw, as a widget moves under the finger when the pages do.
        lastX = ev.getRawX(index)
        lastY = ev.getRawY(index)
        if (
            ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            pointerId = MotionEvent.INVALID_POINTER_ID
        } else if (refused && hypot(lastX - heldX, lastY - heldY) > slop) {
            pointerId = MotionEvent.INVALID_POINTER_ID
            Snackbar.show(
                activity,
                activity.asContext().getText(R.string.page_layout_locked),
                R.string.home_edit_settings,
                null,
            ) {
                openSetting(activity)
            }
        }
    }

    companion object {
        /** Opens the settings at the layout lock. */
        fun openSetting(activity: ActivityContext) {
            val intent =
                Intent(activity.asContext(), SettingsHomescreen::class.java)
                    .putExtra(
                        SettingsActivity.EXTRA_FRAGMENT_HIGHLIGHT_KEY,
                        LauncherPrefs.WORKSPACE_LOCK.sharedPrefKey,
                    )
            // Logs and toasts if it cannot start.
            activity.startActivitySafely(null, intent, null)
        }
    }
}
