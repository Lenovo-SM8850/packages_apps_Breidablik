/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.search;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Cached title tokens and a per-query bounded optimal string alignment matcher. */
final class TitleSearch {
    private static final Pattern BREAK = Pattern.compile("[^\\p{L}]+");
    private static final int MAX_LENGTH = 32;
    final String title;
    final String lower;
    private final String[] words;

    TitleSearch(String title) {
        this.title = title;
        lower = title.toLowerCase(Locale.ROOT);
        words = BREAK.split(lower);
        for (int i = 0; i < words.length; i++) words[i] = decompose(words[i]);
    }

    private static String decompose(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFD);
    }

    static final class Query {
        final String lower;
        private final boolean allowSubstring;
        private final String key;
        private final int limit;
        private final int[][] rows;

        Query(String query) {
            lower = query.toLowerCase(Locale.ROOT);
            allowSubstring = (query.length() == 1 && query.charAt(0) >= '가'
                    && query.charAt(0) <= '힣')
                    || query.codePoints().filter(Character::isLetter).limit(2).count() == 2;
            boolean eligible = lower.length() >= 4 && lower.length() <= MAX_LENGTH
                    && lower.chars().allMatch(Character::isLetter);
            limit = !eligible ? 0 : lower.length() < 8 ? 1 : 2;
            key = eligible ? decompose(lower) : "";
            rows = new int[3][key.length() + limit + 1];
        }

        boolean substring(TitleSearch title) {
            return allowSubstring && title.lower.contains(lower);
        }

        boolean near(TitleSearch title) {
            if (limit == 0) return false;
            for (String word : title.words) {
                if (nearPrefix(word)) return true;
            }
            return false;
        }

        private boolean nearPrefix(String word) {
            int n = key.length();
            int end = Math.min(word.length(), n + limit);
            if (end < n - limit) return false;
            for (int j = 0; j <= end; j++) rows[0][j] = j;
            for (int i = 1; i <= n; i++) {
                int[] current = rows[i % 3];
                int[] previous = rows[(i - 1) % 3];
                int start = Math.max(1, i - limit);
                int last = Math.min(end, i + limit);
                current[start - 1] = start == 1 ? i : limit + 1;
                if (last < end) current[last + 1] = limit + 1;
                int best = limit + 1;
                for (int j = start; j <= last; j++) {
                    int cost = key.charAt(i - 1) == word.charAt(j - 1) ? 0 : 1;
                    int distance = Math.min(previous[j - 1] + cost,
                            1 + Math.min(current[j - 1], previous[j]));
                    if (i > 1 && j > 1 && key.charAt(i - 1) == word.charAt(j - 2)
                            && key.charAt(i - 2) == word.charAt(j - 1)) {
                        distance = Math.min(distance, rows[(i - 2) % 3][j - 2] + 1);
                    }
                    current[j] = distance;
                    best = Math.min(best, distance);
                }
                if (best > limit) return false;
            }
            return true;
        }
    }
}
