/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings;

import android.content.Context;
import android.content.SharedPreferences;
import android.icu.text.ListFormatter;

import androidx.preference.Preference;
import androidx.preference.TwoStatePreference;

import com.android.launcher3.ConstantItem;
import com.android.launcher3.LauncherAppState;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.util.window.WindowManagerProxy;

import java.util.List;

/**
 * Settings activity for the buttons below the tasks in recents, which only have limited room.
 */
public class SettingsRecentsButtons extends SettingsCategoryActivity {

    // In the order of overview_actions_container.xml.
    private static final List<ConstantItem<Boolean>> BUTTONS = List.of(
            LauncherPrefs.RECENTS_SCREENSHOT,
            LauncherPrefs.RECENTS_SPLIT_SCREEN,
            LauncherPrefs.RECENTS_LENS,
            LauncherPrefs.RECENTS_SELECT,
            LauncherPrefs.RECENTS_CLEAR_ALL,
            LauncherPrefs.RECENTS_ADD_DESK);

    @Override
    protected String getSettingsFragmentName() {
        return getString(R.string.recents_buttons_settings_fragment_name);
    }

    @Override
    protected boolean isOpenedFromFirstPage() {
        return false;
    }

    /** Names the buttons that are on. */
    static String getSummary(Context context) {
        List<String> names = getButtons(context).stream()
                .filter(item -> item.get(context))
                .map(item -> context.getString(getTitle(context, item)))
                .toList();
        return names.isEmpty()
                ? context.getString(R.string.pref_homescreen_gestures_none)
                : ListFormatter.getInstance(context.getResources().getConfiguration().getLocales()
                        .get(0)).format(names);
    }

    /** Returns the buttons that this device has. */
    private static List<ConstantItem<Boolean>> getButtons(Context context) {
        return BUTTONS.stream().filter(
                item -> SettingsEntries.isAvailable(context, item.getSharedPrefKey())).toList();
    }

    private static int getTitle(Context context, ConstantItem<Boolean> item) {
        if (item == LauncherPrefs.RECENTS_SCREENSHOT) {
            return R.string.recents_screenshot_title;
        } else if (item == LauncherPrefs.RECENTS_LENS) {
            return R.string.recents_lens_title;
        } else if (item == LauncherPrefs.RECENTS_SELECT) {
            return R.string.recents_select_title;
        } else if (item == LauncherPrefs.RECENTS_CLEAR_ALL) {
            return R.string.recents_clear_all_title;
        } else if (item == LauncherPrefs.RECENTS_SPLIT_SCREEN) {
            return R.string.recents_split_screen_title;
        }
        return WindowManagerProxy.INSTANCE.get(context).getAddDeskLabel();
    }

    public static class RecentsButtonsSettingsFragment extends CategorySettingsFragment
            implements SharedPreferences.OnSharedPreferenceChangeListener {

        private static final String KEY_LIMIT = "recents_buttons_limit";

        @Override
        protected int getPreferencesXmlResId() {
            return R.xml.launcher_recents_buttons_preferences;
        }

        @Override
        protected boolean initPreference(Preference preference) {
            if (LauncherPrefs.RECENTS_ADD_DESK.getSharedPrefKey().equals(preference.getKey())) {
                preference.setTitle(getTitle(getContext(), LauncherPrefs.RECENTS_ADD_DESK));
            }
            return super.initPreference(preference);
        }

        @Override
        protected void updateVisibility() {
            super.updateVisibility();
            Context context = getContext();
            if (context == null || getPreferenceScreen() == null) {
                return;
            }
            // Those on the page, as what is available can have changed since it was made.
            List<ConstantItem<Boolean>> buttons = BUTTONS.stream().filter(
                    item -> findPreference(item.getSharedPrefKey()) != null).toList();
            int count = (int) buttons.stream().filter(item -> item.get(context)).count();
            boolean isCompact = LauncherPrefs.RECENTS_CHIPS.get(context);
            int max = getMax(isCompact);

            Preference limit = findPreference(KEY_LIMIT);
            limit.setVisible(max < buttons.size());
            limit.setTitle(getResources().getQuantityString(
                    R.plurals.recents_max_actions, max, max));

            for (ConstantItem<Boolean> item : buttons) {
                TwoStatePreference button = findPreference(item.getSharedPrefKey());
                button.setEnabled(count < max || button.isChecked());
            }

            // Turning the compact design off must not leave more buttons than fit then.
            Preference compact = findPreference(LauncherPrefs.RECENTS_CHIPS.getSharedPrefKey());
            int maxWithout = getMax(false /* useChips */);
            boolean isNeeded = isCompact && count > maxWithout;
            compact.setEnabled(!isNeeded && count > 0);
            compact.setSummary(isNeeded
                    ? getResources().getQuantityString(
                            R.plurals.recents_chips_needed, maxWithout, maxWithout)
                    : getString(count > 0 ? R.string.recents_chips_summary
                            : R.string.recents_chips_unavailable));
        }

        private int getMax(boolean useChips) {
            return WindowManagerProxy.INSTANCE.get(getContext())
                    .getMaxOverviewActions(getContext(), useChips);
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
            if (LauncherPrefs.RECENTS_CHIPS.getSharedPrefKey().equals(key)) {
                LauncherAppState.INSTANCE.get(getContext()).setNeedsRestart();
            }
        }
    }
}
