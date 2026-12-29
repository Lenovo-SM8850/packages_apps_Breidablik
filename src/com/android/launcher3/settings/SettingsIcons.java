/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings;

import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.SettingsCache.NOTIFICATION_BADGING_URI;

import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Point;
import android.os.Bundle;
import android.provider.Settings;

import androidx.preference.ListPreference;

import com.android.launcher3.InvariantDeviceProfile;
import com.android.launcher3.InvariantDeviceProfile.OnIDPChangeListener;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.deviceprofile.FolderSize;
import com.android.launcher3.util.SafeCloseable;
import com.android.launcher3.util.SettingsCache;

import java.util.List;

/**
 * Settings activity for app icons, folders and notification dots.
 */
public class SettingsIcons extends SettingsCategoryActivity {

    @Override
    protected String getSettingsFragmentName() {
        return getString(R.string.icon_settings_fragment_name);
    }

    public static class IconSettingsFragment extends CategorySettingsFragment {

        private SafeCloseable mDotsListener;

        // The icon size on this page changes which folder sizes fit.
        private final OnIDPChangeListener mGridListener =
                modelPropertiesChanged -> updateFolderSizes();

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
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            super.onCreatePreferences(savedInstanceState, rootKey);
            updateFolderSizes();
        }

        @Override
        public void onStart() {
            super.onStart();
            InvariantDeviceProfile.INSTANCE.get(requireContext())
                    .addOnChangeListener(mGridListener);
            updateFolderSizes();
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
            InvariantDeviceProfile.INSTANCE.get(requireContext())
                    .removeOnChangeListener(mGridListener);
            mDotsListener.close();
            requireContext().getContentResolver().unregisterContentObserver(mAccessObserver);
            super.onStop();
        }

        private void updateFolderSizes() {
            ListPreference preference =
                    findPreference(LauncherPrefs.FOLDER_SIZE.getSharedPrefKey());
            // Not on the page if it shows only another part of it.
            if (preference == null) return;
            Context context = requireContext();
            InvariantDeviceProfile idp = InvariantDeviceProfile.INSTANCE.get(context);
            Point grid = idp.getDeviceProfile(context).getDefaultFolderGrid();
            List<FolderSize> sizes = idp.getOfferedFolderSizes();
            CharSequence[] entries = new CharSequence[sizes.size() + 1];
            CharSequence[] values = new CharSequence[entries.length];
            entries[0] = getString(R.string.folder_size_default,
                    getString(R.string.grid_size_value, grid.x, grid.y));
            values[0] = LauncherPrefs.FOLDER_SIZE.getDefaultValue();
            for (int i = 0; i < sizes.size(); i++) {
                FolderSize size = sizes.get(i);
                entries[i + 1] =
                        getString(R.string.grid_size_value, size.columns, size.rows);
                values[i + 1] = size.getValue();
            }
            preference.setEntries(entries);
            preference.setEntryValues(values);
            preference.setVisible(!sizes.isEmpty());
        }
    }
}
