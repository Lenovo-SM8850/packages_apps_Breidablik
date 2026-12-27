/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.taskbar;

import android.graphics.Canvas;
import android.view.Display;
import android.view.View;

/**
 * Moves the navigation buttons, the stashed handles and the icons of the taskbar by a few pixels
 * every minute, so that they do not burn into an OLED panel.
 */
class TaskbarBurnInProtection {

    private static final long INTERVAL_MS = 60_000;

    // The lengths have no common factor, so that every pair of offsets comes up.
    private static final int[] OFFSETS_X = {0, 1, 2, 1, 0, -1, -2, -1};
    private static final int[] OFFSETS_Y = {0, 1, 2, 2, 1, 0, -1, -2, -1};

    private final View mHost;
    private final Runnable mMove = this::move;
    private int mStep;

    TaskbarBurnInProtection(View host) {
        mHost = host;
    }

    void start() {
        stop();
        final Display display = mHost.getDisplay();
        if (display != null && display.getDisplayId() == Display.DEFAULT_DISPLAY
                && display.getState() != Display.STATE_OFF) {
            mHost.postDelayed(mMove, INTERVAL_MS);
        }
    }

    void stop() {
        mHost.removeCallbacks(mMove);
    }

    private void move() {
        mStep = (mStep + 1) % (OFFSETS_X.length * OFFSETS_Y.length);
        mHost.invalidate();
        mHost.postDelayed(mMove, INTERVAL_MS);
    }

    /** Applies the current offset to {@code canvas}. */
    void translate(Canvas canvas) {
        canvas.translate(OFFSETS_X[mStep % OFFSETS_X.length], OFFSETS_Y[mStep % OFFSETS_Y.length]);
    }
}
