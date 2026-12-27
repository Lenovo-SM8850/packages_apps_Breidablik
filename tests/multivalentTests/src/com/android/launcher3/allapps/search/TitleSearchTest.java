/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.search;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TitleSearchTest {
    @Test
    public void innerLetters() {
        TitleSearch title = new TitleSearch("Calendar 12 카카오");
        assertFalse(new TitleSearch.Query("a").substring(title));
        assertFalse(new TitleSearch.Query("12").substring(title));
        assertTrue(new TitleSearch.Query("AL").substring(title));
        assertTrue(new TitleSearch.Query("오").substring(title));
    }

    @Test
    public void boundedWordPrefixes() {
        TitleSearch title = new TitleSearch("My Calendar");
        assertFalse(new TitleSearch.Query("cln").near(title));
        assertTrue(new TitleSearch.Query("clae").near(title));
        assertTrue(new TitleSearch.Query("calndar").near(title));
        assertTrue(new TitleSearch.Query("calenndar").near(title));
        assertFalse(new TitleSearch.Query("cxlynd").near(title));
        assertTrue(new TitleSearch.Query("cxlyndar").near(title));
        assertFalse(new TitleSearch.Query("cxlyndzr").near(title));
        assertFalse(new TitleSearch.Query("cal1").near(title));
        assertFalse(new TitleSearch.Query("lendar").near(title));
        assertTrue(new TitleSearch.Query("카카오툭").near(new TitleSearch("카카오톡")));
        assertFalse(new TitleSearch.Query("카카오밥").near(new TitleSearch("카카오톡")));
    }
}
