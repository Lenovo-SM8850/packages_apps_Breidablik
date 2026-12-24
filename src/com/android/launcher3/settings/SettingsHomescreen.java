/*
 * Copyright (C) 2015 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.launcher3.settings;

import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.Executors.MODEL_EXECUTOR;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.Preference;
import androidx.preference.TwoStatePreference;

import com.android.launcher3.InvariantDeviceProfile;
import com.android.launcher3.LauncherAppState;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.WorkspaceFreeMode;
import com.android.launcher3.derpfest.DerpFestUtils;

/**
 * Settings activity for home screen preferences.
 */
public class SettingsHomescreen extends SettingsCategoryActivity {

    private static final String SEARCH_PACKAGE = "com.google.android.googlequicksearchbox";

    @Override
    protected String getSettingsFragmentName() {
        return getString(R.string.home_screen_settings_fragment_name);
    }

    public static class HomescreenSettingsFragment extends CategorySettingsFragment
            implements SharedPreferences.OnSharedPreferenceChangeListener {

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_home_screen_preferences;
        }

        @Override
        protected boolean initPreference(Preference preference) {
            if (LauncherPrefs.HOTSEAT_ICONS.getSharedPrefKey().equals(preference.getKey())) {
                preference.setSummaryProvider(pref -> Integer.toString(
                        InvariantDeviceProfile.INSTANCE.get(pref.getContext()).numShownHotseatIcons));
                return true;
            }
            if (LauncherPrefs.ENABLE_MINUS_ONE.getSharedPrefKey().equals(preference.getKey())) {
                return DerpFestUtils.isPackageEnabled(getContext(), SEARCH_PACKAGE);
            }
            if (LauncherPrefs.FILL_EMPTY_CELLS.getSharedPrefKey().equals(preference.getKey())) {
                updateFillEmptyCells(preference, WorkspaceFreeMode.isEnabled(getContext()));
                preference.setOnPreferenceChangeListener((pref, newValue) -> {
                    if (!Boolean.TRUE.equals(newValue)) {
                        return true;
                    }
                    Context context = getContext();
                    if (context == null) {
                        return false;
                    }
                    new AlertDialog.Builder(context)
                            .setTitle(R.string.fill_empty_cells_title)
                            .setMessage(R.string.fill_empty_cells_warning)
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(android.R.string.ok,
                                    (dialog, which) ->
                                            ((TwoStatePreference) pref).setChecked(true))
                            .show();
                    return false;
                });
                return true;
            }
            if (WorkspaceFreeMode.PREF_KEY.equals(preference.getKey())) {
                preference.setOnPreferenceChangeListener((pref, newValue) -> {
                    boolean enabled = Boolean.TRUE.equals(newValue);
                    Context app = getContext().getApplicationContext();
                    LauncherPrefs.get(app).putSync(
                            LauncherPrefs.WORKSPACE_FREE_MODE.to(enabled));
                    Preference fillEmptyCells = findPreference(
                            LauncherPrefs.FILL_EMPTY_CELLS.getSharedPrefKey());
                    if (fillEmptyCells != null) {
                        updateFillEmptyCells(fillEmptyCells, enabled);
                    }
                    MODEL_EXECUTOR.execute(() -> {
                        LauncherAppState.getInstance(app).getModel()
                                .getModelDbController().switchActiveStore();
                        MAIN_EXECUTOR.execute(() ->
                                LauncherAppState.getInstance(app).getModel()
                                        .forceReload("workspace_free_mode"));
                    });
                    return true;
                });
                return true;
            }
            if (WorkspaceFreeMode.PREF_CLEAR_KEY.equals(preference.getKey())) {
                preference.setOnPreferenceClickListener(pref -> {
                    Context context = getContext();
                    if (context == null) {
                        return true;
                    }
                    new AlertDialog.Builder(context)
                            .setTitle(R.string.workspace_free_mode_clear_title)
                            .setMessage(R.string.workspace_free_mode_clear_warning)
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(R.string.workspace_free_mode_clear_confirm,
                                    (dialog, which) -> clearFreeLayoutStore(context))
                            .show();
                    return true;
                });
                return true;
            }
            return super.initPreference(preference);
        }

        private void updateFillEmptyCells(Preference preference, boolean freeLayout) {
            preference.setEnabled(!freeLayout);
            preference.setSummary(freeLayout
                    ? R.string.fill_empty_cells_unavailable
                    : R.string.fill_empty_cells_summary);
        }

        private void clearFreeLayoutStore(Context context) {
            Context app = context.getApplicationContext();
            MODEL_EXECUTOR.execute(() -> {
                LauncherAppState.getInstance(app).getModel()
                        .getModelDbController().clearFreeStore();
                if (WorkspaceFreeMode.isEnabled(app)) {
                    MAIN_EXECUTOR.execute(() -> LauncherAppState.getInstance(app).getModel()
                            .forceReload("workspace_free_mode_clear"));
                }
            });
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
            if (LauncherPrefs.SHOW_HOTSEAT_BG.getSharedPrefKey().equals(key)
                    || LauncherPrefs.SHOW_STATUS_BAR.getSharedPrefKey().equals(key)
                    || LauncherPrefs.SHORT_PARALLAX.getSharedPrefKey().equals(key)
                    || LauncherPrefs.SINGLE_PAGE_CENTER.getSharedPrefKey().equals(key)
                    || LauncherPrefs.AUTO_HIDE_DOTS.getSharedPrefKey().equals(key)
                    || LauncherPrefs.LOOP_PAGES.getSharedPrefKey().equals(key)) {
                LauncherAppState.INSTANCE.get(getContext()).setNeedsRestart();
            }
        }
    }
}
