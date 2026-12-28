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

package com.android.launcher3.settings;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;

import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentManager;
import androidx.preference.ListPreference;
import androidx.preference.Preference;

import com.android.launcher3.InvariantDeviceProfile;
import com.android.launcher3.LauncherAppState;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.allapps.AppDrawerStyle;
import com.android.launcher3.graphics.ThemeManager;

/**
 * Settings activity for app drawer preferences.
 */
public class SettingsAppDrawer extends SettingsCategoryActivity {

    static final String DRAWER_GRID_KEY = "pref_drawer_grid";

    @Override
    protected String getSettingsFragmentName() {
        return getString(R.string.app_drawer_settings_fragment_name);
    }

    public static class AppDrawerSettingsFragment extends CategorySettingsFragment
            implements SharedPreferences.OnSharedPreferenceChangeListener {

        private final InvariantDeviceProfile.OnIDPChangeListener mGridListener =
                modelPropertiesChanged -> updateDrawerGrid(findPreference(DRAWER_GRID_KEY));

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_app_drawer_preferences;
        }

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            AppDrawerStyle.migrateBackgroundMode(getContext());
            super.onCreatePreferences(savedInstanceState, rootKey);
        }

        @Override
        protected boolean initPreference(Preference preference) {
            if (DRAWER_GRID_KEY.equals(preference.getKey())) {
                preference.setFragment(DrawerGridDialog.class.getName());
                updateDrawerGrid(preference);
                return true;
            }
            return super.initPreference(preference);
        }

        private void updateDrawerGrid(@Nullable Preference preference) {
            if (preference == null) {
                return;
            }
            Context context = preference.getContext();
            InvariantDeviceProfile idp = InvariantDeviceProfile.INSTANCE.get(context);
            boolean followsHome = LauncherPrefs.get(context)
                    .get(LauncherPrefs.DRAWER_GRID_FOLLOWS_HOME);
            preference.setEnabled(!idp.isFixedLandscape && !followsHome);
            String size = DrawerGridDialog.getSummary(context, idp);
            if (followsHome) {
                size += "\n" + context.getString(R.string.drawer_grid_follows_home_is_on);
            }
            preference.setSummary(idp.isFixedLandscape
                    ? context.getString(R.string.grid_size_unavailable) : size);
        }

        /** Themed icons all have the same color, so the apps are not sorted by it then. */
        private boolean canSortByColor() {
            return !ThemeManager.INSTANCE.get(getContext()).isIconThemeEnabled();
        }

        private void updateSortMode() {
            ListPreference sortMode = findPreference(
                    LauncherPrefs.APP_DRAWER_SORT_MODE.getSharedPrefKey());
            if (sortMode == null) {
                return;
            }
            boolean isUnavailable = AppSortDialog.SORT_BY_COLOR.equals(sortMode.getValue())
                    && !canSortByColor();
            // The format of the name of the chosen entry.
            sortMode.setSummary(isUnavailable
                    ? "%s\n" + getString(R.string.app_drawer_sort_color_unavailable) : "%s");
        }

        @Override
        public void onDisplayPreferenceDialog(Preference preference) {
            if (!LauncherPrefs.APP_DRAWER_SORT_MODE.getSharedPrefKey().equals(preference.getKey())
                    || canSortByColor()) {
                super.onDisplayPreferenceDialog(preference);
                return;
            }
            FragmentManager manager = getParentFragmentManager();
            if (manager.findFragmentByTag(AppSortDialog.TAG) == null) {
                AppSortDialog dialog = new AppSortDialog();
                // The dialog finds its preference with it.
                dialog.setTargetFragment(this, 0);
                dialog.show(manager, AppSortDialog.TAG);
            }
        }

        @Override
        public void onStart() {
            super.onStart();
            LauncherPrefs.getPrefs(getContext()).registerOnSharedPreferenceChangeListener(this);
            InvariantDeviceProfile.INSTANCE.get(getContext()).addOnChangeListener(mGridListener);
            updateDrawerGrid(findPreference(DRAWER_GRID_KEY));
            updateSortMode();
        }

        @Override
        public void onStop() {
            super.onStop();
            LauncherPrefs.getPrefs(getContext()).unregisterOnSharedPreferenceChangeListener(this);
            InvariantDeviceProfile.INSTANCE.get(getContext()).removeOnChangeListener(mGridListener);
        }

        @Override
        public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
            if (LauncherPrefs.APP_DRAWER_STYLE.getSharedPrefKey().equals(key)
                    || LauncherPrefs.DRAWER_GRID_FOLLOWS_HOME.getSharedPrefKey().equals(key)) {
                updateDrawerGrid(findPreference(DRAWER_GRID_KEY));
            }
            if (LauncherPrefs.APP_DRAWER_SORT_MODE.getSharedPrefKey().equals(key)) {
                updateSortMode();
            }
            if (LauncherPrefs.DRAWER_SEARCH.getSharedPrefKey().equals(key)) {
                try {
                    LauncherAppState appState = LauncherAppState.getInstance(getContext());
                    appState.getModel().rebindCallbacks("drawer-search-changed");
                } catch (Exception e) {
                    LauncherAppState.INSTANCE.get(getContext()).setNeedsRestart();
                }
            }
            if (LauncherPrefs.ALL_APPS_LABEL_COLOR.getSharedPrefKey().equals(key)
                    || LauncherPrefs.APP_DRAWER_STYLE.getSharedPrefKey().equals(key)
                    || LauncherPrefs.APP_DRAWER_BACKGROUND.getSharedPrefKey().equals(key)
                    || LauncherPrefs.APP_DRAWER_CUSTOM_COLOR_LIGHT.getSharedPrefKey().equals(key)
                    || LauncherPrefs.APP_DRAWER_CUSTOM_COLOR_DARK.getSharedPrefKey().equals(key)) {
                LauncherAppState.INSTANCE.get(getContext()).setNeedsRestart();
            }
            if (LauncherPrefs.DRAWER_CATEGORY_FOLDERS.getSharedPrefKey().equals(key)) {
                try {
                    LauncherAppState appState = LauncherAppState.getInstance(getContext());
                    appState.getModel().rebindCallbacks("drawer-category-folders-changed");
                } catch (Exception e) {
                    LauncherAppState.INSTANCE.get(getContext()).setNeedsRestart();
                }
            }
        }
    }
}
