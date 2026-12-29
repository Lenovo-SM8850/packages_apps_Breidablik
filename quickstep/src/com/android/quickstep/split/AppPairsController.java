/*
 * Copyright (C) 2025 The Android Open Source Project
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


package com.android.quickstep.split;

import static android.app.ActivityTaskManager.INVALID_TASK_ID;

import static com.android.internal.jank.Cuj.CUJ_LAUNCHER_LAUNCH_APP_PAIR_FROM_TASKBAR;
import static com.android.launcher3.logging.StatsLogManager.LauncherEvent.LAUNCHER_APP_PAIR_LAUNCH;
import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.Executors.MODEL_EXECUTOR;
import static com.android.launcher3.util.SplitConfigurationOptions.STAGE_POSITION_BOTTOM_OR_RIGHT;
import static com.android.launcher3.util.SplitConfigurationOptions.STAGE_POSITION_TOP_OR_LEFT;
import static com.android.systemui.shared.recents.utilities.Utilities.isFreeformTask;
import static com.android.wm.shell.shared.split.SplitScreenConstants.SNAP_TO_2_50_50;
import static com.android.wm.shell.shared.split.SplitScreenConstants.SNAP_TO_NONE;
import static com.android.wm.shell.shared.split.SplitScreenConstants.isPersistentSnapPosition;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.LauncherApps;
import android.os.UserManager;
import android.util.Log;
import android.util.Pair;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.android.internal.jank.Cuj;
import com.android.launcher3.Launcher;
import com.android.launcher3.LauncherAppState;
import com.android.launcher3.Utilities;
import com.android.launcher3.accessibility.LauncherAccessibilityDelegate;
import com.android.launcher3.allapps.AllAppsStore;
import com.android.launcher3.apppairs.AppPairIcon;
import com.android.launcher3.icons.IconCache;
import com.android.launcher3.logging.InstanceId;
import com.android.launcher3.logging.StatsLogManager;
import com.android.launcher3.model.HiddenApps;
import com.android.launcher3.model.data.AppInfo;
import com.android.launcher3.model.data.AppPairInfo;
import com.android.launcher3.model.data.ItemInfo;
import com.android.launcher3.model.data.ItemInfoWithIcon;
import com.android.launcher3.model.data.ResolvedTargetInfo;
import com.android.launcher3.model.data.TaskViewItemInfo;
import com.android.launcher3.model.data.WorkspaceData;
import com.android.launcher3.model.data.WorkspaceItemInfo;
import com.android.launcher3.taskbar.TaskbarActivityContext;
import com.android.launcher3.touch.ItemClickHandler;
import com.android.launcher3.util.ComponentKey;
import com.android.launcher3.util.PackageManagerHelper;
import com.android.launcher3.util.SplitConfigurationOptions.StagePosition;
import com.android.launcher3.views.ActivityContext;
import com.android.quickstep.BaseContainerInterface;
import com.android.quickstep.OverviewComponentObserver;
import com.android.quickstep.SystemUiProxy;
import com.android.quickstep.TaskUtils;
import com.android.quickstep.TopTaskTracker;
import com.android.quickstep.util.LogUtils;
import com.android.quickstep.util.SplitTask;
import com.android.quickstep.views.GroupedTaskView;
import com.android.quickstep.views.RecentsViewContainer;
import com.android.quickstep.views.TaskContainer;
import com.android.quickstep.views.TaskView;
import com.android.quickstep.window.RecentsWindowManager;
import com.android.systemui.shared.recents.model.Task;
import com.android.systemui.shared.system.InteractionJankMonitorWrapper;
import com.android.wm.shell.shared.desktopmode.DesktopModeStatus;
import com.android.wm.shell.shared.split.SplitGroupLaunch;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Controller class that handles app pair interactions: saving, modifying, deleting, etc.
 * <br>
 * App pairs contain two "member" apps, which are determined at the time of app pair creation
 * and never modified. The member apps are WorkspaceItemInfos, but use the "rank" attribute
 * differently from other ItemInfos -- we use it to store information about the split position and
 * ratio.
 */
public class AppPairsController {
    private static final String TAG = "AppPairsController";

