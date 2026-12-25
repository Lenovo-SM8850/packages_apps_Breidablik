/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings;

import android.content.SharedPreferences;

import androidx.preference.Preference;

import com.android.launcher3.InvariantDeviceProfile;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;

/**
 * Settings activity for dock and taskbar preferences.
 */
public class SettingsDock extends SettingsCategoryActivity {

    @Override
    protected String getSettingsFragmentName() {
        return getString(R.string.dock_settings_fragment_name);
    }

    public static class DockSettingsFragment extends CategorySettingsFragment
            implements SharedPreferences.OnSharedPreferenceChangeListener {

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_dock_preferences;
        }

        @Override
        protected boolean initPreference(Preference preference) {
            if (LauncherPrefs.HOTSEAT_ICONS.getSharedPrefKey().equals(preference.getKey())) {
                preference.setSummaryProvider(pref -> Integer.toString(
                        InvariantDeviceProfile.INSTANCE.get(pref.getContext()).numShownHotseatIcons));
                return true;
            }
            if (LauncherPrefs.DOCK_BG_OPACITY.getSharedPrefKey().equals(preference.getKey())
                    && !isTaskbarPresent()) {
                // Only the dock on the home screen has a background then.
                preference.setDependency(LauncherPrefs.SHOW_HOTSEAT_BG.getSharedPrefKey());
            }
            return super.initPreference(preference);
        }

        private boolean isTaskbarPresent() {
            return InvariantDeviceProfile.INSTANCE.get(getContext())
                    .getDeviceProfile(getContext())
                    .getDeviceProperties()
                    .getTaskbarConfiguration()
                    .isTaskbarPresent();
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
            if (LauncherPrefs.HOTSEAT_ICONS.getSharedPrefKey().equals(key)
                    || LauncherPrefs.DOCK_ALL_APPS_BUTTON.getSharedPrefKey().equals(key)) {
                InvariantDeviceProfile.INSTANCE.get(getContext()).onHotseatIconsChanged();
            }
        }
    }
}
