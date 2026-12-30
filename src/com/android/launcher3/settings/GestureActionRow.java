/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.settings;

import android.content.Context;

import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentManager;
import androidx.preference.ListPreference;
import androidx.preference.PreferenceFragmentCompat;

import com.android.launcher3.ConstantItem;
import com.android.launcher3.util.GestureActions;

import org.lineageos.internal.util.DeviceKeysConstants.Action;
import org.lineageos.internal.util.KeyActions;

import java.util.List;
import java.util.function.Function;

/** Lets the user choose the action of a gesture in a list entry of a settings page. */
final class GestureActionRow {

    private final PreferenceFragmentCompat mFragment;
    private final ConstantItem<String> mItem;
    private final Function<Context, Action> mGetter;
    @Nullable
    private final ListPreference mPreference;

    /** The {@code getter} returns the action that is stored in {@code item}. */
    GestureActionRow(PreferenceFragmentCompat fragment, ConstantItem<String> item,
            Function<Context, Action> getter) {
        mFragment = fragment;
        mItem = item;
        mGetter = getter;
        mPreference = fragment.findPreference(item.getSharedPrefKey());
        if (mPreference == null) {
            return;
        }
        Context context = fragment.requireContext();
        // What needs an app in the foreground does nothing on the home screen.
        List<Action> actions = KeyActions.getAvailable(context).stream()
                .filter(action -> !KeyActions.needsForegroundApp(action))
                .toList();
        mPreference.setEntries(actions.stream()
                .map(action -> KeyActions.getLabel(context, action))
                .toArray(CharSequence[]::new));
        mPreference.setEntryValues(actions.stream()
                .map(action -> Integer.toString(action.getValue()))
                .toArray(CharSequence[]::new));
        mPreference.setOnPreferenceChangeListener((preference, value) -> choose((String) value));
        update();
    }

    /** Shows the stored action. The apps can have changed as well. */
    void update() {
        if (mPreference == null) {
            return;
        }
        Context context = mFragment.requireContext();
        Action action = mGetter.apply(context);
        // The dialog of the app stores the value on its own.
        mPreference.setValue(Integer.toString(action.getValue()));
        // The summary is a format string.
        mPreference.setSummary(GestureActions.getLabel(context, action, getAppItem())
                .toString().replace("%", "%%"));
    }

    /** Shows the stored action if {@code key} is a part of it. */
    void onPreferenceChanged(String key) {
        if (mItem.getSharedPrefKey().equals(key) || getAppItem().getSharedPrefKey().equals(key)) {
            update();
        }
    }

    private boolean choose(String value) {
        if (!Integer.toString(Action.LAUNCH_APP.getValue()).equals(value)) {
            return true;
        }
        // The dialog stores the action together with the app.
        FragmentManager manager = mFragment.getParentFragmentManager();
        if (!manager.isStateSaved()) {
            GestureAppDialog.create(mItem.getSharedPrefKey()).show(manager, GestureAppDialog.TAG);
        }
        return false;
    }

    private ConstantItem<String> getAppItem() {
        return GestureAppDialog.getAppItem(mItem.getSharedPrefKey());
    }
}