    // Used for encoding and decoding the "rank" attribute
    private static final int BITMASK_SIZE = 16;
    private static final int BITMASK_FOR_SNAP_POSITION = (1 << BITMASK_SIZE) - 1;

    private ActivityContext mContext;
    private final SplitSelectStateController mSplitSelectStateController;
    private final StatsLogManager mStatsLogManager;

    private final SplitScreenAppResolver mSplitScreenAppResolver;
    public AppPairsController(ActivityContext context,
            SplitSelectStateController splitSelectStateController,
            StatsLogManager statsLogManager) {
        mContext = context;
        mSplitSelectStateController = splitSelectStateController;
        mStatsLogManager = statsLogManager;
        mSplitScreenAppResolver = new SplitScreenAppResolver(mContext);
    }

    void onDestroy() {
        mContext = null;
        mSplitScreenAppResolver.destroy();
    }

    /** The apps the launcher knows, or null while it is not there. */
    @Nullable
    public AllAppsStore getAppsStore() {
        Launcher launcher = mSplitScreenAppResolver.getLauncher();
        return launcher == null || launcher.getAppsView() == null
                ? null : launcher.getAppsView().getAppsStore();
    }

    /**
     * Calls back on the main thread with the apps that {@code first} is saved with in app pairs
     * and can be split with now. Does not call back while the home layout is not loaded.
     */
    void findPartners(ComponentKey first, Consumer<List<WorkspaceItemInfo>> callback) {
        if (mContext == null) return;
        // As saving a pair does: the component of a task need not be the one of the app's icon.
        AppInfo firstApp = mSplitScreenAppResolver.resolveAppInfoByComponent(first);
        ComponentKey key = firstApp == null ? first : firstApp.getComponentKey();

        LauncherAppState appState = LauncherAppState.getInstance(mContext.asContext());
        IconCache iconCache = appState.getIconCache();
        appState.getModel().enqueueModelUpdateTask((taskController, dataModel, apps) -> {
            WorkspaceData items;
            synchronized (dataModel) {
                items = dataModel.itemsIdMap.copy();
            }
            // Pairs in folders may only have low resolution icons.
            items.forEach(item -> {
                if (item instanceof AppPairInfo pair) pair.fetchHiResIconsIfNeeded(iconCache);
            });
            MAIN_EXECUTOR.execute(() -> callback.accept(
                    SplitPartnerFinder.find(items, key, this::isUsablePartner)));
        });
    }

    /** Whether a saved pair member can be opened as the second app of a split now. */
    public boolean isUsablePartner(WorkspaceItemInfo member) {
        AllAppsStore store = getAppsStore();
        ComponentKey key = member.getComponentKey();
        if (mContext == null || store == null || key == null) return false;
        AppInfo app = store.getApp(key);
        if (app == null) return false;
        Context context = mContext.asContext();
        return !app.isDisabled() && !member.isDisabled()
                && !app.isArchived()
                && !app.isAppLockEnabled()
                && !app.isNonResizeable()
                && !member.hasStatusFlag(WorkspaceItemInfo.FLAG_AUTOINSTALL_ICON)
                && context.getSystemService(UserManager.class).isUserUnlocked(app.user)
                && !HiddenApps.INSTANCE.get(context).isHidden(app.getTargetPackage(), app.user);
    }

    /**
     * Returns whether the specified GroupedTaskView can be saved as an app pair.
     */
    public boolean canSaveAppPair(TaskView taskView) {
        if (mContext == null) {
            // Can ignore as the activity is already destroyed
            return false;
        }

        if (!(taskView instanceof GroupedTaskView grouped)
                || !Utilities.isWorkspaceEditAllowed(mContext.asContext())
                || !AppPairInfo.hasValidItemCount(grouped.getTaskContainers().size())
                || (grouped.isMultiSplit() && (!(grouped.getGroupTask() instanceof SplitTask split)
                        || split.getSavedShape() == null))) {
            return false;
        }

        HiddenApps hidden = HiddenApps.INSTANCE.get(mContext.asContext());
        List<AppInfo> apps = new ArrayList<>();
        for (TaskContainer member : grouped.getTaskContainers()) {
            if ((member.getItemInfo().runtimeStatusFlags & ItemInfoWithIcon.FLAG_NOT_PINNABLE)
                    != 0) return false;
            AppInfo app = mSplitScreenAppResolver.resolveAppInfoByComponent(
                    TaskUtils.getLaunchComponentKeyForTask(member.getTask().key));
            if (app == null || hidden.isHidden(app.getTargetPackage(), app.user)) return false;
            for (AppInfo previous : apps) {
                if (PackageManagerHelper.isSameAppForMultiInstance(previous, app)
                        && (!previous.supportsMultiInstance() || !app.supportsMultiInstance())) {
                    return false;
                }
            }
            apps.add(app);
        }
        return true;
    }

