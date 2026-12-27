/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings;

import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.SettingsCache.NOTIFICATION_BADGING_URI;

import androidx.preference.Preference;

import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.util.SafeCloseable;
import com.android.launcher3.util.SettingsCache;

import kotlin.Unit;

/**
 * Settings activity for the look of app icons and their notification dots.
 */
public class SettingsIcons extends SettingsCategoryActivity {

    @Override
    protected String getSettingsFragmentName() {
        return getString(R.string.icon_settings_fragment_name);
    }

    public static class IconSettingsFragment extends CategorySettingsFragment {

        private Preference mBadgeCountsPref;
        private SafeCloseable mDotsListener;

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_icon_preferences;
        }

        @Override
        protected boolean initPreference(Preference preference) {
            if (LauncherPrefs.NOTIFICATION_BADGE_COUNTS.getSharedPrefKey()
                    .equals(preference.getKey())) {
                mBadgeCountsPref = preference;
                updateBadgeCountsPref(SettingsCache.INSTANCE.get(getContext())
                        .getValue(NOTIFICATION_BADGING_URI));
                return true;
            }
            return super.initPreference(preference);
        }

        @Override
        public void onStart() {
            super.onStart();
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
