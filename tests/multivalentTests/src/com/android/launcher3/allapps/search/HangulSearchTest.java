/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.search;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class HangulSearchTest {
    @Test
    public void joinedInitials() {
        String joined = "ㄳㄵㄶㄺㄻㄼㄽㄾㄿㅀㅄ";
        String[] titles = {"가사", "나자", "나하", "라가", "라마", "라바", "라사", "라타", "라파", "라하", "바사"};
        for (int i = 0; i < titles.length; i++) {
            assertEquals(2, HangulSearch.rank(joined.substring(i, i + 1), titles[i]));
        }
        assertEquals(1, HangulSearch.rank("카ㄳㅄ", "내카가사바사"));
        assertEquals(0, HangulSearch.rank("ㄳ", "가"));
    }

    @Test
    public void consecutiveSyllables() {
        assertEquals(2, HangulSearch.rank("ㅋㅋㅇ", "카카오톡"));
        assertEquals(2, HangulSearch.rank("카ㅋㅇ", "내 카카오톡"));
        assertEquals(1, HangulSearch.rank("ㅋㅋㅇ", "내카카오톡"));
        assertEquals(0, HangulSearch.rank("ㅋㅋㅇ", "카 카오톡"));
        assertEquals(2, HangulSearch.rank("ㄲㅊ", "까치"));
        assertEquals(0, HangulSearch.rank("ㄱㅊ", "까치"));
        assertEquals(2, HangulSearch.rank("카카옽", "카카오토"));
        assertEquals(0, HangulSearch.rank("카카옽", "카카오맵"));
        assertEquals(0, HangulSearch.rank("카카옽", "카카오"));
    }
}