    /** Saves launchable workspace items in the split's spatial order. */
    public void saveAppPair(GroupedTaskView gtv) {
        if (!canSaveAppPair(gtv)) return;

        int snapPosition;
        List<TaskContainer> members = gtv.getTaskContainers();
        if (gtv.isMultiSplit()) {
            SplitTask split = (SplitTask) gtv.getGroupTask();
            snapPosition = split.getSavedShape();
            members = split.getLeafIndices().stream().map(members::get).toList();
        } else {
            snapPosition = gtv.getSnapPosition();
            if (snapPosition == SNAP_TO_NONE) snapPosition = SNAP_TO_2_50_50;
            if (!isPersistentSnapPosition(snapPosition)) {
                Log.wtf(TAG, "Tried to save an app pair with illegal snapPosition " + snapPosition);
                return;
            }
        }

        List<TaskViewItemInfo> recentsInfos =
                members.stream().map(TaskContainer::getItemInfo).toList();
        List<WorkspaceItemInfo> apps =
                recentsInfos.stream().map(this::resolveAppPairWorkspaceInfo).toList();

        if (apps.stream().anyMatch(Objects::isNull)) {
            // This shouldn't happen if canSaveAppPair() is called above, but log an error and do
            // not create the app pair if the workspace items can't be resolved
            StringBuilder error =
                    new StringBuilder("Failed to save app pair due to invalid apps (");
            for (int i = 0; i < recentsInfos.size(); i++) {
                error.append("app").append(i).append("=")
                        .append(recentsInfos.get(i).getComponentKey().componentName).append(" ");
            }
            error.append(")");
            Log.w(TAG, error.toString());
            return;
        }

        for (int i = 0; i < apps.size(); i++) {
            apps.get(i).rank = encodeRank(i, snapPosition);
        }
        InteractionJankMonitorWrapper.begin(gtv, Cuj.CUJ_LAUNCHER_SAVE_APP_PAIR);
        AppPairInfo newAppPair = new AppPairInfo(apps);

        IconCache iconCache = LauncherAppState.getInstance(mContext.asContext()).getIconCache();
        MODEL_EXECUTOR.execute(() -> {
            newAppPair.getAppContents().forEach(member -> {
                member.title = "";
                member.bitmap = iconCache.getDefaultIcon(newAppPair.user);
                iconCache.getTitleAndIcon(member, member.getMatchingLookupFlag());
            });
            MAIN_EXECUTOR.execute(() -> {
                Launcher launcher = mSplitScreenAppResolver.getLauncher();
                LauncherAccessibilityDelegate delegate = launcher == null
                        ? null : launcher.getAccessibilityDelegate();
                if (delegate == null || !Utilities.isWorkspaceEditAllowed(launcher)) {
                    InteractionJankMonitorWrapper.cancel(Cuj.CUJ_LAUNCHER_SAVE_APP_PAIR);
                    return;
                }
                BaseContainerInterface<?, ?> containerInterface =
                        OverviewComponentObserver.INSTANCE.get(
                                mContext.asContext()).getContainerInterface(gtv.getDisplayId());
                if (containerInterface != null) {
                    RecentsViewContainer container = containerInterface.getCreatedContainer();
                    if (container instanceof RecentsWindowManager recentsWindowManager) {
                        recentsWindowManager.getStateManager().moveToRestState();
                    }
                }
                delegate.addToWorkspace(newAppPair, true, (success) -> {
                    if (success) {
                        InteractionJankMonitorWrapper.end(Cuj.CUJ_LAUNCHER_SAVE_APP_PAIR);
                    } else {
                        InteractionJankMonitorWrapper.cancel(Cuj.CUJ_LAUNCHER_SAVE_APP_PAIR);
                    }
                });
                mStatsLogManager.logger().withItemInfo(newAppPair)
                        .log(StatsLogManager.LauncherEvent.LAUNCHER_APP_PAIR_SAVE);
            });
        });
    }

