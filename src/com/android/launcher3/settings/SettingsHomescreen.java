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

import static com.android.launcher3.settings.SettingsActivity.FIXED_LANDSCAPE_MODE;
import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.Executors.MODEL_EXECUTOR;
import static com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.os.Bundle;

import androidx.annotation.Nullable;
import androidx.preference.Preference;
import androidx.preference.TwoStatePreference;

import com.android.launcher3.InvariantDeviceProfile;
import com.android.launcher3.LauncherAppState;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.WorkspaceFreeMode;

/**
 * Settings activity for home screen preferences.
 */
public class SettingsHomescreen extends SettingsCategoryActivity {

    static final String GRID_SIZE_KEY = "pref_grid_size";
    static final String INSTALL_SMARTSPACER_KEY = "pref_install_smartspacer";

    @Override
    protected String getSettingsFragmentName() {
        return getString(R.string.home_screen_settings_fragment_name);
    }

    public static class HomescreenSettingsFragment extends CategorySettingsFragment
            implements SharedPreferences.OnSharedPreferenceChangeListener {

        // Also reports a grid picked elsewhere and a failed change that was taken back.
        private final InvariantDeviceProfile.OnIDPChangeListener mGridListener =
                modelPropertiesChanged -> updateGridSize(findPreference(GRID_SIZE_KEY));

        @Override
        public void onCreate(@Nullable Bundle savedInstanceState) {
            // Before the page is made, so that the result is there when it is shown.
            readHasFreeStore();
            super.onCreate(savedInstanceState);
        }

        /** Updates whether there is a free layout to clear. */
        private void readHasFreeStore() {
            Context app = getContext().getApplicationContext();
            UI_HELPER_EXECUTOR.execute(() -> {
                WorkspaceFreeMode.readHasFreeStore(app);
                MAIN_EXECUTOR.execute(this::updateVisibility);
            });
        }

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_home_screen_preferences;
        }

        @Override
        protected boolean initPreference(Preference preference) {
            if (FIXED_LANDSCAPE_MODE.equals(preference.getKey())) {
                preference.setOnPreferenceChangeListener(
                        (pref, newValue) -> {
                            getActivity().setRequestedOrientation(
                                    (boolean) newValue
                                            ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                                            : ActivityInfo.SCREEN_ORIENTATION_USER
                            );
                            return true;
                        }
                );
                return true;
            }
            if (GRID_SIZE_KEY.equals(preference.getKey())) {
                preference.setFragment(GridSizeDialog.class.getName());
                updateGridSize(preference);
                return true;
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
                        WorkspaceFreeMode.readHasFreeStore(app);
                        MAIN_EXECUTOR.execute(() -> {
                            LauncherAppState.getInstance(app).getModel()
                                    .forceReload("workspace_free_mode");
                            updateVisibility();
                        });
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

        private void updateGridSize(@Nullable Preference preference) {
            if (preference == null) {
                return;
            }
            Context context = preference.getContext();
            InvariantDeviceProfile idp = InvariantDeviceProfile.INSTANCE.get(context);
            preference.setEnabled(!idp.isFixedLandscape);
            preference.setSummary(idp.isFixedLandscape
                    ? context.getString(R.string.grid_size_unavailable)
                    : context.getString(R.string.grid_size_value, idp.numColumns, idp.numRows));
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
                WorkspaceFreeMode.readHasFreeStore(app);
                MAIN_EXECUTOR.execute(() -> {
                    if (WorkspaceFreeMode.isEnabled(app)) {
                        LauncherAppState.getInstance(app).getModel()
                                .forceReload("workspace_free_mode_clear");
                    }
                    updateVisibility();
                });
            });
        }

        @Override
        public void onStart() {
            super.onStart();
            readHasFreeStore();
            LauncherPrefs.getPrefs(getContext()).registerOnSharedPreferenceChangeListener(this);
            InvariantDeviceProfile.INSTANCE.get(getContext()).addOnChangeListener(mGridListener);
            updateGridSize(findPreference(GRID_SIZE_KEY));
        }

        @Override
        public void onResume() {
            super.onResume();
            // Smartspacer may have been installed or removed since the page was made.
            if ((findPreference(INSTALL_SMARTSPACER_KEY) != null)
                    != SettingsEntries.isAvailable(getContext(), INSTALL_SMARTSPACER_KEY)) {
                getActivity().recreate();
            }
        }

        @Override
        public void onStop() {
            super.onStop();
            LauncherPrefs.getPrefs(getContext()).unregisterOnSharedPreferenceChangeListener(this);
            InvariantDeviceProfile.INSTANCE.get(getContext()).removeOnChangeListener(mGridListener);
        }

        @Override
        public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
            if (LauncherPrefs.SHOW_STATUS_BAR.getSharedPrefKey().equals(key)
                    || LauncherPrefs.AUTO_HIDE_DOTS.getSharedPrefKey().equals(key)
                    || LauncherPrefs.LOOP_PAGES.getSharedPrefKey().equals(key)) {
                LauncherAppState.INSTANCE.get(getContext()).setNeedsRestart();
            }
        }
    }
}
