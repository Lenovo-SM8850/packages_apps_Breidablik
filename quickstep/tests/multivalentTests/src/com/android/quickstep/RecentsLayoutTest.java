// SPDX-License-Identifier: Apache-2.0

package com.android.quickstep;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.android.launcher3.deviceprofile.OverviewProfile;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class RecentsLayoutTest {
    @Test
    public void largeStyleRequiresKnownValueAndLargeScreen() {
        assertEquals("default", OverviewProfile.Factory.resolveLargeStyle(true, "unknown"));
        assertEquals("default", OverviewProfile.Factory.resolveLargeStyle(false, "row"));
        assertEquals("default", OverviewProfile.Factory.resolveLargeStyle(true, "default"));
        for (String style : new String[]{
                "small_grid", "row", "stock", "staple", "ios", "oxygen"}) {
            assertEquals(style, OverviewProfile.Factory.resolveLargeStyle(true, style));
        }
    }

    @Test
    public void threeLeavesMatchByIdWithOverlay() {
        assertArrayEquals(new int[]{2, 0, 1}, TaskViewUtils.matchLeafTargets(
                new int[]{10, 20, 11}, new int[]{20, 11, 10, 99}));
    }

    @Test
    public void fourLeavesMatchByIdInBranchOrder() {
        assertArrayEquals(new int[]{0, 2, 3, 1}, TaskViewUtils.matchLeafTargets(
                new int[]{10, 20, 21, 11}, new int[]{10, 11, 20, 21}));
    }

    @Test
    public void sharedTargetsAndPairsKeepBranchMapping() {
        assertNull(TaskViewUtils.matchLeafTargets(new int[]{10, 20, 11}, new int[]{10, 20}));
        assertNull(TaskViewUtils.matchLeafTargets(new int[]{10, 20}, new int[]{10, 20}));
    }
}
