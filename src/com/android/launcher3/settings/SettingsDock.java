/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;

import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.TwoStatePreference;

import com.android.launcher3.InvariantDeviceProfile;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.util.GestureActions;

import lineageos.providers.LineageSettings;

import java.util.ArrayList;
import java.util.List;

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

        private final InvariantDeviceProfile.OnIDPChangeListener mIdpListener =
                modelPropertiesChanged -> updateDockRows();

        private GestureActionRow mHomeButton;

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_dock_preferences;
        }

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            super.onCreatePreferences(savedInstanceState, rootKey);
            if (!SettingsEntries.isTaskbarSupported(getContext())) {
                getActivity().setTitle(R.string.dock_category_title);
            }
            mHomeButton = new GestureActionRow(this, LauncherPrefs.HOME_BUTTON_ACTION,
                    GestureActions::getHomeButtonAction);
            TwoStatePreference taskbar = findPreference(SettingsEntries.ENABLE_TASKBAR_KEY);
            if (taskbar != null) {
                taskbar.setChecked(SettingsEntries.isTaskbarPresent(getContext()));
                // The launcher restarts to apply it. The system then opens this page again.
                taskbar.setOnPreferenceChangeListener((preference, enabled) ->
                        LineageSettings.System.putInt(getContext().getContentResolver(),
                                LineageSettings.System.ENABLE_TASKBAR, (Boolean) enabled ? 1 : 0));
            }
        }

        @Override
        public void onStart() {
            super.onStart();
            LauncherPrefs.getPrefs(getContext()).registerOnSharedPreferenceChangeListener(this);
            InvariantDeviceProfile.INSTANCE.get(getContext()).addOnChangeListener(mIdpListener);
            updateDockRows();
            mHomeButton.update();
        }

        @Override
        public void onStop() {
            super.onStop();
            LauncherPrefs.getPrefs(getContext()).unregisterOnSharedPreferenceChangeListener(this);
            InvariantDeviceProfile.INSTANCE.get(getContext()).removeOnChangeListener(mIdpListener);
        }

        /** Shows what the dock does with the chosen values. */
        private void updateDockRows() {
            Context context = getContext();
            InvariantDeviceProfile idp = InvariantDeviceProfile.INSTANCE.get(context);
            ListPreference icons =
                    findPreference(LauncherPrefs.HOTSEAT_ICONS.getSharedPrefKey());
            if (icons != null) {
                CharSequence[] names =
                        getResources().getTextArray(R.array.hotseat_icons_names);
                CharSequence[] values =
                        getResources().getTextArray(R.array.hotseat_icons_values);
                List<CharSequence> entries = new ArrayList<>();
                List<CharSequence> entryValues = new ArrayList<>();
                for (int i = 0; i < values.length; i++) {
                    String value = values[i].toString();
                    // The default and the stored count are offered in any case.
                    if (value.equals("0") || value.equals(icons.getValue())
                            || idp.canShowHotseatIcons(context, Integer.parseInt(value))) {
                        entries.add(names[i]);
                        entryValues.add(values[i]);
                    }
                }
                icons.setEntries(entries.toArray(new CharSequence[0]));
                icons.setEntryValues(entryValues.toArray(new CharSequence[0]));
                icons.setSummary(Integer.toString(idp.getShownHotseatIcons(context)));
            }
            TwoStatePreference button =
                    findPreference(LauncherPrefs.DOCK_ALL_APPS_BUTTON.getSharedPrefKey());
            if (button != null) {
                boolean hasNoRoom = button.isChecked() && !idp.getDeviceProfile(context)
                        .getHotseatProfile().getHasAllAppsButton();
                button.setSummary(hasNoRoom
                        ? getString(R.string.dock_all_apps_button_no_room) : null);
            }
        }

        @Override
        public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
            if (LauncherPrefs.HOTSEAT_ICONS.getSharedPrefKey().equals(key)
                    || LauncherPrefs.DOCK_ALL_APPS_BUTTON.getSharedPrefKey().equals(key)
                    || LauncherPrefs.SEARCH_BAR_ABOVE_DOCK.getSharedPrefKey().equals(key)) {
                InvariantDeviceProfile.INSTANCE.get(getContext()).onHotseatIconsChanged();
            }
            mHomeButton.onPreferenceChanged(key);
        }
    }
}
