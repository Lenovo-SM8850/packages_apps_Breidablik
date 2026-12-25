/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings;

import android.content.SharedPreferences;

import androidx.preference.Preference;

import com.android.launcher3.InvariantDeviceProfile;
import com.android.launcher3.LauncherAppState;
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
            if (LauncherPrefs.HOTSEAT_ICONS.getSharedPrefKey().equals(key)) {
                InvariantDeviceProfile.INSTANCE.get(getContext()).onHotseatIconsChanged();
                return;
            }
            if (LauncherPrefs.SHOW_HOTSEAT_BG.getSharedPrefKey().equals(key)) {
                LauncherAppState.INSTANCE.get(getContext()).setNeedsRestart();
            }
        }
    }
}
