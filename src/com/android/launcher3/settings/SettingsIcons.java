/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings;

import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.SettingsCache.NOTIFICATION_BADGING_URI;

import android.database.ContentObserver;
import android.provider.Settings;

import com.android.launcher3.R;
import com.android.launcher3.util.SafeCloseable;
import com.android.launcher3.util.SettingsCache;

/**
 * Settings activity for the look of app icons and their notification dots.
 */
public class SettingsIcons extends SettingsCategoryActivity {

    @Override
    protected String getSettingsFragmentName() {
        return getString(R.string.icon_settings_fragment_name);
    }

    public static class IconSettingsFragment extends CategorySettingsFragment {

        private SafeCloseable mDotsListener;

        // For the badge counts, which need the notification access.
        private final ContentObserver mAccessObserver =
                new ContentObserver(MAIN_EXECUTOR.getHandler()) {
            @Override
            public void onChange(boolean selfChange) {
                updateVisibility();
            }
        };

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_icon_preferences;
        }

        @Override
        public void onStart() {
            super.onStart();
            mDotsListener = SettingsCache.INSTANCE.get(requireContext())
                    .getListenableRef(NOTIFICATION_BADGING_URI)
                    .forEach(MAIN_EXECUTOR, enabled -> {
                        updateVisibility();
                        return null;
                    });
            requireContext().getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(
                            NotificationDotsPreference.NOTIFICATION_ENABLED_LISTENERS),
                    false, mAccessObserver);
        }

        @Override
        public void onStop() {
            mDotsListener.close();
            requireContext().getContentResolver().unregisterContentObserver(mAccessObserver);
            super.onStop();
        }
    }
}
