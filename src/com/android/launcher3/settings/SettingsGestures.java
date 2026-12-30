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

import androidx.preference.ListPreference;

import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.util.GestureActions;

/**
 * Settings activity for launcher gesture preferences.
 */
public class SettingsGestures extends SettingsCategoryActivity {

    @Override
    protected String getSettingsFragmentName() {
        return getString(R.string.gesture_settings_fragment_name);
    }

    public static class GestureSettingsFragment extends CategorySettingsFragment
            implements SharedPreferences.OnSharedPreferenceChangeListener {

        private GestureActionRow mSwipeDown;
        private GestureActionRow mTwoFingerDoubleTap;

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_gesture_preferences;
        }

        @Override
        public void onCreatePreferences(android.os.Bundle savedInstanceState, String rootKey) {
            GestureActions.migrateSwipeDown(getContext());
            super.onCreatePreferences(savedInstanceState, rootKey);
            mSwipeDown = new GestureActionRow(this, LauncherPrefs.SWIPE_DOWN_ACTION,
                    GestureActions::getSwipeDownAction);
            mTwoFingerDoubleTap = new GestureActionRow(this,
                    LauncherPrefs.TWO_FINGER_DOUBLE_TAP_ACTION,
                    GestureActions::getTwoFingerDoubleTapAction);
            bindSwipeDownSide();
        }

        @Override
        public void onStart() {
            super.onStart();
            // The apps can have changed.
            mSwipeDown.update();
            mTwoFingerDoubleTap.update();
            LauncherPrefs.getPrefs(getContext()).registerOnSharedPreferenceChangeListener(this);
        }

        @Override
        public void onStop() {
            super.onStop();
            LauncherPrefs.getPrefs(getContext()).unregisterOnSharedPreferenceChangeListener(this);
        }

        @Override
        public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
            if (LauncherPrefs.SWIPE_DOWN_SIDE.getSharedPrefKey().equals(key)) {
                bindSwipeDownSide();
            }
            mSwipeDown.onPreferenceChanged(key);
            mTwoFingerDoubleTap.onPreferenceChanged(key);
        }

        private void bindSwipeDownSide() {
            ListPreference preference =
                    findPreference(LauncherPrefs.SWIPE_DOWN_SIDE.getSharedPrefKey());
            if (preference == null) {
                return;
            }
            preference.setSummary(preference.getEntry());
            preference.setOnPreferenceChangeListener((pref, newValue) -> {
                preference.setValue((String) newValue);
                preference.setSummary(preference.getEntry());
                return true;
            });
        }
    }
}