    /**
     * Launches an app pair by searching the RecentsModel for running instances of each app, and
     * staging either those running instances or launching the apps as new Intents.
     *
     * @param cuj Should be an integer from {@link Cuj} or -1 if no CUJ needs to be logged for jank
     *            monitoring
     * @param callback Called after the app pair launch finishes animating, or null if no method is
     *                 to be called
     */
    public void launchAppPair(AppPairIcon appPairIcon, int cuj,
            @Nullable Consumer<Boolean> callback) {
        AppPairInfo info = appPairIcon.getInfo();
        if (info.getAppContents().size() > 2) {
            if (!ItemClickHandler.canLaunchAppPair(info, appPairIcon.getContext())) {
                if (callback != null) callback.accept(false);
                return;
            }
            launchGroup(info, callback);
            return;
        }
        final WorkspaceItemInfo app1 = appPairIcon.getInfo().getFirstApp();
        final WorkspaceItemInfo app2 = appPairIcon.getInfo().getSecondApp();
        final ResolvedTargetInfo resolvedTargetInfo1 = app1.getResolvedTargetInfo();
        final ResolvedTargetInfo resolvedTargetInfo2 = app2.getResolvedTargetInfo();
        mSplitSelectStateController.setLaunchingCuj(appPairIcon, cuj);

        mSplitSelectStateController.findLastActiveTasksAndRunCallback(
                Arrays.asList(resolvedTargetInfo1, resolvedTargetInfo2),
                false /* findExactPairMatch */,
                foundTasks -> {
                    @Nullable Task foundTask1 = foundTasks[0];
                    Intent task1Intent;
                    int task1Id;
                    if (foundTask1 != null) {
                        task1Id = foundTask1.key.id;
                        task1Intent = null;
                    } else {
                        task1Id = INVALID_TASK_ID;
                        task1Intent = app1.intent;
                    }

                    mSplitSelectStateController.setInitialTaskSelect(task1Intent,
                            AppPairsController.convertRankToStagePosition(app1.rank),
                            app1,
                            LAUNCHER_APP_PAIR_LAUNCH,
                            task1Id);

                    @Nullable Task foundTask2 = foundTasks[1];
                    if (foundTask2 != null) {
                        mSplitSelectStateController.setSecondTask(foundTask2, app2);
                    } else {
                        mSplitSelectStateController.setSecondTask(
                                app2.intent, app2.user, app2);
                    }

                    mSplitSelectStateController.setLaunchingIconView(appPairIcon);

                    mSplitSelectStateController.launchSplitTasks(
                            AppPairsController.convertRankToSnapPosition(app1.rank), callback);
                }
        );
    }

    private void launchGroup(AppPairInfo info, @Nullable Consumer<Boolean> callback) {
        List<WorkspaceItemInfo> apps = info.getAppContents();
        int shape = convertRankToGroupShape(apps.get(0).rank);
        if (mContext == null || shape < 0
                || apps.size() != (shape == SplitGroupLaunch.FOUR ? 4 : 3)) {
            if (callback != null) callback.accept(false);
            return;
        }
        mSplitSelectStateController.findLastActiveTasksAndRunCallback(
                apps.stream().map(ItemInfo::getResolvedTargetInfo).toList(), false, tasks -> {
                    boolean sent = tasks.length == apps.size() && mContext != null
                            && ItemClickHandler.canLaunchAppPair(info, mContext.asContext())
                            && startGroup(info, shape, tasks);
                    // Shell's one-way group call has no transition completion callback.
                    if (callback != null) callback.accept(sent);
                });
    }

