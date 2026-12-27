/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Locale;

public class DrawerCalculatorTest {
    @Test
    public void arithmetic() {
        String[][] cases = {
            {"125*4", "500"}, {"12.5 / 3", "4.1666666667"},
            {"100/5/2", "10"}, {"10-5-2", "3"}, {"5000-1000-2000", "2000"},
            {"1/3", "0.3333333333"}, {"1.00000000005+0", "1.0000000001"},
            {"1/30000000000", "0.00000000003333333333"},
            {"10^39+1", "1" + "0".repeat(38) + "1"},
            {"2^10", "1024"}, {"(3+4)*2", "14"}, {"50%", "0.5"}, {"３×４", "12"},
            {"１０÷２", "5"}, {"4−7", "-3"}, {"2+3*4", "14"}, {"(1+2)%", "0.03"},
            {"1/2", "0.5"}, {"2^-2", "0.25"}, {"-2^2", "-4"}, {"(-2)^2", "4"},
            {"2^3^2", "512"}, {" .1 + .2 ", "0.3"}, {"100*5%", "5"}, {"0*4", "0"},
            {"2*-3", "-6"}, {"1-1", "0"}, {"6 / 3 * 2", "4"}, {"2^0", "1"}
        };
        for (String[] pair : cases) {
            assertEquals(pair[1], DrawerCalculator.evaluate(pair[0], Locale.US));
        }
        assertEquals("6,25", DrawerCalculator.evaluate("12,5/2", Locale.GERMANY));
    }

    @Test
    public void ignoreNonExpressionsAndOverflow() {
        for (String input : new String[] {null, "", " ", "4", "-12", "+123", "(1)", "12.5",
                "1.2.3", "2026-12-27", "12/27/2026", "010-1234-5678", "+1 415 555 1234",
                "1588-1234", "555-1234", "2026-12", "10^40", "10^-41",
                "1/0", "0^-1", "2^101", "2^-101", "2^1.5", "2^2^100", "(", "(2+3",
                "5+", "q", "2+3)", "1,2+1", "1 2+3", "1e10+1", "5%%", "2(3)",
                "1+".repeat(50) + "1"}) {
            assertNull(DrawerCalculator.evaluate(input, Locale.US));
        }
        assertNull(DrawerCalculator.evaluate("1.000*2", Locale.GERMANY));
        assertNull(DrawerCalculator.evaluate("2+12.345.678", Locale.GERMANY));
        assertNull(DrawerCalculator.evaluate("1,2+1.2", Locale.GERMANY));
    }
}
