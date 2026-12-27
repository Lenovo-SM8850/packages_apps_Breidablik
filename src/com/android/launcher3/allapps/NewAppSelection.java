/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Keeps the prediction service's capacity and order after the two newest packages. */
public final class NewAppSelection {
    public static final long WINDOW = TimeUnit.DAYS.toMillis(3);

    public static boolean recent(long first, long now) {
        return first > 0 && first <= now && now - first < WINDOW;
    }

    public static boolean eligible(long first, long updated, long now, boolean opened) {
        return !opened && first == updated && recent(first, now);
    }

    /** appKey identifies a component and user. Shortcuts return null and always keep their slot. */
    public static <T> List<T> merge(List<T> predictions, List<T> fresh, Comparator<T> newest,
            Function<T, ?> appKey) {
        if (predictions.isEmpty() || fresh.isEmpty()) return predictions;
        List<T> result = new ArrayList<>();
        Set<Object> promoted = new HashSet<>();
        fresh.stream().sorted(newest).filter(app -> promoted.add(appKey.apply(app)))
                .limit(Math.min(2, predictions.size())).forEachOrdered(result::add);
        for (T app : predictions) {
            if (result.size() == predictions.size()) break;
            if (!promoted.contains(appKey.apply(app))) result.add(app);
        }
        return result;
    }
}
