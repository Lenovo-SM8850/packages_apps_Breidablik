/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings;

import com.android.launcher3.R;

/**
 * Settings activity for the preferences of all folders, opened from the menu of a folder.
 */
public class SettingsFolder extends SettingsCategoryActivity {

    @Override
    protected String getSettingsFragmentName() {
        return getString(R.string.folder_settings_fragment_name);
    }

    public static class FolderSettingsFragment extends CategorySettingsFragment {

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_folder_preferences;
        }
    }
}
