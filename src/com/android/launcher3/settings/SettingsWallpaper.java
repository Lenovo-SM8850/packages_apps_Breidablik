/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings;

import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.SettingsCache.NOTIFICATION_BADGING_URI;

import android.content.Intent;
import android.content.SharedPreferences;

import androidx.preference.Preference;

import com.android.launcher3.BuildConfig;
import com.android.launcher3.LauncherAppState;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.Utilities;
import com.android.launcher3.popup.WorkspaceLongPressOptions;
import com.android.launcher3.util.SafeCloseable;
import com.android.launcher3.util.SettingsCache;
import com.android.systemui.shared.system.BlurUtils;

import kotlin.Unit;

import org.derpfest.support.preferences.ProperSeekBarPreference;

/**
 * Settings activity for icon, wallpaper and effect preferences.
 */
public class SettingsWallpaper extends SettingsCategoryActivity {

    private static final String NOTIFICATION_DOTS_PREFERENCE_KEY = "pref_icon_badging";
    private static final String KEY_NOTIFICATION_BADGE_COUNTS = "pref_notification_badge_counts";
    private static final String KEY_WALLPAPER_STYLE_APP = "wallpaper_style_app";

    @Override
    protected String getSettingsFragmentName() {
        return getString(R.string.wallpaper_settings_fragment_name);
    }

    public static class WallpaperSettingsFragment extends CategorySettingsFragment
            implements SharedPreferences.OnSharedPreferenceChangeListener {

        private Preference mBadgeCountsPref;
        private SafeCloseable mDotsListener;

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_wallpaper_preferences;
        }

        @Override
        protected boolean initPreference(Preference preference) {
            if (NOTIFICATION_DOTS_PREFERENCE_KEY.equals(preference.getKey())) {
                return BuildConfig.NOTIFICATION_DOTS_ENABLED;
            }
            if (KEY_NOTIFICATION_BADGE_COUNTS.equals(preference.getKey())) {
                mBadgeCountsPref = preference;
                updateBadgeCountsPref(SettingsCache.INSTANCE.get(getContext())
                        .getValue(NOTIFICATION_BADGING_URI));
                return BuildConfig.NOTIFICATION_DOTS_ENABLED;
            }
            if (KEY_WALLPAPER_STYLE_APP.equals(preference.getKey())) {
                Intent intent = WorkspaceLongPressOptions.getWallpaperPickerIntent(getContext());
                preference.setIntent(intent);
                preference.setEnabled(Utilities.isWallpaperAllowed(getContext()));
                return intent.resolveActivity(getContext().getPackageManager()) != null;
            }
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
            if (mBadgeCountsPref != null) {
                mDotsListener = SettingsCache.INSTANCE.get(requireContext())
                        .getListenableRef(NOTIFICATION_BADGING_URI)
                        .forEach(MAIN_EXECUTOR, this::updateBadgeCountsPref);
            }
        }

        @Override
        public void onStop() {
            if (mDotsListener != null) {
                mDotsListener.close();
                mDotsListener = null;
            }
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

        private Unit updateBadgeCountsPref(boolean dotsEnabled) {
            if (mBadgeCountsPref == null) {
                return null;
            }
            mBadgeCountsPref.setEnabled(dotsEnabled);
            mBadgeCountsPref.setSummary(dotsEnabled
                    ? R.string.notification_badge_counts_summary
                    : R.string.notification_badge_counts_disabled_summary);
            return null;
        }
    }
}