    private boolean startGroup(AppPairInfo info, int shape, Task[] tasks) {
        var context = mContext.asContext();
        HiddenApps hidden = HiddenApps.INSTANCE.get(context);
        List<SplitGroupLaunch.Member> members = new ArrayList<>();
        for (int i = 0; i < tasks.length; i++) {
            WorkspaceItemInfo app = info.getAppContents().get(i);
            if (app.intent == null || app.intent.getComponent() == null
                    || hidden.isHidden(app.getTargetPackage(), app.user)) return false;
            PendingIntent intent = PendingIntent.getActivityAsUser(context, 0, app.intent,
                    PendingIntent.FLAG_MUTABLE, null, app.user);
            if (intent == null) return false;
            members.add(new SplitGroupLaunch.Member(intent, null, app.user.getIdentifier(),
                    tasks[i] == null ? INVALID_TASK_ID : tasks[i].key.id));
        }
        var ids = LogUtils.getShellShareableInstanceId();
        if (!SystemUiProxy.INSTANCE.get(context).startMultiSplitGroup(
                new SplitGroupLaunch(shape, members), ids.first)) return false;
        mStatsLogManager.logger().withItemInfo(info).withInstanceId(ids.second)
                .log(LAUNCHER_APP_PAIR_LAUNCH);
        return true;
    }

    @VisibleForTesting
    public static int convertRankToGroupShape(int rank) {
        return switch (convertRankToSnapPosition(rank)) {
            case AppPairInfo.FIRST_HALF_SPLIT -> SplitGroupLaunch.FIRST_HALF_SPLIT;
            case AppPairInfo.SECOND_HALF_SPLIT -> SplitGroupLaunch.SECOND_HALF_SPLIT;
            case AppPairInfo.THREE_COLUMNS -> SplitGroupLaunch.THREE_COLUMNS;
            case AppPairInfo.FOUR -> SplitGroupLaunch.FOUR;
            default -> -1;
        };
    }

    /**
     * Launches an app pair but does not specify a callback
     */
    public void launchAppPair(AppPairIcon appPairIcon, int cuj) {
        launchAppPair(appPairIcon, cuj, null);
    }

    /**
     * Creates a new launchable WorkspaceItemInfo of itemType=ITEM_TYPE_APPLICATION by looking the
     * ComponentKey up in the AllAppsStore. If no app is found, attempts a lookup by package
     * instead. If that lookup fails, returns null.
     */
    @Nullable
    private WorkspaceItemInfo resolveAppPairWorkspaceInfo(
            @NonNull WorkspaceItemInfo recentTaskInfo) {
        // ComponentKey should never be null (see TaskView#getItemInfo)
        AppInfo appInfo = mSplitScreenAppResolver
                .resolveAppInfoByComponent(recentTaskInfo.getComponentKey());
        if (appInfo == null) {
            return null;
        }
        return appInfo.makeWorkspaceItem(mContext.asContext());
    }

