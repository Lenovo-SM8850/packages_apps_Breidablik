/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps;

/** Twelve hue groups starting at red, then neutral tones in descending brightness. */
final class IconColorOrder {
    static int key(int color) {
        int r = (color >> 16) & 255;
        int g = (color >> 8) & 255;
        int b = color & 255;
        int max = Math.max(r, Math.max(g, b));
        int range = max - Math.min(r, Math.min(g, b));
        if (range <= 10 || range * 8 < max) return 12 + 255 - max;

        // HSV hue measured in sixths of a turn. Centre each group on a multiple of 30°.
        float sector;
        if (max == r) sector = (g - b) / (float) range;
        else if (max == g) sector = 2 + (b - r) / (float) range;
        else sector = 4 + (r - g) / (float) range;
        return (Math.round(sector * 2) + 12) % 12;
    }
}
