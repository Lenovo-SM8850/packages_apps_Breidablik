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
import android.widget.Toast;

import androidx.annotation.PluralsRes;
import androidx.preference.Preference;

import com.android.launcher3.ConstantItem;
import com.android.launcher3.LauncherAppState;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.util.window.WindowManagerProxy;

import java.util.List;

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

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_recents_preferences;
        }

        // The buttons below the tasks, which only have limited room.
        private static final List<ConstantItem<Boolean>> ACTIONS = List.of(
                LauncherPrefs.RECENTS_SCREENSHOT,
                LauncherPrefs.RECENTS_CLEAR_ALL,
                LauncherPrefs.RECENTS_SPLIT_SCREEN,
                LauncherPrefs.RECENTS_ADD_DESK,
                LauncherPrefs.RECENTS_LENS,
                LauncherPrefs.RECENTS_SELECT);

        @Override
        protected boolean initPreference(Preference preference) {
            String key = preference.getKey();
            if (LauncherPrefs.RECENTS_CHIPS.getSharedPrefKey().equals(key)) {
                preference.setOnPreferenceChangeListener((p, value) -> (Boolean) value
                        || checkRoom(countActions(), false, R.plurals.recents_chips_needed));
            } else if (ACTIONS.stream().anyMatch(item -> item.getSharedPrefKey().equals(key))) {
                preference.setOnPreferenceChangeListener((p, value) -> !(Boolean) value
                        || checkRoom(countActions() + 1,
                                LauncherPrefs.RECENTS_CHIPS.get(getContext()),
                                R.plurals.recents_max_actions));
            }
            if (LauncherPrefs.RECENTS_ADD_DESK.getSharedPrefKey().equals(key)) {
                preference.setTitle(
                        WindowManagerProxy.INSTANCE.get(getContext()).getAddDeskLabel());
                return true;
            }
            return super.initPreference(preference);
        }

        private int countActions() {
            Context context = getContext();
            return (int) ACTIONS.stream().filter(item -> item.get(context)
                    && SettingsEntries.isAvailable(context, item.getSharedPrefKey())).count();
        }

        /** Tells the user the limit and returns false if there is no room for the actions. */
        private boolean checkRoom(int count, boolean useChips, @PluralsRes int message) {
            Context context = getContext();
            int max = WindowManagerProxy.INSTANCE.get(context)
                    .getMaxOverviewActions(context, useChips);
            if (count <= max) {
                return true;
            }
            Toast.makeText(context, getResources().getQuantityString(message, max, max),
                    Toast.LENGTH_SHORT).show();
            return false;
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
