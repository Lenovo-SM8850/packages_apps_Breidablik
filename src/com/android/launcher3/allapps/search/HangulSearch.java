/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.search;

/** Matches one query character per syllable, including the IME's pending final consonant. */
final class HangulSearch {
    private static final String INITIALS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ";
    private static final String FINALS = " ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ";
    private static final String JOINED = "ㄳㄵㄶㄺㄻㄼㄽㄾㄿㅀㅄ";
    private static final String[] PAIRS = {
        "ㄱㅅ", "ㄴㅈ", "ㄴㅎ", "ㄹㄱ", "ㄹㅁ", "ㄹㅂ", "ㄹㅅ", "ㄹㅌ", "ㄹㅍ", "ㄹㅎ", "ㅂㅅ"
    };
    static final int NONE = 0;
    static final int INNER = 1;
    static final int START = 2;

    private static char initial(char c) {
        return c >= '가' && c <= '힣' ? INITIALS.charAt((c - '가') / 588) : 0;
    }

    static int rank(String query, String title) {
        if (query.isEmpty() || query.length() > title.length()) return NONE;
        for (int i = 0; i < query.length(); i++) {
            char c = query.charAt(i);
            if (initial(c) == 0 && INITIALS.indexOf(c) < 0) {
                if (JOINED.indexOf(c) < 0) return NONE;
                StringBuilder expanded = new StringBuilder(query.substring(0, i));
                for (; i < query.length(); i++) {
                    int joined = JOINED.indexOf(query.charAt(i));
                    if (joined < 0) expanded.append(query.charAt(i));
                    else expanded.append(PAIRS[joined]);
                }
                query = expanded.toString();
                break;
            }
        }
        int best = NONE;
        outer:
        for (int i = 0; i <= title.length() - query.length(); i++) {
            for (int j = 0; j < query.length(); j++) {
                char c = query.charAt(j);
                char actual = title.charAt(i + j);
                if (c == actual || c == initial(actual)) continue;
                // 카카옽 becomes 카카오토 when the next vowel arrives.
                if (j + 1 != query.length() || i + j + 1 >= title.length()
                        || initial(c) == 0 || initial(actual) == 0
                        || actual != c - (c - '가') % 28
                        || FINALS.charAt((c - '가') % 28) != initial(title.charAt(i + j + 1))) {
                    continue outer;
                }
            }
            if (i == 0 || !Character.isLetterOrDigit(title.charAt(i - 1))) return START;
            best = INNER;
        }
        return best;
    }
}