    /**
     * Handles the complicated logic for how to animate an app pair entrance when already inside an
     * app or app pair.
     *
     * If the user tapped on an app pair while already in an app pair, there are 4 general cases:
     *   a) Clicked app pair A|B, but both apps are already running on screen.
     *   b) App A is already on-screen, but App B isn't.
     *   c) App B is on-screen, but App A isn't.
     *   d) Neither is on-screen.
     *
     * If the user tapped an app pair while a fullscreen or freeform app is visible on screen,
     * there are 4 cases:
     *   a) At least one of the apps in the app pair is in freeform windowing mode.
     *   b) The on-screen app is App A of the app pair.
     *   c) The on-screen app is App B of the app pair.
     *   d) It is neither.
     *
     * For each case, we call the appropriate animation and split launch type.
     */
    public void handleAppPairLaunchInApp(AppPairIcon launchingIconView,
            List<? extends ItemInfo> itemInfos) {
        if (itemInfos.size() > 2) {
            launchAppPair(launchingIconView, CUJ_LAUNCHER_LAUNCH_APP_PAIR_FROM_TASKBAR);
            return;
        }
        TaskbarActivityContext context = (TaskbarActivityContext) launchingIconView.getContext();
        List<ResolvedTargetInfo> resolvedTargetInfos = itemInfos.stream()
                        .map(itemInfo -> itemInfo.getResolvedTargetInfo())
                .toList();
        // Use TopTaskTracker to find the currently running app (or apps)
        TopTaskTracker topTaskTracker = getTopTaskTracker();

        // getRunningSplitTasksIds() will return a pair of ids if we are currently running a
        // split pair, or an empty array with zero length if we are running a single app.
        int[] runningSplitTasks = topTaskTracker.getRunningSplitTaskIds();
        if (runningSplitTasks != null && runningSplitTasks.length == 2) {
            // Tapped an app pair while in an app pair
            int runningTaskId1 = runningSplitTasks[0];
            int runningTaskId2 = runningSplitTasks[1];

            mSplitSelectStateController.findLastActiveTasksAndRunCallback(
                    resolvedTargetInfos,
                    false /* findExactPairMatch */,
                    foundTasks -> {
                        // If our clicked app pair has already-running Tasks, we grab the
                        // taskIds here so we can see if those ids are already on-screen now
                        List<Integer> lastActiveTasksOfAppPair =
                                Arrays.stream(foundTasks).map((Task task) -> {
                                    if (task != null) {
                                        return task.getKey().getId();
                                    } else {
                                        return INVALID_TASK_ID;
                                    }
                                }).toList();

                        if (lastActiveTasksOfAppPair.contains(runningTaskId1)
                                && lastActiveTasksOfAppPair.contains(runningTaskId2)) {
                            // App A and App B are already on-screen, so do nothing.
                        } else if (!lastActiveTasksOfAppPair.contains(runningTaskId1)
                                && !lastActiveTasksOfAppPair.contains(runningTaskId2)) {
                            // Neither A nor B are on screen, so just launch a new app pair
                            // normally.
                            launchAppPair(launchingIconView,
                                    CUJ_LAUNCHER_LAUNCH_APP_PAIR_FROM_TASKBAR);
                        } else {
                            // Exactly one app (A or B) is on-screen, so we have to launch the other
                            // on the appropriate side.
                            ItemInfo app1 = itemInfos.get(0);
                            ItemInfo app2 = itemInfos.get(1);
                            int task1 = lastActiveTasksOfAppPair.get(0);
                            int task2 = lastActiveTasksOfAppPair.get(1);

                            // If task1 is one of the running on-screen tasks, we launch app2.
                            // If not, task2 must be the running task, and we launch app1.
                            ItemInfo appToLaunch =
                                    task1 == runningTaskId1 || task1 == runningTaskId2
                                            ? app2
                                            : app1;
                            // If the on-screen task is on the bottom/right position, we launch to
                            // the top/left. If not, we launch to the bottom/right.
                            @StagePosition int sideToLaunch =
                                    task1 == runningTaskId2 || task2 == runningTaskId2
                                            ? STAGE_POSITION_TOP_OR_LEFT
                                            : STAGE_POSITION_BOTTOM_OR_RIGHT;

                            launchToSide(context, launchingIconView.getInfo(), appToLaunch,
                                    sideToLaunch);
                        }
                    }
            );
        } else {
            // Tapped an app pair while in a single app
            final TopTaskTracker.CachedTaskInfo runningTask = topTaskTracker
                    .getCachedTopTask(false /* filterOnlyVisibleRecents */, context.getDisplayId());

            mSplitSelectStateController.findLastActiveTasksAndRunCallback(
                    resolvedTargetInfos,
                    false /* findExactPairMatch */,
                    foundTasks -> {
                        Task foundTask1 = foundTasks[0];
                        Task foundTask2 = foundTasks[1];

                        if (DesktopModeStatus.canEnterDesktopMode(context) && (isFreeformTask(
                                foundTask1) || isFreeformTask(foundTask2))) {
                            launchAppPair(launchingIconView,
                                    CUJ_LAUNCHER_LAUNCH_APP_PAIR_FROM_TASKBAR);
                            return;
                        }

                        boolean task1IsOnScreen;
                        boolean task2IsOnScreen;
                        if (com.android.wm.shell.Flags.enableShellTopTaskTracking()) {
                            task1IsOnScreen = foundTask1 != null
                                    && runningTask.topGroupedTaskContainsTask(
                                    foundTask1.getKey().getId());
                            task2IsOnScreen = foundTask2 != null
                                    && runningTask.topGroupedTaskContainsTask(
                                    foundTask2.getKey().getId());
                        } else {
                            task1IsOnScreen = foundTask1 != null && foundTask1.getKey().getId()
                                    == runningTask.getTaskId();
                            task2IsOnScreen = foundTask2 != null && foundTask2.getKey().getId()
                                    == runningTask.getTaskId();
                        }

                        if (!task1IsOnScreen && !task2IsOnScreen) {
                            // Neither App A nor App B are on-screen, launch the app pair normally.
                            launchAppPair(launchingIconView,
                                    CUJ_LAUNCHER_LAUNCH_APP_PAIR_FROM_TASKBAR);
                        } else {
                            // Either A or B is on-screen, so launch the other on the appropriate
                            // side.
                            ItemInfo app1 = itemInfos.get(0);
                            ItemInfo app2 = itemInfos.get(1);
                            // If task1 is the running on-screen task, we launch app2 on the
                            // bottom/right. If task2 is on-screen, launch app1 on the top/left.
                            ItemInfo appToLaunch = task1IsOnScreen ? app2 : app1;
                            @StagePosition int sideToLaunch = task1IsOnScreen
                                    ? STAGE_POSITION_BOTTOM_OR_RIGHT
                                    : STAGE_POSITION_TOP_OR_LEFT;

                            launchToSide(context, launchingIconView.getInfo(), appToLaunch,
                                    sideToLaunch);
                        }
                }
            );
        }
    }

