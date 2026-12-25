/*
 * SPDX-FileCopyrightText: DerpFest AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.util;

import android.content.Context;

import com.android.launcher3.R;
import com.android.launcher3.flowerpot.Flowerpot;
import com.android.launcher3.model.data.AppInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Utility functions for working with app lists.
 */
public class AppsListUtils {

    /**
     * Recategorization is computed on each call; kept so All Apps can signal that the installed
     * set changed (Flowerpot also refreshes intent matches at that point).
     */
    public static void clearPackageInfoCache() {
        // No-op: Flowerpot recategorizes from the current app list on every call.
    }

    /**
     * Categorizes apps using Lawnchair's Flowerpot rules (Play-store category lists plus
     * intent/code rules).
     */
    public static Map<String, List<AppInfo>> categorizeApps(
            Context context, List<AppInfo> appList) {
        Map<String, List<AppInfo>> categories = new TreeMap<>();
        if (appList == null || appList.isEmpty()) {
            return categories;
        }
        categories.putAll(Flowerpot.Manager.getInstance(context).categorizeApps(appList));
        return categories;
    }

    /**
     * Categorizes apps with Flowerpot first. Leftover apps that did not match a category are then
     * split into System Apps, Google Apps, and Others.
     */
    public static Map<String, List<AppInfo>> categorizeAppsWithSystemAndGoogle(
            Context context, List<AppInfo> appList) {
        Map<String, List<AppInfo>> categorized = categorizeApps(context, appList);
        if (categorized.isEmpty()) {
            return categorized;
        }

        String othersLabel = context.getString(R.string.others_category_label);
        List<AppInfo> leftovers = categorized.remove(othersLabel);
        if (leftovers == null || leftovers.isEmpty()) {
            return categorized;
        }

        List<AppInfo> systemApps = new ArrayList<>();
        List<AppInfo> googleApps = new ArrayList<>();
        List<AppInfo> otherApps = new ArrayList<>();

        for (AppInfo app : leftovers) {
            String packageName = app.getTargetPackage();
            if (packageName != null && packageName.startsWith("com.google.")) {
                googleApps.add(app);
            } else if (isSystemApp(context, app)) {
                systemApps.add(app);
            } else {
                otherApps.add(app);
            }
        }

        if (!systemApps.isEmpty()) {
            categorized.put(context.getString(R.string.system_apps_category_label), systemApps);
        }
        if (!googleApps.isEmpty()) {
            categorized.put(context.getString(R.string.google_apps_category_label), googleApps);
        }
        if (!otherApps.isEmpty()) {
            categorized.put(othersLabel, otherApps);
        }
        return categorized;
    }

    private static boolean isSystemApp(Context context, AppInfo app) {
        if (app == null || app.getTargetPackage() == null) {
            return false;
        }
        try {
            return new ApplicationInfoWrapper(context, app.getTargetPackage(), app.user)
                    .isSystem();
        } catch (Exception e) {
            return false;
        }
    }
}
