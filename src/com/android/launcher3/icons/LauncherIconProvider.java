/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.launcher3.icons;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.os.UserHandle;
import android.util.ArrayMap;
import android.util.Log;

import androidx.annotation.VisibleForTesting;

import com.android.launcher3.R;
import com.android.launcher3.config.FeatureFlags;
import com.android.launcher3.customization.IconDatabase;
import com.android.launcher3.dagger.ApplicationContext;
import com.android.launcher3.dagger.LauncherAppSingleton;
import com.android.launcher3.graphics.ThemeManager;
import com.android.launcher3.icons.pack.IconPackManager;

import org.xmlpull.v1.XmlPullParser;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import javax.inject.Inject;

/**
 * Extension of {@link IconProvider} with support for overriding theme icons
 */
@LauncherAppSingleton
public class LauncherIconProvider extends ThirdPartyIconProvider {

    private static final String TAG_ICON = "icon";
    private static final String ATTR_PACKAGE = "package";
    private static final String ATTR_DRAWABLE = "drawable";

    private static final String TAG = "LIconProvider";
    private static final Map<String, ThemeData> DISABLED_MAP = Collections.emptyMap();

    /** Bump when the grayscale map changes so cached icons for those apps reload. */
    private static final String THEMED_ICON_MAP_STATE = "themed-icon-map-v1";

    private Map<String, ThemeData> mThemedIconMap;

    protected final ThemeManager mThemeManager;

    @Inject
    public LauncherIconProvider(
            @ApplicationContext Context context,
            ThemeManager themeManager) {
        super(context);
        mThemeManager = themeManager;
        mThemedIconMap = FeatureFlags.USE_LOCAL_ICON_OVERRIDES.get() ? null : DISABLED_MAP;
        IconPackManager.get(context);
    }

    @Override
    protected ThemeData getThemeDataForPackage(String packageName) {
        return getThemedIconMap().get(packageName);
    }

    @Override
    public void updateSystemState() {
        super.updateSystemState();
        // Icons coming from an icon pack look different from the ones the system provides, so the
        // pack has to be part of the state, otherwise cached bitmaps survive a pack change.
        String themeCode = mThemeManager.getIconState().getThemeCode();
        String iconPack = IconDatabase.getGlobal(mContext);
        mSystemState = mSystemState.withTheme(
                iconPack.isEmpty() ? themeCode : themeCode + ":" + iconPack,
                mThemeManager.getIconState().isCircle());
    }

    @Override
    public PersistedItemState getStateForApp(ApplicationInfo info) {
        // Force one refresh of rasters made before pack artwork was drawn as-is.
        // v3: themed packs are recolored on the pack raster. v2 sent them through the
        // themed delegate, which painted a white square behind the glyph.
        PersistedItemState state = super.getStateForApp(info)
                .withAdditionalValues("icon-pack-theme-v3");
        // The theme preference is already in the cache key. The fallback map is not,
        // so apps that gain an inbuilt monochrome icon must be named here too.
        if (info != null && getThemedIconMap().containsKey(info.packageName)) {
            state = state.withAdditionalValues(THEMED_ICON_MAP_STATE);
        }
        if (info != null) {
            UserHandle user = UserHandle.getUserHandleForUid(info.uid);
            String photos = IconDatabase.getPhotoState(mContext, info.packageName, user);
            if (!photos.isEmpty()) {
                state = state.withAdditionalValues(photos);
            }
            state = withPackState(state, info.packageName, user);
        }
        return state;
    }

    /** Adds what changes the icons that packs draw, so that they are not kept in the cache. */
    private PersistedItemState withPackState(
            PersistedItemState state, String packageName, UserHandle user) {
        IconPackManager packs = IconPackManager.get(mContext);
        List<String> sourceDirs =
                packs.getSourceDirs(IconDatabase.getPacks(mContext, packageName, user));
        if (sourceDirs.isEmpty()) {
            return state;
        }
        int night = mContext.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        state = state.withAdditionalValues(sourceDirs.toArray(new String[0]))
                .withAdditionalValues("night:" + night);
        if (packs.drawsByDate(mContext, packageName, user)) {
            state = state.withAdditionalValues("day:" + getToday());
        }
        return state;
    }

    @VisibleForTesting
    protected int getToday() {
        return getDay();
    }

    private Map<String, ThemeData> getThemedIconMap() {
        if (mThemedIconMap != null) {
            return mThemedIconMap;
        }
        ArrayMap<String, ThemeData> map = new ArrayMap<>();
        Resources res = mContext.getResources();
        try (XmlResourceParser parser = res.getXml(R.xml.grayscale_icon_map)) {
            final int depth = parser.getDepth();
            int type;
            while ((type = parser.next()) != XmlPullParser.START_TAG
                    && type != XmlPullParser.END_DOCUMENT);

            while (((type = parser.next()) != XmlPullParser.END_TAG
                    || parser.getDepth() > depth) && type != XmlPullParser.END_DOCUMENT) {
                if (type != XmlPullParser.START_TAG) {
                    continue;
                }
                if (TAG_ICON.equals(parser.getName())) {
                    String pkg = parser.getAttributeValue(null, ATTR_PACKAGE);
                    int iconId = parser.getAttributeResourceValue(null, ATTR_DRAWABLE, 0);
                    if (iconId != 0 && pkg != null && !pkg.isEmpty()) {
                        map.put(pkg, new ThemeData(res, iconId));
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Unable to parse icon map", e);
        }
        mThemedIconMap = map;
        return mThemedIconMap;
    }
}
