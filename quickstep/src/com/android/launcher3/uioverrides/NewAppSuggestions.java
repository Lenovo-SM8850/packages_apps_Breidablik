/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.uioverrides;

import static com.android.launcher3.LauncherPrefs.OPENED_NEW_APPS;
import static com.android.launcher3.LauncherPrefs.SHOW_NEW_APPS_FIRST;
import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.Executors.MODEL_EXECUTOR;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Process;
import android.text.TextUtils;
import android.util.Pair;

import com.android.launcher3.LauncherPrefChangeListener;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.LauncherSettings.Favorites;
import com.android.launcher3.allapps.NewAppSelection;
import com.android.launcher3.appprediction.PredictionRowView;
import com.android.launcher3.model.HiddenApps;
import com.android.launcher3.model.data.AppInfo;
import com.android.launcher3.model.data.ItemInfo;
import com.android.launcher3.model.data.PredictedItemInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Decorates only the primary drawer's copy of the service predictions. */
final class NewAppSuggestions implements LauncherPrefChangeListener {
    private final QuickstepLauncher mLauncher;
    private final LauncherPrefs mPrefs;
    private final Handler mHandler = new Handler(MAIN_EXECUTOR.getLooper());
    private final Runnable mExpire = this::refresh;
    private List<ItemInfo> mPredictions = List.of();
    // Model thread only. Keep promoted Intent identities stable across refreshes.
    private final Map<AppInfo, PredictedItemInfo> mPromoted = new IdentityHashMap<>();
    private volatile int mGeneration;
    private boolean mClosed;

    NewAppSuggestions(QuickstepLauncher launcher) {
        mLauncher = launcher;
        mPrefs = LauncherPrefs.get(launcher);
        mPrefs.addListener(this, SHOW_NEW_APPS_FIRST);
    }

    void close() {
        mClosed = true;
        mGeneration++;
        mHandler.removeCallbacks(mExpire);
        mPrefs.removeListener(this, SHOW_NEW_APPS_FIRST);
    }

    @Override
    public void onPrefChanged(String key) {
        if (SHOW_NEW_APPS_FIRST.getSharedPrefKey().equals(key)) refresh();
    }

    void bind(List<ItemInfo> predictions) {
        mPredictions = predictions;
        if (predictions.isEmpty() || row().getPredictedApps().isEmpty()) show(predictions);
        refresh();
    }

    private PredictionRowView<?> row() {
        return mLauncher.getAppsView().getFloatingHeaderView().findFixedRowByType(
                PredictionRowView.class);
    }

    private void show(List<ItemInfo> items) {
        PredictionRowView<?> row = row();
        if (!items.equals(row.getPredictedApps())) row.setPredictedApps(items);
    }

    // Record launches even with suggestions off. An install timestamp distinguishes reinstalls.
    void opened(ItemInfo item) {
        String pkg = item.getTargetPackage();
        if (pkg == null || !Process.myUserHandle().equals(item.user)) return;
        MODEL_EXECUTOR.execute(() -> {
            long now = System.currentTimeMillis();
            long first = firstInstall(pkg, now, false);
            if (first == 0) return;
            Set<String> opened = new HashSet<>(mPrefs.get(OPENED_NEW_APPS));
            if (!opened.add(pkg + ":" + first)) return;
            opened.removeIf(entry -> {
                try {
                    return !NewAppSelection.recent(
                            Long.parseLong(entry.substring(entry.lastIndexOf(':') + 1)), now);
                } catch (NumberFormatException invalid) {
                    return true;
                }
            });
            mPrefs.put(OPENED_NEW_APPS, opened);
            MAIN_EXECUTOR.execute(this::refresh);
        });
    }

    private long firstInstall(String pkg, long now, boolean opened) {
        try {
            PackageInfo info = mLauncher.getPackageManager().getPackageInfo(pkg, 0);
            if (info.applicationInfo == null || (info.applicationInfo.flags
                    & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) {
                return 0;
            }
            return NewAppSelection.eligible(info.firstInstallTime, info.lastUpdateTime, now, opened)
                    ? info.firstInstallTime : 0;
        } catch (PackageManager.NameNotFoundException | SecurityException unavailable) {
            return 0;
        }
    }

    void refresh() {
        if (mClosed) return;
        int generation = ++mGeneration;
        mHandler.removeCallbacks(mExpire);
        List<ItemInfo> predictions = mPredictions;
        if (predictions.isEmpty()) return;
        AppInfo[] apps = mLauncher.getAppsView().getAppsStore().getApps();
        boolean enabled = mPrefs.get(SHOW_NEW_APPS_FIRST);
        MODEL_EXECUTOR.execute(() -> {
            if (generation != mGeneration) return;
            HiddenApps hidden = HiddenApps.INSTANCE.get(mLauncher);
            List<ItemInfo> visible = new ArrayList<>();
            for (ItemInfo item : predictions) {
                if (item instanceof PredictedItemInfo
                        && !hidden.isHidden(item.getTargetPackage(), item.user)) {
                    visible.add(item);
                }
            }
            List<ItemInfo> fresh = new ArrayList<>();
            Map<AppInfo, PredictedItemInfo> current = new IdentityHashMap<>();
            Map<String, Long> times = new HashMap<>();
            long now = System.currentTimeMillis();
            Set<String> opened = mPrefs.get(OPENED_NEW_APPS);
            for (AppInfo app : apps) {
                if (!enabled || visible.isEmpty()) break;
                if (!Process.myUserHandle().equals(app.user) || app.isDisabled()
                        || !NewAppSelection.recent(app.firstInstallTime, now)) continue;
                String pkg = app.getTargetPackage();
                if (pkg == null || times.containsKey(pkg) || hidden.isHidden(pkg, app.user)) continue;
                long first = firstInstall(pkg, now, opened.contains(pkg + ":" + app.firstInstallTime));
                if (first != app.firstInstallTime) continue;
                times.put(pkg, first);
                PredictedItemInfo icon = mPromoted.get(app);
                if (icon == null || icon.bitmap != app.bitmap
                        || icon.runtimeStatusFlags != app.runtimeStatusFlags
                        || !TextUtils.equals(icon.title, app.title)
                        || !icon.getIntent().filterEquals(app.getIntent())) {
                    icon = new PredictedItemInfo(app.makeWorkspaceItem(mLauncher));
                    icon.container = Favorites.CONTAINER_ALL_APPS_PREDICTION;
                }
                current.put(app, icon);
                fresh.add(icon);
            }
            mPromoted.clear();
            mPromoted.putAll(current);
            List<ItemInfo> merged = NewAppSelection.merge(visible, fresh,
                    (a, b) -> Long.compare(times.get(b.getTargetPackage()),
                            times.get(a.getTargetPackage())),
                    item -> item.itemType == Favorites.ITEM_TYPE_APPLICATION
                            ? Pair.create(item.getTargetComponent(), item.user) : null);
            MAIN_EXECUTOR.execute(() -> {
                if (generation != mGeneration) return;
                show(merged);
                if (!times.isEmpty()) {
                    long oldest = java.util.Collections.min(times.values());
                    mHandler.postDelayed(mExpire, Math.max(1,
                            oldest + NewAppSelection.WINDOW - System.currentTimeMillis()));
                }
            });
        });
    }
}
