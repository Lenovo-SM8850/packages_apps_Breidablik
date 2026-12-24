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

import android.content.SharedPreferences;

import androidx.preference.Preference;

import com.android.launcher3.LauncherAppState;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.display.DisplayController;
import com.android.launcher3.display.LauncherDisplayInfo;
import com.android.launcher3.util.window.WindowManagerProxy;

/**
 * Settings activity for recents preferences.
 */
public class SettingsRecents extends SettingsCategoryActivity {

    @Override
    protected String getSettingsFragmentName() {
        return getString(R.string.recents_settings_fragment_name);
    }

    public static class RecentsSettingsFragment extends CategorySettingsFragment
            implements SharedPreferences.OnSharedPreferenceChangeListener {

        private static final String RECENTS_STYLE_PREF = "pref_recents_style";

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_recents_preferences;
        }

        @Override
        protected boolean initPreference(Preference preference) {
            String key = preference.getKey();
            boolean largeStyle = "pref_recents_style_large".equals(key);
            if (RECENTS_STYLE_PREF.equals(key) || largeStyle) {
                LauncherDisplayInfo info = DisplayController.INSTANCE.get(getContext()).getInfo();
                return largeStyle == info.isLargeScreen(info.realBounds);
            }
            if (LauncherPrefs.RECENTS_ADD_DESK.getSharedPrefKey().equals(key)) {
                int label = WindowManagerProxy.INSTANCE.get(getContext()).getAddDeskLabel();
                if (label == 0) {
                    return false;
                }
                preference.setTitle(label);
                return true;
            }
            return super.initPreference(preference);
        }

        @Override
        public void onStart() {
            super.onStart();
            LauncherPrefs.getPrefs(getContext()).registerOnSharedPreferenceChangeListener(this);
        }

        @Override
        public void onStop() {
            super.onStop();
            LauncherPrefs.getPrefs(getContext()).unregisterOnSharedPreferenceChangeListener(this);
        }

        @Override
        public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
            if (LauncherPrefs.RECENTS_MEMINFO.getSharedPrefKey().equals(key)
                    || LauncherPrefs.RECENTS_OPACITY.getSharedPrefKey().equals(key)
                    || LauncherPrefs.RECENTS_CHIPS.getSharedPrefKey().equals(key)) {
                LauncherAppState.INSTANCE.get(getContext()).setNeedsRestart();
            }
        }
    }
}
