/*
 * Copyright (C) 2015 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.allapps.search;

import static com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_EMPTY_SEARCH;

import android.content.Context;
import android.os.Handler;
import android.os.UserHandle;
import android.os.UserManager;

import androidx.annotation.AnyThread;

import com.android.launcher3.LauncherAppState;
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem;
import com.android.launcher3.model.HiddenApps;
import com.android.launcher3.model.data.AppInfo;
import com.android.launcher3.search.SearchAlgorithm;
import com.android.launcher3.search.SearchCallback;
import com.android.launcher3.search.StringMatcherUtility;
import com.android.launcher3.util.LooperExecutor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The default search implementation.
 */
public class DefaultAppSearchAlgorithm implements SearchAlgorithm<AdapterItem> {

    private final LauncherAppState mAppState;
    private final Handler mResultHandler;
    private final boolean mAddNoResultsMessage;
    // Changes with each new or cancelled query, so that older work is dropped.
    private final AtomicInteger mGeneration = new AtomicInteger();
    // Shortcuts and settings of this search session, null while nothing is searched.
    private LocalSearchSources mLocalSources;
    // Model thread only. Reuse tokens until the title at this position changes.
    private final ArrayList<TitleSearch> mTitles = new ArrayList<>();

    public DefaultAppSearchAlgorithm(Context context, LooperExecutor uiExecutor) {
        this(context, uiExecutor, false);
    }

    public DefaultAppSearchAlgorithm(
            Context context, LooperExecutor uiExecutor, boolean addNoResultsMessage) {
        mAppState = LauncherAppState.getInstance(context);
        mResultHandler = new Handler(uiExecutor.getLooper());
        mAddNoResultsMessage = addNoResultsMessage;
    }

    @Override
    public void cancel(boolean interruptActiveRequests) {
        if (interruptActiveRequests) {
            mGeneration.incrementAndGet();
            mLocalSources = null;
            mResultHandler.removeCallbacksAndMessages(null);
        }
    }

    @Override
    public void doSearch(String query, SearchCallback<AdapterItem> callback) {
        final int generation = mGeneration.incrementAndGet();
        if (mLocalSources == null) {
            mLocalSources = new LocalSearchSources(mAppState.getContext());
        }
        final LocalSearchSources localSources = mLocalSources;
        mAppState.getModel().enqueueModelUpdateTask((taskController, dataModel, apps) ->  {
            if (generation != mGeneration.get()) {
                return;
            }
            ArrayList<AdapterItem> result = getTitleMatchResult(mAppState.getContext(), apps.data,
                    query, mTitles);
            AdapterItem calculation = localSources.calculation(query);
            if (calculation != null) result.add(0, calculation);
            int firstNear = result.size();
            while (firstNear > 0 && result.get(firstNear - 1).nearMatch) firstNear--;
            result.addAll(firstNear, localSources.search(query, result));
            if (mAddNoResultsMessage && result.isEmpty()) {
                result.add(getEmptyMessageAdapterItem(query));
            }
            mResultHandler.post(() -> {
                if (generation == mGeneration.get()) {
                    callback.onSearchResult(query, result);
                }
            });
            // Loaded after the first results, so that these do not wait for it.
            localSources.preload();
        });
    }

    private static AdapterItem getEmptyMessageAdapterItem(String query) {
        AdapterItem item = new AdapterItem(VIEW_TYPE_EMPTY_SEARCH);
        // Add a place holder info to propagate the query
        AppInfo placeHolder = new AppInfo();
        placeHolder.title = query;
        item.itemInfo = placeHolder;
        return item;
    }

    /**
     * Filters {@link AppInfo}s matching specified query
     */
    @AnyThread
    public static ArrayList<AdapterItem> getTitleMatchResult(Context context, List<AppInfo> apps,
            String query) {
        return getTitleMatchResult(context, apps, query, new ArrayList<>());
    }

    private static ArrayList<AdapterItem> getTitleMatchResult(Context context, List<AppInfo> apps,
            String query, ArrayList<TitleSearch> titles) {
        ArrayList<AdapterItem> result = new ArrayList<>();
        ArrayList<AdapterItem> starts = new ArrayList<>();
        ArrayList<AdapterItem> inner = new ArrayList<>();
        ArrayList<AdapterItem> near = new ArrayList<>();
        TitleSearch.Query search = new TitleSearch.Query(query);
        StringMatcherUtility.StringMatcher matcher =
                StringMatcherUtility.StringMatcher.getInstance();
        HiddenApps hidden = HiddenApps.INSTANCE.get(context);
        UserManager users = UserManager.get(context);
        HashMap<UserHandle, Boolean> paused = new HashMap<>();
        if (titles.size() > apps.size()) titles.subList(apps.size(), titles.size()).clear();
        for (int i = 0; i < apps.size(); i++) {
            AppInfo info = apps.get(i);
            String title = info.title.toString();
            if (i == titles.size()) titles.add(new TitleSearch(title));
            if (!titles.get(i).title.equals(title)) titles.set(i, new TitleSearch(title));
            if (hidden.isHidden(info.getTargetPackage(), info.user)
                    || paused.computeIfAbsent(info.user, users::isQuietModeEnabled)) continue;

            TitleSearch index = titles.get(i);
            if (index.lower.equals(search.lower)) {
                result.add(AdapterItem.asApp(info));
                continue;
            }
            int rank = HangulSearch.rank(query, title);
            if (rank == HangulSearch.START
                    || StringMatcherUtility.matches(search.lower, title, matcher)) {
                starts.add(AdapterItem.asApp(info));
            } else if (rank == HangulSearch.INNER
                    || search.substring(index)) {
                inner.add(AdapterItem.asApp(info));
            } else if (search.near(index)) {
                AdapterItem item = AdapterItem.asApp(info);
                item.nearMatch = true;
                near.add(item);
            }
        }
        result.addAll(starts);
        result.addAll(inner);
        result.addAll(near);
        return result;
    }
}
