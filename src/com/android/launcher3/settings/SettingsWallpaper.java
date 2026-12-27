/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings;

import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;

import androidx.preference.Preference;
import androidx.preference.TwoStatePreference;

import com.android.launcher3.LauncherAppState;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.Utilities;
import com.android.launcher3.popup.WorkspaceLongPressOptions;

import org.derpfest.support.preferences.ProperSeekBarPreference;

/**
 * Settings activity for wallpaper and blur preferences.
 */
public class SettingsWallpaper extends SettingsCategoryActivity {

    @Override
    protected String getSettingsFragmentName() {
        return getString(R.string.wallpaper_settings_fragment_name);
    }

    public static class WallpaperSettingsFragment extends CategorySettingsFragment
            implements SharedPreferences.OnSharedPreferenceChangeListener {

        private static final String KEY_WALLPAPER_STYLE_APP = "wallpaper_style_app";
        // The key of the system setting as well.
        private static final String KEY_WALLPAPER_ZOOM = "wallpaper_zoom_enabled";

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_wallpaper_preferences;
        }

        @Override
        protected boolean initPreference(Preference preference) {
            if (LauncherPrefs.BLUR_DEPTH.getSharedPrefKey().equals(preference.getKey())) {
                ProperSeekBarPreference blurDepth = (ProperSeekBarPreference) preference;
                int defaultDepth = getResources().getDimensionPixelSize(
                        R.dimen.max_depth_blur_radius_enhanced);
                blurDepth.setDefaultValue(defaultDepth, false /* update */);
                blurDepth.setValue(Utilities.getBlurRadius(getContext()), false /* update */);
                return true;
            }
            if (KEY_WALLPAPER_ZOOM.equals(preference.getKey())) {
                ContentResolver resolver = requireContext().getContentResolver();
                preference.setOnPreferenceChangeListener((pref, newValue) ->
                        Settings.System.putInt(
                                resolver, KEY_WALLPAPER_ZOOM, (Boolean) newValue ? 1 : 0));
                return true;
            }
            if (KEY_WALLPAPER_STYLE_APP.equals(preference.getKey())) {
                preference.setIntent(
                        WorkspaceLongPressOptions.getWallpaperPickerIntent(requireContext()));
                preference.setEnabled(Utilities.isWallpaperAllowed(requireContext()));
            }
            Intent intent = preference.getIntent();
            if (intent != null) {
                return intent.resolveActivity(requireContext().getPackageManager()) != null;
            }
            return super.initPreference(preference);
        }

        @Override
        public void onStart() {
            super.onStart();
            TwoStatePreference zoom = findPreference(KEY_WALLPAPER_ZOOM);
            if (zoom != null) {
                zoom.setChecked(Settings.System.getInt(
                        requireContext().getContentResolver(), KEY_WALLPAPER_ZOOM, 1) != 0);
            }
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
