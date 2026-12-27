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

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.util.Log;
import android.view.View;
import android.view.WindowManagerGlobal;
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

/**
 * Shared home-screen gesture actions used by double-tap and swipe-down.
 */
public final class GestureActions {

    private static final String TAG = "GestureActions";
    private static final long TORCH_STATE_TIMEOUT_MS = 500;

    /** The action that opens an app, which each gesture stores on its own. */
    public static final int OPEN_APP = 12;

    private GestureActions() {}

    public static int getDoubleTapMode(Context context) {
        SharedPreferences prefs = LauncherPrefs.getPrefs(context);
        if (!prefs.contains(LauncherPrefs.HOMESCREEN_DT_GESTURES.getSharedPrefKey())
                && prefs.contains("pref_sleep_gesture")) {
            return prefs.getBoolean("pref_sleep_gesture", true) ? 1 : 0;
        }
        return parseMode(LauncherPrefs.HOMESCREEN_DT_GESTURES.get(context), 1);
    }

    /** The side that was once chosen to turn the action off. */
    private static final int SIDE_DISABLED = 3;

    public static int getSwipeDownMode(Context context) {
        if (getSwipeDownSide(context) == SIDE_DISABLED) {
            return 0;
        }
        return parseMode(LauncherPrefs.HOMESCREEN_SWIPE_DOWN_GESTURES.get(context), 0);
    }

    public static int getSwipeDownSide(Context context) {
        return parseMode(LauncherPrefs.SWIPE_DOWN_SIDE.get(context), 0);
    }

    /** Stores a side that turned the action off as the default action, which does the same. */
    public static void migrateSwipeDownSide(Context context) {
        if (getSwipeDownSide(context) == SIDE_DISABLED) {
            LauncherPrefs.get(context).put(
                    LauncherPrefs.HOMESCREEN_SWIPE_DOWN_GESTURES.to("0"),
                    LauncherPrefs.SWIPE_DOWN_SIDE.to("0"));
        }
    }

    /** Runs an action. The {@code app} is what {@link #OPEN_APP} opens. */
    public static void execute(Context context, @Nullable Launcher launcher, int gestureType,
            ConstantItem<String> app) {
        if (gestureType == 0) {
            return;
        }
        VibratorWrapper.INSTANCE.get(context).vibrate(VibratorWrapper.EFFECT_CLICK);
        switch (gestureType) {
            case 1:
                Utils.switchScreenOff(context);
                break;
            case 2:
                toggleTorch(context);
                break;
            case 3:
                showVolumePanel(context);
                break;
            case 4:
                callStatusBar(
                        bar -> bar.onClearAllNotifications(context.getUserId()));
                break;
            case 5:
                ApiWrapper.INSTANCE.get(context).takeScreenshot();
                break;
            case 6:
                callStatusBar(IStatusBarService::togglePanel);
                break;
            case 7:
                callStatusBar(bar -> bar.expandSettingsPanel(null));
                break;
            case 8:
                showPowerMenu();
                break;
            case 9:
                clearAllApps(launcher);
                break;
            case 10:
                openAppList(launcher, /* focusSearch= */ true);
                break;
            case 11:
                openAppList(launcher, /* focusSearch= */ false);
                break;
            case OPEN_APP:
                openApp(launcher, app.get(context));
                break;
            default:
                break;
        }
    }

    private interface StatusBarCall {
        void run(IStatusBarService bar) throws RemoteException;
    }

    private static void callStatusBar(StatusBarCall call) {
        IStatusBarService bar = IStatusBarService.Stub.asInterface(
                ServiceManager.getService(Context.STATUS_BAR_SERVICE));
        if (bar == null) {
            return;
        }
        try {
            call.run(bar);
        } catch (RemoteException e) {
            Log.e(TAG, "Status bar call failed", e);
        }
    }

    private static void showPowerMenu() {
        try {
            WindowManagerGlobal.getWindowManagerService().showGlobalActions();
        } catch (RemoteException e) {
            Log.e(TAG, "Failed to show power menu", e);
        }
    }

    private static void showVolumePanel(Context context) {
        context.getSystemService(AudioManager.class)
                .adjustVolume(AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI);
    }

    private static void toggleTorch(Context context) {
        CameraManager manager = context.getSystemService(CameraManager.class);
        String cameraId = findTorchCamera(manager);
        if (cameraId == null) {
            return;
        }
        Handler handler = new Handler(Looper.getMainLooper());
        CameraManager.TorchCallback callback = new CameraManager.TorchCallback() {
            // Events queued before unregistering still arrive.
            private boolean mDone;

            private boolean finish(String id) {
                if (mDone || !cameraId.equals(id)) {
                    return false;
                }
                mDone = true;
                manager.unregisterTorchCallback(this);
                return true;
            }

            @Override
            public void onTorchModeChanged(String id, boolean enabled) {
                if (!finish(id)) {
                    return;
                }
                try {
                    manager.setTorchMode(id, !enabled);
                } catch (CameraAccessException | IllegalArgumentException e) {
                    Log.e(TAG, "Failed to toggle torch", e);
                }
            }

            @Override
            public void onTorchModeUnavailable(String id) {
                finish(id);
            }
        };
        // The current state is reported right after registration. Give up when it is not, so that
        // a late report does not switch the torch.
        manager.registerTorchCallback(callback, handler);
        handler.postDelayed(
                () -> callback.onTorchModeUnavailable(cameraId), TORCH_STATE_TIMEOUT_MS);
    }

    @Nullable
    private static String findTorchCamera(CameraManager manager) {
        try {
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics info = manager.getCameraCharacteristics(id);
                Integer facing = info.get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE))
                        && facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    return id;
                }
            }
        } catch (CameraAccessException | IllegalArgumentException e) {
            Log.e(TAG, "Failed to find torch", e);
        }
        return null;
    }

    public static boolean isSwipeDownAllowedOnSide(Context context, float x) {
        int sideMode = getSwipeDownSide(context);
        if (sideMode == 3) {
            return false;
        }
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

    private static int parseMode(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
