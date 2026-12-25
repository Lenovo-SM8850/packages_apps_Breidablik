/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings;

import android.content.SharedPreferences;

import androidx.preference.Preference;

import com.android.launcher3.LauncherAppState;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.Utilities;
import com.android.systemui.shared.system.BlurUtils;

import org.derpfest.support.preferences.ProperSeekBarPreference;

/**
 * Settings activity for wallpaper and effect preferences.
 */
public class SettingsWallpaper extends SettingsCategoryActivity {

    @Override
    protected String getSettingsFragmentName() {
        return getString(R.string.wallpaper_settings_fragment_name);
    }

    public static class WallpaperSettingsFragment extends CategorySettingsFragment
            implements SharedPreferences.OnSharedPreferenceChangeListener {

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_wallpaper_preferences;
        }

        @Override
        protected boolean initPreference(Preference preference) {
            if (LauncherPrefs.BLUR_DEPTH.getSharedPrefKey().equals(preference.getKey())
                    || LauncherPrefs.ANIMATION_BLUR.getSharedPrefKey().equals(
                            preference.getKey())) {
                if (preference instanceof ProperSeekBarPreference blurDepth) {
                    int defaultDepth = getResources().getDimensionPixelSize(
                            R.dimen.max_depth_blur_radius_enhanced);
                    blurDepth.setDefaultValue(defaultDepth, false /* update */);
                    blurDepth.setValue(Utilities.getBlurRadius(getContext()), false /* update */);
                }
                return BlurUtils.supportsBlursOnWindows();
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
            if (LauncherPrefs.SHORT_PARALLAX.getSharedPrefKey().equals(key)
                    || LauncherPrefs.SINGLE_PAGE_CENTER.getSharedPrefKey().equals(key)
                    || LauncherPrefs.BLUR_DEPTH.getSharedPrefKey().equals(key)) {
                LauncherAppState.INSTANCE.get(getContext()).setNeedsRestart();
            }
        }
    }
}
