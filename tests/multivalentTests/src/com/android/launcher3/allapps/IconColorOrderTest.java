/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class IconColorOrderTest {
    @Test
    public void rainbowThenNeutrals() {
        int[] colors = {0xffff0000, 0xffffff00, 0xff00ff00, 0xff00ffff, 0xff0000ff,
                0xffff00ff, 0xffffffff, 0xffcccccd, 0xff888888, 0xff000000};
        for (int i = 1; i < colors.length; i++) {
            assertTrue(IconColorOrder.key(colors[i - 1]) < IconColorOrder.key(colors[i]));
        }
        assertEquals(IconColorOrder.key(0xffff0010), IconColorOrder.key(0xffdd1000));
    }
}
