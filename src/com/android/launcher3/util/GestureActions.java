/*
 * Copyright (C) 2018 The Dirty Unicorns Project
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

package com.android.launcher3.util;

import android.app.ActivityManager;
import android.content.Context;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.Nullable;

import com.android.internal.statusbar.IStatusBarService;
import com.android.internal.util.synkaeon.Utils;
import com.android.launcher3.ConstantItem;
import com.android.launcher3.Launcher;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.LauncherState;
import com.android.launcher3.R;
import com.android.launcher3.anim.AnimatorListeners;
import com.android.launcher3.model.data.AppInfo;

import org.lineageos.internal.util.DeviceKeysConstants.Action;
import org.lineageos.internal.util.KeyActions;

import java.util.List;

/**
 * Actions of the home screen gestures.
 */
public final class GestureActions {

    private static final String TAG = "GestureActions";

    /** What the values of {@link LauncherPrefs#HOMESCREEN_SWIPE_DOWN_GESTURES} meant. */
    private static final Action[] FORMER_SWIPE_DOWN_ACTIONS = {
            Action.NOTIFICATIONS,
            Action.SLEEP,
            Action.TORCH,
            Action.VOLUME_PANEL,
            Action.CLEAR_ALL_NOTIFICATIONS,
            Action.SCREENSHOT,
            Action.NOTIFICATIONS,
            Action.QS_PANEL,
            Action.POWER_MENU,
            Action.CLEAR_RECENT_APPS,
            Action.APP_SEARCH,
            Action.ALL_APPS,
            Action.LAUNCH_APP,
    };

    /** What older versions stored for a double tap. It can name an app and its user. */
    public static final List<String> RETIRED_KEYS = List.of(
            "pref_sleep_gesture",
            "pref_haptics_on_dt2s",
            "pref_haptics_on_dt_gestures",
            "pref_homescreen_dt_gestures",
            "pref_homescreen_dt_app");

    private GestureActions() {}

    /** Turns the screen off if the system setting for the home and lock screen is on. */
    public static boolean sleepOnDoubleTap(Context context) {
        if (Settings.Secure.getInt(context.getContentResolver(),
                Settings.Secure.DOUBLE_TAP_TO_SLEEP, 0) == 0) {
            return false;
        }
        VibratorWrapper.INSTANCE.get(context).vibrate(VibratorWrapper.EFFECT_CLICK);
        Utils.switchScreenOff(context);
        return true;
    }

    /** The side that was once chosen to turn the action off. */
    private static final int SIDE_DISABLED = 3;

    /** The action of a swipe down. {@link Action#NOTIFICATIONS} lets the shade follow the finger. */
    public static Action getSwipeDownAction(Context context) {
        LauncherPrefs prefs = LauncherPrefs.get(context);
        // The value of an older version is there after an update or the restore of a backup.
        if (prefs.has(LauncherPrefs.SWIPE_DOWN_ACTION)
                || !prefs.has(LauncherPrefs.HOMESCREEN_SWIPE_DOWN_GESTURES)
                || getSwipeDownSide(context) == SIDE_DISABLED) {
            return getAction(context, LauncherPrefs.SWIPE_DOWN_ACTION);
        }
        int former = parseInt(LauncherPrefs.HOMESCREEN_SWIPE_DOWN_GESTURES.get(context), 0);
        return former >= 0 && former < FORMER_SWIPE_DOWN_ACTIONS.length
                ? FORMER_SWIPE_DOWN_ACTIONS[former] : Action.NOTIFICATIONS;
    }

    public static Action getTwoFingerDoubleTapAction(Context context) {
        return getAction(context, LauncherPrefs.TWO_FINGER_DOUBLE_TAP_ACTION);
    }

    /** The action of pressing Home on the main page. */
    public static Action getHomeButtonAction(Context context) {
        return getAction(context, LauncherPrefs.HOME_BUTTON_ACTION);
    }

    private static Action getAction(Context context, ConstantItem<String> item) {
        return Action.fromIntSafe(parseInt(
                item.get(context), Integer.parseInt(item.getDefaultValue())));
    }

    private static int getSwipeDownSide(Context context) {
        return parseInt(LauncherPrefs.SWIPE_DOWN_SIDE.get(context), 0);
    }

    /**
     * Stores what an older version stored for a swipe down in the present form.
     */
    public static void migrateSwipeDown(Context context) {
        LauncherPrefs prefs = LauncherPrefs.get(context);
        if (prefs.has(LauncherPrefs.HOMESCREEN_SWIPE_DOWN_GESTURES)) {
            prefs.put(LauncherPrefs.SWIPE_DOWN_ACTION,
                    Integer.toString(getSwipeDownAction(context).getValue()));
            prefs.remove(LauncherPrefs.HOMESCREEN_SWIPE_DOWN_GESTURES);
        }
        if (getSwipeDownSide(context) == SIDE_DISABLED) {
            prefs.put(LauncherPrefs.SWIPE_DOWN_SIDE, "0");
        }
    }