    /**
     * Executes a split launch by launching an app to the side of an existing app.
     * @param context The TaskbarActivityContext that we are launching the app pair from.
     * @param launchingItemInfo The itemInfo of the icon that was tapped.
     * @param app The app that will launch to the side of the existing running app (not necessarily
     *  the same as the previous parameter; e.g. we tap an app pair but launch an app).
     * @param side A @StagePosition, either STAGE_POSITION_TOP_OR_LEFT or
     *  STAGE_POSITION_BOTTOM_OR_RIGHT.
     */
    @VisibleForTesting
    public void launchToSide(
            TaskbarActivityContext context,
            ItemInfo launchingItemInfo,
            ItemInfo app,
            @StagePosition int side
    ) {
        LauncherApps launcherApps = context.getSystemService(LauncherApps.class);

        // Set up to log app pair launch event
        Pair<com.android.internal.logging.InstanceId, InstanceId> instanceIds =
                LogUtils.getShellShareableInstanceId();
        context.getStatsLogManager()
                .logger()
                .withItemInfo(launchingItemInfo)
                .withInstanceId(instanceIds.second)
                .log(LAUNCHER_APP_PAIR_LAUNCH);

        SystemUiProxy.INSTANCE.get(context)
                .startIntent(
                        launcherApps.getMainActivityLaunchIntent(
                                app.getIntent().getComponent(),
                                null,
                                app.user
                        ),
                        app.user.getIdentifier(),
                        new Intent(),
                        side,
                        null,
                        instanceIds.first
                );
    }

    /**
     * App pair members have a "rank" attribute that contains information about the split position
     * and ratio. We implement this by splitting the int in half (e.g. 16 bits each), then use one
     * half to store splitPosition (left vs right) and the other half to store snapPosition
     * (30-70 split vs 50-50 split)
     */
    @VisibleForTesting
    public int encodeRank(int splitPosition, int snapPosition) {
        return (splitPosition << BITMASK_SIZE) + snapPosition;
    }

    /**
     * Returns the desired stage position for the app pair to be launched in (decoded from the
     * "rank" integer).
     */
    public static int convertRankToStagePosition(int rank) {
        return rank >> BITMASK_SIZE;
    }

    /**
     * Returns the desired split ratio for the app pair to be launched in (decoded from the "rank"
     * integer).
     */
    public static int convertRankToSnapPosition(int rank) {
        return rank & BITMASK_FOR_SNAP_POSITION;
    }

    /**
     * Gets the TopTaskTracker, which is a cached record of the top running Task.
     */
    @VisibleForTesting
    public TopTaskTracker getTopTaskTracker() {
        return TopTaskTracker.INSTANCE.get(mContext.asContext());
    }
}
