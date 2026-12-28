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

import com.android.launcher3.ConstantItem;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.util.GestureActions;

import org.lineageos.internal.util.DeviceKeysConstants.Action;
import org.lineageos.internal.util.KeyActions;

import java.util.List;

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

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_gesture_preferences;
        }

        @Override
        public void onCreatePreferences(android.os.Bundle savedInstanceState, String rootKey) {
            GestureActions.migrateSwipeDown(getContext());
            super.onCreatePreferences(savedInstanceState, rootKey);
            // What needs an app in the foreground does nothing on the home screen.
            List<Action> actions = KeyActions.getAvailable(getContext()).stream()
                    .filter(action -> !KeyActions.needsForegroundApp(action))
                    .toList();
            setActions(LauncherPrefs.SWIPE_DOWN_ACTION, actions);
            setActions(LauncherPrefs.TWO_FINGER_DOUBLE_TAP_ACTION, actions);
            bindGestures();
            bindListPreference(LauncherPrefs.SWIPE_DOWN_SIDE.getSharedPrefKey());
        }

        @Override
        public void onStart() {
            super.onStart();
            // The apps can have changed.
            bindGestures();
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
                bindListPreference(key);
            } else if (LauncherPrefs.SWIPE_DOWN_ACTION.getSharedPrefKey().equals(key)
                    || LauncherPrefs.SWIPE_DOWN_APP.getSharedPrefKey().equals(key)) {
                bindListPreference(LauncherPrefs.SWIPE_DOWN_ACTION.getSharedPrefKey());
            } else if (LauncherPrefs.TWO_FINGER_DOUBLE_TAP_ACTION.getSharedPrefKey().equals(key)
                    || LauncherPrefs.TWO_FINGER_DOUBLE_TAP_APP.getSharedPrefKey().equals(key)) {
                bindListPreference(LauncherPrefs.TWO_FINGER_DOUBLE_TAP_ACTION.getSharedPrefKey());
            }
        }

        private void setActions(ConstantItem<String> item, List<Action> actions) {
            ListPreference preference = findPreference(item.getSharedPrefKey());
            if (preference == null) {
                return;
            }
            preference.setEntries(actions.stream()
                    .map(action -> KeyActions.getLabel(getContext(), action))
                    .toArray(CharSequence[]::new));
            preference.setEntryValues(actions.stream()
                    .map(action -> Integer.toString(action.getValue()))
                    .toArray(CharSequence[]::new));
        }

        private void bindGestures() {
            bindListPreference(LauncherPrefs.SWIPE_DOWN_ACTION.getSharedPrefKey());
            bindListPreference(LauncherPrefs.TWO_FINGER_DOUBLE_TAP_ACTION.getSharedPrefKey());
        }

        private void bindListPreference(String key) {
            ListPreference preference = findPreference(key);
            if (preference == null) {
                return;
            }
            updateSummary(preference);
            preference.setOnPreferenceChangeListener((pref, newValue) -> {
                if (GestureAppDialog.getAppItem(key) != null && isOpenApp((String) newValue)) {
                    // The dialog stores the action together with the app.
                    if (!getParentFragmentManager().isStateSaved()) {
                        GestureAppDialog.create(key)
                                .show(getParentFragmentManager(), GestureAppDialog.TAG);
                    }
                    return false;
                }
                ListPreference listPref = (ListPreference) pref;
                listPref.setValue((String) newValue);
                updateSummary(listPref);
                return true;
            });
        }

        private void updateSummary(ListPreference preference) {
            ConstantItem<String> app = GestureAppDialog.getAppItem(preference.getKey());
            if (app == null) {
                preference.setSummary(preference.getEntry());
                return;
            }
            Action action = app == LauncherPrefs.SWIPE_DOWN_APP
                    ? GestureActions.getSwipeDownAction(getContext())
                    : GestureActions.getTwoFingerDoubleTapAction(getContext());
            // The dialog of the app stores the value on its own.
            preference.setValue(Integer.toString(action.getValue()));
            // The summary is a format string.
            preference.setSummary(GestureActions.getLabel(getContext(), action, app)
                    .toString().replace("%", "%%"));
        }

        private static boolean isOpenApp(String value) {
            return Integer.toString(Action.LAUNCH_APP.getValue()).equals(value);
        }
    }
}
