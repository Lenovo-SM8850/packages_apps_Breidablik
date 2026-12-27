/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Comparator;
import java.util.List;

public class NewAppSelectionTest {
    @Test
    public void firstInstallOnly() {
        long now = NewAppSelection.WINDOW + 1;
        assertTrue(NewAppSelection.eligible(2, 2, now, false));
        assertFalse(NewAppSelection.eligible(1, 1, now, false));
        assertFalse(NewAppSelection.eligible(2, 3, now, false));
        assertFalse(NewAppSelection.eligible(2, 2, now, true));
        assertFalse(NewAppSelection.eligible(now + 1, now + 1, now, false));
    }

    @Test
    public void preserveOtherProfilesActivitiesAndShortcuts() {
        List<String> predictions = List.of("main:0", "main:10", "main:11", "second:0",
                "shortcut:0", "other:0");
        List<String> result = NewAppSelection.merge(predictions, List.of("main:0", "new:0"),
                Comparator.naturalOrder(), s -> s.startsWith("shortcut") ? null : s);
        assertEquals(List.of("main:0", "new:0", "main:10", "main:11", "second:0", "shortcut:0"),
                result);
    }

    @Test
    public void limitedAndUnique() {
        List<String> fresh = List.of("c", "z", "z", "y");
        assertEquals(List.of("z", "y", "a", "b"), NewAppSelection.merge(
                List.of("a", "z", "b", "d"), fresh, Comparator.reverseOrder(), s -> s));
        assertEquals(List.of("z"), NewAppSelection.merge(
                List.of("a"), fresh, Comparator.reverseOrder(), s -> s));
        assertTrue(NewAppSelection.merge(List.<String>of(), fresh,
                Comparator.reverseOrder(), s -> s).isEmpty());
    }
}