    /** The name of the action, or of what is in {@code app} if the action opens that. */
    public static CharSequence getLabel(Context context, Action action, ConstantItem<String> app) {
        return action == Action.LAUNCH_APP
                ? GestureApp.getName(context, app.get(context))
                : KeyActions.getLabel(context, action);
    }

    /** Runs an action. The {@code app} is what {@link Action#LAUNCH_APP} opens. */
    public static void execute(Context context, @Nullable Launcher launcher, Action action,
            ConstantItem<String> app) {
        if (action == Action.NOTHING || isBlockedInLockTaskMode(context, action)) {
            return;
        }
        VibratorWrapper.INSTANCE.get(context).vibrate(VibratorWrapper.EFFECT_CLICK);
        switch (action) {
            case SLEEP:
                Utils.switchScreenOff(context);
                break;
            case CLEAR_RECENT_APPS:
                clearAllApps(launcher);
                break;
            case APP_SEARCH:
                openAppList(launcher, /* focusSearch= */ true);
                break;
            case ALL_APPS:
                openAppList(launcher, /* focusSearch= */ false);
                break;
            case LAUNCH_APP:
                openApp(launcher, app.get(context));
                break;
            default:
                performKeyAction(context, action);
                break;
        }
    }

    /** The system checks the actions it runs itself. */
    private static boolean isBlockedInLockTaskMode(Context context, Action action) {
        return switch (action) {
            case ALL_APPS, APP_SEARCH, CLEAR_RECENT_APPS ->
                    context.getSystemService(ActivityManager.class).getLockTaskModeState()
                            != ActivityManager.LOCK_TASK_MODE_NONE;
            default -> false;
        };
    }

    /** Lets the system run the action, as for its own gestures. */
    private static void performKeyAction(Context context, Action action) {
        IStatusBarService bar = IStatusBarService.Stub.asInterface(
                ServiceManager.getService(Context.STATUS_BAR_SERVICE));
        if (bar == null) {
            return;
        }
        try {
            bar.performKeyAction(action.getValue(), context.getDisplayId());
        } catch (RemoteException e) {
            Log.e(TAG, "Failed to perform " + action, e);
        }
    }

    public static boolean isSwipeDownAllowedOnSide(Context context, float x) {
        int sideMode = getSwipeDownSide(context);
        float screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        boolean isRtl = context.getResources().getConfiguration().getLayoutDirection()
                == android.view.View.LAYOUT_DIRECTION_RTL;
        return switch (sideMode) {
            case 1 -> isRtl ? (x > screenWidth / 2) : (x < screenWidth / 2);
            case 2 -> isRtl ? (x < screenWidth / 2) : (x > screenWidth / 2);
            default -> true;
        };
    }

    private static void clearAllApps(@Nullable Launcher launcher) {
        if (launcher == null) {
            return;
        }
        launcher.getStateManager().goToState(LauncherState.OVERVIEW, true);
        launcher.getDragLayer().post(() -> {
            View overview = launcher.getOverviewPanel();
            if (overview == null) {
                return;
            }
            try {
                overview.getClass().getMethod("dismissAllTasks").invoke(overview);
            } catch (ReflectiveOperationException ignored) {
                // Overview panel is only RecentsView in the Quickstep build.
            }
        });
    }

    private static void openAppList(@Nullable Launcher launcher, boolean focusSearch) {
        if (launcher == null || !launcher.isInState(LauncherState.NORMAL)) {
            return;
        }
        // With DRAWER_OPEN_KEYBOARD the launcher focuses the field itself.
        if (focusSearch && LauncherPrefs.DRAWER_SEARCH.get(launcher)
                && !LauncherPrefs.DRAWER_OPEN_KEYBOARD.get(launcher)) {
            launcher.getStateManager().goToState(LauncherState.ALL_APPS, true,
                    AnimatorListeners.forSuccessCallback(
                            () -> launcher.getAppsView().getSearchUiManager().focusSearchField()));
        } else {
            launcher.getStateManager().goToState(LauncherState.ALL_APPS, true);
        }
    }

    private static void openApp(@Nullable Launcher launcher, String value) {
        if (launcher == null || !launcher.isInState(LauncherState.NORMAL)) {
            return;
        }
        AppInfo app = GestureApp.find(launcher, value);
        if (app == null) {
            Toast.makeText(launcher, R.string.activity_not_available, Toast.LENGTH_SHORT).show();
            return;
        }
        launcher.startActivitySafely(/* v= */ null, app.getIntent(), app);
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
