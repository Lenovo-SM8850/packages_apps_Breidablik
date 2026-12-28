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

import static androidx.core.view.accessibility.AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS;
import static androidx.preference.PreferenceFragmentCompat.ARG_PREFERENCE_ROOT;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.MenuItem;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.core.view.WindowCompat;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceFragmentCompat.OnPreferenceStartFragmentCallback;
import androidx.preference.PreferenceFragmentCompat.OnPreferenceStartScreenCallback;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceGroup.PreferencePositionCallback;
import androidx.preference.PreferenceScreen;
import androidx.recyclerview.widget.RecyclerView;

import com.android.launcher3.LauncherFiles;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;
import com.android.settingslib.widget.SettingsThemeHelper;

import java.util.HashMap;
import java.util.Map;

/**
 * Base settings activity for a launcher settings category.
 */
public abstract class SettingsCategoryActivity extends SettingsPaneActivity
        implements OnPreferenceStartFragmentCallback, OnPreferenceStartScreenCallback {

    private static final int DELAY_HIGHLIGHT_DURATION_MILLIS = 600;

    @VisibleForTesting
    static final String EXTRA_FRAGMENT = ":settings:fragment";
    @VisibleForTesting
    static final String EXTRA_FRAGMENT_ARGS = ":settings:fragment_args";

    protected abstract String getSettingsFragmentName();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.settings_activity);

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);

        Intent intent = getIntent();
        if (savedInstanceState == null) {
            // Other apps can open this, so only take what is known from the extras.
            Bundle extraArgs = intent.getBundleExtra(EXTRA_FRAGMENT_ARGS);
            Bundle args = new Bundle();

            String prefKey = intent.getStringExtra(SettingsActivity.EXTRA_FRAGMENT_HIGHLIGHT_KEY);
            if (TextUtils.isEmpty(prefKey) && extraArgs != null) {
                prefKey = extraArgs.getString(SettingsActivity.EXTRA_FRAGMENT_HIGHLIGHT_KEY);
            }
            if (!TextUtils.isEmpty(prefKey)) {
                args.putString(SettingsActivity.EXTRA_FRAGMENT_HIGHLIGHT_KEY, prefKey);
            }

            final FragmentManager fm = getSupportFragmentManager();
            final Fragment f = fm.getFragmentFactory().instantiate(
                    getClassLoader(), getSettingsFragmentName());
            f.setArguments(args);
            fm.beginTransaction()
                    .replace(com.android.settingslib.collapsingtoolbar.R.id.content_frame, f)
                    .commit();
        }
    }

    @Override
    public Resources.Theme getTheme() {
        Resources.Theme theme = super.getTheme();
        if (SettingsThemeHelper.isExpressiveTheme(this)) {
            theme.applyStyle(
                    com.android.settingslib.widget.theme.R.style.Theme_SubSettingsBase_Expressive,
                    true);
        }
        return theme;
    }

    private boolean startPreference(String fragment, Bundle args, String key) {
        if (getSupportFragmentManager().isStateSaved()) {
            return false;
        }
        final FragmentManager fm = getSupportFragmentManager();
        final Fragment f = fm.getFragmentFactory().instantiate(getClassLoader(), fragment);
        if (f instanceof DialogFragment) {
            f.setArguments(args);
            ((DialogFragment) f).show(fm, key);
        } else {
            startActivity(new Intent(this, getClass())
                    .putExtra(EXTRA_FRAGMENT, fragment)
                    .putExtra(EXTRA_FRAGMENT_ARGS, args));
        }
        return true;
    }

    @Override
    public boolean onPreferenceStartFragment(
            PreferenceFragmentCompat preferenceFragment, Preference pref) {
        return startPreference(pref.getFragment(), pref.getExtras(), pref.getKey());
    }

    @Override
    public boolean onPreferenceStartScreen(PreferenceFragmentCompat caller, PreferenceScreen pref) {
        Bundle args = new Bundle();
        args.putString(ARG_PREFERENCE_ROOT, pref.getKey());
        return startPreference(getSettingsFragmentName(), args, pref.getKey());
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            onBackPressed();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /**
     * Base fragment for category launcher preferences.
     */
    public abstract static class CategorySettingsFragment extends SettingsBasePreferenceFragment {

        protected abstract int getPreferencesXmlResId();

        private String mHighLightKey;
        private boolean mPreferenceHighlighted = false;

        // Whether each entry of the page was available when the page was made.
        private final Map<String, Boolean> mAvailability = new HashMap<>();

        // The own summaries of the entries that show why they are disabled.
        private final Map<String, CharSequence> mReplacedSummaries = new HashMap<>();

        // Kept here, as the preferences only have a weak reference to it.
        private final SharedPreferences.OnSharedPreferenceChangeListener mVisibilityListener =
                (prefs, key) -> updateVisibility();

        protected String getParentKeyForPref(String key) {
            return null;
        }

        protected boolean initPreference(Preference preference) {
            SettingsLinks.bind((SettingsPaneActivity) requireActivity(), preference);
            return true;
        }

        private boolean isShown(Preference preference) {
            String key = preference.getKey();
            boolean isAvailable = SettingsEntries.isAvailable(getContext(), key);
            if (key != null) {
                mAvailability.put(key, isAvailable);
            }
            return isAvailable && initPreference(preference);
        }

        /** Whether the device has other entries than when this page was made. */
        private boolean isAvailabilityChanged() {
            return mAvailability.entrySet().stream().anyMatch(entry ->
                    SettingsEntries.isAvailable(getContext(), entry.getKey()) != entry.getValue());
        }

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            final Bundle args = getArguments();
            mHighLightKey = args == null
                    ? null : args.getString(SettingsActivity.EXTRA_FRAGMENT_HIGHLIGHT_KEY);
            if (rootKey == null && !TextUtils.isEmpty(mHighLightKey)) {
                rootKey = getParentKeyForPref(mHighLightKey);
            }

            if (savedInstanceState != null) {
                mPreferenceHighlighted = savedInstanceState.getBoolean(
                        SettingsActivity.SAVE_HIGHLIGHTED_KEY);
            }

            getPreferenceManager().setSharedPreferencesName(LauncherFiles.SHARED_PREFERENCES_KEY);
            setPreferencesFromResource(getPreferencesXmlResId(), rootKey);

            PreferenceScreen screen = getPreferenceScreen();
            for (int i = screen.getPreferenceCount() - 1; i >= 0; i--) {
                Preference preference = screen.getPreference(i);
                if (preference instanceof PreferenceGroup) {
                    PreferenceGroup category = (PreferenceGroup) preference;
                    for (int j = category.getPreferenceCount() - 1; j >= 0; j--) {
                        Preference innerPref = category.getPreference(j);
                        if (!isShown(innerPref)) {
                            category.removePreference(innerPref);
                        }
                    }
                    if (category.getPreferenceCount() == 0) {
                        screen.removePreference(category);
                    }
                    continue;
                }
                if (!isShown(preference)) {
                    screen.removePreference(preference);
                }
            }

            updateVisibility();

            if (getActivity() != null && !TextUtils.isEmpty(getPreferenceScreen().getTitle())) {
                getActivity().setTitle(getPreferenceScreen().getTitle());
            }
        }

        /** Hides or disables the entries without an effect, as another one is off. */
        protected void updateVisibility() {
            if (getContext() != null && getPreferenceScreen() != null) {
                updateVisibility(getPreferenceScreen());
            }
        }

        private void updateVisibility(PreferenceGroup group) {
            for (int i = 0; i < group.getPreferenceCount(); i++) {
                Preference preference = group.getPreference(i);
                if (preference instanceof PreferenceGroup) {
                    updateVisibility((PreferenceGroup) preference);
                } else {
                    preference.setVisible(
                            SettingsEntries.isRelevant(getContext(), preference.getKey()));
                    updateDisabledReason(preference);
                }
            }
        }

        private void updateDisabledReason(Preference preference) {
            String key = preference.getKey();
            int reason = SettingsEntries.getDisabledReason(getContext(), key);
            if (reason != 0) {
                if (!mReplacedSummaries.containsKey(key)) {
                    mReplacedSummaries.put(key, preference.getSummary());
                }
                preference.setEnabled(false);
                preference.setSummary(reason);
            } else if (mReplacedSummaries.containsKey(key)) {
                preference.setEnabled(true);
                preference.setSummary(mReplacedSummaries.remove(key));
            }
        }

        @Override
        public void onStart() {
            super.onStart();
            LauncherPrefs.getPrefs(getContext())
                    .registerOnSharedPreferenceChangeListener(mVisibilityListener);
            updateVisibility();
            if (isAvailabilityChanged()) {
                // Entries that are not available were removed, so make the page again.
                requireActivity().recreate();
            }
        }

        @Override
        public void onStop() {
            super.onStop();
            LauncherPrefs.getPrefs(getContext())
                    .unregisterOnSharedPreferenceChangeListener(mVisibilityListener);
        }

        @Override
        public void onViewCreated(View view, Bundle savedInstanceState) {
            super.onViewCreated(view, savedInstanceState);
            View listView = getListView();
            final int bottomPadding = listView.getPaddingBottom();
            listView.setOnApplyWindowInsetsListener((v, insets) -> {
                v.setPadding(
                        v.getPaddingLeft(),
                        v.getPaddingTop(),
                        v.getPaddingRight(),
                        bottomPadding + insets.getSystemWindowInsetBottom());
                return insets.consumeSystemWindowInsets();
            });

            view.setTextDirection(View.TEXT_DIRECTION_LOCALE);
        }

        @Override
        public void onSaveInstanceState(Bundle outState) {
            super.onSaveInstanceState(outState);
            outState.putBoolean(SettingsActivity.SAVE_HIGHLIGHTED_KEY, mPreferenceHighlighted);
        }

        @Override
        public void onResume() {
            super.onResume();

            if (isAdded() && !mPreferenceHighlighted) {
                PreferenceHighlighter highlighter = createHighlighter();
                if (highlighter != null) {
                    getView().postDelayed(highlighter, DELAY_HIGHLIGHT_DURATION_MILLIS);
                    mPreferenceHighlighted = true;
                } else {
                    requestAccessibilityFocus(getListView());
                }
            }
        }

        private PreferenceHighlighter createHighlighter() {
            if (TextUtils.isEmpty(mHighLightKey)) {
                return null;
            }

            PreferenceScreen screen = getPreferenceScreen();
            if (screen == null) {
                return null;
            }

            RecyclerView list = getListView();
            PreferencePositionCallback callback = (PreferencePositionCallback) list.getAdapter();
            int position = callback.getPreferenceAdapterPosition(mHighLightKey);
            return position >= 0 ? new PreferenceHighlighter(
                    list, position, screen.findPreference(mHighLightKey))
                    : null;
        }

        private void requestAccessibilityFocus(@NonNull final RecyclerView rv) {
            rv.post(() -> {
                if (!rv.hasFocus() && rv.getChildCount() > 0) {
                    rv.getChildAt(0)
                            .performAccessibilityAction(ACTION_ACCESSIBILITY_FOCUS, null);
                }
            });
        }
    }
}
