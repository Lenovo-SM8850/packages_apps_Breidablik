/*
 * Copyright (C) 2008 The Android Open Source Project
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

package com.android.launcher3;

import static com.android.launcher3.AbstractFloatingView.TYPE_ACTION_POPUP;
import static com.android.launcher3.AbstractFloatingView.TYPE_FOLDER;
import static com.android.launcher3.AbstractFloatingView.TYPE_FREE_ICON_TRANSFORM;
import static com.android.launcher3.AbstractFloatingView.TYPE_OPTIONS_POPUP;
import static com.android.launcher3.AbstractFloatingView.TYPE_WIDGET_RESIZE_FRAME;
import static com.android.launcher3.BubbleTextView.DISPLAY_FOLDER;
import static com.android.launcher3.Flags.enableCursorDrivenWorkflows;
import static com.android.launcher3.Flags.enableFileSystemFoldersAsDropTargets;
import static com.android.launcher3.Flags.enableSystemDragToOtherApps;
import static com.android.launcher3.Flags.enableTaskbarDragAndDrop;
import static com.android.launcher3.LauncherAnimUtils.SPRING_LOADED_EXIT_DELAY;
import static com.android.launcher3.LauncherSettings.Favorites.CONTAINER_ALL_APPS_PREDICTION;
import static com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP;
import static com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT;
import static com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT_PREDICTION;
import static com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPWIDGET;
import static com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_FILE_SYSTEM_FILE;
import static com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_FILE_SYSTEM_FOLDER;
import static com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_SYSTEM_DRAG;
import static com.android.launcher3.LauncherState.ALL_APPS;
import static com.android.launcher3.LauncherState.DESKTOP_DRAG_MODE;
import static com.android.launcher3.LauncherState.EDIT_MODE;
import static com.android.launcher3.LauncherState.FLAG_MULTI_PAGE;
import static com.android.launcher3.LauncherState.FLAG_WORKSPACE_ICONS_BEING_DRAGGED;
import static com.android.launcher3.LauncherState.FLAG_WORKSPACE_ICONS_CAN_BE_DRAGGED;
import static com.android.launcher3.LauncherState.FLAG_WORKSPACE_INACCESSIBLE;
import static com.android.launcher3.LauncherState.HINT_STATE;
import static com.android.launcher3.LauncherState.NORMAL;
import static com.android.launcher3.LauncherState.SPRING_LOADED;
import static com.android.launcher3.MotionEventsUtils.isTrackpadMultiFingerSwipe;
import static com.android.launcher3.Utilities.firstPagePinnedItemEnabled;
import static com.android.launcher3.anim.AnimatorListeners.forSuccessCallback;
import static com.android.launcher3.config.FeatureFlags.FOLDABLE_SINGLE_PAGE;
import static com.android.launcher3.logging.StatsLogManager.LAUNCHER_STATE_HOME;
import static com.android.launcher3.logging.StatsLogManager.LauncherEvent.LAUNCHER_SWIPELEFT;
import static com.android.launcher3.logging.StatsLogManager.LauncherEvent.LAUNCHER_SWIPERIGHT;
import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.Executors.MODEL_EXECUTOR;

import static java.util.Objects.requireNonNull;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.LayoutTransition;
import android.animation.ValueAnimator;
import android.animation.ValueAnimator.AnimatorUpdateListener;
import android.annotation.SuppressLint;
import android.app.WallpaperManager;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Point;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcelable;
import android.util.ArraySet;
import android.util.AttributeSet;
import android.util.Log;
import android.util.SparseArray;
import android.view.DragAndDropPermissions;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.view.ViewCompat;

import com.android.app.animation.Interpolators;
import com.android.launcher3.accessibility.AccessibleDragListenerAdapter;
import com.android.launcher3.accessibility.WorkspaceAccessibilityHelper;
import com.android.launcher3.allapps.folders.DrawerFolderCopy;
import com.android.launcher3.anim.PendingAnimation;
import com.android.launcher3.apppairs.AppPairIcon;
import com.android.launcher3.automation.AutomationRepository;
import com.android.launcher3.celllayout.CellInfo;
import com.android.launcher3.celllayout.CellLayoutLayoutParams;
import com.android.launcher3.celllayout.CellPosMapper;
import com.android.launcher3.celllayout.CellPosMapper.CellPos;
import com.android.launcher3.celllayout.PageCompactor;
import com.android.launcher3.config.FeatureFlags;
import com.android.launcher3.dragndrop.BaseItemDragListener;
import com.android.launcher3.dragndrop.DragController;
import com.android.launcher3.dragndrop.DragLayer;
import com.android.launcher3.dragndrop.DragOptions;
import com.android.launcher3.dragndrop.DragView;
import com.android.launcher3.dragndrop.DraggableView;
import com.android.launcher3.dragndrop.LauncherDragController;
import com.android.launcher3.dragndrop.SpringLoadedDragController;
import com.android.launcher3.dragndrop.SystemDragItemInfo;
import com.android.launcher3.dragndrop.SystemDragParams;
import com.android.launcher3.folder.Folder;
import com.android.launcher3.folder.FolderIcon;
import com.android.launcher3.folder.FolderPreviewLayout;
import com.android.launcher3.folder.LinkedFolderActions;
import com.android.launcher3.folder.PreviewBackground;
import com.android.launcher3.graphics.DragPreviewProvider;
import com.android.launcher3.homeedit.HomeEditController;
import com.android.launcher3.homescreenfiles.HomeScreenFile;
import com.android.launcher3.homescreenfiles.HomeScreenFilesProvider;
import com.android.launcher3.homescreenfiles.HomeScreenFilesUpdate;
import com.android.launcher3.homescreenfiles.HomeScreenFilesUtils;
import com.android.launcher3.homescreenfiles.HomeScreenFilesUtilsKt;
import com.android.launcher3.icons.FastBitmapDrawable;
import com.android.launcher3.logger.LauncherAtom;
import com.android.launcher3.logging.InstanceId;
import com.android.launcher3.logging.StatsLogManager;
import com.android.launcher3.logging.StatsLogManager.LauncherEvent;
import com.android.launcher3.model.HomeIconSpan;
import com.android.launcher3.model.HomePages;
import com.android.launcher3.model.ModelWriter;
import com.android.launcher3.model.data.AppPairInfo;
import com.android.launcher3.model.data.DrawerFolderInfo;
import com.android.launcher3.model.data.FolderInfo;
import com.android.launcher3.model.data.ItemInfo;
import com.android.launcher3.model.data.ItemInfoWithIcon;
import com.android.launcher3.model.data.LauncherAppWidgetInfo;
import com.android.launcher3.model.data.WorkspaceItemCoordinates;
import com.android.launcher3.model.data.WorkspaceItemInfo;
import com.android.launcher3.pageindicators.PageIndicator;
import com.android.launcher3.smartspacer.LauncherSmartspacer;
import com.android.launcher3.pageindicators.PageIndicatorDotsWithArrows;
import com.android.launcher3.popup.Poppable;
import com.android.launcher3.popup.Popup;
import com.android.launcher3.statemanager.StateManager;
import com.android.launcher3.statemanager.StateManager.StateHandler;
import com.android.launcher3.statemanager.StateManager.StateListener;
import com.android.launcher3.states.StateAnimationConfig;
import com.android.launcher3.testing.shared.ResourceUtils;
import com.android.launcher3.touch.OverScroll;
import com.android.launcher3.touch.WorkspaceTouchListener;
import com.android.launcher3.util.CellAndSpan;
import com.android.launcher3.util.GestureActions;
import com.android.launcher3.util.EdgeEffectCompat;
import com.android.launcher3.util.Executors;
import com.android.launcher3.util.GridOccupancy;
import com.android.launcher3.util.IntArray;
import com.android.launcher3.util.IntSet;
import com.android.launcher3.util.IntSparseArrayMap;
import com.android.launcher3.util.LauncherBindableItemsContainer;
import com.android.launcher3.util.MSDLPlayerWrapper;
import com.android.launcher3.util.ObjectWrapper;
import com.android.launcher3.util.OverlayEdgeEffect;
import com.android.launcher3.util.RunnableList;
import com.android.launcher3.util.Thunk;
import com.android.launcher3.util.TranslateEdgeEffect;
import com.android.launcher3.util.ViewEx;
import com.android.launcher3.util.WallpaperOffsetInterpolator;
import com.android.launcher3.views.Snackbar;
import com.android.launcher3.widget.LauncherAppWidgetHostView;
import com.android.launcher3.widget.NavigableAppWidgetHostView;
import com.android.launcher3.widget.WidgetStackView;
import com.android.launcher3.widget.PendingAddShortcutInfo;
import com.android.launcher3.widget.PendingAddWidgetInfo;
import com.android.launcher3.widget.util.WidgetSizeHandler;
import com.android.systemui.plugins.shared.LauncherOverlayManager.LauncherOverlayCallbacks;
import com.android.systemui.plugins.shared.LauncherOverlayManager.LauncherOverlayTouchProxy;

import com.google.android.msdl.data.model.MSDLToken;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The workspace is a wide area with a wallpaper and a finite number of pages.
 * Each page contains a number of icons, folders or widgets the user can
 * interact with. A workspace is meant to be used with a fixed width only.
 *
 * @param <T> Class that extends View and PageIndicator
 */
public class Workspace<T extends View & PageIndicator> extends PagedView<T>
        implements DropTarget, DragSource, View.OnTouchListener, CellLayoutContainer,
        DragController.DragListener, Insettable, StateHandler<LauncherState>,
        WorkspaceLayoutManager, LauncherBindableItemsContainer, LauncherOverlayCallbacks {

    /**
     * The value that {@link #mTransitionProgress} must be greater than for
     * {@link #transitionStateShouldAllowDrop()} to return true.
     */
    private static final float ALLOW_DROP_TRANSITION_PROGRESS = 0.25f;

    /**
     * The value that {@link #mTransitionProgress} must be greater than for
     * {@link #isFinishedSwitchingState()} ()} to return true.
     */
    private static final float FINISHED_SWITCHING_STATE_TRANSITION_PROGRESS = 0.5f;

    private static final float SIGNIFICANT_MOVE_SCREEN_WIDTH_PERCENTAGE = 0.15f;

    private static final boolean ENFORCE_DRAG_EVENT_ORDER = false;

    private static final int ADJACENT_SCREEN_DROP_DURATION = 300;

    private final int mAllAppsIconSize;

    private LayoutTransition mLayoutTransition;
    private boolean mPageSortPending;
    private final Runnable mSortPagesRunnable = this::sortPendingPages;
    @Thunk
    final WallpaperManager mWallpaperManager;

    protected ShortcutAndWidgetContainer mDragSourceInternal;

    @VisibleForTesting(otherwise = VisibleForTesting.PRIVATE)
    @Thunk
    public final IntSparseArrayMap<CellLayout> mWorkspaceScreens = new IntSparseArrayMap<>();

    @Thunk
    final IntArray mScreenOrder = new IntArray();

    @Thunk
    boolean mDeferRemoveExtraEmptyScreen = false;

    private static final int COMPACT_RETRY_DELAY_MS = 300;

    /** Home pages which may have a new gap, until the launcher is idle. */
    private final ArraySet<CellLayout> mPagesToCompact = new ArraySet<>();
    private final Runnable mCompactPagesRunnable = this::compactPagesAfterModel;
    private final OnHierarchyChangeListener mPageContentListener = new OnHierarchyChangeListener() {
        @Override
        public void onChildViewAdded(View parent, View child) {
            compactPageWhenIdle((CellLayout) parent.getParent());
        }

        @Override
        public void onChildViewRemoved(View parent, View child) {
            compactPageWhenIdle((CellLayout) parent.getParent());
        }
    };

    /**
     * CellInfo for the cell that is currently being dragged
     */
    protected CellInfo mDragInfo;

    /**
     * Target drop area calculated during last acceptDrop call.
     */
    @Thunk
    int[] mTargetCell = new int[2];
    private int mDragOverX = -1;
    private int mDragOverY = -1;

    /**
     * The CellLayout that is currently being dragged over
     */
    @Thunk
    CellLayout mDragTargetLayout = null;
    /**
     * The CellLayout that we will show as highlighted
     */
    private CellLayout mDragOverlappingLayout = null;

    /**
     * The CellLayout which will be dropped to
     */
    private CellLayout mDropToLayout = null;

    @Thunk
    final Launcher mLauncher;
    final LauncherUiState mLauncherUiState;
    @Thunk
    DragController mDragController;

    protected final int[] mTempXY = new int[2];
    private final float[] mTempFXY = new float[2];
    private final Rect mTempRect = new Rect();
    @Thunk
    float[] mDragViewVisualCenter = new float[2];

    private SpringLoadedDragController mSpringLoadedDragController;

    private boolean mIsSwitchingState = false;

    boolean mChildrenLayersEnabled = true;

    private boolean mStripScreensOnPageStopMoving = false;

    private @Nullable Runnable mOnPagesSettled;

    public boolean mHasOnLayoutBeenCalled = false;

    private boolean mWorkspaceFadeInAdjacentScreens;

    final WallpaperOffsetInterpolator mWallpaperOffset;
    private boolean mUnlockWallpaperFromDefaultPageOnLayout;

    public static final int REORDER_TIMEOUT = 650;
    protected final Alarm mReorderAlarm = new Alarm();
    private PreviewBackground mFolderAddBg;
    private PreviewBackground mFolderCreateBg;
    /** The underlying view that we are dragging something over. */
    private View mDragOverView = null;
    private View mFirstPagePinnedItem;
    private FolderIcon mDragOverFolderIcon = null;
    private boolean mCreateUserFolderOnDrop = false;
    private boolean mAddToExistingFolderOnDrop = false;

    private boolean mIsDownOverHorizontalScrollContent;

    /** A home without stacks never has another state. */
    private static final int STACK_TOUCH_NONE = 0;
    /** The first finger is on a stack, which can still take the gesture. */
    private static final int STACK_TOUCH_WAITING = 1;
    /** A stack has taken the gesture. It goes to nobody else, also if the stack has left it. */
    private static final int STACK_TOUCH_OWNED = 2;
    private int mStackTouch = STACK_TOUCH_NONE;
    @Nullable private WidgetStackView mStackUnderFinger;
    private long mDownEventTime;

    final static float START_DAMPING_TOUCH_SLOP_ANGLE = (float) Math.PI / 6;
    final static float MAX_SWIPE_ANGLE = (float) Math.PI / 3;
    final static float TOUCH_SLOP_DAMPING_FACTOR = 4;

    // Relating to the animation of items being dropped externally
    public static final int ANIMATE_INTO_POSITION_AND_DISAPPEAR = 0;
    public static final int ANIMATE_INTO_POSITION_AND_REMAIN = 1;
    public static final int ANIMATE_INTO_POSITION_AND_RESIZE = 2;
    public static final int COMPLETE_TWO_STAGE_WIDGET_DROP_ANIMATION = 3;
    public static final int CANCEL_TWO_STAGE_WIDGET_DROP_ANIMATION = 4;

    // Related to dragging, folder creation and reordering
    private static final int DRAG_MODE_NONE = 0;
    private static final int DRAG_MODE_CREATE_FOLDER = 1;
    private static final int DRAG_MODE_ADD_TO_FOLDER = 2;
    private static final int DRAG_MODE_REORDER = 3;
    protected int mDragMode = DRAG_MODE_NONE;
    @Thunk
    int mLastReorderX = -1;
    @Thunk
    int mLastReorderY = -1;

    private SparseArray<Parcelable> mSavedStates;
    private final IntArray mRestoredPages = new IntArray();

    private float mCurrentScale;
    private float mTransitionProgress;

    // State related to Launcher Overlay
    private OverlayEdgeEffect mOverlayEdgeEffect;
    private boolean mHomeEditOverlayBlocked;
    private final float[] mTempShift = new float[1];
    private int mHomeEditOverScroll;
    private boolean mIsDownOnSidePage;
    private int mSidePageScrollOnDown;
    private long mHeldEventTime = -1;
    private boolean mLoopPages;
    private final LauncherPrefChangeListener mLoopListener =
            key -> mLoopPages = LauncherPrefs.LOOP_PAGES.get(getContext());
    private WorkspaceLoopScroller mLoop;
    private View mLoopPage;
    private int mLoopTranslation;
    private int mLoopSnapOffset;
    private boolean mOverlayShown = false;
    private float mOverlayProgress; // 1 -> overlay completely visible, 0 -> home visible
    private final List<LauncherOverlayCallbacks> mOverlayCallbacks = new ArrayList<>();

    private boolean mForceDrawAdjacentPages = false;

    // Handles workspace state transitions
    private final WorkspaceStateTransitionAnimation mStateTransitionAnimation;

    private final StatsLogManager mStatsLogManager;

    private final MSDLPlayerWrapper mMSDLPlayerWrapper;
    private GestureDetector mGestureListener;

    /**
     * State tracking accessibility focus for items being moved.
     * @param movedItemCell the item being moved
     * @param deferAccessibilityFocus defers focus to the layout transition end
     * if a screen is removed.
     */
    private record MoveItemA11yState(View movedItemCell, boolean deferAccessibilityFocus) {}

    private MoveItemA11yState mMoveItemA11yState = new MoveItemA11yState(
        /* movedItemCell= */ null,
        /* deferAccessibilityFocus= */ false);

    @VisibleForTesting
    public void setMoveItemA11yState(View movedItemCell, boolean deferAccessibilityFocus) {
        mMoveItemA11yState = new MoveItemA11yState(movedItemCell, deferAccessibilityFocus);
    }

    private final StateManager.StateListener<LauncherState> mAccessibilityDropListener =
            new StateListener<>() {
                @Override
                public void onStateTransitionComplete(LauncherState finalState) {
                    if (finalState == NORMAL) {
                        if (!mMoveItemA11yState.deferAccessibilityFocus()
                                && mMoveItemA11yState.movedItemCell() != null) {
                            requestA11yFocusOnMovedItem();
                            Utilities.debugLog(TAG, "Requested talkback focus after anim ends");
                        }
                    }
                }
            };

    @VisibleForTesting
    public StateManager.StateListener<LauncherState> getAccessibilityDropListener() {
        return mAccessibilityDropListener;
    }

    private final LayoutTransition.TransitionListener mTransitionListener =
            new LayoutTransition.TransitionListener() {
                @Override
                public void startTransition(LayoutTransition transition, ViewGroup container,
                        View view, int transitionType) {
                }

                @Override
                public void endTransition(LayoutTransition transition, ViewGroup container,
                        View view, int transitionType) {
                    if (!transition.isRunning()) {
                        onLayoutTransitionEnd();
                    }
                }
            };

    @Nullable
    private DragController.DragListener mAccessibilityDragListener;

    /**
     * Used to inflate the Workspace from XML.
     *
     * @param context The application's context.
     * @param attrs   The attributes set containing the Workspace's customization values.
     */
    public Workspace(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    /**
     * Used to inflate the Workspace from XML.
     *
     * @param context  The application's context.
     * @param attrs    The attributes set containing the Workspace's customization values.
     * @param defStyle Unused.
     */
    public Workspace(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        mLauncher = Launcher.getLauncher(context);
        mLauncherUiState = mLauncher.getLauncherUiState();
        mStateTransitionAnimation = new WorkspaceStateTransitionAnimation(mLauncher, this);
        mWallpaperManager = WallpaperManager.getInstance(context);
        mAllAppsIconSize = mLauncher.getDeviceProfile().getAllAppsProfile().getIconSizePx();
        mWallpaperOffset = new WallpaperOffsetInterpolator(this);

        setHapticFeedbackEnabled(false);
        initWorkspace();
        mLoopPages = LauncherPrefs.LOOP_PAGES.get(context);
        LauncherPrefs.get(context).addListener(mLoopListener, LauncherPrefs.LOOP_PAGES);

        // Disable multitouch across the workspace/all apps/customize tray
        setMotionEventSplittingEnabled(true);
        setOnTouchListener(new WorkspaceTouchListener(mLauncher, this));
        mStatsLogManager = StatsLogManager.newInstance(context);
        mMSDLPlayerWrapper = MSDLPlayerWrapper.INSTANCE.get(context);
        mGestureListener = new GestureDetector(context,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDoubleTap(MotionEvent event) {
                        return GestureActions.sleepOnDoubleTap(getContext());
                    }
                });
    }

    /** Forwards workspace touches to the detector that turns the screen off on a double tap. */
    public boolean checkDoubleTap(MotionEvent ev) {
        return !mLauncher.getWorkspaceSelection().isActive() && mGestureListener.onTouchEvent(ev);
    }

    @Override
    public void initParentViews(View parent) {
        super.initParentViews(parent);
        if (mPageIndicator instanceof PageIndicatorDotsWithArrows) {
            ((PageIndicatorDotsWithArrows) mPageIndicator).setOnNextArrowClickedListener(v ->
                    snapToPage(getIndicatorPage() < 0 ? 0 : getCurrentPage() + 1)
            );
            ((PageIndicatorDotsWithArrows) mPageIndicator).setOnPrevArrowClickedListener(v -> {
                if (getCurrentPage() == 0 && mLauncher.getHomeEditController().getHasSidePage()) {
                    snapToSidePage();
                } else {
                    snapToPage(getCurrentPage() - 1);
                }
            });
        }
    }

    @Override
    public void setInsets(Rect insets) {
        DeviceProfile grid = mLauncher.getDeviceProfile();

        mWorkspaceFadeInAdjacentScreens = grid.shouldFadeAdjacentWorkspaceScreens();

        Rect padding = grid.getWorkspaceProfile().getWorkspacePadding();
        setPadding(padding.left, padding.top, padding.right, padding.bottom);
        mInsets.set(insets);

        if (mWorkspaceFadeInAdjacentScreens) {
            // In landscape mode the page spacing is set to the default.
            setPageSpacing(grid.getWorkspaceProfile().getEdgeMarginPx());
        } else {
            // In portrait, we want the pages spaced such that there is no
            // overhang of the previous / next page into the current page viewport.
            // We assume symmetrical padding in portrait mode.
            int maxInsets = Math.max(insets.left, insets.right);
            int maxPadding = Math.max(
                    grid.getWorkspaceProfile().getEdgeMarginPx(), padding.left + 1
            );
            setPageSpacing(Math.max(maxInsets, maxPadding));
        }

        updateCellLayoutMeasures();
        updateWorkspaceWidgetsSizes();
        setPageIndicatorInset();
    }

    private void setPageIndicatorInset() {
        DeviceProfile grid = mLauncher.getDeviceProfile();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mPageIndicator.getLayoutParams();
        // Set insets for page indicator
        lp.topMargin = lp.leftMargin = lp.rightMargin = 0;
        lp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
        lp.bottomMargin = grid.getHotseatProfile().getBarSizePx();
        mPageIndicator.setLayoutParams(lp);
    }

    private void updateCellLayoutMeasures() {
        Rect padding = mLauncher.getDeviceProfile().getWorkspaceProfile().getCellLayoutPaddingPx();
        mWorkspaceScreens.forEach(cellLayout -> {
            cellLayout.setPadding(padding.left, padding.top, padding.right, padding.bottom);
            cellLayout.setSpaceBetweenCellLayoutsPx(getPageSpacing() / 4);
        });
    }

    private void updateWorkspaceWidgetsSizes() {
        int numberOfScreens = mScreenOrder.size();
        for (int i = 0; i < numberOfScreens; i++) {
            ShortcutAndWidgetContainer shortcutAndWidgetContainer =
                    mWorkspaceScreens.get(mScreenOrder.get(i)).getShortcutsAndWidgets();
            int shortcutsAndWidgetCount = shortcutAndWidgetContainer.getChildCount();
            for (int j = 0; j < shortcutsAndWidgetCount; j++) {
                View view = shortcutAndWidgetContainer.getChildAt(j);
                if (view instanceof LauncherAppWidgetHostView widgetView
                        && view.getTag() instanceof LauncherAppWidgetInfo info) {
                    WidgetSizeHandler.updateSizeRanges(widgetView, info.spanX, info.spanY);
                }
            }
        }
    }

    /**
     * Estimates the size of an item using spans: hSpan, vSpan.
     *
     * @return MAX_VALUE for each dimension if unsuccessful.
     */
    public int[] estimateItemSize(ItemInfo itemInfo) {
        int[] size = new int[2];
        if (getChildCount() > 0) {
            // Use the first page to estimate the child position
            CellLayout cl = (CellLayout) getChildAt(0);
            boolean isWidget = itemInfo.itemType == LauncherSettings.Favorites.ITEM_TYPE_APPWIDGET;

            Rect r = estimateItemPosition(cl, 0, 0, itemInfo.spanX, itemInfo.spanY);

            float scale = 1;
            if (isWidget) {
                DeviceProfile profile = mLauncher.getDeviceProfile();
                final PointF appWidgetScale = profile.getAppWidgetScale(null);
                scale = Utilities.shrinkRect(r, appWidgetScale.x, appWidgetScale.y);
            }
            size[0] = r.width();
            size[1] = r.height();

            if (isWidget) {
                size[0] /= scale;
                size[1] /= scale;
            }
            return size;
        } else {
            size[0] = Integer.MAX_VALUE;
            size[1] = Integer.MAX_VALUE;
            return size;
        }
    }

    public float getWallpaperOffsetForCenterPage() {
        return getWallpaperOffsetForPage(getPageNearestToCenterOfScreen());
    }

    private float getWallpaperOffsetForPage(int page) {
        int pageScroll = getScrollForPage(page);
        return mWallpaperOffset.wallpaperOffsetForScroll(pageScroll);
    }

    /**
     * Returns the number of pages used for the wallpaper parallax.
     */
    public int getNumPagesForWallpaperParallax() {
        return mWallpaperOffset.getNumPagesForWallpaperParallax();
    }

    public Rect estimateItemPosition(CellLayout cl, int hCell, int vCell, int hSpan, int vSpan) {
        Rect r = new Rect();
        cl.cellToRect(hCell, vCell, hSpan, vSpan, r);
        return r;
    }

    @Override
    public void onDragStart(DragObject dragObject, DragOptions options) {
        cancelLoop();
        if (ENFORCE_DRAG_EVENT_ORDER) {
            enforceDragParity("onDragStart", 0, 0);
        }

        if (mDragInfo != null && mDragInfo.cell != null) {
            CellLayout layout = (CellLayout) (mDragInfo.cell instanceof LauncherAppWidgetHostView
                    ? dragObject.dragView.getContentViewParent().getParent()
                    : mDragInfo.cell.getParent().getParent());
            if (mDragInfo.cell instanceof WidgetStackView stack) {
                stack.beginResize(mLauncher.getModel());
            }
            layout.markCellsAsUnoccupiedForView(mDragInfo.cell);
            // A move within the page removes no view, so note the page the item leaves.
            if (mDragInfo.container == CONTAINER_DESKTOP) {
                compactPageWhenIdle(layout);
            }
        }

        updateChildrenLayersEnabled();

        // Do not add a new page if it is a accessible drag which was not started by the workspace.
        // We do not support accessibility drag from other sources and instead provide a direct
        // action for move/add to homescreen.
        // When a accessible drag is started by the folder, we only allow rearranging withing the
        // folder.
        boolean addNewPage = !(options.isAccessibleDrag && dragObject.dragSource != this);
        if (addNewPage) {
            mDeferRemoveExtraEmptyScreen = false;
            addExtraEmptyScreenOnDrag(dragObject);

            if (dragObject.dragInfo.itemType == LauncherSettings.Favorites.ITEM_TYPE_APPWIDGET
                    && dragObject.dragSource != this) {
                // When dragging a widget from different source, move to a page which has
                // enough space to place this widget (after rearranging/resizing). We special case
                // widgets as they cannot be placed inside a folder.
                // Start at the current page and search right (on LTR) until finding a page with
                // enough space. Since an empty screen is the furthest right, a page must be found.
                int currentPage = getDestinationPage();
                for (int pageIndex = currentPage; pageIndex < getPageCount(); pageIndex++) {
                    CellLayout page = (CellLayout) getPageAt(pageIndex);
                    if (page.hasReorderSolution(dragObject.dragInfo)) {
                        setCurrentPage(pageIndex);
                        break;
                    }
                }
            }
        }

        if (mAccessibilityDragListener != null) {
            mAccessibilityDragListener.onDragStart(dragObject, options);
        }
        if (!mLauncher.isInState(EDIT_MODE)) {
            if (WorkspaceFreeMode.isEnabled(mLauncher)) {
                // Stay full-size (no spring-loaded grid), but leave All Apps / pickers
                // so the icon can be placed on the workspace.
                if (mLauncher.isInState(ALL_APPS) || dragObject.dragSource != this) {
                    mLauncher.getStateManager().goToState(NORMAL);
                }
            } else {
                mLauncher.getStateManager().goToState(
                        (enableCursorDrivenWorkflows() && options.isMouseDrag)
                                ? DESKTOP_DRAG_MODE : SPRING_LOADED);
            }
        }
        mStatsLogManager.logger().withItemInfo(dragObject.dragInfo)
                .withInstanceId(dragObject.logInstanceId)
                .log(LauncherEvent.LAUNCHER_ITEM_DRAG_STARTED);
    }

    private boolean isTwoPanelEnabled() {
        return !FOLDABLE_SINGLE_PAGE.get() && mLauncher.mDeviceProfile.getDeviceProperties().isTwoPanels();
    }

    public void deferRemoveExtraEmptyScreen() {
        mDeferRemoveExtraEmptyScreen = true;
    }

    @Override
    public void onDragEnd() {
        if (ENFORCE_DRAG_EVENT_ORDER) {
            enforceDragParity("onDragEnd", 0, 0);
        }

        updateChildrenLayersEnabled();

        runOnLauncherState(NORMAL, ()-> {
            if (!mDeferRemoveExtraEmptyScreen) {
                removeExtraEmptyScreen(true /* stripEmptyScreens */);
            }
        });

        if (mAccessibilityDragListener != null) {
            mAccessibilityDragListener.onDragEnd();
        }
        mDragInfo = null;
        mDragSourceInternal = null;
        sortPagesIfPending();
    }

    /**
     * Initializes various states for this workspace.
     */
    protected void initWorkspace() {
        mCurrentPage = 0;
        setClipToPadding(false);

        setupLayoutTransition();

        // Set the wallpaper dimensions when Launcher starts up
        setWallpaperDimension();
        LauncherPrefs.get(getContext()).addListener(this::onWorkspaceFreeModePrefChanged,
                LauncherPrefs.WORKSPACE_FREE_MODE);
    }

    private void onWorkspaceFreeModePrefChanged(String key) {
        if (!WorkspaceFreeMode.PREF_KEY.equals(key)) {
            return;
        }
        Executors.MODEL_EXECUTOR.execute(() -> {
            mLauncher.getModel().getModelDbController().switchActiveStore();
            Executors.MAIN_EXECUTOR.execute(() ->
                    mLauncher.getModel().forceReload("workspace_free_mode"));
        });
    }

    private void setupLayoutTransition() {
        // We want to show layout transitions when pages are deleted, to close the gap.
        mLayoutTransition = new LayoutTransition();

        mLayoutTransition.enableTransitionType(LayoutTransition.DISAPPEARING);
        mLayoutTransition.enableTransitionType(LayoutTransition.CHANGE_DISAPPEARING);
        // Change the interpolators such that the fade animation plays before the move animation.
        // This prevents empty adjacent pages to overlay during animation
        mLayoutTransition.setInterpolator(LayoutTransition.DISAPPEARING,
                Interpolators.clampToProgress(Interpolators.ACCELERATE_DECELERATE, 0, 0.5f));
        mLayoutTransition.setInterpolator(LayoutTransition.CHANGE_DISAPPEARING,
                Interpolators.clampToProgress(Interpolators.ACCELERATE_DECELERATE, 0.5f, 1));

        mLayoutTransition.disableTransitionType(LayoutTransition.APPEARING);
        mLayoutTransition.disableTransitionType(LayoutTransition.CHANGE_APPEARING);
        setLayoutTransition(mLayoutTransition);
    }

    /**
     * Called when the layout transition (e.g. screen removal) has finished animating.
     */
    @VisibleForTesting
    public void onLayoutTransitionEnd() {
        if (mMoveItemA11yState.deferAccessibilityFocus()
                && mMoveItemA11yState.movedItemCell() != null) {
            requestA11yFocusOnMovedItem();
            Utilities.debugLog(TAG, "Requested talkback focus after layout transition ends");
        }
        sortPagesIfPending();
    }

    private void requestA11yFocusOnMovedItem() {
        View toFocusCell = mMoveItemA11yState.movedItemCell();
        toFocusCell.performAccessibilityAction(
                AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
        mMoveItemA11yState = new MoveItemA11yState(
            /* movedItemCell= */ null,
            /* deferAccessibilityFocus= */ false);
    }

    void enableLayoutTransitions() {
        setLayoutTransition(mLayoutTransition);
    }

    void disableLayoutTransitions() {
        setLayoutTransition(null);
    }

    @Override
    public void onViewAdded(View child) {
        cancelLoop();
        if (!(child instanceof CellLayout)) {
            throw new IllegalArgumentException("A Workspace can only have CellLayout children.");
        }
        CellLayout cl = ((CellLayout) child);
        cl.setOnInterceptTouchListener(this);
        cl.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        super.onViewAdded(child);
    }

    @Override
    public void onViewRemoved(View child) {
        cancelLoop();
        // A replacement before layout can restore the old count with a different current page.
        mPageScrolls = null;
        super.onViewRemoved(child);
    }

    /**
     * Initializes and binds the first page
     */
    public void bindAndInitFirstWorkspaceScreen() {
        // Add the first page
        CellLayout firstPage = insertNewWorkspaceScreen(Workspace.FIRST_SCREEN_ID, getChildCount());
        if (!firstPagePinnedItemEnabled(getContext())) {
            mFirstPagePinnedItem = null;
            return;
        }

        if (mFirstPagePinnedItem == null) {
            int firstPagePinnedLayout = LauncherSmartspacer.isEnabled(getContext())
                    ? R.layout.search_container_smartspacer
                    : R.layout.search_container_workspace;
            mFirstPagePinnedItem = LayoutInflater.from(getContext())
                    .inflate(firstPagePinnedLayout, firstPage, false);
        }

        int cellHSpan = firstPage.getCountX();
        CellLayoutLayoutParams lp = new CellLayoutLayoutParams(0, 0, cellHSpan, 1);
        lp.canReorder = false;
        ViewParent parent = mFirstPagePinnedItem.getParent();
        if (parent instanceof ViewGroup) {
            ((ViewGroup) parent).removeView(mFirstPagePinnedItem);
        }
        if (!firstPage.addViewToCellLayout(
                mFirstPagePinnedItem, 0, R.id.search_container_workspace, lp, true)) {
            Log.e(TAG, "Failed to add to item at (0, 0) to CellLayout");
            mFirstPagePinnedItem = null;
        }
    }

    public void removeAllWorkspaceScreens() {
        mPageSortPending = false;
        mLauncher.getHomeEditController().beforeRebind();
        // Disable all layout transitions before removing all pages to ensure that we don't get the
        // transition animations competing with us changing the scroll when we add pages
        disableLayoutTransitions();

        // Recycle the first page pinned item
        if (mFirstPagePinnedItem != null
                && mFirstPagePinnedItem.getParent() instanceof ViewGroup parent) {
            parent.removeView(mFirstPagePinnedItem);
        }

        // Remove the pages and clear the screen models
        removeAllViews();
        mScreenOrder.clear();
        mWorkspaceScreens.clear();

        // Re-enable the layout transitions
        enableLayoutTransitions();
    }

    public void insertNewWorkspaceScreenBeforeEmptyScreen(int screenId) {
        insertNewWorkspaceScreens(IntSet.wrap(screenId));
    }

    private List<Integer> orderedPages(IntSet ids) {
        boolean pairs = mLauncher.getDeviceProfile().getDeviceProperties().isTwoPanels();
        return new HomePages(getContext()).sorted(ids, pairs);
    }

    public void insertNewWorkspaceScreens(IntSet additions) {
        // Appending invalidates the scrolls used to detect the side page.
        boolean onSidePage = isPartlyOnSidePage();
        IntSet ids = new IntSet().addAll(additions);
        if (isTwoPanelEnabled()) {
            for (int id : additions) ids.add(getScreenPair(id));
        }
        int index = mScreenOrder.indexOf(EXTRA_EMPTY_SCREEN_ID);
        if (index < 0) index = mScreenOrder.size();
        int firstNew = index;
        boolean onPlusPage = mNextPage == INVALID_PAGE
                && EXTRA_EMPTY_SCREEN_IDS.contains(getScreenIdForPageIndex(mCurrentPage));
        for (int id : orderedPages(ids)) {
            if (id >= 0 && !containsScreenId(id)) insertNewWorkspaceScreen(id, index++);
        }
        if (onPlusPage) {
            // It moved behind the new pages. The next layout sets the scroll.
            mCurrentPage += index - firstNew;
            mCurrentScrollOverPage = mCurrentPage;
        }
        mPageSortPending = true;
        if (!onSidePage) sortPages();
    }

    /** Posted, as the callers can still hold page indices. */
    void sortPagesIfPending() {
        if (!mPageSortPending) return;
        removeCallbacks(mSortPagesRunnable);
        post(mSortPagesRunnable);
    }

    /** Whether the pages can still be shown in another order than the stored one. */
    boolean isPageSortPending() {
        return mPageSortPending;
    }

    /** Sorts the pages now, or once what holds them has ended. */
    void sortPagesWhenPossible() {
        mPageSortPending = true;
        sortPendingPages();
    }

    private void sortPendingPages() {
        if (!mPageSortPending) return;
        if (isPageScrollsInitialized()) {
            sortPages();
        } else {
            // A snap to an index can wait for the same layout.
            runOnPageScrollsInitialized(this::sortPagesIfPending);
        }
    }

    public boolean sortPages() {
        LayoutTransition transition = getLayoutTransition();
        if (mLauncher.isWorkspaceLoading() || isDraggingItem() || isPageInTransition()
                || isHandlingTouch() || isSwitchingState()
                || mLauncher.getStateManager().isInTransition()
                || mOverlayShown || mOverlayProgress > 0 || isPartlyOnSidePage()
                || (transition != null && transition.isRunning())) {
            return false;
        }
        boolean wasPending = mPageSortPending;
        mPageSortPending = false;
        // A finger can still rest where the side page was.
        mIsDownOnSidePage = false;
        cancelLoop();
        IntSet ids = new IntSet();
        for (int id : mScreenOrder) {
            if (id >= 0) ids.add(id);
        }
        IntArray order = new IntArray();
        orderedPages(ids).forEach(order::add);
        for (int id : mScreenOrder) {
            if (EXTRA_EMPTY_SCREEN_IDS.contains(id)) order.add(id);
        }
        if (order.equals(mScreenOrder)) {
            // Pages can be moved again.
            if (wasPending) mLauncher.getHomeEditController().onPagesChanged();
            return true;
        }

        int currentId = getScreenIdForPageIndex(getNextPage());
        disableLayoutTransitions();
        try {
            // Keep the pages and their widgets attached. No item hierarchy changes.
            for (int id : order) {
                bringChildToFront(mWorkspaceScreens.get(id));
            }
            mScreenOrder.copyFrom(order);
            // Wallpaper offsets use the actual child coordinates as well as the page scrolls.
            if (isPageScrollsInitialized()) {
                getPageScrolls(mPageScrolls, true, SIMPLE_SCROLL_LOGIC);
                updateMinAndMaxScrollX();
            }
            int page = getPageIndexForScreenId(currentId);
            setCurrentPage(page, page);
            for (int i = 0; i < getChildCount(); i++) {
                mStateTransitionAnimation.applyChildState(
                        mLauncher.getStateManager().getState(), (CellLayout) getChildAt(i), i);
            }
            updatePageAlphaValues();
            updatePageScrollValues();
            showPageIndicatorAtCurrentScroll();
            mWallpaperOffset.syncWithScroll();
            updateAccessibilityViewPageDescription();
        } finally {
            setLayoutTransition(transition);
        }
        mLauncher.getHomeEditController().onPagesChanged();
        return true;
    }

    public void insertNewWorkspaceScreen(int screenId) {
        insertNewWorkspaceScreen(screenId, getChildCount());
    }

    public CellLayout insertNewWorkspaceScreen(int screenId, int insertIndex) {
        if (mWorkspaceScreens.containsKey(screenId)) {
            throw new RuntimeException("Screen id " + screenId + " already exists!");
        }

        // Inflate the cell layout, but do not add it automatically so that we can get the newly
        // created CellLayout.
        DeviceProfile dp = mLauncher.getDeviceProfile();
        CellLayout newScreen;
        if (FOLDABLE_SINGLE_PAGE.get() && dp.getDeviceProperties().isTwoPanels()) {
            newScreen = (CellLayout) LayoutInflater.from(getContext()).inflate(
                    R.layout.workspace_screen_foldable, this, false /* attachToRoot */);
        } else {
            newScreen = (CellLayout) LayoutInflater.from(getContext()).inflate(
                    R.layout.workspace_screen, this, false /* attachToRoot */);
        }
        newScreen.setCellLayoutContainer(this);
        newScreen.getShortcutsAndWidgets().setOnHierarchyChangeListener(mPageContentListener);

        cancelLoop();
        mWorkspaceScreens.put(screenId, newScreen);
        mScreenOrder.add(insertIndex, screenId);
        addView(newScreen, insertIndex);
        mStateTransitionAnimation.applyChildState(
                mLauncher.getStateManager().getState(), newScreen, insertIndex);

        updatePageScrollValues();
        updateCellLayoutMeasures();
        return newScreen;
    }

    private void addExtraEmptyScreenOnDrag(DragObject dragObject) {
        boolean lastChildOnScreen = false;
        boolean childOnFinalScreen = false;

        if (mDragSourceInternal != null) {
            int dragSourceChildCount = mDragSourceInternal.getChildCount();

            // If the icon was dragged from Hotseat, there is no page pair
            if (isTwoPanelEnabled() && !(mDragSourceInternal.getParent() instanceof Hotseat)) {
                int pagePairScreenId = getScreenPair(getCellPosMapper().mapModelToPresenter(
                        dragObject.dragInfo).screenId);
                CellLayout pagePair = mWorkspaceScreens.get(pagePairScreenId);
                dragSourceChildCount += pagePair.getShortcutsAndWidgets().getChildCount();
            }

            // When the drag view content is a LauncherAppWidgetHostView, we should increment the
            // drag source child count by 1 because the widget in drag has been detached from its
            // original parent, ShortcutAndWidgetContainer, and reattached to the DragView.
            if (dragObject.dragView.getContentView() instanceof LauncherAppWidgetHostView) {
                dragSourceChildCount++;
            }

            if (dragSourceChildCount == 1) {
                lastChildOnScreen = true;
            }
            CellLayout cl = (CellLayout) mDragSourceInternal.getParent();
            if (!FOLDABLE_SINGLE_PAGE.get() && getLeftmostVisiblePageForIndex(indexOfChild(cl))
                    == getLeftmostVisiblePageForIndex(getPageCount() - 1)) {
                childOnFinalScreen = true;
            }
        }

        // If this is the last item on the final screen
        if (lastChildOnScreen && childOnFinalScreen) {
            return;
        }

        forEachExtraEmptyPageId(extraEmptyPageId -> {
            if (!mWorkspaceScreens.containsKey(extraEmptyPageId)) {
                insertNewWorkspaceScreen(extraEmptyPageId);
            }
        });
    }


    /**
     * Returns if the given screenId is already in the Workspace
     */
    public boolean containsScreenId(int screenId) {
        return this.mWorkspaceScreens.containsKey(screenId);
    }

    /**
     * Inserts extra empty pages to the end of the existing workspaces.
     * Usually we add one extra empty screen, but when two panel home is enabled we add
     * two extra screens.
     **/
    public void addExtraEmptyScreens() {
        // HomePageActions.add() requests the next plus even after committing page 20.
        if (mLauncher.getHomeEditController().isActive()) {
            mLauncher.getHomeEditController().onPagesChanged();
        } else {
            insertExtraEmptyScreens();
        }
    }

    public void insertExtraEmptyScreens() {
        forEachExtraEmptyPageId(extraEmptyPageId -> {
            if (!mWorkspaceScreens.containsKey(extraEmptyPageId)) {
                insertNewWorkspaceScreen(extraEmptyPageId);
            }
        });
    }

    /**
     * Calls the consumer with all the necessary extra empty page IDs.
     * On a normal one panel Workspace that means only EXTRA_EMPTY_SCREEN_ID,
     * but in a two panel scenario this also includes EXTRA_EMPTY_SCREEN_SECOND_ID.
     */
    private void forEachExtraEmptyPageId(Consumer<Integer> callback) {
        callback.accept(EXTRA_EMPTY_SCREEN_ID);
        if (isTwoPanelEnabled()) {
            callback.accept(EXTRA_EMPTY_SCREEN_SECOND_ID);
        }
    }

    private boolean canRemoveEmptyScreen(int screenId, CellLayout screen) {
        if (screenId <= FIRST_SCREEN_ID || screen.getShortcutsAndWidgets().getChildCount() != 0
                || screen.isDropPending()) {
            return false;
        }
        HomePages pages = new HomePages(getContext());
        IntSet kept = pages.kept();
        if (kept.contains(screenId)) return false;
        if (getCellPosMapper() instanceof CellPosMapper.TwoPanelCellPosMapper) {
            return !kept.contains(getScreenPair(screenId));
        }
        return true;
    }

    /**
     * If two panel home is enabled we convert the last two screens that are visible at the same
     * time. In other cases we only convert the last page.
     */
    private void convertFinalScreenToEmptyScreenIfNecessary() {
        if (mLauncher.isWorkspaceLoading()) {
            // Invalid and dangerous operation if workspace is loading
            return;
        }

        int panelCount = getPanelCount();
        if (hasExtraEmptyScreens() || mScreenOrder.size() < panelCount) {
            return;
        }

        SparseArray<CellLayout> finalScreens = new SparseArray<>();

        int pageCount = mScreenOrder.size();
        // First we add the last page(s) to the finalScreens collection. The number of final pages
        // depends on the panel count.
        for (int pageIndex = pageCount - panelCount; pageIndex < pageCount; pageIndex++) {
            int screenId = mScreenOrder.get(pageIndex);
            CellLayout screen = mWorkspaceScreens.get(screenId);
            if (screen == null || !canRemoveEmptyScreen(screenId, screen)) {
                // Final screen doesn't exist or it isn't empty or there's a pending drop
                return;
            }
            finalScreens.append(screenId, screen);
        }

        // Then we remove the final screens from the collections (but not from the view hierarchy)
        // and we store them as extra empty screens.
        for (int i = 0; i < finalScreens.size(); i++) {
            int screenId = finalScreens.keyAt(i);

            CellLayout screen = finalScreens.get(screenId);

            mWorkspaceScreens.remove(screenId);
            mScreenOrder.removeValue(screenId);

            int newScreenId = mWorkspaceScreens.containsKey(EXTRA_EMPTY_SCREEN_ID)
                    ? EXTRA_EMPTY_SCREEN_SECOND_ID : EXTRA_EMPTY_SCREEN_ID;
            mWorkspaceScreens.put(newScreenId, screen);
            mScreenOrder.add(newScreenId);
        }
    }

    public void removeExtraEmptyScreen(boolean stripEmptyScreens) {
        removeExtraEmptyScreenDelayed(0, stripEmptyScreens, null);
    }

    /**
     * The purpose of this method is to remove empty pages from Workspace.
     * Empty page(s) from the end of mWorkspaceScreens will always be removed. The pages with
     * ID = Workspace.EXTRA_EMPTY_SCREEN_IDS will be removed if there are other non-empty pages.
     * If there are no more non-empty pages left, extra empty page(s) will either stay or get added.
     * <p>
     * If stripEmptyScreens is true, all empty pages (not just the ones on the end) will be removed
     * from the Workspace, and if there are no more pages left then extra empty page(s) will be
     * added.
     * <p>
     * The number of extra empty pages is equal to what getPanelCount() returns.
     * <p>
     * After the method returns the possible pages are:
     * stripEmptyScreens = true : [non-empty pages, extra empty page(s) alone]
     * stripEmptyScreens = false : [non-empty pages, empty pages (not in the end),
     * extra empty page(s) alone]
     */
    public void removeExtraEmptyScreenDelayed(
            int delay, boolean stripEmptyScreens, Runnable onComplete) {
        if (mLauncher.isWorkspaceLoading()) {
            // Don't strip empty screens if the workspace is still loading
            return;
        }

        if (delay > 0) {
            postDelayed(
                    () -> removeExtraEmptyScreenDelayed(0, stripEmptyScreens, onComplete), delay);
            return;
        }

        boolean wasOnExtra = mLauncher.getHomeEditController().isActive()
                && EXTRA_EMPTY_SCREEN_IDS.contains(getScreenIdForPageIndex(getNextPage()));
        // First we convert the last page to an extra page if the last page is empty
        // and we don't already have an extra page.
        convertFinalScreenToEmptyScreenIfNecessary();
        // Then we remove the extra page(s) if they are not the only pages left in Workspace.
        if (hasExtraEmptyScreens()) {
            forEachExtraEmptyPageId(extraEmptyPageId -> {
                removeView(mWorkspaceScreens.get(extraEmptyPageId));
                mWorkspaceScreens.remove(extraEmptyPageId);
                mScreenOrder.removeValue(extraEmptyPageId);
            });

            // Since we removed some screens, before moving to next page, update the state
            // description with correct page numbers.
            updateAccessibilityViewPageDescription();
            setCurrentPage(getNextPage());

            // Update the page indicator to reflect the removed page.
            showPageIndicatorAtCurrentScroll();
        }

        if (stripEmptyScreens) {
            // This will remove all empty pages from the Workspace. If there are no more pages left,
            // it will add extra page(s) so that users can put items on at least one page.
            stripEmptyScreens();
        }

        if (!stripEmptyScreens || mStripScreensOnPageStopMoving) {
            mLauncher.getHomeEditController().onPagesChanged();
        }
        if (wasOnExtra && hasExtraEmptyScreens()) {
            setCurrentPage(getPageCount() - getPanelCount());
        }
        if (onComplete != null) {
            onComplete.run();
        }
    }

    /**
     * Returns true if the page at the given index will become empty after an item is removed.
     */
    private boolean willPageBeEmptyAfterItemRemoval(int pageIndex) {
        CellLayout page = (CellLayout) getChildAt(pageIndex);
        if (page != null) {
            int itemsOnPage = page.getShortcutsAndWidgets().getChildCount();
            Utilities.debugLog(TAG,
                "willPageBeEmptyAfterItemRemoval itemsOnPage num " + itemsOnPage);
            // If only one or less item is left, removing it will make the page empty.
            return itemsOnPage <= 1;
        }
        return false;
    }

    public boolean hasExtraEmptyScreens() {
        return mWorkspaceScreens.containsKey(EXTRA_EMPTY_SCREEN_ID)
                && getChildCount() > getPanelCount()
                && (!isTwoPanelEnabled()
                || mWorkspaceScreens.containsKey(EXTRA_EMPTY_SCREEN_SECOND_ID));
    }

    /**
     * Commits the extra empty pages then returns the screen ids of those new screens.
     * Usually there's only one extra empty screen, but when two panel home is enabled we commit
     * two extra screens.
     * <p>
     * Returns an empty IntSet in case we cannot commit any new screens.
     */
    public IntSet commitExtraEmptyScreens() {
        if (mLauncher.isWorkspaceLoading() || !hasExtraEmptyScreens()) {
            return new IntSet();
        }

        // Check the whole allocation before changing either half of the plus page.
        int next = LauncherAppState.getInstance(getContext())
                .getModel().getModelDbController().getNewScreenId();
        if (next < 0) return new IntSet();
        int highest = Math.max(mWorkspaceScreens.keyAt(mWorkspaceScreens.size() - 1),
                new HomePages(getContext()).lastKept());
        try {
            next = Math.max(next, Math.addExact(highest, 1));
            if (mLauncher.getDeviceProfile().getDeviceProperties().isTwoPanels()) {
                next = Math.addExact(next, next % 2);
            }
        } catch (ArithmeticException exhausted) {
            return new IntSet();
        }

        IntSet committed = new IntSet();
        commitExtraEmptyScreen(EXTRA_EMPTY_SCREEN_ID, next);
        committed.add(next);
        if (isTwoPanelEnabled()) {
            int right = Math.addExact(next, 1);
            commitExtraEmptyScreen(EXTRA_EMPTY_SCREEN_SECOND_ID, right);
            committed.add(right);
        }
        return committed;
    }

    private void commitExtraEmptyScreen(int emptyScreenId, int newScreenId) {
        CellLayout screen = mWorkspaceScreens.get(emptyScreenId);
        mWorkspaceScreens.remove(emptyScreenId);
        mWorkspaceScreens.put(newScreenId, screen);
        mScreenOrder.set(mScreenOrder.indexOf(emptyScreenId), newScreenId);
    }

    @Override
    public Hotseat getHotseat() {
        return mLauncher.getHotseat();
    }

    @Override
    public void onAddDropTarget(DropTarget target) {
        mDragController.addDropTarget(target);
    }

    @Override
    public CellLayout getScreenWithId(int screenId) {
        return mWorkspaceScreens.get(screenId);
    }

    @Override
    public int getCellLayoutId(CellLayout layout) {
        int index = mWorkspaceScreens.indexOfValue(layout);
        if (index != -1) {
            return mWorkspaceScreens.keyAt(index);
        }
        return -1;
    }

    public int getPageIndexForScreenId(int screenId) {
        return indexOfChild(mWorkspaceScreens.get(screenId));
    }

    public int getPageIndexForModelScreenId(int screenId) {
        if (screenId >= 0 && getCellPosMapper() instanceof CellPosMapper.TwoPanelCellPosMapper) {
            screenId -= screenId % 2;
        }
        return getPageIndexForScreenId(screenId);
    }

    @Override
    public int getCellLayoutIndex(CellLayout cellLayout) {
        return indexOfChild(mWorkspaceScreens.get(getCellLayoutId(cellLayout)));
    }

    @Override
    public int getPanelCount() {
        return isTwoPanelEnabled() ? 2 : super.getPanelCount();
    }

    public IntSet getCurrentPageScreenIds() {
        return IntSet.wrap(getScreenIdForPageIndex(getCurrentPage()));
    }

    public int getScreenIdForPageIndex(int index) {
        if (0 <= index && index < mScreenOrder.size()) {
            return mScreenOrder.get(index);
        }
        return -1;
    }

    public IntArray getScreenOrder() {
        return mScreenOrder;
    }

    /**
     * Returns the screen ID of a page that is shown together with the given page screen ID when the
     * two panel UI is enabled.
     */
    public int getScreenPair(int screenId) {
        if (screenId == EXTRA_EMPTY_SCREEN_ID) {
            return EXTRA_EMPTY_SCREEN_SECOND_ID;
        } else if (screenId == EXTRA_EMPTY_SCREEN_SECOND_ID) {
            return EXTRA_EMPTY_SCREEN_ID;
        } else if (screenId % 2 == 0) {
            return screenId + 1;
        } else {
            return screenId - 1;
        }
    }

    /**
     * Returns {@link CellLayout} that is shown together with the given {@link CellLayout} when the
     * two panel UI is enabled.
     */
    @Nullable
    public CellLayout getScreenPair(CellLayout cellLayout) {
        if (!isTwoPanelEnabled()) {
            return null;
        }
        int screenId = getCellLayoutId(cellLayout);
        if (screenId == -1) {
            return null;
        }
        return getScreenWithId(getScreenPair(screenId));
    }

    /**
     * Removes the pages of {@code screenIds}, whose items the caller has removed, and keeps the
     * shown page as {@link #stripEmptyScreens()} does.
     */
    void removePage(IntSet screenIds) {
        int currentPage = getNextPage();
        int pageShift = 0;
        ArrayList<CellLayout> pages = new ArrayList<>();
        for (int id : screenIds) {
            CellLayout page = mWorkspaceScreens.get(id);
            if (page == null) continue;
            // Read every index before a page is removed.
            if (indexOfChild(page) < currentPage) pageShift++;
            pages.add(page);
            mWorkspaceScreens.remove(id);
            mScreenOrder.removeValue(id);
        }
        for (CellLayout page : pages) {
            removeView(page);
        }
        setCurrentPage(currentPage - pageShift);
        updateAccessibilityViewPageDescription();
        mLauncher.getHomeEditController().onPagesChanged();
    }

    public void stripEmptyScreens() {
        if (mLauncher.isWorkspaceLoading()) {
            // Don't strip empty screens if the workspace is still loading.
            // This is dangerous and can result in data loss.
            return;
        }

        if (isPageInTransition()) {
            mStripScreensOnPageStopMoving = true;
            return;
        }

        int currentPage = getNextPage();
        IntArray removeScreens = new IntArray();
        int total = mWorkspaceScreens.size();
        for (int i = 0; i < total; i++) {
            int id = mWorkspaceScreens.keyAt(i);
            CellLayout cl = mWorkspaceScreens.valueAt(i);
            // FIRST_SCREEN_ID can never be removed.
            if (canRemoveEmptyScreen(id, cl)) removeScreens.add(id);
        }

        // When two panel home is enabled we only remove an empty page if both visible pages are
        // empty.
        if (isTwoPanelEnabled()) {
            // We go through all the pages that were marked as removable and check their page pair
            Iterator<Integer> removeScreensIterator = removeScreens.iterator();
            while (removeScreensIterator.hasNext()) {
                int pageToRemove = removeScreensIterator.next();
                int pagePair = getScreenPair(pageToRemove);
                if (!removeScreens.contains(pagePair)) {
                    // The page pair isn't empty so we want to remove the current page from the
                    // removable pages' collection
                    removeScreensIterator.remove();
                }
            }
        }

        // We enforce at least one page (two pages on two panel home) to add new items to.
        // In the case that we remove the last such screen(s), we convert the last screen(s)
        // to the empty screen(s)
        int minScreens = getPanelCount();

        int pageShift = 0;
        for (int i = 0; i < removeScreens.size(); i++) {
            int id = removeScreens.get(i);
            CellLayout cl = mWorkspaceScreens.get(id);
            mWorkspaceScreens.remove(id);
            mScreenOrder.removeValue(id);

            if (getChildCount() > minScreens) {
                // If this isn't the last page, just remove it
                if (indexOfChild(cl) < currentPage - pageShift) {
                    pageShift++;
                }
                removeView(cl);
            } else {
                // The last page(s) should be converted into extra empty page(s)
                int extraScreenId = isTwoPanelEnabled() && id % 2 == 1
                        // This is the right panel in a two panel scenario
                        ? EXTRA_EMPTY_SCREEN_SECOND_ID
                        // This is either the last screen in a one panel scenario, or the left panel
                        // in a two panel scenario when there are only two empty pages left
                        : EXTRA_EMPTY_SCREEN_ID;
                mWorkspaceScreens.put(extraScreenId, cl);
                mScreenOrder.add(extraScreenId);
            }
        }

        if (pageShift >= 0) {
            setCurrentPage(currentPage - pageShift);
        }

        // Now that we have removed some pages, ensure state description is up to date.
        updateAccessibilityViewPageDescription();
        mLauncher.getHomeEditController().onPagesChanged();
    }

    /**
     * Needed here because launcher has a fullscreen exclusion rect and doesn't pilfer the pointers.
     */
    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (isTrackpadMultiFingerSwipe(ev)) {
            return false;
        }
        return super.onInterceptTouchEvent(ev)
                || mLauncher.getHomeEditController().getMode() == HomeEditController.Mode.PAGES;
    }

    // ViewGroup checks this before dispatching to a scaled child. The visible neighbours
    // extend outside our local bounds. The three-argument View method is hidden in the SDK.
    public boolean pointInView(float x, float y, float slop) {
        return (x >= -slop && y >= -slop && x < getWidth() + slop && y < getHeight() + slop)
                || (mLauncher.getHomeEditController().isActive()
                        && getHomeEditPageAt(x, y) != INVALID_PAGE);
    }

    public int getHomeEditPageAt(float x, float y) {
        for (int i = 0; i < getPageCount(); i++) {
            View page = getPageAt(i);
            if (page.getVisibility() != VISIBLE) continue;
            page.getHitRect(mTempRect);
            if (mTempRect.contains((int) (x + getScrollX()), (int) (y + getScrollY()))) {
                return getLeftmostVisiblePageForIndex(i);
            }
        }
        return INVALID_PAGE;
    }

    /**
     * Needed here because launcher has a fullscreen exclusion rect and doesn't pilfer the pointers.
     */
    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (isTrackpadMultiFingerSwipe(ev)) {
            return false;
        }
        boolean handled = super.onTouchEvent(ev);
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN && mScroller.isFinished()
                && hasPendingWrap()) {
            if (hasOverlay() && isHandlingTouch()) {
                // The feed clamps a rebased scroll. Keep the last page as the release origin.
                mNextPage = INVALID_PAGE;
                return handled;
            }
            // The next down may arrive before the first frame of the wrap.
            setLoopTranslation(mLoop.translation(mScroller.getFinalX()));
            computeScrollHelper();
        }
        return handled;
    }

    @Override
    protected void onDisallowSwipeToMinusOnePage() {
        mLauncher.getOverlayManager().onDisallowSwipeToMinusOnePage();
    }

    /**
     * Called directly from a CellLayout (not by the framework), after we've been added as a
     * listener via setOnInterceptTouchEventListener(). This allows us to tell the CellLayout
     * that it should intercept touch events, which is not something that is normally supported.
     */
    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouch(View v, MotionEvent event) {
        if (shouldConsumeTouch(v)) return true;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN
                && mLauncher.getHomeEditController().isActive()
                && mLauncher.getWorkspaceSelection().isSelecting()) {
            View child = getItemAt((CellLayout) v, event.getX(), event.getY());
            return child instanceof LauncherAppWidgetHostView
                    || (child != null && child == mFirstPagePinnedItem)
                    || (child != null && child.getTag() instanceof LauncherAppWidgetInfo);
        }
        return false;
    }

    /** Hit-tests the actual views in draw order, including overlapping free-layout items. */
    @Nullable
    private View getItemAt(CellLayout page, float pageX, float pageY) {
        ShortcutAndWidgetContainer items = page.getShortcutsAndWidgets();
        int x = (int) pageX - items.getLeft();
        int y = (int) pageY - items.getTop();
        for (int i = items.getChildCount() - 1; i >= 0; i--) {
            View child = items.getChildAt(i);
            if (child.getVisibility() != VISIBLE) continue;
            child.getHitRect(mTempRect);
            if (mTempRect.contains(x, y)) return child;
        }
        return null;
    }

    /** Returns the item at a point of this view, also while the pages are small. */
    @Nullable
    public View getHomeEditItemAt(float x, float y) {
        for (int i = 0; i < getPageCount(); i++) {
            CellLayout page = (CellLayout) getPageAt(i);
            if (page.getVisibility() != VISIBLE) continue;
            float[] point = {x, y};
            Utilities.mapCoordInSelfToDescendant(page, this, point);
            if (Utilities.pointInView(page, point[0], point[1], 0)) {
                return getItemAt(page, point[0], point[1]);
            }
        }
        return null;
    }

    private boolean shouldConsumeTouch(View v) {
        if (mLauncher.isInState(EDIT_MODE)) return !mLauncher.getWorkspaceSelection().isSelecting();
        return !workspaceIconsCanBeDragged()
                || (!workspaceInModalState() && !isVisible(v));
    }

    public boolean isSwitchingState() {
        return mIsSwitchingState;
    }

    /**
     * This differs from isSwitchingState in that we take into account how far the transition
     * has completed.
     */
    public boolean isFinishedSwitchingState() {
        return !mIsSwitchingState
                || (mTransitionProgress > FINISHED_SWITCHING_STATE_TRANSITION_PROGRESS);
    }

    @Override
    public boolean dispatchUnhandledMove(View focused, int direction) {
        if (workspaceInModalState() || !isFinishedSwitchingState()) {
            // when the home screens are shrunken, shouldn't allow side-scrolling
            return false;
        }
        return super.dispatchUnhandledMove(focused, direction);
    }

    @Override
    protected void updateIsBeingDraggedOnTouchDown(MotionEvent ev) {
        mIsDownOnSidePage = isOnOrGoingToSidePage();
        super.updateIsBeingDraggedOnTouchDown(ev);
        mIsDownOverHorizontalScrollContent = false;
        mDownEventTime = ev.getEventTime();
        if (mIsDownOnSidePage && !isHandlingTouch()) {
            // A scroll that is about to end was finished on the first page.
            scrollTo(getSidePagePosition(), getScrollY());
        }
        mSidePageScrollOnDown = getSidePageScroll();
        if (mLauncher.getHomeEditController().isActive()) {
            cancelLoop();
            return;
        }
        int count = getChildCount();
        int stride = mLoopPages && count > 1 ? mMaxScroll / (count - 1) : 0;
        if (stride > 0 && isPageScrollsInitialized()
                && mLauncher.isInState(NORMAL) && !mIsSwitchingState && !isTwoPanelEnabled()
                && !mDragController.isDragging() && !hasExtraEmptyScreens()
                && !mLayoutTransition.isRunning()) {
            mLoop = new WorkspaceLoopScroller(count, mIsRtl, hasOverlay(), stride);
        } else {
            cancelLoop();
        }
        float x = ev.getX();
        float y = ev.getY();

        int childCount = getChildCount();
        if (childCount <= 0) return;
        int currentPage = getCurrentPage();
        int lastVisiblePage = getPanelCount() + currentPage;
        CellLayout targetPage = null;
        for (int index = currentPage; index < lastVisiblePage && index < childCount; index++) {
            CellLayout page = (CellLayout) getPageAt(index);
            int left = page.getLeft() - getScrollX();

            if (x >= left && x <= (left + page.getWidth())) {
                targetPage = page;
                break;
            }
        }
        if (targetPage == null) return;

        // Find the item at the original down point
        final float[] tempFXY = new float[] {x, y};
        Utilities.mapCoordInSelfToDescendant(targetPage, this, tempFXY);
        int[] coordinates = new int[2];
        targetPage.pointToCellExact((int) tempFXY[0], (int) tempFXY[1], coordinates);
        View targetItem = targetPage.getChildAt(coordinates[0], coordinates[1]);

        mIsDownOverHorizontalScrollContent =
                (targetItem instanceof ScrollableContent sc) && sc.canScrollHorizontally();
    }

    // Public for the pinch gesture, which runs above this view.
    @Override
    public void cancelCurrentPageLongPress() {
        super.cancelCurrentPageLongPress();
    }

    /**
     * Keeps the event with this time from starting a page swipe, because two fingers may still
     * become a pinch. The drag layer sees every event before this view.
     */
    public void holdPageSwipe(long eventTime) {
        mHeldEventTime = eventTime;
    }

    /**
     * Called by a stack for each finger that comes down on it, after this view saw the event. Only
     * the first finger of a gesture can swipe. Returns whether this is the one.
     *
     * @param owns whether the finger has caught moving widgets, so that the stack has it already
     */
    public boolean setStackUnderFinger(WidgetStackView stack, MotionEvent ev, boolean owns) {
        // Another finger can come down within the same millisecond, but not with the same id.
        if (ev.getEventTime() != mDownEventTime || ev.getPointerId(0) != mActivePointerId) {
            return false;
        }
        mStackUnderFinger = stack;
        mStackTouch = owns ? STACK_TOUCH_OWNED : STACK_TOUCH_WAITING;
        return true;
    }

    /** Called by a stack that goes away or changes. It does not get the gesture back. */
    public void releaseStackUnderFinger(WidgetStackView stack) {
        if (mStackUnderFinger != stack) return;
        mStackUnderFinger = null;
        if (mStackTouch == STACK_TOUCH_WAITING) mStackTouch = STACK_TOUCH_NONE;
    }

    private void endStackTouch() {
        boolean wasOwned = mStackTouch == STACK_TOUCH_OWNED;
        mStackTouch = STACK_TOUCH_NONE;
        mStackUnderFinger = null;
        // The end of a gesture that a stack has taken does not get to onInterceptTouchEvent.
        if (wasOwned) resetTouchState();
    }

    /** Whether a swipe changes the widget of a stack, and not only pages. */
    public boolean canSwipeStacks() {
        return mLauncher.isInState(NORMAL) && isFinishedSwitchingState()
                && !mLauncher.getHomeEditController().isActive()
                && !mLauncher.getWorkspaceSelection().isActive()
                && !mDragController.isDragging()
                && !AbstractFloatingView.hasOpenView(mLauncher, TYPE_FOLDER | TYPE_ACTION_POPUP
                        | TYPE_OPTIONS_POPUP | TYPE_WIDGET_RESIZE_FRAME | TYPE_FREE_ICON_TRANSFORM);
    }

    /** Settles before the page moves whether the gesture belongs to the stack below the finger. */
    @Override
    protected boolean isScrollTakenByChild(MotionEvent ev) {
        WidgetStackView stack = mStackUnderFinger;
        if (stack == null) return false;
        // A finger that caught moving widgets has them already.
        if (mStackTouch == STACK_TOUCH_OWNED) return stack.getSwipe().start(0);
        if (!canSwipeStacks()) return false;
        // A stack in the free layout can be rotated, and its widgets move along its own width.
        float[] points = {getDownMotionX(), getDownMotionY(), ev.getX(), ev.getY()};
        Utilities.mapCoordInSelfToDescendant(stack, this, points);
        float deltaX = points[2] - points[0];
        float deltaY = points[3] - points[1];
        if (Math.atan2(Math.abs(deltaY), Math.abs(deltaX)) > MAX_SWIPE_ANGLE
                || !stack.getSwipe().start(deltaX)) {
            return false;
        }
        mStackTouch = STACK_TOUCH_OWNED;
        return true;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        return mStackTouch == STACK_TOUCH_NONE
                ? super.dispatchTouchEvent(ev) : dispatchStackTouchEvent(ev);
    }

    private boolean dispatchStackTouchEvent(MotionEvent ev) {
        final int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            // The end of the last gesture got lost.
            endStackTouch();
            return super.dispatchTouchEvent(ev);
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN && mStackUnderFinger != null) {
            mStackUnderFinger.getSwipe().onSecondFinger();
            releaseStackUnderFinger(mStackUnderFinger);
        }
        final boolean isLast =
                action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
        final boolean handled;
        if (mStackTouch != STACK_TOUCH_OWNED || mStackUnderFinger != null) {
            handled = super.dispatchTouchEvent(ev);
        } else {
            // The swipe is over. Another item must not take one of the fingers for a new touch.
            handled = true;
            if (isLast) {
                ev.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(ev);
                ev.setAction(action);
            }
        }
        if (isLast) endStackTouch();
        return handled;
    }

    @Override
    protected void determineScrollingStart(MotionEvent ev) {
        if (ev.getEventTime() == mHeldEventTime) return;
        if (!isFinishedSwitchingState() || mIsDownOverHorizontalScrollContent) return;

        float deltaX = ev.getX() - getDownMotionX();
        float absDeltaX = Math.abs(deltaX);
        float absDeltaY = Math.abs(ev.getY() - getDownMotionY());

        if (Float.compare(absDeltaX, 0f) == 0) return;

        float slope = absDeltaY / absDeltaX;
        float theta = (float) Math.atan(slope);

        if (absDeltaX > mTouchSlop || absDeltaY > mTouchSlop) {
            cancelCurrentPageLongPress();
        }

        if (theta > MAX_SWIPE_ANGLE) {
            // Above MAX_SWIPE_ANGLE, we don't want to ever start scrolling the workspace
            return;
        } else if (theta > START_DAMPING_TOUCH_SLOP_ANGLE) {
            // Above START_DAMPING_TOUCH_SLOP_ANGLE and below MAX_SWIPE_ANGLE, we want to
            // increase the touch slop to make it harder to begin scrolling the workspace. This
            // results in vertically scrolling widgets to more easily. The higher the angle, the
            // more we increase touch slop.
            theta -= START_DAMPING_TOUCH_SLOP_ANGLE;
            float extraRatio = (float)
                    Math.sqrt((theta / (MAX_SWIPE_ANGLE - START_DAMPING_TOUCH_SLOP_ANGLE)));
            super.determineScrollingStart(ev, 1 + TOUCH_SLOP_DAMPING_FACTOR * extraRatio);
        } else {
            // Below START_DAMPING_TOUCH_SLOP_ANGLE, we don't do anything special
            super.determineScrollingStart(ev);
        }
    }

    protected void onPageBeginTransition() {
        // Widget resize frame doesn't receive events to close when talkback is enabled. For that
        // case, close it here.
        // Open folders are already animated closed on first touch outside. If page is swiped after,
        // then make sure folder is closed immediately.
        AbstractFloatingView.closeOpenViews(mLauncher, false, TYPE_WIDGET_RESIZE_FRAME
            | TYPE_FREE_ICON_TRANSFORM | TYPE_FOLDER);

        super.onPageBeginTransition();
        updateChildrenLayersEnabled();
    }

    protected void onPageEndTransition() {
        super.onPageEndTransition();
        updateChildrenLayersEnabled();

        if (mDragController.isDragging()) {
            if (workspaceInModalState()) {
                // If we are in springloaded mode, then force an event to check if the current touch
                // is under a new page (to scroll to)
                mDragController.forceTouchMove();
            }
        }

        if (mStripScreensOnPageStopMoving) {
            stripEmptyScreens();
            mStripScreensOnPageStopMoving = false;
        }

        sortPagesIfPending();
        // Inform the Launcher activity that the page transition ended so that it can react to the
        // newly visible page if it wants to.
        mLauncher.onPageEndTransition();
        runPagesSettledCallback();
    }

    /** Runs {@code callback} once, when the pages are at rest. It replaces one still waiting. */
    public void runWhenPagesSettled(Runnable callback) {
        mOnPagesSettled = callback;
        if (!isPageInTransition()) {
            runPagesSettledCallback();
        }
    }

    private void runPagesSettledCallback() {
        Runnable callback = mOnPagesSettled;
        mOnPagesSettled = null;
        if (callback != null) {
            callback.run();
        }
    }

    public void setLauncherOverlay(LauncherOverlayTouchProxy overlay) {
        final EdgeEffectCompat newEffect;
        if (overlay == null) {
            newEffect = new EdgeEffectCompat(getContext());
            mOverlayEdgeEffect = null;
        } else {
            newEffect = mOverlayEdgeEffect = new OverlayEdgeEffect(getContext(), overlay);
            overlay.setOverlayCallbacks(this);
        }

        if (!mHomeEditOverlayBlocked) setStartEdgeEffect(newEffect);
        onOverlayScrollChanged(0);
    }

    public boolean canEnterHomeEdit() {
        return mOverlayProgress == 0 && !mOverlayShown && mLoopPage == null && !hasPendingWrap()
                && !isPageInTransition() && !isHandlingTouch();
    }

    public void setHomeEditOverlayBlocked(boolean blocked) {
        if (blocked == mHomeEditOverlayBlocked) return;
        mHomeEditOverlayBlocked = blocked;
        setStartEdgeEffect(blocked || mOverlayEdgeEffect == null
                ? createEdgeEffect() : mOverlayEdgeEffect);
        setEndEdgeEffect(createEdgeEffect());
        setHomeEditOverScroll(0);
    }

    // The platform effect stretches this view and cuts off the pages that are drawn outside it.
    private EdgeEffectCompat createEdgeEffect() {
        return mHomeEditOverlayBlocked ? new TranslateEdgeEffect(getContext())
                : new EdgeEffectCompat(getContext());
    }

    @Override
    protected void drawEdgeEffect(Canvas canvas) {
        if (!mHomeEditOverlayBlocked) {
            super.drawEdgeEffect(canvas);
            return;
        }
        // Drawn from the next frame on, together with the buttons around the pages.
        float shift = getEdgeShift(mEdgeGlowLeft) - getEdgeShift(mEdgeGlowRight);
        setHomeEditOverScroll(OverScroll.dampedScroll(shift * getWidth(), getWidth()));
    }

    private float getEdgeShift(EdgeEffectCompat effect) {
        if (!(effect instanceof TranslateEdgeEffect translate) || effect.isFinished()) return 0;
        effect.setSize(getHeight(), getWidth());
        if (!translate.getTranslationShift(mTempShift)) return 0;
        postInvalidateOnAnimation();
        return mTempShift[0];
    }

    private void setHomeEditOverScroll(int shift) {
        if (shift == mHomeEditOverScroll) return;
        mHomeEditOverScroll = shift;
        postInvalidateOnAnimation();
    }

    /** Returns how far the pages are drawn from their place, before scaling. */
    public int getHomeEditOverScroll() {
        return mHomeEditOverScroll;
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        int count = canvas.save();
        canvas.translate(mHomeEditOverScroll, 0);
        super.dispatchDraw(canvas);
        canvas.restoreToCount(count);
    }

    private void setStartEdgeEffect(EdgeEffectCompat effect) {
        if (mIsRtl) {
            mEdgeGlowRight = effect;
        } else {
            mEdgeGlowLeft = effect;
        }
    }

    private void setEndEdgeEffect(EdgeEffectCompat effect) {
        if (mIsRtl) {
            mEdgeGlowLeft = effect;
        } else {
            mEdgeGlowRight = effect;
        }
    }

    @Override
    protected int getMinScrollLimit() {
        if (mLoop != null) return mLoop.getMinScroll();
        return super.getMinScrollLimit() - (mIsRtl ? 0 : getSidePageDistance());
    }

    @Override
    protected int getMaxScrollLimit() {
        if (mLoop != null) return mLoop.getMaxScroll();
        return super.getMaxScrollLimit() + (mIsRtl ? getSidePageDistance() : 0);
    }

    /** Returns how far the side page is before the first page, 0 if there is none to scroll to. */
    private int getSidePageDistance() {
        HomeEditController homeEdit = mLauncher.getHomeEditController();
        return homeEdit.getHasSidePage() || (homeEdit.isActive() && getSidePageScroll() > 0)
                ? getHomeEditPageDistance() : 0;
    }

    /** Returns how far apart the pages are in the small view, before scaling. */
    public int getHomeEditPageDistance() {
        int panelCount = getPanelCount();
        return getChildCount() > panelCount
                ? Math.abs(getScrollForPage(panelCount) - getScrollForPage(0)) : getWidth();
    }

    /** Returns how far the workspace is scrolled from the first page towards the side page. */
    private int getSidePageScroll() {
        return getSidePageScroll(getScrollX());
    }

    private int getSidePageScroll(int scroll) {
        int offset = scroll - getScrollForPage(0);
        return Math.max(0, mIsRtl ? offset : -offset);
    }

    private int getSidePagePosition() {
        int distance = getHomeEditPageDistance();
        return getScrollForPage(0) + (mIsRtl ? distance : -distance);
    }

    /** Whether a scroll that is still running ends on the side page, or it is shown already. */
    private boolean isOnOrGoingToSidePage() {
        if (!mLauncher.getHomeEditController().getHasSidePage() || !isPageScrollsInitialized()) {
            return false;
        }
        int scroll = mScroller.isFinished() ? getScrollX() : mScroller.getFinalX();
        return getSidePageScroll(scroll) > getHomeEditPageDistance() / 2;
    }

    /** Whether any part of the way to the side page is scrolled. */
    public boolean isPartlyOnSidePage() {
        return isPageScrollsInitialized() && getSidePageScroll() > 0;
    }

    public boolean isOnSidePage() {
        return isPageScrollsInitialized() && getSidePageScroll() > getHomeEditPageDistance() / 2;
    }

    /** Scrolls to the page before the first one in the small view of the pages. */
    public void snapToSidePage() {
        if (!mLauncher.getHomeEditController().getHasSidePage() || !isPageScrollsInitialized()) {
            return;
        }
        snapToPage(0, getSidePagePosition() - getScrollX(), getSnapAnimationDuration());
    }

    @Override
    protected boolean canSwipePastEdge(boolean forward) {
        return mLoop != null ? mLoop.allows(forward)
                : (!forward || mIsDownOnSidePage)
                        && mLauncher.getHomeEditController().getHasSidePage();
    }

    @Override
    protected int getDestinationPage(int scroll) {
        int nearest = super.getDestinationPage(scroll);
        return mLoop == null ? nearest : mLoop.destination(scroll, nearest);
    }

    @Override
    protected boolean snapToPageWithVelocity(int page, int velocity) {
        if (mLauncher.getHomeEditController().getHasSidePage()) {
            // The side page has no index. A touch there, or one that stopped the scroll to the
            // first page and went on from there, starts from the first page or a later one.
            if (page < 0 || (page == 0 && (mIsDownOnSidePage
                    || (mCurrentPage > 0 && isDraggedToSidePage())))) {
                snapToSidePage();
                return true;
            }
            if (mIsDownOnSidePage) page = 0;
        }
        int offset = mLoop == null ? 0 : mLoop.snapOffset(page);
        if (offset == 0) {
            return super.snapToPageWithVelocity(page, velocity);
        }
        // Keep mNextPage real, even for the virtual page at -1 (INVALID_PAGE).
        mLoopSnapOffset = offset;
        boolean result = super.snapToPageWithVelocity(mLoop.translatedPage(offset), velocity);
        mLoopSnapOffset = 0;
        return result;
    }

    @Override
    public int getScrollDelta(int page) {
        return super.getScrollDelta(page) + mLoopSnapOffset;
    }

    @Override
    protected int getIndicatorPage() {
        if (isOnOrGoingToSidePage()) return -1;
        return mLoopSnapOffset == 0 ? super.getIndicatorPage() : mCurrentPage;
    }

    @Override
    protected float getScrollProgress(int center, View child, int page) {
        // Fade widgets and shortcuts relative to the displayed position.
        int offset = child == mLoopPage ? mLoopTranslation : 0;
        return super.getScrollProgress(center - offset, child, page);
    }

    @Override
    public int getLayoutTransitionOffsetForPage(int index) {
        int offset = super.getLayoutTransitionOffsetForPage(index);
        return mLoopPage != null && mLoopPage == getChildAt(index) && isPageScrollsInitialized()
                ? offset - mLoopTranslation : offset;
    }

    private void setLoopTranslation(int offset) {
        if (offset == mLoopTranslation) return;
        if (mLoopPage != null) {
            mLoopPage.setTranslationX(mLoopPage.getTranslationX() - mLoopTranslation);
        }
        mLoopTranslation = offset;
        mLoopPage = offset == 0 ? null : getChildAt(mLoop.translatedPage(offset));
        if (mLoopPage != null) {
            mLoopPage.setTranslationX(mLoopPage.getTranslationX() + offset);
        }
    }

    private boolean hasPendingWrap() {
        return mLoop != null && mNextPage != INVALID_PAGE
                && mLoop.translation(mScroller.getFinalX()) != 0;
    }

    private void clearLoop() {
        setLoopTranslation(0);
        mLoop = null;
    }

    @Override
    protected void resetTouchState() {
        super.resetTouchState();
        if (mNextPage == INVALID_PAGE) {
            cancelLoop();
        }
        sortPagesIfPending();
    }

    private void cancelLoop() {
        if (mLoop == null) return;
        if (mLoopPage == null) {
            clearLoop();
            return;
        }
        int nearest = mLoop.nearestRealPage(getScrollX());
        clearLoop();
        forceFinishScroller();
        if (isPageScrollsInitialized()) {
            setCurrentPage(nearest);
        } else {
            mCurrentPage = Math.max(0, Math.min(nearest, getChildCount() - 1));
            // Without them the next layout sets the scroll.
            if (mPageScrolls != null && mCurrentPage < mPageScrolls.length) {
                scrollTo(mPageScrolls[mCurrentPage], getScrollY());
            }
        }
    }

    public boolean hasOverlay() {
        return mOverlayEdgeEffect != null;
    }

    /** Whether a release leads to the side page, by what the touch moved since it began. */
    private boolean isDraggedToSidePage() {
        int moved = getSidePageScroll() - mSidePageScrollOnDown;
        float threshold = getHomeEditPageDistance() * 0.1f;
        return mIsDownOnSidePage ? moved > -threshold : moved > threshold;
    }

    @Override
    protected void snapToDestination() {
        if (mOverlayEdgeEffect != null && !mHomeEditOverlayBlocked
                && !mOverlayEdgeEffect.isFinished()) {
            snapToPageImmediately(0);
        } else if (mLauncher.getHomeEditController().getHasSidePage() && isDraggedToSidePage()) {
            snapToSidePage();
        } else {
            if (mLoopPage != null && getDestinationPage() == indexOfChild(mLoopPage)) {
                mLoopSnapOffset = mLoopTranslation;
            }
            super.snapToDestination();
            mLoopSnapOffset = 0;
        }
    }

    @Override
    protected void onScrollChanged(int l, int t, int oldl, int oldt) {
        if (mLoop != null) {
            // A wrap crosses directly to the opposite edge, including setCurrentPage()
            // when a down event catches the last few pixels of a snap.
            boolean wrapped = mLoopPage != null
                    && (mLoopTranslation > 0 ? l <= 0 : l >= mMaxScroll);
            setLoopTranslation(mLoop.translation(l));
            if (wrapped) {
                mWallpaperOffset.syncWithScroll(true);
            }
        }
        super.onScrollChanged(l, t, oldl, oldt);

        // Update the page indicator progress.
        // Unlike from other states, we show the page indicator when transitioning from HINT_STATE.
        boolean isSwitchingState = mIsSwitchingState
                && mLauncher.getStateManager().getCurrentStableState() != HINT_STATE;
        boolean isTransitioning = isSwitchingState
                || (getLayoutTransition() != null && getLayoutTransition().isRunning());
        if (!isTransitioning) {
            showPageIndicatorAtCurrentScroll();
        }

        updatePageAlphaValues();
        updatePageScrollValues();
        enableHwLayersOnVisiblePages();
    }

    public void showPageIndicatorAtCurrentScroll() {
        if (mPageIndicator != null) {
            int max = computeMaxScroll();
            int sidePageScroll = isPageScrollsInitialized() ? getSidePageScroll() : 0;
            mPageIndicator.setScroll(Utilities.boundToRange(getScrollX(), 0, max), max,
                    sidePageScroll == 0 ? 0 : Math.min(1,
                            (float) sidePageScroll / getHomeEditPageDistance()));
        }
    }

    @Override
    protected boolean shouldFlingForVelocity(int velocityX) {
        // When the overlay is moving, the fling or settle transition is controlled by the overlay.
        return Float.compare(Math.abs(mOverlayProgress), 0) == 0
                && super.shouldFlingForVelocity(velocityX);
    }

    /**
     * The overlay scroll is being controlled locally, just update our overlay effect
     */
    @Override
    public void onOverlayScrollChanged(float scroll) {
        mOverlayProgress = Utilities.boundToRange(scroll, 0, 1);
        if (Float.compare(mOverlayProgress, 1f) == 0) {
            if (!mOverlayShown) {
                mOverlayShown = true;
                mLauncher.onOverlayVisibilityChanged(true);
            }
        } else if (Float.compare(mOverlayProgress, 0f) == 0) {
            if (mOverlayShown) {
                mOverlayShown = false;
                mLauncher.onOverlayVisibilityChanged(false);
            }
        }
        mLauncherUiState.setOverlayShown(mOverlayShown);
        int count = mOverlayCallbacks.size();
        for (int i = 0; i < count; i++) {
            mOverlayCallbacks.get(i).onOverlayScrollChanged(mOverlayProgress);
        }
        if (mOverlayProgress == 0) sortPagesIfPending();
    }

    /**
     * Adds a callback for receiving overlay progress
     */
    public void addOverlayCallback(LauncherOverlayCallbacks callback) {
        mOverlayCallbacks.add(callback);
        callback.onOverlayScrollChanged(mOverlayProgress);
    }

    /**
     * Removes a previously added overlay progress callback
     */
    public void removeOverlayCallback(LauncherOverlayCallbacks callback) {
        mOverlayCallbacks.remove(callback);
    }

    @Override
    protected void notifyPageSwitchListener(int prevPage) {
        if (mLoop != null) {
            if (mLoopPage != null && mLoopPage == getChildAt(mCurrentPage)) {
                // Keep both visible pages under the finger when taking over a wrap.
                int scroll = isHandlingTouch() ? getScrollX() - mLoopTranslation
                        : getScrollForPage(mCurrentPage);
                scrollTo(scroll, getScrollY());
            }
            if (!isHandlingTouch()) {
                clearLoop();
            }
        }
        super.notifyPageSwitchListener(prevPage);
        if (prevPage != mCurrentPage) {
            StatsLogManager.EventEnum event = (prevPage < mCurrentPage)
                    ? LAUNCHER_SWIPERIGHT : LAUNCHER_SWIPELEFT;
            mLauncher.getStatsLogManager().logger()
                    .withSrcState(LAUNCHER_STATE_HOME)
                    .withDstState(LAUNCHER_STATE_HOME)
                    .withContainerInfo(LauncherAtom.ContainerInfo.newBuilder()
                            .setWorkspace(
                                    LauncherAtom.WorkspaceContainer.newBuilder()
                                            .setPageIndex(prevPage)).build())
                    .log(event);
        }
        // Leaving the side page with setCurrentPage has no transition end.
        if (!isPageInTransition()) sortPagesIfPending();
    }

    protected void setWallpaperDimension() {
        Executors.THREAD_POOL_EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                final Point size = LauncherAppState.getIDP(getContext()).defaultWallpaperSize;
                if (!mWallpaperManager.isWallpaperSupported()) {
                    mWallpaperManager.suggestDesiredDimensions(0, 0);
                } else if (size.x != mWallpaperManager.getDesiredMinimumWidth()
                        || size.y != mWallpaperManager.getDesiredMinimumHeight()) {
                    mWallpaperManager.suggestDesiredDimensions(size.x, size.y);
                }
            }
        });
    }

    public void lockWallpaperToDefaultPage() {
        mWallpaperOffset.setLockToDefaultPage(true);
    }

    public void unlockWallpaperFromDefaultPageOnNextLayout() {
        if (mWallpaperOffset.isLockedToDefaultPage()) {
            mUnlockWallpaperFromDefaultPageOnLayout = true;
            requestLayout();
        }
    }

    @Override
    public void computeScroll() {
        super.computeScroll();
        mWallpaperOffset.syncWithScroll();
    }

    @Override
    public void announceForAccessibility(CharSequence text) {
        // Don't announce if apps is on top of us.
        if (!mLauncher.isInState(ALL_APPS)) {
            super.announceForAccessibility(text);
        }
    }

    private void updatePageAlphaValues() {
        // We need to check the isDragging case because updatePageAlphaValues is called between
        // goToState(SPRING_LOADED) and onStartStateTransition.
        if (!workspaceInModalState() && !mIsSwitchingState && !mDragController.isDragging()) {
            int screenCenter = getScrollX() + getMeasuredWidth() / 2;
            for (int i = 0; i < getChildCount(); i++) {
                CellLayout child = (CellLayout) getChildAt(i);
                if (child != null) {
                    float scrollProgress = getScrollProgress(screenCenter, child, i);
                    float alpha = 1 - Math.abs(scrollProgress);
                    if (mWorkspaceFadeInAdjacentScreens) {
                        child.getShortcutsAndWidgets().setAlpha(alpha);
                    } else {
                        // Pages that are off-screen aren't important for accessibility.
                        child.getShortcutsAndWidgets().setImportantForAccessibility(
                                alpha > 0 ? IMPORTANT_FOR_ACCESSIBILITY_AUTO
                                        : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                    }
                }
            }
        }
    }

    private void updatePageScrollValues() {
        int screenCenter = getScrollX() + getMeasuredWidth() / 2;
        for (int i = 0; i < getChildCount(); i++) {
            CellLayout child = (CellLayout) getChildAt(i);
            if (child != null) {
                float scrollProgress = getScrollProgress(screenCenter, child, i);
                child.setScrollProgress(scrollProgress);
            }
        }
    }

    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mWallpaperOffset.setWindowToken(getWindowToken());
        computeScroll();
        mLauncher.getStateManager().addStateListener(mAccessibilityDropListener);
        mLayoutTransition.addTransitionListener(mTransitionListener);
    }

    protected void onDetachedFromWindow() {
        cancelLoop();
        super.onDetachedFromWindow();
        mWallpaperOffset.setWindowToken(null);
        mWallpaperOffset.destroy();
        mLauncher.getStateManager().removeStateListener(mAccessibilityDropListener);
        if (mLayoutTransition != null) {
            mLayoutTransition.removeTransitionListener(mTransitionListener);
        }
        mOverlayCallbacks.clear();
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        if (changed) {
            cancelLoop();
        }
        mHasOnLayoutBeenCalled = true; // b/349929393 - is the required call to onLayout not done?
        if (mUnlockWallpaperFromDefaultPageOnLayout) {
            mWallpaperOffset.setLockToDefaultPage(false);
            mUnlockWallpaperFromDefaultPageOnLayout = false;
        }
        if (mFirstLayout && mCurrentPage >= 0 && mCurrentPage < getChildCount()) {
            mWallpaperOffset.syncWithScroll();
            mWallpaperOffset.jumpToFinal();
        }
        super.onLayout(changed, left, top, right, bottom);
        if (mLauncher.getHomeEditController().isActive()) {
            mLauncher.getHomeEditController().invalidateLayout();
            if (mLauncher.getStateManager().isInStableState(EDIT_MODE)
                    && !mLauncher.getStateManager().isInTransition()) {
                // Restore can run before the first pair of pages has been measured.
                mStateTransitionAnimation.setState(EDIT_MODE);
            }
        }
        updatePageAlphaValues();
    }

    @Override
    public int getDescendantFocusability() {
        if (workspaceInModalState() && (!mLauncher.isInState(EDIT_MODE)
                || !mLauncher.getWorkspaceSelection().isSelecting())) {
            return ViewGroup.FOCUS_BLOCK_DESCENDANTS;
        }
        return super.getDescendantFocusability();
    }

    private boolean workspaceInModalState() {
        return !mLauncher.isInState(NORMAL);
    }

    private boolean workspaceInScrollableState() {
        return mLauncher.getStateManager().getState().hasFlag(FLAG_WORKSPACE_ICONS_BEING_DRAGGED)
                || mLauncher.isInState(EDIT_MODE) || !workspaceInModalState();
    }

    /**
     * Returns whether a drag should be allowed to be started from the current workspace state.
     */
    public boolean workspaceIconsCanBeDragged() {
        return mLauncher.getStateManager().getState().hasFlag(FLAG_WORKSPACE_ICONS_CAN_BE_DRAGGED);
    }

    private void updateChildrenLayersEnabled() {
        boolean enableChildrenLayers = mIsSwitchingState || isPageInTransition();

        if (enableChildrenLayers != mChildrenLayersEnabled) {
            mChildrenLayersEnabled = enableChildrenLayers;
            if (mChildrenLayersEnabled) {
                enableHwLayersOnVisiblePages();
            } else {
                for (int i = 0; i < getPageCount(); i++) {
                    final CellLayout cl = (CellLayout) getChildAt(i);
                    cl.enableHardwareLayer(false);
                }
            }
        }
    }

    private void enableHwLayersOnVisiblePages() {
        if (mChildrenLayersEnabled) {
            final int screenCount = getChildCount();

            final int[] visibleScreens = getVisibleChildrenRange();
            int leftScreen = visibleScreens[0];
            int rightScreen = visibleScreens[1];
            if (mForceDrawAdjacentPages) {
                // In overview mode, make sure that the two side pages are visible.
                leftScreen = Utilities.boundToRange(getCurrentPage() - 1, 0, rightScreen);
                rightScreen = Utilities.boundToRange(getCurrentPage() + 1,
                        leftScreen, getPageCount() - 1);
            }

            if (leftScreen == rightScreen) {
                // make sure we're caching at least two pages always
                if (rightScreen < screenCount - 1) {
                    rightScreen++;
                } else if (leftScreen > 0) {
                    leftScreen--;
                }
            }

            for (int i = 0; i < screenCount; i++) {
                final CellLayout layout = (CellLayout) getPageAt(i);
                // enable layers between left and right screen inclusive.
                boolean enableLayer = leftScreen <= i && i <= rightScreen;
                layout.enableHardwareLayer(enableLayer);
            }
        }
    }

    public void onWallpaperTap(MotionEvent ev) {
        if (mLauncher.getWorkspaceSelection().isActive()) return;
        final int[] position = mTempXY;
        getLocationOnScreen(position);

        int pointerIndex = ev.getActionIndex();
        position[0] += (int) ev.getX(pointerIndex);
        position[1] += (int) ev.getY(pointerIndex);

        mWallpaperManager.sendWallpaperCommand(getWindowToken(),
                ev.getAction() == MotionEvent.ACTION_UP
                        ? WallpaperManager.COMMAND_TAP : WallpaperManager.COMMAND_SECONDARY_TAP,
                position[0], position[1], 0, null);
    }

    private void onStartStateTransition() {
        cancelLoop();
        mIsSwitchingState = true;
        mTransitionProgress = 0;

        updateChildrenLayersEnabled();
    }

    private void onEndStateTransition() {
        mIsSwitchingState = false;
        mForceDrawAdjacentPages = false;
        mTransitionProgress = 1;

        updateChildrenLayersEnabled();
        updateAccessibilityFlags();
        sortPagesIfPending();
    }

    /**
     * Sets the current workspace {@link LauncherState} and updates the UI without any animations
     */
    @Override
    public void setState(LauncherState toState) {
        onStartStateTransition();
        mLauncher.getStateManager().getState().onLeavingState(mLauncher, toState);
        mStateTransitionAnimation.setState(toState);
        onEndStateTransition();
    }

    /**
     * Sets the current workspace {@link LauncherState}, then animates the UI
     */
    @Override
    public void setStateWithAnimation(
            LauncherState toState, StateAnimationConfig config, PendingAnimation animation) {
        StateTransitionListener listener = new StateTransitionListener();
        mLauncher.getStateManager().getState().onLeavingState(mLauncher, toState);
        mStateTransitionAnimation.setStateWithAnimation(toState, config, animation);

        // Invalidate the pages now, so that we have the visible pages before the
        // animation is started
        if (toState.hasFlag(FLAG_MULTI_PAGE)) {
            mForceDrawAdjacentPages = true;
        }
        invalidate(); // This will call dispatchDraw(), which calls getVisiblePages().

        ValueAnimator stepAnimator = ValueAnimator.ofFloat(0, 1);
        stepAnimator.addUpdateListener(listener);
        stepAnimator.addListener(listener);
        animation.add(stepAnimator);
    }

    public WorkspaceStateTransitionAnimation getStateTransitionAnimation() {
        return mStateTransitionAnimation;
    }

    public void updateAccessibilityFlags() {
        // TODO: Update the accessibility flags appropriately when dragging.
        boolean editingPages = mLauncher.isInState(EDIT_MODE)
                && !mLauncher.getWorkspaceSelection().isSelecting();
        if (editingPages && hasFocus()) clearFocus();
        int accessibilityFlag = editingPages
                || mLauncher.getStateManager().getState().hasFlag(FLAG_WORKSPACE_INACCESSIBLE)
                ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                : IMPORTANT_FOR_ACCESSIBILITY_AUTO;
        if (!mLauncher.getAccessibilityDelegate().isInAccessibleDrag()) {
            int total = getPageCount();
            for (int i = 0; i < total; i++) {
                updateAccessibilityFlags(accessibilityFlag, (CellLayout) getPageAt(i));
            }
            setImportantForAccessibility(accessibilityFlag);
        }
    }

    @Override
    public AccessibilityNodeInfo createAccessibilityNodeInfo() {
        if (getImportantForAccessibility() == IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) {
            // TAPL tests verify that workspace is not present in Overview and AllApps states.
            // TAPL can work only if UIDevice is set up as setCompressedLayoutHeirarchy(false).
            // Hiding workspace from the tests when it's
            // IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS.
            return AccessibilityNodeInfo.obtain();
        }
        return super.createAccessibilityNodeInfo();
    }

    private void updateAccessibilityFlags(int accessibilityFlag, CellLayout page) {
        page.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        page.getShortcutsAndWidgets().setImportantForAccessibility(accessibilityFlag);
        page.setContentDescription(null);
        page.setAccessibilityDelegate(null);
    }

    public void startDrag(CellInfo cellInfo, DragOptions options) {
        View child = cellInfo.cell;

        mDragInfo = cellInfo;
        // A scaled or rotated icon stays on the workspace. The drag bitmap would clip it.
        if (!WorkspaceFreeMode.viewIsTransformed(child)) {
            child.setVisibility(INVISIBLE);
        }

        if (options.isAccessibleDrag) {
            mAccessibilityDragListener =
                    new AccessibleDragListenerAdapter(this, WorkspaceAccessibilityHelper::new) {
                        @Override
                        protected void enableAccessibleDrag(boolean enable,
                                @Nullable DragObject dragObject) {
                            super.enableAccessibleDrag(enable, dragObject);
                            setEnableForLayout(mLauncher.getHotseat(), enable);
                            if (enable && dragObject != null
                                    && dragObject.dragInfo instanceof LauncherAppWidgetInfo) {
                                mLauncher.getHotseat().setImportantForAccessibility(
                                        IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                            }
                        }
                    };
        }

        beginDragShared(child, this, options);
    }

    public void beginDragShared(View child, DragSource source, DragOptions options) {
        Object dragObject = child.getTag();
        if (!(dragObject instanceof ItemInfo)) {
            String msg = "Drag started with a view that has no tag set. This "
                    + "will cause a crash (issue 11627249) down the line. "
                    + "View: " + child + "  tag: " + child.getTag();
            throw new IllegalStateException(msg);
        }
        beginDragShared(child, null, source, (ItemInfo) dragObject,
                new DragPreviewProvider(child), options);
    }

    // Gets ClipData to used for system drag if dragging the item is expected to start a system
    // drag. Returns null otherwise.
    @Nullable
    private ClipData getClipDataForSystemDrag(ItemInfo item) {
        if (!enableSystemDragToOtherApps()) {
            return null;
        }

        if (HomeScreenFilesUtilsKt.isFileSystemItem(item)) {
            final HomeScreenFile file = HomeScreenFilesUtilsKt.getHomeScreenFile(item);
            if (file == null) {
                return null;
            }
            return new ClipData(
                    /* label= */ "",
                    new String[]{file.getMimeType()},
                    new ClipData.Item(file.getUri()));

        }

        if (!enableTaskbarDragAndDrop()) {
            return null;
        }
        String internalMimeType = BaseItemDragListener.getInternalMimeTypeForItem(item);
        if (internalMimeType == null) {
            return null;
        }

        ClipDescription clipDescription = new ClipDescription("", new String[]{internalMimeType});
        Intent intent = new Intent();
        Bundle wrappedItem = new Bundle();
        wrappedItem.putBinder(BaseItemDragListener.EXTRA_WRAPPED_ITEM_INFO,
                ObjectWrapper.wrap(item));
        intent.putExtra(BaseItemDragListener.EXTRA_WRAPPED_ITEM_INFO, wrappedItem);

        return new ClipData(clipDescription, new ClipData.Item(intent));
    }

    /**
     * Core functionality for beginning a drag operation for an item that will be dropped within
     * the workspace
     */
    public DragView beginDragShared(View child, DraggableView draggableView, DragSource source,
            ItemInfo dragObject, DragPreviewProvider previewProvider, DragOptions dragOptions) {
        float iconScale = 1f;
        if (child instanceof BubbleTextView) {
            Drawable icon = ((BubbleTextView) child).getIcon();
            if (icon instanceof FastBitmapDrawable) {
                iconScale = ((FastBitmapDrawable) icon).getAnimatedScale();
            }
        }

        // Clear the pressed state if necessary
        child.clearFocus();
        child.setPressed(false);
        if (child instanceof BubbleTextView) {
            BubbleTextView icon = (BubbleTextView) child;
            icon.clearPressedBackground();
        }

        if (draggableView == null && child instanceof DraggableView) {
            draggableView = (DraggableView) child;
        }

        final View contentView = previewProvider.getContentView();
        final float scale;
        // The draggable drawable follows the touch point around on the screen
        final Drawable drawable;
        if (contentView == null) {
            drawable = previewProvider.createDrawable();
            scale = previewProvider.getScaleAndPosition(drawable, mTempXY);
        } else {
            drawable = null;
            scale = previewProvider.getScaleAndPosition(contentView, mTempXY);
        }

        int dragLayerX = mTempXY[0];
        int dragLayerY = mTempXY[1];

        Rect dragRect = new Rect();

        if (draggableView != null) {
            draggableView.getSourceVisualDragBounds(dragRect);
            dragLayerY += dragRect.top;
        }


        if (child.getParent() instanceof ShortcutAndWidgetContainer) {
            mDragSourceInternal = (ShortcutAndWidgetContainer) child.getParent();
        }

        if (child.getTag() instanceof ItemInfo item) {
            if (child instanceof BubbleTextView && !HomeScreenFilesUtilsKt.isFileSystemItem(item)) {
                BubbleTextView btv = (BubbleTextView) child;
                if (!dragOptions.isAccessibleDrag && !dragOptions.isMouseDrag) {
                    dragOptions.preDragCondition =
                            btv.startLongPressAction(mLauncher.getPopupControllerForAppIcons());
                }
                if (btv.isDisplaySearchResult()) {
                    dragOptions.preDragEndScale = (float) mAllAppsIconSize / btv.getIconSize();
                }
            } else if (((child instanceof Poppable
                            && (Flags.homeScreenEditImprovements() || isHomeFolderIcon(child)
                                    || isListFolderIcon(child)))
                    || HomeScreenFilesUtilsKt.isFileSystemItem(item))
                    && !dragOptions.isAccessibleDrag && !dragOptions.isMouseDrag) {
                Popup popup = mLauncher.getPopupControllerForHomeScreenItems()
                        .show(child);
                if (popup != null) {
                    dragOptions.preDragCondition = popup.createPreDragCondition();
                }
            }
        }

        if (dragOptions.preDragCondition != null) {
            int xDragOffSet = dragOptions.preDragCondition.getDragOffset().x;
            int yDragOffSet = dragOptions.preDragCondition.getDragOffset().y;
            if (xDragOffSet != 0 || yDragOffSet != 0) {
                dragLayerX += xDragOffSet;
                dragLayerY += yDragOffSet;
            }
        }

        DragView dv = null;
        // TODO(458058227): Move this entire code block to [DragController].
        final ClipData systemDragClipData = getClipDataForSystemDrag(dragObject);
        if (systemDragClipData != null) {
            dv = mLauncher.getActivityComponent().getSystemDragController().startDrag(
                    new SystemDragParams(
                            systemDragClipData,
                            HomeScreenFilesUtilsKt.isFileSystemItem(dragObject)
                                    ? DRAG_FLAG_GLOBAL | DRAG_FLAG_GLOBAL_URI_READ
                                            | DRAG_FLAG_GLOBAL_URI_WRITE
                                    : DRAG_FLAG_GLOBAL_SAME_APPLICATION,
                            /*closeAllOpenViews=*/ false,
                            requireNonNull(drawable),
                            dragObject,
                            dragLayerX,
                            dragLayerY,
                            dragOptions,
                            dragRect,
                            source,
                            /*dragViewScaleOnDrop=*/ scale,
                            requireNonNull(draggableView),
                            /*initialDragViewScale=*/ scale * iconScale));
        }

        if (dv == null) {
            if (contentView != null) {
                if (Flags.homeScreenEditImprovements()
                        && ((ItemInfo) child.getTag()).itemType == ITEM_TYPE_APPWIDGET
                        && mDragController instanceof LauncherDragController dragController
                        && !WorkspaceFreeMode.isEnabled(mLauncher)) {
                    dragOptions.deferDragToPreDragEnd = true;
                    dragOptions.preDragEndScale = (contentView.getMeasuredWidth()
                            + dragController.getWidgetDragScalePx(null, contentView, dragObject))
                            / contentView.getMeasuredWidth();
                }
                dv = mDragController.startDrag(
                        contentView,
                        draggableView,
                        dragLayerX,
                        dragLayerY,
                        source,
                        dragObject,
                        dragRect,
                        scale * iconScale,
                        scale,
                        dragOptions);
            } else {
                if (Flags.homeScreenEditImprovements()
                        && child.getTag() instanceof ItemInfo childItemInfo
                        && childItemInfo.itemType == ITEM_TYPE_APPWIDGET
                        && mDragController instanceof LauncherDragController dragController
                        && !WorkspaceFreeMode.isEnabled(mLauncher)) {
                    dragOptions.preDragEndScale = (drawable.getIntrinsicWidth()
                            + dragController.getWidgetDragScalePx(drawable, null, dragObject))
                            / drawable.getIntrinsicWidth();
                }
                dv = mDragController.startDrag(
                        drawable,
                        draggableView,
                        dragLayerX,
                        dragLayerY,
                        source,
                        dragObject,
                        dragRect,
                        scale * iconScale,
                        scale,
                        dragOptions);
            }
        }

        return dv;
    }

    private boolean transitionStateShouldAllowDrop() {
        return (!isSwitchingState() || mTransitionProgress > ALLOW_DROP_TRANSITION_PROGRESS) &&
                workspaceIconsCanBeDragged();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean acceptDrop(DragObject d) {
        // If it's an external drop (e.g. from All Apps), check if it should be accepted
        CellLayout dropTargetLayout = mDropToLayout;
        if (d.dragSource != this) {
            // Don't accept the drop if we're not over a valid drop target at time of drop
            if (dropTargetLayout == null) {
                return false;
            }
            if (!transitionStateShouldAllowDrop()) return false;

            // Reject system-level drops if we cannot handle the payload.
            if (d.dragInfo instanceof SystemDragItemInfo dragInfo) {
                final SystemDragItemInfo.Payload payload = dragInfo.getPayload();
                if (!payload.isAcceptable()) {
                    return false;
                }
                // NOTE: Workspace currently only supports dropping URIs.
                if (!(payload instanceof SystemDragItemInfo.UriListPayload uriListPayload)
                        || !HomeScreenFilesProvider.INSTANCE
                                .get(mLauncher)
                                .canMoveToHomeScreen(uriListPayload.getUriList())) {
                    return false;
                }
            }

            mDragViewVisualCenter = d.getVisualCenter(mDragViewVisualCenter);

            // We want the point to be mapped to the dragTarget.
            mapPointFromDropLayout(dropTargetLayout, mDragViewVisualCenter);

            int spanX;
            int spanY;
            if (mDragInfo != null) {
                final CellInfo dragCellInfo = mDragInfo;
                spanX = dragCellInfo.spanX;
                spanY = dragCellInfo.spanY;
            } else {
                spanX = d.dragInfo.spanX;
                spanY = d.dragInfo.spanY;
            }

            if (shouldCollapseFolderForHotseat(d.dragInfo, dropTargetLayout)) {
                spanX = spanY = 1;
            }

            int minSpanX = spanX;
            int minSpanY = spanY;
            if (d.dragInfo instanceof PendingAddWidgetInfo) {
                minSpanX = ((PendingAddWidgetInfo) d.dragInfo).minSpanX;
                minSpanY = ((PendingAddWidgetInfo) d.dragInfo).minSpanY;
            }

            // A folder is made with the icon under the middle of a large one.
            boolean largeIcon = spanX > 1 && HomeIconSpan.isLarge(d.dragInfo);
            mTargetCell = findNearestArea((int) mDragViewVisualCenter[0],
                    (int) mDragViewVisualCenter[1], largeIcon ? 1 : minSpanX,
                    largeIcon ? 1 : minSpanY, dropTargetLayout, mTargetCell);
            if (WorkspaceFreeMode.isActive(dropTargetLayout)) {
                View dropOver = WorkspaceFreeMode.findDropOverView(dropTargetLayout,
                        mDragViewVisualCenter[0], mDragViewVisualCenter[1],
                        mDragInfo != null ? mDragInfo.cell : null);
                float distance = dropOver == null ? Float.MAX_VALUE
                        : WorkspaceFreeMode.distanceToViewCenter(dropTargetLayout, dropOver,
                                mDragViewVisualCenter);
                if (mCreateUserFolderOnDrop && willCreateUserFolder(d.dragInfo, dropOver, true)
                        && distance <= WorkspaceFreeMode.folderCreationRadius(dropTargetLayout,
                                dropOver)) {
                    return true;
                }
                if (mAddToExistingFolderOnDrop && willAddToExistingUserFolder(d.dragInfo, dropOver)
                        && distance <= WorkspaceFreeMode.folderCreationRadius(dropTargetLayout,
                                dropOver)) {
                    return true;
                }
            } else {
                float distance = dropTargetLayout.getDistanceFromWorkspaceCellVisualCenter(
                        mDragViewVisualCenter[0], mDragViewVisualCenter[1], mTargetCell);
                if (mCreateUserFolderOnDrop && willCreateUserFolder(d.dragInfo,
                        dropTargetLayout, mTargetCell, distance, true)) {
                    return true;
                }

                if (mAddToExistingFolderOnDrop && willAddToExistingUserFolder(d.dragInfo,
                        dropTargetLayout, mTargetCell, distance)) {
                    return true;
                }
            }

            int[] resultSpan = new int[2];
            mTargetCell = dropTargetLayout.performReorder((int) mDragViewVisualCenter[0],
                    (int) mDragViewVisualCenter[1], minSpanX, minSpanY, spanX, spanY,
                    largeIcon && mDragInfo != null ? mDragInfo.cell : null, mTargetCell,
                    resultSpan, CellLayout.MODE_ACCEPT_DROP);
            boolean foundCell = mTargetCell[0] >= 0 && mTargetCell[1] >= 0;

            // Don't accept the drop if there's no room for the item
            if (!foundCell) {
                onNoCellFound(dropTargetLayout, d.dragInfo, d.logInstanceId);
                return false;
            }
        }

        int screenId = getCellLayoutId(dropTargetLayout);
        if (Workspace.EXTRA_EMPTY_SCREEN_IDS.contains(screenId)) {
            return !commitExtraEmptyScreens().isEmpty();
        }

        return true;
    }

    boolean willCreateUserFolder(ItemInfo info, CellLayout target, int[] targetCell,
                                 float distance, boolean considerTimeout) {
        if (distance > target.getFolderCreationRadius(targetCell)) return false;
        View dropOverView = target.getChildAt(targetCell[0], targetCell[1]);
        return willCreateUserFolder(info, dropOverView, considerTimeout);
    }

    boolean willCreateUserFolder(ItemInfo info, View dropOverView, boolean considerTimeout) {
        if (dropOverView != null && !WorkspaceFreeMode.canMergeIntoNewFolder(info, dropOverView)) {
            return false;
        }
        if (dropOverView != null) {
            CellLayoutLayoutParams lp = (CellLayoutLayoutParams) dropOverView.getLayoutParams();
            if (lp.useTmpCoords && (lp.getTmpCellX() != lp.getCellX()
                    || lp.getTmpCellY() != lp.getCellY())) {
                return false;
            }
        }

        boolean hasntMoved = false;
        if (mDragInfo != null) {
            hasntMoved = dropOverView == mDragInfo.cell;
        }

        if (dropOverView == null || hasntMoved || (considerTimeout && !mCreateUserFolderOnDrop)) {
            return false;
        }

        boolean aboveShortcut = Folder.willAccept(dropOverView.getTag())
                && ((ItemInfo) dropOverView.getTag()).container != CONTAINER_HOTSEAT_PREDICTION;
        boolean willBecomeShortcut = FolderInfo.willAcceptItemType(info.itemType);

        return (aboveShortcut && willBecomeShortcut);
    }

    private boolean isWithinFolderDropArea(
            FolderIcon folderIcon, CellLayout target, int[] targetCell, float distance) {
        if (!folderIcon.isMultiSpanFolder()) {
            return distance <= target.getFolderCreationRadius(targetCell);
        }

        mTempFXY[0] = mDragViewVisualCenter[0];
        mTempFXY[1] = mDragViewVisualCenter[1];
        Utilities.mapCoordInSelfToDescendant(folderIcon, target, mTempFXY);

        return folderIcon.isPointInBackground(mTempFXY[0], mTempFXY[1]);
    }

    boolean willAddToExistingUserFolder(
            ItemInfo dragInfo, CellLayout target, int[] targetCell, float distance) {
        View dropOverView = target.getChildAt(targetCell[0], targetCell[1]);

        if (dropOverView instanceof FolderIcon folderIcon) {
            if (!isWithinFolderDropArea(folderIcon, target, targetCell, distance)) {
                return false;
            }
        } else if (distance > target.getFolderCreationRadius(targetCell)) {
            // Other drop targets (e.g. file system folders) use the standard creation radius.
            return false;
        }

        return willAddToExistingUserFolder(dragInfo, dropOverView);
    }

    boolean willAddToExistingUserFolder(ItemInfo dragInfo, View dropOverView) {
        if (dropOverView != null) {
            CellLayoutLayoutParams lp = (CellLayoutLayoutParams) dropOverView.getLayoutParams();
            if (lp.useTmpCoords && (lp.getTmpCellX() != lp.getCellX()
                    || lp.getTmpCellY() != lp.getCellY())) {
                return false;
            }
        }

        if (dropOverView instanceof FolderIcon) {
            FolderIcon fi = (FolderIcon) dropOverView;
            if (fi.acceptDrop(dragInfo)) {
                return true;
            }
        }

        if (enableFileSystemFoldersAsDropTargets()
                && dropOverView != null
                && dropOverView.getTag() instanceof ItemInfo dropOverInfo
                && dropOverInfo.itemType == ITEM_TYPE_FILE_SYSTEM_FOLDER) {
            final boolean hasMoved = mDragInfo == null || dropOverView != mDragInfo.cell;
            if (hasMoved && (dragInfo.itemType == ITEM_TYPE_SYSTEM_DRAG
                    || HomeScreenFilesUtilsKt.isFileSystemItem(dragInfo))) {
                return true;
            }
        }

        return false;
    }

    boolean createUserFolderIfNecessary(View newView, int container, CellLayout target,
            int[] targetCell, float distance, boolean external, DragObject d) {
        if (distance > target.getFolderCreationRadius(targetCell)) return false;
        View v = target.getChildAt(targetCell[0], targetCell[1]);
        return createUserFolderIfNecessary(newView, container, target, v, distance, external, d);
    }

    boolean createUserFolderIfNecessary(View newView, int container, CellLayout target, View v,
            float distance, boolean external, DragObject d) {
        if (v == null) return false;
        if (newView.getTag() instanceof ItemInfo source
                && !WorkspaceFreeMode.canMergeIntoNewFolder(source, v)) {
            return false;
        }
        CellLayoutLayoutParams destLp = (CellLayoutLayoutParams) v.getLayoutParams();
        int[] targetCell = new int[]{destLp.getCellX(), destLp.getCellY()};
        float folderRadius = WorkspaceFreeMode.isActive(target)
                ? WorkspaceFreeMode.folderCreationRadius(target, v)
                : target.getFolderCreationRadius(targetCell);
        if (distance > folderRadius) return false;

        boolean hasntMoved = mDragInfo != null && v == mDragInfo.cell;

        if (hasntMoved || !mCreateUserFolderOnDrop) return false;
        mCreateUserFolderOnDrop = false;
        final int screenId = getCellLayoutId(target);

        boolean aboveShortcut = Folder.willAccept(v.getTag());
        boolean willBecomeShortcut = Folder.willAccept(newView.getTag());

        if (aboveShortcut && willBecomeShortcut) {
            ItemInfo sourceInfo = (ItemInfo) newView.getTag();
            ItemInfo destInfo = (ItemInfo) v.getTag();
            int destFreeX = destInfo.freeX;
            int destFreeY = destInfo.freeY;
            boolean destHadFree = destInfo.hasFreePosition();
            if (!destHadFree && WorkspaceFreeMode.isActive(target)) {
                WorkspaceFreeMode.setFromView(destInfo, v);
                destFreeX = destInfo.freeX;
                destFreeY = destInfo.freeY;
                destHadFree = destInfo.hasFreePosition();
            }
            // if the drag started here, we need to remove it from the workspace
            if (!external) {
                getParentCellLayoutForView(newView).removeView(newView);
            }

            Rect folderLocation = new Rect();
            float scale = mLauncher.getDragLayer().getDescendantRectRelativeToSelf(v, folderLocation);
            target.removeView(v);
            mStatsLogManager.logger().withItemInfo(destInfo).withInstanceId(d.logInstanceId)
                    .log(LauncherEvent.LAUNCHER_ITEM_DROP_FOLDER_CREATED);
            FolderInfo folderInfo = new FolderInfo();
            if (container == CONTAINER_DESKTOP && HomeIconSpan.isLarge(destInfo)) {
                folderInfo.spanX = folderInfo.minSpanX = destInfo.spanX;
                folderInfo.spanY = folderInfo.minSpanY = destInfo.spanY;
            }
            if (destHadFree) {
                folderInfo.freeX = destFreeX;
                folderInfo.freeY = destFreeY;
            }
            if (mLauncher.getModelWriter() instanceof ModelWriter writer
                    && destInfo.id != ItemInfo.NO_ID) {
                writer.createFolderOnIcon(folderInfo, destInfo, container, screenId,
                        targetCell[0], targetCell[1]);
            } else {
                mLauncher.getModelWriter().addItemToDatabase(folderInfo, container, screenId,
                        targetCell[0], targetCell[1]);
            }
            FolderIcon fi = mLauncher.addFolder(target, folderInfo);
            if (WorkspaceFreeMode.isActive(target)) {
                WorkspaceFreeMode.bringDroppedToFront(target, fi);
            }
            if (destHadFree || WorkspaceFreeMode.isActive(target)) {
                mLauncher.getModelWriter().updateItemInDatabase(folderInfo);
            }
            destInfo.cellX = -1;
            destInfo.cellY = -1;
            sourceInfo.cellX = -1;
            sourceInfo.cellY = -1;

            // If the dragView is null, we can't animate
            boolean animate = d != null;
            if (animate) {
                // In order to keep everything continuous, we hand off the currently rendered
                // folder background to the newly created icon. This preserves animation state.
                fi.setFolderBackground(mFolderCreateBg);
                mFolderCreateBg = new PreviewBackground(getContext());
                fi.performCreateAnimation(destInfo, v, sourceInfo, d, folderLocation, scale);
            } else {
                fi.prepareCreateAnimation(v);
                fi.getFolder().addFolderContent(destInfo);
                fi.getFolder().addFolderContent(sourceInfo);
            }
            return true;
        }
        return false;
    }

    boolean addToExistingFolderIfNecessary(View newView, CellLayout target, int[] targetCell,
            float distance, DragObject d, boolean external) {
        View dropOverView = target.getChildAt(targetCell[0], targetCell[1]);
        if (dropOverView instanceof FolderIcon folderIcon) {
            if (!isWithinFolderDropArea(folderIcon, target, targetCell, distance)) {
                return false;
            }
        } else if (distance > target.getFolderCreationRadius(targetCell)) {
            return false;
        }
        return addToExistingFolderIfNecessary(newView, target, dropOverView, distance, d, external);
    }

    boolean addToExistingFolderIfNecessary(View newView, CellLayout target, View dropOverView,
            float distance, DragObject d, boolean external) {
        if (dropOverView == null) return false;
        CellLayoutLayoutParams lp = (CellLayoutLayoutParams) dropOverView.getLayoutParams();
        int[] targetCell = new int[]{lp.getCellX(), lp.getCellY()};
        if (dropOverView instanceof FolderIcon folderIcon) {
            // A wide folder is still a valid drop target away from the nearest cell center.
            if (!isWithinFolderDropArea(folderIcon, target, targetCell, distance)) {
                return false;
            }
        } else {
            float folderRadius = WorkspaceFreeMode.isActive(target)
                    ? WorkspaceFreeMode.folderCreationRadius(target, dropOverView)
                    : target.getFolderCreationRadius(targetCell);
            if (distance > folderRadius) return false;
        }
        return addToKnownFolderIfNecessary(dropOverView, newView, d, external);
    }

    boolean addToKnownFolderIfNecessary(View dropOverView, View newView, DragObject d,
            boolean external) {
        if (!mAddToExistingFolderOnDrop) return false;
        mAddToExistingFolderOnDrop = false;

        return addToExistingFolder(dropOverView, newView, d, external);
    }

    boolean addToExistingFolder(View dropOverView, View newView, DragObject d, boolean external) {
        if (dropOverView instanceof FolderIcon) {
            FolderIcon fi = (FolderIcon) dropOverView;
            if (fi.acceptDrop(d.dragInfo)) {
                mStatsLogManager.logger().withItemInfo(fi.mInfo).withInstanceId(d.logInstanceId)
                        .log(LauncherEvent.LAUNCHER_ITEM_DROP_COMPLETED_ON_FOLDER_ICON);
                fi.onDrop(d, false /* itemReturnedOnFailedDrop */);
                // if the drag started here, we need to remove it from the workspace
                if (!external) {
                    getParentCellLayoutForView(newView).removeView(newView);
                }
                return true;
            }
        }

        if (enableFileSystemFoldersAsDropTargets()
                && dropOverView != null
                && dropOverView.getTag() instanceof ItemInfo dropOverInfo
                && dropOverInfo.itemType == ITEM_TYPE_FILE_SYSTEM_FOLDER) {
            final List<Uri> uriList;

            if (d.originalDragInfo instanceof SystemDragItemInfo dragInfo
                    && dragInfo.getPayload() instanceof SystemDragItemInfo.UriListPayload payload) {
                uriList = payload.getUriList();
            } else {
                final HomeScreenFile file = HomeScreenFilesUtilsKt.getHomeScreenFile(d.dragInfo);
                uriList = file != null ? Collections.singletonList(file.getUri()) : null;
            }

            if (uriList != null) {
                final String relativeFolderPath =
                        requireNonNull(HomeScreenFilesUtilsKt.getHomeScreenFile(dropOverInfo))
                                .getDisplayName();

                final List<CompletableFuture<Boolean>> results =
                        HomeScreenFilesProvider.INSTANCE.get(mLauncher)
                                .moveToHomeScreen(uriList,
                                        HomeScreenFilesUpdate.Extras.builder()
                                                .findSpaceStartingFrom(new WorkspaceItemCoordinates(
                                                        dropOverInfo.screenId, dropOverInfo.cellX,
                                                        dropOverInfo.cellY, dropOverInfo.container))
                                                .build(),
                                        relativeFolderPath);

                runOnFirstFailure(
                        results,
                        () -> mLauncher.runOnUiThread(() ->
                                Toast.makeText(
                                        mLauncher,
                                        R.string.something_went_wrong,
                                        Toast.LENGTH_SHORT).show()));

                if (mDragInfo != null) {
                    getParentCellLayoutForView(mDragInfo.cell).removeView(mDragInfo.cell);
                }

                if (d.dragView != null) {
                    mLauncher.getDragLayer().animateViewIntoPosition(
                            d.dragView, /*pos=*/ new int[]{0, 0}, /*alpha=*/ 0.0f,
                            /*scaleX=*/ 0.0f, /*scaleY=*/ 0.0f,
                            DragLayer.ANIMATION_END_DISAPPEAR,
                            /*onFinishRunnable=*/ null, /*duration=*/ 0);
                }

                return true;
            }
        }

        return false;
    }

    @Override
    public void prepareAccessibilityDrop() {}

    @Override
    public void onDrop(final DragObject d, DragOptions options) {
        mDragViewVisualCenter = d.getVisualCenter(mDragViewVisualCenter);
        CellLayout dropTargetLayout = mDropToLayout;

        // We want the point to be mapped to the dragTarget.
        if (dropTargetLayout != null) {
            mapPointFromDropLayout(dropTargetLayout, mDragViewVisualCenter);
        }

        boolean droppedOnOriginalCell = false;

        boolean snappedToNewPage = false;
        boolean resizeOnDrop = false;
        ItemInfo resizedStack = null;
        Runnable onCompleteRunnable = null;
        if (d.dragSource != this || mDragInfo == null) {
            final int[] touchXY = new int[]{(int) mDragViewVisualCenter[0],
                    (int) mDragViewVisualCenter[1]};
            onDropExternal(touchXY, dropTargetLayout, d);
        } else {
            final View cell = mDragInfo.cell;
            if (mDragInfo != null) {
                int sourceScreenId = mDragInfo.screenId;
                int sourcePageIndex = getPageIndexForScreenId(sourceScreenId);
                // Now you have the source page index
                boolean deferAccessibilityFocus = willPageBeEmptyAfterItemRemoval(sourcePageIndex);
                View movedItemCell = cell;
                mMoveItemA11yState = new MoveItemA11yState(
                    /* movedItemCell= */ movedItemCell,
                    /* deferAccessibilityFocus= */ deferAccessibilityFocus);
            }
            boolean droppedOnOriginalCellDuringTransition = false;
            if (dropTargetLayout != null && !d.cancelled) {
                // Move internally
                boolean hasMovedLayouts = (getParentCellLayoutForView(cell) != dropTargetLayout);
                boolean hasMovedIntoHotseat = mLauncher.isHotseatLayout(dropTargetLayout);
                if (hasMovedIntoHotseat) {
                    WorkspaceFreeMode.abandonTransformedDrag(cell);
                }
                boolean placedTransformed = !hasMovedIntoHotseat
                        && WorkspaceFreeMode.placeTransformedDrag(
                                cell, dropTargetLayout, d.dragInfo,
                                getCellLayoutId(dropTargetLayout));
                if (placedTransformed) {
                    // The icon already sits on this page, under the finger.
                    hasMovedLayouts = false;
                }
                int container = hasMovedIntoHotseat ? CONTAINER_HOTSEAT : CONTAINER_DESKTOP;
                int screenId = (mTargetCell[0] < 0) ?
                        mDragInfo.screenId : getCellLayoutId(dropTargetLayout);
                int spanX = mDragInfo != null ? mDragInfo.spanX : 1;
                int spanY = mDragInfo != null ? mDragInfo.spanY : 1;
                boolean collapseFolder = shouldCollapseFolderForHotseat(d.dragInfo, dropTargetLayout);
                if (collapseFolder) {
                    spanX = spanY = 1;
                }
                // First we find the cell nearest to point at which the item is
                // dropped, without any consideration to whether there is an item there.

                boolean largeIcon = spanX > 1 && HomeIconSpan.isLarge(d.dragInfo);
                mTargetCell = findNearestArea((int) mDragViewVisualCenter[0], (int)
                        mDragViewVisualCenter[1], largeIcon ? 1 : spanX, largeIcon ? 1 : spanY,
                        dropTargetLayout, mTargetCell);
                boolean freeLayout = WorkspaceFreeMode.isActive(dropTargetLayout)
                        && !hasMovedIntoHotseat;
                boolean createdOrAddedToFolder;
                if (freeLayout) {
                    // The drag image of a scaled icon is not where the icon is. Hit-test the
                    // icon that is actually under the finger.
                    float[] folderPoint = mDragViewVisualCenter;
                    if (placedTransformed) {
                        folderPoint = new float[] {
                                cell.getX() + cell.getWidth() / 2f,
                                cell.getY() + cell.getHeight() / 2f};
                    }
                    View dropOver = WorkspaceFreeMode.findDropOverView(dropTargetLayout,
                            folderPoint[0], folderPoint[1], cell);
                    float distance = dropOver == null ? Float.MAX_VALUE
                            : WorkspaceFreeMode.distanceToViewCenter(dropTargetLayout, dropOver,
                                    folderPoint);
                    createdOrAddedToFolder = dropOver != null
                            && (createUserFolderIfNecessary(cell, container, dropTargetLayout,
                                    dropOver, distance, false, d)
                            || addToExistingFolderIfNecessary(cell, dropTargetLayout, dropOver,
                                    distance, d, false));
                } else {
                    float distance = dropTargetLayout.getDistanceFromWorkspaceCellVisualCenter(
                            mDragViewVisualCenter[0], mDragViewVisualCenter[1], mTargetCell);
                    createdOrAddedToFolder = createUserFolderIfNecessary(cell, container,
                            dropTargetLayout, mTargetCell, distance, false, d)
                            || addToExistingFolderIfNecessary(cell, dropTargetLayout, mTargetCell,
                            distance, d, false);
                }
                if (createdOrAddedToFolder) {
                    if (!mLauncher.isInState(EDIT_MODE)) {
                        mLauncher.getStateManager().goToState(NORMAL, SPRING_LOADED_EXIT_DELAY);
                    }
                    return;
                }

                if (largeIcon) {
                    mTargetCell = findNearestArea((int) mDragViewVisualCenter[0],
                            (int) mDragViewVisualCenter[1], spanX, spanY, dropTargetLayout,
                            mTargetCell);
                }

                // Aside from the special case where we're dropping a shortcut onto a shortcut,
                // we need to find the nearest cell location that is vacant
                ItemInfo item = d.dragInfo;
                int minSpanX = spanX;
                int minSpanY = spanY;
                if (cell instanceof WidgetStackView stack && stack.getResize() != null) {
                    minSpanX = stack.getResize().getLimits().minSpanX;
                    minSpanY = stack.getResize().getLimits().minSpanY;
                } else if (!collapseFolder && !largeIcon
                        && canUseMinSpan(mLauncher.getModel(), item)) {
                    minSpanX = item.minSpanX;
                    minSpanY = item.minSpanY;
                }

                CellPos originalPresenterPos = getCellPosMapper().mapModelToPresenter(item);
                droppedOnOriginalCell = originalPresenterPos.screenId == screenId
                        && item.container == container
                        && originalPresenterPos.cellX == mTargetCell[0]
                        && originalPresenterPos.cellY == mTargetCell[1];
                droppedOnOriginalCellDuringTransition = droppedOnOriginalCell && mIsSwitchingState;

                // When quickly moving an item, a user may accidentally rearrange their
                // workspace. So instead we move the icon back safely to its original position.
                boolean returnToOriginalCellToPreventShuffling = !freeLayout
                        && !isFinishedSwitchingState()
                        && !droppedOnOriginalCellDuringTransition && !dropTargetLayout
                        .isRegionVacant(mTargetCell[0], mTargetCell[1], spanX, spanY);
                int[] resultSpan = new int[2];
                if (returnToOriginalCellToPreventShuffling) {
                    mTargetCell[0] = mTargetCell[1] = -1;
                } else if (freeLayout) {
                    // Nearest cell only. performReorder would push every icon that shares it.
                    resultSpan[0] = spanX;
                    resultSpan[1] = spanY;
                } else {
                    mTargetCell = dropTargetLayout.performReorder((int) mDragViewVisualCenter[0],
                            (int) mDragViewVisualCenter[1], minSpanX, minSpanY, spanX, spanY,
                            cell, mTargetCell, resultSpan, CellLayout.MODE_ON_DROP);
                }
                if (freeLayout) {
                    if (!placedTransformed
                            && !WorkspaceFreeMode.commitTransformedDrag(item, cell)) {
                        WorkspaceFreeMode.setFromVisualCenter(item, dropTargetLayout,
                                mDragViewVisualCenter[0], mDragViewVisualCenter[1], spanX, spanY,
                                cell);
                    }
                    mTargetCell[0] = item.cellX;
                    mTargetCell[1] = item.cellY;
                } else if (cell instanceof WidgetStackView && mTargetCell[0] >= 0
                        && (resultSpan[0] != spanX || resultSpan[1] != spanY)) {
                    // CellLayout submitted the resize with the other placements. Animate the
                    // destination without changing the model row before the transaction commits.
                    resizedStack = item.makeShallowCopy();
                    resizedStack.spanX = resultSpan[0];
                    resizedStack.spanY = resultSpan[1];
                    resizeOnDrop = true;
                } else {
                    item.clearFreePosition();
                }

                boolean foundCell = mTargetCell[0] >= 0 && mTargetCell[1] >= 0;

                // if the widget resizes on drop
                if (foundCell && resizedStack == null && (cell instanceof AppWidgetHostView) &&
                        (resultSpan[0] != item.spanX || resultSpan[1] != item.spanY)) {
                    resizeOnDrop = true;
                    item.spanX = resultSpan[0];
                    item.spanY = resultSpan[1];
                    AppWidgetHostView awhv = (AppWidgetHostView) cell;
                    WidgetSizeHandler.updateSizeRanges(awhv, resultSpan[0], resultSpan[1]);
                }

                if (foundCell) {
                    if (collapseFolder) {
                        item.spanX = item.spanY = 1;
                        item.minSpanX = item.minSpanY = 1;
                    }
                    int targetScreenIndex = getPageIndexForScreenId(screenId);
                    int snapScreen = getLeftmostVisiblePageForIndex(targetScreenIndex);
                    // On large screen devices two pages can be shown at the same time, and snap
                    // isn't needed if the source and target screens appear at the same time
                    if (snapScreen != mCurrentPage && !hasMovedIntoHotseat) {
                        snapToPage(snapScreen);
                        snappedToNewPage = true;
                    }
                    final ItemInfo info = (ItemInfo) cell.getTag();
                    if (largeIcon) {
                        HomeIconSpan.setSpan(item, resultSpan[0]);
                        HomeIconSpan.setSpan(info, resultSpan[0]);
                    }
                    if (info != item && resizedStack == null) {
                        info.freeX = item.freeX;
                        info.freeY = item.freeY;
                        info.freeScale = item.freeScale;
                        info.freeRotation = item.freeRotation;
                    }
                    if (freeLayout
                            && cell.getLayoutParams() instanceof CellLayoutLayoutParams curLp
                            && curLp.cellHSpan > 0 && curLp.cellVSpan > 0) {
                        item.spanX = curLp.cellHSpan;
                        item.spanY = curLp.cellVSpan;
                        info.spanX = curLp.cellHSpan;
                        info.spanY = curLp.cellVSpan;
                    }
                    if (hasMovedLayouts) {
                        // Reparent the view
                        CellLayout parentCell = getParentCellLayoutForView(cell);
                        if (parentCell != null) {
                            parentCell.removeView(cell);
                        } else if (mDragInfo.cell instanceof LauncherAppWidgetHostView) {
                            d.dragView.detachContentView(/* reattachToPreviousParent= */ false);
                        } else if (FeatureFlags.IS_STUDIO_BUILD) {
                            throw new NullPointerException("mDragInfo.cell has null parent");
                        }
                        ItemInfo size = resizedStack != null ? resizedStack : info;
                        addInScreen(cell, container, screenId, mTargetCell[0], mTargetCell[1],
                                size.spanX, size.spanY);
                    }
                    if (freeLayout) {
                        WorkspaceFreeMode.bringDroppedToFront(dropTargetLayout, cell);
                    }

                    // update the item's position after drop
                    CellLayoutLayoutParams lp = (CellLayoutLayoutParams) cell.getLayoutParams();
                    lp.setTmpCellX(mTargetCell[0]);
                    lp.setCellX(mTargetCell[0]);
                    lp.setTmpCellY(mTargetCell[1]);
                    lp.setCellY(mTargetCell[1]);
                    lp.cellHSpan = resizedStack != null ? resizedStack.spanX : item.spanX;
                    lp.cellVSpan = resizedStack != null ? resizedStack.spanY : item.spanY;
                    lp.isLockedToGrid = true;

                    if (container != CONTAINER_HOTSEAT
                            && cell instanceof LauncherAppWidgetHostView) {

                        // We post this call so that the widget has a chance to be placed
                        // in its final location
                        onCompleteRunnable = getWidgetResizeFrameRunnable(options,
                                (LauncherAppWidgetHostView) cell, dropTargetLayout);
                    }
                    if (resizedStack == null) {
                        dropTargetLayout.commitDrop(info, container, screenId,
                                lp.getCellX(), lp.getCellY(), item.spanX, item.spanY);
                    }
                } else {
                    if (!returnToOriginalCellToPreventShuffling) {
                        onNoCellFound(dropTargetLayout, d.dragInfo, d.logInstanceId);
                    }
                    if (mDragInfo.cell instanceof LauncherAppWidgetHostView) {
                        d.dragView.detachContentView(/* reattachToPreviousParent= */ true);
                    }

                    // If we can't find a drop location, we return the item to its original position
                    CellLayoutLayoutParams lp = (CellLayoutLayoutParams) cell.getLayoutParams();
                    mTargetCell[0] = lp.getCellX();
                    mTargetCell[1] = lp.getCellY();
                    CellLayout layout = (CellLayout) cell.getParent().getParent();
                    layout.markCellsAsOccupiedForView(cell);
                }
            } else {
                // When drag is cancelled, reattach content view back to its original parent.
                if (cell instanceof LauncherAppWidgetHostView) {
                    d.dragView.detachContentView(/* reattachToPreviousParent= */ true);

                    final CellLayout cellLayout = getParentCellLayoutForView(cell);
                    boolean pageIsVisible = isVisible(cellLayout);

                    if (pageIsVisible) {
                        onCompleteRunnable = getWidgetResizeFrameRunnable(options,
                                (LauncherAppWidgetHostView) cell, cellLayout);
                    }
                }
            }

            final CellLayout parent = (CellLayout) cell.getParent().getParent();
            if (d.dragView.hasDrawn()) {
                if (droppedOnOriginalCellDuringTransition) {
                    // Animate the item to its original position, while simultaneously exiting
                    // spring-loaded mode so the page meets the icon where it was picked up.
                    final RunnableList callbackList = new RunnableList();
                    final Runnable onCompleteCallback = onCompleteRunnable;
                    LauncherState currentState = mLauncher.getStateManager().getState();
                    mLauncher.getDragController().animateDragViewToOriginalPosition(
                            /* onComplete= */ callbackList::executeAllAndDestroy, cell,
                            currentState.getTransitionDuration(mLauncher, true /* isToState */));
                    if (!mLauncher.isInState(EDIT_MODE)) {
                        mLauncher.getStateManager().goToState(NORMAL, /* delay= */ 0,
                                onCompleteCallback == null
                                        ? null
                                        : forSuccessCallback(
                                                () -> callbackList.add(onCompleteCallback)));
                    } else if (onCompleteCallback != null) {
                        forSuccessCallback(() -> callbackList.add(onCompleteCallback));
                    }
                    mLauncher.getDropTargetBar().onDragEnd();
                    parent.onDropChild(cell);
                    return;
                }
                final ItemInfo info = (ItemInfo) cell.getTag();
                boolean isWidget = info.itemType == LauncherSettings.Favorites.ITEM_TYPE_APPWIDGET
                        || info.itemType == LauncherSettings.Favorites.ITEM_TYPE_CUSTOM_APPWIDGET;
                if (isWidget && dropTargetLayout != null) {
                    // animate widget to a valid place
                    int animationType = resizeOnDrop ? ANIMATE_INTO_POSITION_AND_RESIZE :
                            ANIMATE_INTO_POSITION_AND_DISAPPEAR;
                    animateWidgetDrop(resizedStack != null ? resizedStack : info, parent,
                            d.dragView, null, animationType, cell, false);
                } else if (WorkspaceFreeMode.viewIsTransformed(cell)) {
                    // The icon already sits where the finger left it.
                    d.deferDragViewCleanupPostAnimation = false;
                    cell.setVisibility(VISIBLE);
                } else {
                    int duration = snappedToNewPage ? ADJACENT_SCREEN_DROP_DURATION : -1;
                    mLauncher.getDragLayer().animateViewIntoPosition(d.dragView, cell, duration,
                            this);
                }
            } else {
                d.deferDragViewCleanupPostAnimation = false;
                cell.setVisibility(VISIBLE);
            }
            parent.onDropChild(cell);

            Folder openFolder = Folder.getOpen(mLauncher);
            if (openFolder != null) {
                openFolder.completeDragExitIfScheduled();
            }
            if (!mLauncher.isInState(EDIT_MODE)) {
                mLauncher.getStateManager().goToState(NORMAL, SPRING_LOADED_EXIT_DELAY,
                        onCompleteRunnable == null ? null : forSuccessCallback(onCompleteRunnable));
            } else if (onCompleteRunnable != null) {
                forSuccessCallback(onCompleteRunnable);
            }
            mStatsLogManager.logger().withItemInfo(d.dragInfo).withInstanceId(d.logInstanceId)
                    .log(LauncherEvent.LAUNCHER_ITEM_DROP_COMPLETED);
        }

        if (d.stateAnnouncer != null && !droppedOnOriginalCell) {
            d.stateAnnouncer.completeAction(R.string.item_moved);
        }
    }

    @VisibleForTesting
    static boolean canUseMinSpan(LauncherModel model, ItemInfo item) {
        return item.minSpanX > 0 && item.minSpanY > 0 && !model.isWidgetStackAnchor(item);
    }

    @Nullable
    private Runnable getWidgetResizeFrameRunnable(DragOptions options,
            LauncherAppWidgetHostView hostView, CellLayout cellLayout) {
        AppWidgetProviderInfo pInfo = hostView.getAppWidgetInfo();
        if (pInfo != null) {
            return () -> {
                if (!isPageInTransition() && (!(hostView instanceof WidgetStackView)
                        || hostView.getParent() == cellLayout.getShortcutsAndWidgets())) {
                    AppWidgetResizeFrame.showForWidget(hostView, cellLayout);
                }
            };
        }
        return null;
    }

    public void onNoCellFound(
            View dropTargetLayout, ItemInfo itemInfo, @Nullable InstanceId logInstanceId) {
        int strId = mLauncher.isHotseatLayout(dropTargetLayout)
                ? R.string.hotseat_out_of_space : R.string.out_of_space;
        Toast.makeText(mLauncher, mLauncher.getString(strId), Toast.LENGTH_SHORT).show();
        StatsLogManager.StatsLogger logger = mStatsLogManager.logger().withItemInfo(itemInfo);
        if (logInstanceId != null) {
            logger = logger.withInstanceId(logInstanceId);
        }
        logger.log(LauncherEvent.LAUNCHER_ITEM_DROP_FAILED_INSUFFICIENT_SPACE);
    }

    /**
     * Computes and returns the area relative to dragLayer which is used to display a page.
     * In case we have multiple pages displayed at the same time, we return the union of the areas.
     */
    public Rect getPageAreaRelativeToDragLayer() {
        Rect area = new Rect();
        int nextPage = getNextPage();
        int panelCount = getPanelCount();
        for (int page = nextPage; page < nextPage + panelCount; page++) {
            CellLayout child = (CellLayout) getChildAt(page);
            if (child == null) {
                break;
            }

            ShortcutAndWidgetContainer boundingLayout = child.getShortcutsAndWidgets();
            Rect tmpRect = new Rect();
            mLauncher.getDragLayer().getDescendantRectRelativeToSelf(boundingLayout, tmpRect);
            area.union(tmpRect);
        }

        return area;
    }

    @Override
    public void onDragEnter(DragObject d) {
        if (ENFORCE_DRAG_EVENT_ORDER) {
            enforceDragParity("onDragEnter", 1, 1);
        }

        mCreateUserFolderOnDrop = false;
        mAddToExistingFolderOnDrop = false;

        mDropToLayout = null;
        mDragViewVisualCenter = d.getVisualCenter(mDragViewVisualCenter);
        setDropLayoutForDragObject(d, mDragViewVisualCenter[0], mDragViewVisualCenter[1]);
    }

    @Override
    public void onDragExit(DragObject d) {
        if (ENFORCE_DRAG_EVENT_ORDER) {
            enforceDragParity("onDragExit", -1, 0);
        }

        // Here we store the final page that will be dropped to, if the workspace in fact
        // receives the drop
        mDropToLayout = mDragTargetLayout;
        if (mDragMode == DRAG_MODE_CREATE_FOLDER) {
            mCreateUserFolderOnDrop = true;
        } else if (mDragMode == DRAG_MODE_ADD_TO_FOLDER) {
            mAddToExistingFolderOnDrop = true;
        }

        // Reset the previous drag target
        setCurrentDropLayout(null);
        setCurrentDragOverlappingLayout(null);

        mSpringLoadedDragController.cancel();
    }

    private void enforceDragParity(String event, int update, int expectedValue) {
        enforceDragParity(this, event, update, expectedValue);
        for (int i = 0; i < getChildCount(); i++) {
            enforceDragParity(getChildAt(i), event, update, expectedValue);
        }
    }

    private void enforceDragParity(View v, String event, int update, int expectedValue) {
        Object tag = v.getTag(R.id.drag_event_parity);
        int value = tag == null ? 0 : (Integer) tag;
        value += update;
        v.setTag(R.id.drag_event_parity, value);

        if (value != expectedValue) {
            Log.e(TAG, event + ": Drag contract violated: " + value);
        }
    }

    void setCurrentDropLayout(CellLayout layout) {
        if (mDragTargetLayout != null) {
            mDragTargetLayout.revertTempState();
            mDragTargetLayout.onDragExit();
        }
        mDragTargetLayout = layout;
        if (mDragTargetLayout != null) {
            mDragTargetLayout.onDragEnter();
        }
        cleanupReorder(true);
        cleanupFolderCreation();
        setCurrentDropOverCell(-1, -1);
    }

    void setCurrentDragOverlappingLayout(CellLayout layout) {
        if (mDragOverlappingLayout != null) {
            mDragOverlappingLayout.setIsDragOverlapping(false);
        }
        mDragOverlappingLayout = layout;
        if (mDragOverlappingLayout != null) {
            mDragOverlappingLayout.setIsDragOverlapping(true);
        }
    }

    void setCurrentDropOverCell(int x, int y) {
        if (x != mDragOverX || y != mDragOverY) {
            mDragOverX = x;
            mDragOverY = y;
            setDragMode(DRAG_MODE_NONE);
        }
    }

    void setDragMode(int dragMode) {
        if (dragMode != mDragMode) {
            if (dragMode == DRAG_MODE_NONE) {
                cleanupAddToFolder();
                // We don't want to cancel the re-order alarm every time the target cell changes
                // as this feels to slow / unresponsive.
                cleanupReorder(false);
                cleanupFolderCreation();
            } else if (dragMode == DRAG_MODE_ADD_TO_FOLDER) {
                cleanupReorder(true);
                cleanupFolderCreation();
            } else if (dragMode == DRAG_MODE_CREATE_FOLDER) {
                cleanupAddToFolder();
                cleanupReorder(true);
            } else if (dragMode == DRAG_MODE_REORDER) {
                cleanupAddToFolder();
                cleanupFolderCreation();
            }
            mDragMode = dragMode;
        }
    }

    protected void cleanupFolderCreation() {
        if (mFolderCreateBg != null) {
            mFolderCreateBg.animateToRest();
        }

        if (mDragOverView instanceof AppPairIcon api) {
            api.getIconDrawableArea().onTemporaryContainerChange(null);
            mDragOverView = null;
        }
    }

    private void cleanupAddToFolder() {
        if (mDragOverFolderIcon != null) {
            mDragOverFolderIcon.onDragExit();
            mDragOverFolderIcon = null;
        }
        if (mFolderAddBg != null) {
            mFolderAddBg.animateToRest();
        }
    }

    protected void cleanupReorder(boolean cancelAlarm) {
        // Any pending reorders are canceled
        if (cancelAlarm) {
            mReorderAlarm.cancelAlarm();
        }
        mLastReorderX = -1;
        mLastReorderY = -1;
    }

    /*
     *
     * Convert the 2D coordinate xy from the parent View's coordinate space to this CellLayout's
     * coordinate space. The argument xy is modified with the return result.
     */
    private void mapPointFromSelfToChild(View v, float[] xy) {
        xy[0] = xy[0] - v.getLeft();
        xy[1] = xy[1] - v.getTop();
    }

    /**
     * Updates the point in {@param xy} to point to the co-ordinate space of {@param layout}
     *
     * @param layout either hotseat of a page in workspace
     * @param xy     the point location in workspace co-ordinate space
     */
    private void mapPointFromDropLayout(CellLayout layout, float[] xy) {
        if (mLauncher.isHotseatLayout(layout)) {
            mLauncher.getDragLayer().getDescendantCoordRelativeToSelf(this, xy, true);
            mLauncher.getDragLayer().mapCoordInSelfToDescendant(layout, xy);
        } else {
            mapPointFromSelfToChild(layout, xy);
        }
    }

    private boolean shouldCollapseFolderForHotseat(ItemInfo item, CellLayout target) {
        return (item instanceof FolderInfo || HomeIconSpan.isLarge(item))
                && mLauncher.isHotseatLayout(target);
    }

    /** Whether the view is a folder on a home page or in the dock. */
    private static boolean isHomeFolderIcon(View view) {
        return view instanceof FolderIcon folderIcon
                && folderIcon.mInfo != null
                && (folderIcon.mInfo.container == CONTAINER_DESKTOP
                        || folderIcon.mInfo.container == CONTAINER_HOTSEAT);
    }

    /** Whether the view is a user folder of the app list. */
    private static boolean isListFolderIcon(View view) {
        return view instanceof FolderIcon folderIcon
                && folderIcon.mInfo instanceof DrawerFolderInfo;
    }

    public void onDragOver(DragObject d) {
        handleLauncherStateForDrag(d);

        // Skip drag over events while we are dragging over side pages
        if (!transitionStateShouldAllowDrop()) return;

        ItemInfo item = d.dragInfo;
        if (item == null) {
            if (FeatureFlags.IS_STUDIO_BUILD) {
                throw new NullPointerException("DragObject has null info");
            }
            return;
        }

        // Ensure that we have proper spans for the item that we are dropping
        if (item.spanX < 0 || item.spanY < 0) throw new RuntimeException("Improper spans found");
        mDragViewVisualCenter = d.getVisualCenter(mDragViewVisualCenter);

        final View child = (mDragInfo == null) ? null : mDragInfo.cell;
        if (setDropLayoutForDragObject(d, mDragViewVisualCenter[0], mDragViewVisualCenter[1])) {
            if (mDragTargetLayout == null || mLauncher.isHotseatLayout(mDragTargetLayout)) {
                mSpringLoadedDragController.cancel();
            } else {
                mSpringLoadedDragController.setAlarm(mDragTargetLayout);
            }
        }

        // Handle the drag over
        if (mDragTargetLayout != null) {
            // We want the point to be mapped to the dragTarget.
            mapPointFromDropLayout(mDragTargetLayout, mDragViewVisualCenter);

            boolean collapseFolder = shouldCollapseFolderForHotseat(item, mDragTargetLayout);
            int spanX = collapseFolder ? 1 : item.spanX;
            int spanY = collapseFolder ? 1 : item.spanY;
            int minSpanX = spanX;
            int minSpanY = spanY;
            boolean largeIcon = spanX > 1 && HomeIconSpan.isLarge(item);
            if (child instanceof WidgetStackView stack && stack.getResize() != null) {
                minSpanX = stack.getResize().getLimits().minSpanX;
                minSpanY = stack.getResize().getLimits().minSpanY;
            } else if (!collapseFolder && !largeIcon
                    && canUseMinSpan(mLauncher.getModel(), item)) {
                minSpanX = item.minSpanX;
                minSpanY = item.minSpanY;
            }

            mTargetCell = findNearestArea((int) mDragViewVisualCenter[0],
                    (int) mDragViewVisualCenter[1], spanX, spanY,
                    mDragTargetLayout, mTargetCell);
            int reorderX = mTargetCell[0];
            int reorderY = mTargetCell[1];

            setCurrentDropOverCell(mTargetCell[0], mTargetCell[1]);

            if (WorkspaceFreeMode.isActive(mDragTargetLayout)) {
                mReorderAlarm.cancelAlarm();
                View dropOver = WorkspaceFreeMode.findDropOverView(mDragTargetLayout,
                        mDragViewVisualCenter[0], mDragViewVisualCenter[1], child);
                float targetCellDistance = dropOver == null ? Float.MAX_VALUE
                        : WorkspaceFreeMode.distanceToViewCenter(mDragTargetLayout, dropOver,
                                mDragViewVisualCenter);
                if (dropOver != null) {
                    CellLayoutLayoutParams dropLp =
                            (CellLayoutLayoutParams) dropOver.getLayoutParams();
                    mTargetCell[0] = dropLp.getCellX();
                    mTargetCell[1] = dropLp.getCellY();
                }
                manageFolderFeedback(targetCellDistance, d, dropOver);
                mDragTargetLayout.revertTempState();
                if (mDragMode != DRAG_MODE_CREATE_FOLDER && mDragMode != DRAG_MODE_ADD_TO_FOLDER) {
                    mDragTargetLayout.clearDragOutlines();
                }
            } else {
                if (largeIcon) {
                    mTargetCell = findNearestArea((int) mDragViewVisualCenter[0],
                            (int) mDragViewVisualCenter[1], 1, 1, mDragTargetLayout, mTargetCell);
                }
                float targetCellDistance = mDragTargetLayout.getDistanceFromWorkspaceCellVisualCenter(
                        mDragViewVisualCenter[0], mDragViewVisualCenter[1], mTargetCell);

                manageFolderFeedback(targetCellDistance, d);
                if (largeIcon) {
                    mTargetCell[0] = reorderX;
                    mTargetCell[1] = reorderY;
                    targetCellDistance = mDragTargetLayout.getDistanceFromWorkspaceCellVisualCenter(
                            mDragViewVisualCenter[0], mDragViewVisualCenter[1], mTargetCell);
                }

                boolean nearestDropOccupied = mDragTargetLayout.isNearestDropLocationOccupied((int)
                                mDragViewVisualCenter[0], (int) mDragViewVisualCenter[1], spanX,
                        spanY, child, mTargetCell);

                // Crossing the dock must not preview-shuffle its icons. A real drop still
                // reorders, because the hotseat stays on the grid.
                if (WorkspaceFreeMode.isEnabled(mLauncher)) {
                    mReorderAlarm.cancelAlarm();
                    if (mDragTargetLayout != null) {
                        mDragTargetLayout.revertTempState();
                    }
                } else {
                    manageReorderOnDragOver(d, targetCellDistance, nearestDropOccupied, minSpanX,
                            minSpanY, reorderX, reorderY);

                    if (mDragMode == DRAG_MODE_CREATE_FOLDER || mDragMode == DRAG_MODE_ADD_TO_FOLDER
                            || !nearestDropOccupied) {
                        if (mDragTargetLayout != null) {
                            mDragTargetLayout.revertTempState();
                        }
                    }
                }
            }
        }
    }

    private void handleLauncherStateForDrag(DragObject d) {
        // Only mouse drag should transition between SPRING_LOADED and DESKTOP_DRAG_MODE when
        // dragging near the screen edge.
        if (!enableCursorDrivenWorkflows() || !mDragController.isMouseDrag()) {
            return;
        }
        if (!mLauncher.isInState(SPRING_LOADED) && !mLauncher.isInState(DESKTOP_DRAG_MODE)) {
            return;
        }
        int screenWidth = getMeasuredWidth();
        int edgeMargin =  ResourceUtils.pxFromDp(40,
                mLauncher.getResources().getDisplayMetrics());
        boolean isNearEdge = d.x - getScrollX() < edgeMargin
                || d.x - getScrollX() > screenWidth - edgeMargin;
        mLauncher.getStateManager().goToState(isNearEdge ? SPRING_LOADED : DESKTOP_DRAG_MODE);
    }

    protected void manageReorderOnDragOver(DragObject d, float targetCellDistance,
            boolean nearestDropOccupied, int minSpanX, int minSpanY, int reorderX, int reorderY) {

        ItemInfo item = d.dragInfo;
        boolean collapseFolder = shouldCollapseFolderForHotseat(item, mDragTargetLayout);
        int spanX = collapseFolder ? 1 : item.spanX;
        int spanY = collapseFolder ? 1 : item.spanY;
        final View child = (mDragInfo == null) ? null : mDragInfo.cell;
        if (!nearestDropOccupied) {
            int[] span = new int[2];
            mDragTargetLayout.performReorder((int) mDragViewVisualCenter[0],
                    (int) mDragViewVisualCenter[1], minSpanX, minSpanY, spanX, spanY,
                    child, mTargetCell, span, CellLayout.MODE_SHOW_REORDER_HINT);
            mDragTargetLayout.visualizeDropLocation(mTargetCell[0], mTargetCell[1], span[0],
                    span[1], d);
            nearestDropOccupied = mDragTargetLayout.isNearestDropLocationOccupied((int)
                            mDragViewVisualCenter[0], (int) mDragViewVisualCenter[1], spanX,
                    spanY, child, mTargetCell);
        } else if ((mDragMode == DRAG_MODE_NONE || mDragMode == DRAG_MODE_REORDER)
                && (mLastReorderX != reorderX || mLastReorderY != reorderY)
                && targetCellDistance < mDragTargetLayout.getReorderRadius(mTargetCell, spanX,
                spanY)) {
            mReorderAlarm.cancelAlarm();
            mLastReorderX = reorderX;
            mLastReorderY = reorderY;
            mDragTargetLayout.performReorder((int) mDragViewVisualCenter[0],
                    (int) mDragViewVisualCenter[1], minSpanX, minSpanY, spanX, spanY,
                    child, mTargetCell, new int[2], CellLayout.MODE_SHOW_REORDER_HINT);
            // Otherwise, if we aren't adding to or creating a folder and there's no pending
            // reorder, then we schedule a reorder
            ReorderAlarmListener listener = new ReorderAlarmListener(mDragViewVisualCenter,
                    minSpanX, minSpanY, spanX, spanY, d, child);
            mReorderAlarm.setOnAlarmListener(listener);
            mReorderAlarm.setAlarm(REORDER_TIMEOUT);
        }
    }

    /**
     * Updates {@link #mDragTargetLayout} and {@link #mDragOverlappingLayout}
     * based on the DragObject's position.
     *
     * The layout will be:
     * - The Hotseat if the drag object is over it
     * - A side page if we are in spring-loaded mode and the drag object is over it
     * - The current page otherwise
     *
     * @return whether the layout is different from the current {@link #mDragTargetLayout}.
     */
    private boolean setDropLayoutForDragObject(DragObject d, float centerX, float centerY) {
        CellLayout layout = null;
        if (shouldUseHotseatAsDropLayout(d)) {
            layout = mLauncher.getHotseat();
        } else {
            // Check neighbour pages
            layout = checkDragObjectIsOverNeighbourPages(d, centerX);

            if (layout == null) {
                // Check visible pages
                IntSet visiblePageIndices = getVisiblePageIndices();
                for (int visiblePageIndex : visiblePageIndices) {
                    layout = verifyInsidePage(visiblePageIndex, d.x, d.y);
                    if (layout != null) break;
                }
            }
        }

        // Update the current drop layout if the target changed
        if (layout != mDragTargetLayout) {
            setCurrentDropLayout(layout);
            setCurrentDragOverlappingLayout(layout);
            return true;
        }
        return false;
    }

    private boolean shouldUseHotseatAsDropLayout(DragObject dragObject) {
        Hotseat hotseat = mLauncher.getHotseat();
        if (hotseat == null || !hotseat.isValidDropTarget(dragObject)) {
            return false;
        }
        getViewBoundsRelativeToWorkspace(hotseat.getShortcutsAndWidgets(), mTempRect);
        return mTempRect.contains(dragObject.x, dragObject.y);
    }

    private CellLayout checkDragObjectIsOverNeighbourPages(DragObject d, float centerX) {
        if (isPageInTransition()) {
            return null;
        }

        // Check the workspace pages whether the object is over any of them

        // Note, centerX represents the center of the object that is being dragged, visually.
        // d.x represents the location of the finger within the dragged item.
        float touchX;
        float touchY = d.y;

        // Go through the pages and check if the dragged item is inside one of them. This block
        // is responsible for determining whether we need to snap to a different screen.
        int nextPage = getNextPage();
        IntSet pageIndexesToVerify = IntSet.wrap(nextPage - 1,
                nextPage + (isTwoPanelEnabled() ? 2 : 1));

        for (int pageIndex : pageIndexesToVerify) {
            // When deciding whether to perform a page switch, we need to consider the most
            // extreme X coordinate between the finger location and the center of the object
            // being dragged. This is either the max or the min of the two depending on whether
            // dragging to the left / right, respectively.
            // A scaled icon's drag image is much wider than the finger. Using that
            // center trips the neighbour page while the finger is still mid-screen.
            if (freeTransformedDrag(d)) {
                touchX = d.x;
            } else {
                touchX = (((pageIndex < nextPage) && !mIsRtl)
                        || (pageIndex > nextPage && mIsRtl))
                        ? Math.min(d.x, centerX) : Math.max(d.x, centerX);
            }
            CellLayout layout = verifyInsidePage(pageIndex, touchX, touchY);
            if (layout != null) {
                return layout;
            }
        }
        // Full-size pages do not overlap; edge hover still feeds SpringLoadedDragController.
        if (WorkspaceFreeMode.isEnabled(mLauncher)) {
            return getFreeModeEdgePage(d, centerX);
        }
        return null;
    }

    private CellLayout getFreeModeEdgePage(DragObject d, float centerX) {
        int nextPage = getNextPage();
        int width = getMeasuredWidth();
        if (width <= 0) {
            return null;
        }
        int edge = Utilities.dpToPx(40);
        int scroll = getScrollX();
        int step = isTwoPanelEnabled() ? 2 : 1;
        int page = -1;
        // Menu-open hold must not turn the page. Once the drag is real, only the
        // finger counts — the scaled bitmap's center reaches the edge too soon.
        boolean transformed = freeTransformedDrag(d);
        if (transformed && mDragController.isInPreDrag()) {
            return null;
        }
        float leftX = transformed ? d.x : Math.min(d.x, centerX);
        float rightX = transformed ? d.x : Math.max(d.x, centerX);
        if (leftX <= scroll + edge) {
            page = mIsRtl ? nextPage + step : nextPage - step;
        } else if (rightX >= scroll + width - edge) {
            page = mIsRtl ? nextPage - step : nextPage + step;
        }
        if (page >= 0 && page < getPageCount()) {
            CellLayout cl = (CellLayout) getPageAt(page);
            if (d.y >= cl.getTop() && d.y <= cl.getBottom()) {
                return cl;
            }
        }
        return null;
    }

    private boolean freeTransformedDrag(DragObject d) {
        if (!WorkspaceFreeMode.isEnabled(mLauncher) || !(d.originalView instanceof View)) {
            return false;
        }
        return WorkspaceFreeMode.viewIsTransformed((View) d.originalView);
    }

    /**
     * Gets the given view's bounds relative to Workspace
     */
    private void getViewBoundsRelativeToWorkspace(View view, Rect outRect) {
        mLauncher.getDragLayer()
                .getDescendantRectRelativeToSelf(view, mTempRect);
        // map draglayer relative bounds to workspace
        mLauncher.getDragLayer().mapRectInSelfToDescendant(this, mTempRect);
        outRect.set(mTempRect);
    }

    /**
     * Returns the child CellLayout if the point is inside the page coordinates, null otherwise.
     */
    private CellLayout verifyInsidePage(int pageNo, float x, float y) {
        if (pageNo >= 0 && pageNo < getPageCount()) {
            CellLayout cl = (CellLayout) getChildAt(pageNo);
            if (x >= cl.getLeft() && x <= cl.getRight()
                    && y >= cl.getTop() && y <= cl.getBottom()) {
                // This point is inside the cell layout
                return cl;
            }
        }
        return null;
    }

    private void manageFolderFeedback(float distance, DragObject dragObject) {
        manageFolderFeedback(distance, dragObject, mDragTargetLayout.getChildAt(
                mTargetCell[0], mTargetCell[1]));
    }

    private void manageFolderFeedback(float distance, DragObject dragObject, View dropOverView) {
        mDragOverView = dropOverView;
        ItemInfo info = dragObject.dragInfo;

        float folderRadius = WorkspaceFreeMode.isActive(mDragTargetLayout)
                ? WorkspaceFreeMode.folderCreationRadius(mDragTargetLayout, dropOverView)
                : mDragTargetLayout.getFolderCreationRadius(mTargetCell);
        boolean isWithinFolderCreationArea = distance <= folderRadius;
        boolean isWithinExistingFolderArea =
                mDragOverView instanceof FolderIcon folderIcon && folderIcon.isMultiSpanFolder()
                        ? isWithinFolderDropArea(
                                folderIcon, mDragTargetLayout, mTargetCell, distance)
                        : isWithinFolderCreationArea;

        if (!isWithinFolderCreationArea && !isWithinExistingFolderArea) {
            if (mDragMode == DRAG_MODE_ADD_TO_FOLDER || mDragMode == DRAG_MODE_CREATE_FOLDER) {
                setDragMode(DRAG_MODE_NONE);
            }
            return;
        }

        boolean userFolderPending =
                isWithinFolderCreationArea && willCreateUserFolder(info, mDragOverView, false);
        if (mDragMode == DRAG_MODE_NONE && userFolderPending) {
            if (Flags.msdlFeedback()) {
                mMSDLPlayerWrapper.playToken(MSDLToken.DRAG_INDICATOR_DISCRETE);
            }
            mFolderCreateBg = new PreviewBackground(getContext());
            // The folder takes the size of a large icon.
            CellLayoutLayoutParams largeLp = HomeIconSpan.isLarge(mDragOverView.getTag())
                    ? (CellLayoutLayoutParams) mDragOverView.getLayoutParams() : null;
            mFolderCreateBg.setup(mLauncher, mLauncher, null,
                    mDragOverView.getMeasuredWidth(), mDragOverView.getMeasuredHeight(),
                    largeLp != null ? 0 : mDragOverView.getPaddingTop(),
                    largeLp != null ? largeLp.cellHSpan : 1,
                    largeLp != null ? largeLp.cellVSpan : 1);

            // The full preview background should appear behind the icon
            mFolderCreateBg.isClipping = false;

            if (mDragOverView instanceof AppPairIcon api) {
                api.getIconDrawableArea().onTemporaryContainerChange(DISPLAY_FOLDER);
            }

            mFolderCreateBg.animateToAccept(mDragTargetLayout,
                    largeLp != null ? largeLp.getCellX() : mTargetCell[0],
                    largeLp != null ? largeLp.getCellY() : mTargetCell[1]);
            if (WorkspaceFreeMode.isActive(mDragTargetLayout)) {
                WorkspaceFreeMode.alignFolderPreview(mFolderCreateBg, mDragTargetLayout,
                        mDragOverView);
            }
            mDragTargetLayout.clearDragOutlines();
            setDragMode(DRAG_MODE_CREATE_FOLDER);

            if (dragObject.stateAnnouncer != null) {
                String pageDescription = getDropPageDescription();
                dragObject.stateAnnouncer.announce(WorkspaceAccessibilityHelper
                        .getDescriptionForDropOver(mDragOverView, getContext(), pageDescription));
            }
            return;
        }

        boolean willAddToFolder =
                isWithinExistingFolderArea && willAddToExistingUserFolder(info, mDragOverView);

        if (willAddToFolder && mDragMode == DRAG_MODE_NONE) {
            if (mDragOverView instanceof FolderIcon) {
                mDragOverFolderIcon = ((FolderIcon) mDragOverView);
                mDragOverFolderIcon.onDragEnter(info);
            } else if (enableFileSystemFoldersAsDropTargets()) {
                mFolderAddBg = new PreviewBackground(getContext());
                mFolderAddBg.setup(
                        mLauncher, mLauncher, /*invalidateDelegate=*/ null,
                        mDragOverView.getMeasuredWidth(),
                        mDragOverView.getMeasuredHeight(),
                        mDragOverView.getPaddingTop(),
                        1,
                        1);
                mFolderAddBg.isClipping = false;
                mFolderAddBg.animateToAccept(mDragTargetLayout, mTargetCell[0], mTargetCell[1]);
                if (WorkspaceFreeMode.isActive(mDragTargetLayout)) {
                    WorkspaceFreeMode.alignFolderPreview(mFolderAddBg, mDragTargetLayout,
                            mDragOverView);
                }
            }

            if (mDragTargetLayout != null) {
                mDragTargetLayout.clearDragOutlines();
            }
            setDragMode(DRAG_MODE_ADD_TO_FOLDER);

            if (dragObject.stateAnnouncer != null) {
                String pageDescription = getDropPageDescription();
                dragObject.stateAnnouncer.announce(WorkspaceAccessibilityHelper
                        .getDescriptionForDropOver(mDragOverView, getContext(), pageDescription));
            }
            return;
        }

        if (mDragMode == DRAG_MODE_ADD_TO_FOLDER && !willAddToFolder) {
            setDragMode(DRAG_MODE_NONE);
        }
        if (mDragMode == DRAG_MODE_CREATE_FOLDER && !userFolderPending) {
            setDragMode(DRAG_MODE_NONE);
        }
    }

    class ReorderAlarmListener implements OnAlarmListener {
        final float[] dragViewCenter;
        final int minSpanX, minSpanY, spanX, spanY;
        final DragObject dragObject;
        final View child;

        public ReorderAlarmListener(float[] dragViewCenter, int minSpanX, int minSpanY, int spanX,
                                    int spanY, DragObject dragObject, View child) {
            this.dragViewCenter = dragViewCenter;
            this.minSpanX = minSpanX;
            this.minSpanY = minSpanY;
            this.spanX = spanX;
            this.spanY = spanY;
            this.child = child;
            this.dragObject = dragObject;
        }

        public void onAlarm(Alarm alarm) {
            int[] resultSpan = new int[2];
            mTargetCell = findNearestArea((int) mDragViewVisualCenter[0],
                    (int) mDragViewVisualCenter[1], minSpanX, minSpanY, mDragTargetLayout,
                    mTargetCell);

            mTargetCell = mDragTargetLayout.performReorder((int) mDragViewVisualCenter[0],
                    (int) mDragViewVisualCenter[1], minSpanX, minSpanY, spanX, spanY,
                    child, mTargetCell, resultSpan, CellLayout.MODE_DRAG_OVER);

            if (mTargetCell[0] < 0 || mTargetCell[1] < 0) {
                mDragTargetLayout.revertTempState();
            } else {
                setDragMode(DRAG_MODE_REORDER);
            }

            mDragTargetLayout.visualizeDropLocation(mTargetCell[0], mTargetCell[1],
                    resultSpan[0], resultSpan[1], dragObject);
        }
    }

    @Override
    public void getHitRectRelativeToDragLayer(Rect outRect) {
        // We want the workspace to have the whole area of the display (it will find the correct
        // cell layout to drop to in the existing drag/drop logic.
        mLauncher.getDragLayer().getDescendantRectRelativeToSelf(this, outRect);
    }

    /**
     * Drop an item that didn't originate on one of the workspace screens.
     * It may have come from Launcher (e.g. from all apps or customize), or it may have
     * come from another app altogether.
     * <p>
     * NOTE: This can also be called when we are outside of a drag event, when we want
     * to add an item to one of the workspace screens.
     */
    private void onDropExternal(final int[] touchXY, final CellLayout cellLayout, DragObject d) {
        final int container = mLauncher.isHotseatLayout(cellLayout)
                ? CONTAINER_HOTSEAT
                : CONTAINER_DESKTOP;

        if (d.dragInfo instanceof DrawerFolderInfo listFolder) {
            // The list folder stays in the app list. Only a copy may reach the model.
            ItemInfo copy = DrawerFolderCopy.toHomeItem(
                    mLauncher, listFolder, mLauncher.getDeviceProfile());
            if (copy == null) {
                d.cancelled = true;
                d.deferDragViewCleanupPostAnimation = false;
                mLauncher.getStateManager().goToState(NORMAL, SPRING_LOADED_EXIT_DELAY);
                return;
            }
            // Read by the inflation of a folder.
            copy.container = container;
            d.dragInfo = copy;
        } else {
            d.dragInfo = LinkedFolderActions.draggedItem(d);
        }

        Optional<SystemDragItemInfo.UriListPayload> systemDragUriListPayload = Optional.empty();

        if (d.dragInfo instanceof PendingAddShortcutInfo) {
            WorkspaceItemInfo si = ((PendingAddShortcutInfo) d.dragInfo)
                    .getActivityInfo(mLauncher).createWorkspaceItemInfo();
            if (si != null) {
                d.dragInfo = si;
                si.container = container;
            }
        } else if (d.dragInfo instanceof SystemDragItemInfo dragInfo
                && dragInfo.getPayload() instanceof SystemDragItemInfo.UriListPayload payload) {
            systemDragUriListPayload = Optional.of(payload);

            // NOTE: If necessary, the [itemType] for the created item will be updated to
            // [ITEM_TYPE_FILE_SYSTEM_FOLDER] during the resulting [HomeScreenFilesUpdateTask] which
            // is privy to more information about the underlying file system metadata.
            final WorkspaceItemInfo info = new WorkspaceItemInfo();
            info.itemType = ITEM_TYPE_FILE_SYSTEM_FILE;
            info.intent = HomeScreenFilesUtils.Companion.buildLaunchIntent(
                    requireNonNull(payload.getUriList()).get(0));

            d.dragInfo = info;
        }

        ItemInfo info = d.dragInfo;
        if (info instanceof ItemInfoWithIcon iiwi) {
            iiwi.checkAndApplyAutomationFlag(AutomationRepository.INSTANCE.get(getContext()));
        }
        int spanX = info.spanX;
        int spanY = info.spanY;
        if (mDragInfo != null) {
            spanX = mDragInfo.spanX;
            spanY = mDragInfo.spanY;
        }
        if (shouldCollapseFolderForHotseat(info, cellLayout)) {
            spanX = spanY = 1;
        }
        final int screenId = getCellLayoutId(cellLayout);
        if (!mLauncher.isHotseatLayout(cellLayout)
                && screenId != getScreenIdForPageIndex(mCurrentPage)
                && !mLauncher.getStateManager().getState().hasFlag(
                        FLAG_WORKSPACE_ICONS_BEING_DRAGGED)) {
            snapToPage(getPageIndexForScreenId(screenId));
        }

        if (info instanceof PendingAddItemInfo) {
            final PendingAddItemInfo pendingInfo = (PendingAddItemInfo) info;

            boolean findNearestVacantCell = true;
            if (pendingInfo.itemType == LauncherSettings.Favorites.ITEM_TYPE_DEEP_SHORTCUT) {
                mTargetCell = findNearestArea(touchXY[0], touchXY[1], spanX, spanY,
                        cellLayout, mTargetCell);
                float distance = cellLayout.getDistanceFromWorkspaceCellVisualCenter(
                        mDragViewVisualCenter[0], mDragViewVisualCenter[1], mTargetCell);
                if (willCreateUserFolder(d.dragInfo, cellLayout, mTargetCell, distance, true)
                        || willAddToExistingUserFolder(
                        d.dragInfo, cellLayout, mTargetCell, distance)) {
                    findNearestVacantCell = false;
                }
            }

            final ItemInfo item = d.dragInfo;
            boolean updateWidgetSize = false;
            if (findNearestVacantCell) {
                int minSpanX = item.spanX;
                int minSpanY = item.spanY;
                if (canUseMinSpan(mLauncher.getModel(), item)) {
                    minSpanX = item.minSpanX;
                    minSpanY = item.minSpanY;
                }
                int[] resultSpan = new int[2];
                mTargetCell = cellLayout.performReorder((int) mDragViewVisualCenter[0],
                        (int) mDragViewVisualCenter[1], minSpanX, minSpanY, info.spanX, info.spanY,
                        null, mTargetCell, resultSpan, CellLayout.MODE_ON_DROP_EXTERNAL);

                if (resultSpan[0] != item.spanX || resultSpan[1] != item.spanY) {
                    updateWidgetSize = true;
                }
                item.spanX = resultSpan[0];
                item.spanY = resultSpan[1];
            }
            if (WorkspaceFreeMode.isActive(cellLayout)) {
                WorkspaceFreeMode.setFromVisualCenter(item, cellLayout,
                        mDragViewVisualCenter[0], mDragViewVisualCenter[1],
                        item.spanX, item.spanY, null);
                mTargetCell[0] = item.cellX;
                mTargetCell[1] = item.cellY;
                item.rank = WorkspaceFreeMode.nextDesktopRank(cellLayout);
            }

            Runnable onAnimationCompleteRunnable = new Runnable() {
                @Override
                public void run() {
                    // Normally removeExtraEmptyScreen is called in Workspace#onDrop, but when
                    // adding an item that may not be dropped right away (due to a config activity)
                    // we defer the removal until the activity returns.
                    deferRemoveExtraEmptyScreen();

                    // When dragging and dropping from customization tray, we deal with creating
                    // widgets/shortcuts/folders in a slightly different way
                    mLauncher.addPendingItem(pendingInfo, container, screenId, mTargetCell,
                            item.spanX, item.spanY);
                    mStatsLogManager.logger().withItemInfo(d.dragInfo)
                            .withInstanceId(d.logInstanceId)
                            .log(LauncherEvent.LAUNCHER_ITEM_DROP_COMPLETED);
                }
            };
            boolean isWidget = pendingInfo.itemType == LauncherSettings.Favorites.ITEM_TYPE_APPWIDGET
                    || pendingInfo.itemType == LauncherSettings.Favorites.ITEM_TYPE_CUSTOM_APPWIDGET;

            AppWidgetHostView finalView = isWidget ?
                    ((PendingAddWidgetInfo) pendingInfo).boundWidget : null;

            if (finalView != null && updateWidgetSize) {
                WidgetSizeHandler.updateSizeRanges(finalView, item.spanX, item.spanY);
            }

            int animationStyle = ANIMATE_INTO_POSITION_AND_DISAPPEAR;
            if (isWidget && ((PendingAddWidgetInfo) pendingInfo).info != null &&
                    ((PendingAddWidgetInfo) pendingInfo).getHandler().needsConfigure()) {
                animationStyle = ANIMATE_INTO_POSITION_AND_REMAIN;
            }
            animateWidgetDrop(info, cellLayout, d.dragView, onAnimationCompleteRunnable,
                    animationStyle, finalView, true);
        } else {
            // This is for other drag/drop cases, like dragging from All Apps
            mLauncher.getStateManager().goToState(NORMAL, SPRING_LOADED_EXIT_DELAY);
            // TODO(b/414409465) We could just create a new info making a copy with all the new
            //  needed values instead of choosing on each case what to modify.
            View view = mLauncher.getItemInflater().inflateItem(info, cellLayout, container);
            d.dragInfo = info = (ItemInfo) view.getTag();
            if (info instanceof FolderInfo) {
                info.spanX = info.minSpanX = spanX;
                info.spanY = info.minSpanY = spanY;
            }

            // First we find the cell nearest to point at which the item is
            // dropped, without any consideration to whether there is an item there.
            boolean freeLayout = WorkspaceFreeMode.isActive(cellLayout);
            if (touchXY != null) {
                mTargetCell = findNearestArea(touchXY[0], touchXY[1], spanX, spanY,
                        cellLayout, mTargetCell);
                if (freeLayout) {
                    View dropOver = WorkspaceFreeMode.findDropOverView(cellLayout,
                            mDragViewVisualCenter[0], mDragViewVisualCenter[1], view);
                    float distance = dropOver == null ? Float.MAX_VALUE
                            : WorkspaceFreeMode.distanceToViewCenter(cellLayout, dropOver,
                                    mDragViewVisualCenter);
                    if (dropOver != null
                            && (createUserFolderIfNecessary(view, container, cellLayout, dropOver,
                                    distance, true, d)
                            || addToExistingFolderIfNecessary(view, cellLayout, dropOver, distance,
                                    d, true))) {
                        return;
                    }
                } else {
                    float distance = cellLayout.getDistanceFromWorkspaceCellVisualCenter(
                            mDragViewVisualCenter[0], mDragViewVisualCenter[1], mTargetCell);
                    if (createUserFolderIfNecessary(view, container, cellLayout, mTargetCell,
                            distance, true, d)) {
                        return;
                    }
                    if (addToExistingFolderIfNecessary(view, cellLayout, mTargetCell, distance, d,
                            true)) {
                        return;
                    }
                }
            }

            if (freeLayout && touchXY != null) {
                WorkspaceFreeMode.setFromVisualCenter(info, cellLayout,
                        mDragViewVisualCenter[0], mDragViewVisualCenter[1],
                        info.spanX, info.spanY, view);
                mTargetCell[0] = info.cellX;
                mTargetCell[1] = info.cellY;
                info.rank = WorkspaceFreeMode.nextDesktopRank(cellLayout);
            } else if (touchXY != null) {
                // when dragging and dropping, just find the closest free spot
                mTargetCell = cellLayout.performReorder((int) mDragViewVisualCenter[0],
                        (int) mDragViewVisualCenter[1], spanX, spanY, spanX, spanY,
                        null, mTargetCell, null, CellLayout.MODE_ON_DROP_EXTERNAL);
                info.clearFreePosition();
            } else {
                cellLayout.findCellForSpan(mTargetCell, spanX, spanY);
                if (!freeLayout) {
                    info.clearFreePosition();
                }
            }
            // Add the item to DB before adding to screen ensures that the container and other
            // values of the info is properly updated.
            if (info instanceof DrawerFolderCopy.HomeFolder copy) {
                // Written below, together with its contents.
                DrawerFolderCopy.place(mLauncher, copy, container, screenId,
                        mTargetCell[0], mTargetCell[1]);
            } else {
                mLauncher.getModelWriter().addOrMoveItemInDatabase(info, container,
                        screenId, mTargetCell[0], mTargetCell[1]);
            }

            addInScreen(view, container, screenId, mTargetCell[0], mTargetCell[1],
                    info.spanX, info.spanY);
            if (freeLayout) {
                WorkspaceFreeMode.bringDroppedToFront(cellLayout, view);
            }
            cellLayout.onDropChild(view);
            if (freeLayout && touchXY != null) {
                cellLayout.getShortcutsAndWidgets().measureChild(view);
                WorkspaceFreeMode.setFromVisualCenter(info, cellLayout,
                        mDragViewVisualCenter[0], mDragViewVisualCenter[1],
                        info.spanX, info.spanY, view);
                cellLayout.getShortcutsAndWidgets().measureChild(view);
                if (!(info instanceof DrawerFolderCopy.HomeFolder)) {
                    mLauncher.getModelWriter().updateItemInDatabase(info);
                }
            } else {
                cellLayout.getShortcutsAndWidgets().measureChild(view);
            }
            if (info instanceof DrawerFolderCopy.HomeFolder copy) {
                DrawerFolderCopy.save(mLauncher, copy, null, null);
            }

            if (d.dragView != null) {
                // We wrap the animation call in the temporary set and reset of the current
                // cellLayout to its final transform -- this means we animate the drag view to
                // the correct final location.
                setFinalTransitionTransform();
                mLauncher.getDragLayer().animateViewIntoPosition(d.dragView, view, this);
                resetTransitionTransform();
            }

            final View firstItemView = view;
            final ItemInfo firstItemInfo = info;
            systemDragUriListPayload.ifPresent((payload) -> {

                // After having created the workspace item for the first URI dropped in a system-
                // level drag-and-drop sequence, attempt to move all dropped URIs to the home screen
                // folder in the local file system. This will result in:
                // (1) an update to the created workspace item for the first dropped URI, and
                // (2) the creation of new workspace items for any additionally dropped URIs.
                List<Uri> uriList = requireNonNull(payload.getUriList());
                HomeScreenFilesProvider provider = HomeScreenFilesProvider.INSTANCE.get(mLauncher);
                List<CompletableFuture<Boolean>> results =
                        provider.moveToHomeScreen(uriList,
                                HomeScreenFilesUpdate.Extras.builder()
                                        .findSpaceStartingFrom(new WorkspaceItemCoordinates(
                                                firstItemInfo.screenId, firstItemInfo.cellX,
                                                firstItemInfo.cellY, firstItemInfo.container))
                                        .build(),
                                /*relativeFolderPath=*/ null);

                runOnFirstFailure(
                        results,
                        () -> mLauncher.runOnUiThread(() ->
                                Toast.makeText(
                                        mLauncher,
                                        R.string.something_went_wrong,
                                        Toast.LENGTH_SHORT).show()));

                // NOTE: On failure to move the first dropped URI, we must explicitly remove its
                // associated workspace item to keep launcher state in sync with file system state.
                results.get(0).whenComplete((result, throwable) ->
                        mLauncher.runOnUiThread(() -> {
                            if (throwable != null || !result) {
                                mLauncher.removeItem(firstItemView, firstItemInfo, true);
                            }
                        }));

                // NOTE: On completion of all move attempts we can release any held URI permissions.
                CompletableFuture.allOf(results.toArray(new CompletableFuture[0]))
                        .whenComplete((result, throwable) ->
                                mLauncher.runOnUiThread(() -> {
                                    final DragAndDropPermissions permissions =
                                            payload.getPermissions();
                                    if (permissions != null) {
                                        permissions.release();
                                    }
                                }));
            });

            mStatsLogManager.logger().withItemInfo(d.dragInfo).withInstanceId(d.logInstanceId)
                    .log(LauncherEvent.LAUNCHER_ITEM_DROP_COMPLETED);
        }

    }

    private Drawable createWidgetDrawable(ItemInfo widgetInfo, View layout) {
        int[] unScaledSize = estimateItemSize(widgetInfo);
        int visibility = layout.getVisibility();
        layout.setVisibility(VISIBLE);

        int width = MeasureSpec.makeMeasureSpec(unScaledSize[0], MeasureSpec.EXACTLY);
        int height = MeasureSpec.makeMeasureSpec(unScaledSize[1], MeasureSpec.EXACTLY);
        layout.measure(width, height);
        layout.layout(0, 0, unScaledSize[0], unScaledSize[1]);
        Drawable widgetSnapshot = ViewEx.captureSnapshotAsDrawable(layout,
                /*debugString=*/ "NewWidgetDrop", unScaledSize[0], unScaledSize[1]);
        layout.setVisibility(visibility);
        return widgetSnapshot;
    }

    private void getFinalPositionForDropAnimation(int[] loc, float[] scaleXY,
            DragView dragView, CellLayout layout, ItemInfo info, int[] targetCell, boolean scale,
            final View finalView) {
        // Now we animate the dragView, (ie. the widget or shortcut preview) into its final
        // location and size on the home screen.
        int spanX = info.spanX;
        int spanY = info.spanY;

        Rect r = estimateItemPosition(layout, targetCell[0], targetCell[1], spanX, spanY);
        WorkspaceFreeMode.shiftDropRectToFreePosition(layout, info, r);
        if (info.itemType == LauncherSettings.Favorites.ITEM_TYPE_APPWIDGET) {
            DeviceProfile profile = mLauncher.getDeviceProfile();
            if (finalView instanceof NavigableAppWidgetHostView) {
                Rect widgetPadding = profile.getWorkspaceProfile().getWidgetPadding();
                r.left -= widgetPadding.left;
                r.right += widgetPadding.right;
                r.top -= widgetPadding.top;
                r.bottom += widgetPadding.bottom;
            }
            PointF appWidgetScale = profile.getAppWidgetScale(null);
            Utilities.shrinkRect(r, appWidgetScale.x, appWidgetScale.y);
        }

        mTempFXY[0] = r.left;
        mTempFXY[1] = r.top;
        setFinalTransitionTransform();
        float cellLayoutScale =
                mLauncher.getDragLayer().getDescendantCoordRelativeToSelf(layout, mTempFXY, true);
        resetTransitionTransform();
        Utilities.roundArray(mTempFXY, loc);

        if (scale) {
            float dragViewScaleX = (1.0f * r.width()) / dragView.getMeasuredWidth();
            float dragViewScaleY = (1.0f * r.height()) / dragView.getMeasuredHeight();

            // The animation will scale the dragView about its center, so we need to center about
            // the final location.
            loc[0] -= (dragView.getMeasuredWidth() - cellLayoutScale * r.width()) / 2
                    - Math.ceil(layout.getUnusedHorizontalSpace() / 2f);
            loc[1] -= (dragView.getMeasuredHeight() - cellLayoutScale * r.height()) / 2;
            scaleXY[0] = dragViewScaleX * cellLayoutScale;
            scaleXY[1] = dragViewScaleY * cellLayoutScale;
        } else {
            // Since we are not cross-fading the dragView, align the drag view to the
            // final cell position.
            float dragScale = dragView.getInitialScale() * cellLayoutScale;
            loc[0] += (dragScale - 1) * dragView.getWidth() / 2;
            loc[1] += (dragScale - 1) * dragView.getHeight() / 2;
            scaleXY[0] = scaleXY[1] = dragScale;

            // If a dragRegion was provided, offset the final position accordingly.
            Rect dragRegion = dragView.getDragRegion();
            if (dragRegion != null) {
                loc[0] += cellLayoutScale * dragRegion.left;
                loc[1] += cellLayoutScale * dragRegion.top;
            }
        }
    }

    public void animateWidgetDrop(ItemInfo info, CellLayout cellLayout, final DragView dragView,
            final Runnable onCompleteRunnable, int animationType, @Nullable final View finalView,
            boolean external) {
        int[] finalPos = new int[2];
        float scaleXY[] = new float[2];
        boolean scalePreview = !(info instanceof PendingAddShortcutInfo);
        getFinalPositionForDropAnimation(finalPos, scaleXY, dragView, cellLayout, info, mTargetCell,
                scalePreview, finalView);

        Resources res = mLauncher.getResources();
        final int duration = res.getInteger(R.integer.config_dropAnimMaxDuration) - 200;

        boolean isWidget = info.itemType == LauncherSettings.Favorites.ITEM_TYPE_APPWIDGET ||
                info.itemType == LauncherSettings.Favorites.ITEM_TYPE_CUSTOM_APPWIDGET;
        if ((animationType == ANIMATE_INTO_POSITION_AND_RESIZE || external)
                && finalView != null
                && dragView.getContentView() != finalView) {
            Drawable crossFadeDrawable = createWidgetDrawable(info, finalView);
            dragView.crossFadeContent(crossFadeDrawable, (int) (duration * 0.8f));
        } else if (isWidget && external) {
            scaleXY[0] = scaleXY[1] = Math.min(scaleXY[0], scaleXY[1]);
        }

        DragLayer dragLayer = mLauncher.getDragLayer();
        if (animationType == CANCEL_TWO_STAGE_WIDGET_DROP_ANIMATION) {
            mLauncher.getDragLayer().animateViewIntoPosition(dragView, finalPos, 0f, 0.1f, 0.1f,
                    DragLayer.ANIMATION_END_DISAPPEAR, onCompleteRunnable, duration);
        } else {
            int endStyle;
            if (animationType == ANIMATE_INTO_POSITION_AND_REMAIN) {
                endStyle = DragLayer.ANIMATION_END_REMAIN_VISIBLE;
            } else {
                endStyle = DragLayer.ANIMATION_END_DISAPPEAR;
            }

            Runnable onComplete = new Runnable() {
                @Override
                public void run() {
                    if (finalView != null) {
                        finalView.setVisibility(VISIBLE);
                    }
                    if (onCompleteRunnable != null) {
                        onCompleteRunnable.run();
                    }
                }
            };
            dragLayer.animateViewIntoPosition(dragView, finalPos[0],
                    finalPos[1], 1, scaleXY[0], scaleXY[1], onComplete, endStyle,
                    duration, this);
        }
    }

    public void setFinalTransitionTransform() {
        if (isSwitchingState()) {
            mCurrentScale = getScaleX();
            setScaleX(mStateTransitionAnimation.getFinalScale());
            setScaleY(mStateTransitionAnimation.getFinalScale());
        }
    }

    public void resetTransitionTransform() {
        if (isSwitchingState()) {
            setScaleX(mCurrentScale);
            setScaleY(mCurrentScale);
        }
    }

    /**
     * Return the current CellInfo describing our current drag; this method exists
     * so that Launcher can sync this object with the correct info when the activity is created/
     * destroyed
     */
    public CellInfo getDragInfo() {
        return mDragInfo;
    }

    /**
     * Calculate the nearest cell where the given object would be dropped.
     * <p>
     * pixelX and pixelY should be in the coordinate system of layout
     */
    @Thunk
    int[] findNearestArea(int pixelX, int pixelY,
                          int spanX, int spanY, CellLayout layout, int[] recycle) {
        return layout.findNearestAreaIgnoreOccupied(
                pixelX, pixelY, spanX, spanY, recycle);
    }

    void setup(DragController dragController) {
        mSpringLoadedDragController = new SpringLoadedDragController(mLauncher);
        mDragController = dragController;

        // hardware layers on children are enabled on startup, but should be disabled until
        // needed
        updateChildrenLayersEnabled();
    }

    /**
     * Called at the end of a drag which originated on the workspace.
     */
    public void onDropCompleted(final @Nullable View target, final DragObject d,
                                final boolean success) {
        if (success && target instanceof DeleteDropTarget
                && d.dragInfo instanceof LauncherAppWidgetInfo && mDragInfo != null) {
            // completeDrop checks the stack after the animation. Keep its cells until then.
            // A fling skips the usual reattachment in ButtonDropTarget.
            if (d.dragView != null) d.dragView.detachContentView(true);
            CellLayout layout = getParentCellLayoutForView(mDragInfo.cell);
            if (layout != null) layout.markCellsAsOccupiedForView(mDragInfo.cell);
        } else if (success) {
            if (target != this && mDragInfo != null) {
                removeWorkspaceItem(mDragInfo.cell);
            }
        } else if (mDragInfo != null) {
            WorkspaceFreeMode.cancelTransformedDrag(mDragInfo.cell);
            // Reattach the widget before finding its page. A merged page can hold two screen ids.
            if (mDragInfo.cell instanceof LauncherAppWidgetHostView && d.dragView != null) {
                d.dragView.detachContentView(/* reattachToPreviousParent= */ true);
            }
            final CellLayout cellLayout = getParentCellLayoutForView(mDragInfo.cell);
            if (cellLayout != null) {
                cellLayout.onDropChild(mDragInfo.cell);
                if (target == this || target == null) {
                    mDragInfo.cell.setVisibility(VISIBLE);
                }
            } else if (!d.cancelled && FeatureFlags.IS_STUDIO_BUILD) {
                throw new RuntimeException("Invalid state: cellLayout == null in "
                        + "Workspace#onDropCompleted. Please file a bug. ");
            }
        }
        View cell = getViewByItemId(d.originalDragInfo.id);
        if (d.cancelled && cell != null) {
            cell.setVisibility(VISIBLE);
        }
        mDragInfo = null;
    }

    /** Fills the empty cells of every home page once the launcher is idle. */
    public void compactAllPages() {
        mWorkspaceScreens.forEach(this::compactPageWhenIdle);
    }

    void resumePageCompaction() {
        if (!mPagesToCompact.isEmpty()) {
            removeCallbacks(mCompactPagesRunnable);
            post(mCompactPagesRunnable);
        }
    }

    private void compactPageWhenIdle(CellLayout page) {
        mPagesToCompact.add(page);
        if (!mLauncher.getWorkspaceSelection().isActive()) resumePageCompaction();
    }

    private void compactPagesAfterModel() {
        afterModel(this::compactPages);
    }

    private void afterModel(Runnable action) {
        // Round trip through the model thread, so that a reload or a new item already queued
        // there is bound before the pages are read.
        MODEL_EXECUTOR.execute(() -> MAIN_EXECUTOR.execute(action));
    }

    private void compactPages() {
        if (mPagesToCompact.isEmpty() || !isAttachedToWindow()) {
            return;
        }
        Context context = getContext();
        if (!LauncherPrefs.get(context).get(LauncherPrefs.FILL_EMPTY_CELLS)
                || !Utilities.isWorkspaceEditAllowed(context)
                || WorkspaceFreeMode.isEnabled(context)) {
            mPagesToCompact.clear();
            return;
        }
        // Selection exit schedules one pass over all affected pages.
        if (mLauncher.getWorkspaceSelection().isActive()) return;
        if (!isIdleForCompaction()) {
            removeCallbacks(mCompactPagesRunnable);
            postDelayed(mCompactPagesRunnable, COMPACT_RETRY_DELAY_MS);
            return;
        }
        for (CellLayout page : mPagesToCompact) {
            int screenId = getCellLayoutId(page);
            // Skips removed pages and the temporary drag pages.
            if (screenId >= FIRST_SCREEN_ID) {
                compactPage(page, screenId);
            }
        }
        mPagesToCompact.clear();
    }

    private boolean isIdleForCompaction() {
        return !mLauncher.isWorkspaceLocked()
                && mLauncher.isInState(NORMAL)
                && !mLauncher.getStateManager().isInTransition()
                && !mIsSwitchingState
                && !isPageInTransition()
                && !mLauncher.isTouchInProgress()
                && !mDragController.isDragging()
                && mDragInfo == null
                && mLauncher.getDragLayer().getAnimatedView() == null
                // Open folders, popups and the undo snackbar.
                && AbstractFloatingView.getTopOpenViewWithType(mLauncher,
                        AbstractFloatingView.TYPE_TOUCH_CONTROLLER_NO_INTERCEPT) == null;
    }

    private void compactPage(CellLayout page, int screenId) {
        PagePlan plan = planPage(page, screenId);
        if (plan != null && !plan.moves().isEmpty()) {
            movePage(page, screenId, plan.views(), plan.cells(), plan.moves());
        }
    }

    /** The movable items of one page and where compaction takes them. Null on a broken page. */
    private PagePlan planPage(CellLayout page, int screenId) {
        ShortcutAndWidgetContainer container = page.getShortcutsAndWidgets();
        GridOccupancy blocked = new GridOccupancy(page.getCountX(), page.getCountY());
        List<View> views = new ArrayList<>();
        List<PageCompactor.Cell> cells = new ArrayList<>();
        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            CellLayoutLayoutParams lp = (CellLayoutLayoutParams) child.getLayoutParams();
            if (isMovableByCompaction(child, lp)) {
                views.add(child);
                cells.add(new PageCompactor.Cell(lp.getCellX(), lp.getCellY()));
            } else {
                blocked.markCells(lp.getCellX(), lp.getCellY(), lp.cellHSpan, lp.cellVSpan, true);
            }
        }

        // Unless the page mirrors its columns, reading order starts at the right in RTL.
        boolean rtl = Utilities.isRtl(getResources()) && !container.invertLayoutHorizontally();
        List<PageCompactor.Move> moves = PageCompactor.compact(
                cells, blocked, page.getCountX(), page.getCountY(), rtl);
        if (moves == null) {
            Log.e(TAG, "Not filling empty cells, items overlap on screen " + screenId);
            return null;
        }
        return new PagePlan(views, cells, moves);
    }

    /**
     * Moves the views and the database rows of one page together, or neither.
     *
     * @param views the items of the page, in the order of cells
     * @param cells where the items are now
     */
    private boolean movePage(CellLayout page, int screenId, List<View> views,
            List<PageCompactor.Cell> cells, List<PageCompactor.Move> moves) {
        int moved = 0;
        for (PageCompactor.Move move : moves) {
            if (!page.animateChildToPosition(views.get(move.getIndex()), move.getX(), move.getY(),
                    CellLayout.REORDER_ANIMATION_DURATION, 0, true, true)) {
                break;
            }
            moved++;
        }
        if (moved != moves.size()) {
            Log.e(TAG, "Not filling empty cells, a move was refused on screen " + screenId);
            for (PageCompactor.Move back
                    : PageCompactor.undo(cells, moves.subList(0, moved))) {
                page.animateChildToPosition(views.get(back.getIndex()), back.getX(), back.getY(),
                        CellLayout.REORDER_ANIMATION_DURATION, 0, true, true);
            }
            return false;
        }

        List<ItemInfo> items = new ArrayList<>();
        for (PageCompactor.Move move : moves) {
            ItemInfo info = (ItemInfo) views.get(move.getIndex()).getTag();
            info.cellX = move.getX();
            info.cellY = move.getY();
            items.add(info);
        }
        mLauncher.getModelWriter().moveItemsInDatabase(items, CONTAINER_DESKTOP, screenId);
        return true;
    }

    /** Whether {@link #tidyPages} would move an item of one of these pages. */
    public boolean canTidyPages(int[] screenIds) {
        if (!allowsTidy()) return false;
        for (int screenId : screenIds) {
            CellLayout page = getScreenWithId(screenId);
            PagePlan plan = page == null ? null : planPage(page, screenId);
            if (plan != null && !plan.moves().isEmpty()) return true;
        }
        return false;
    }

    /** Closes the gaps of these pages once, towards the top, and offers to undo it. */
    public void tidyPages(int[] screenIds) {
        afterModel(() -> {
            if (!isAttachedToWindow() || !mLauncher.isInState(EDIT_MODE)
                    || mLauncher.getStateManager().isInTransition() || isDraggingItem()
                    || !canTidyPages(screenIds)) {
                return;
            }
            // Undo of an earlier removal drops every write that waits behind it.
            mLauncher.getUndoDeleteController().commit();
            List<TidiedPage> tidied = new ArrayList<>();
            for (int screenId : screenIds) {
                CellLayout page = getScreenWithId(screenId);
                PagePlan plan = page == null ? null : planPage(page, screenId);
                if (plan != null && !plan.moves().isEmpty() && movePage(
                        page, screenId, plan.views(), plan.cells(), plan.moves())) {
                    int[] ids = plan.views().stream()
                            .mapToInt(view -> ((ItemInfo) view.getTag()).id)
                            .toArray();
                    tidied.add(new TidiedPage(screenId, ids, plan.cells(), plan.moves()));
                }
            }
            if (tidied.isEmpty()) return;
            mLauncher.getHomeEditController().onPagesChanged();
            Set<List<Object>> layout = storedLayout();
            Snackbar.show(mLauncher, R.string.page_tidied, R.string.undo, null,
                    () -> afterModel(() -> undoTidy(tidied, layout)));
        });
    }

    /** Puts every item back, or none if the home screen has changed since it was tidied. */
    private void undoTidy(List<TidiedPage> tidied, Set<List<Object>> layout) {
        if (!isAttachedToWindow() || !allowsTidy() || isDraggingItem()
                || !layout.equals(storedLayout())) {
            return;
        }
        mLauncher.getUndoDeleteController().commit();
        for (TidiedPage page : tidied) {
            List<View> views = new ArrayList<>();
            for (int id : page.ids()) {
                views.add(getViewByItemId(id));
            }
            movePage(getScreenWithId(page.screenId()), page.screenId(), views,
                    PageCompactor.apply(page.cells(), page.moves()),
                    PageCompactor.undo(page.cells(), page.moves()));
        }
        mLauncher.getHomeEditController().onPagesChanged();
    }

    private boolean allowsTidy() {
        return !mLauncher.isWorkspaceLocked()
                && Utilities.isWorkspaceEditAllowed(getContext())
                && !WorkspaceFreeMode.isEnabled(getContext());
    }

    private boolean isDraggingItem() {
        return mDragController.isDragging() || mDragInfo != null;
    }

    /** The grid, the load and the place of every stored item, which an undo relies on. */
    private Set<List<Object>> storedLayout() {
        Set<List<Object>> layout = new HashSet<>();
        InvariantDeviceProfile idp = mLauncher.getDeviceProfile().inv;
        layout.add(List.of(mLauncher.getModel().getModelDbController().getOpenStoreName(),
                mLauncher.getModel().getLastLoadId(), idp.numColumns, idp.numRows));
        mapOverItems((info, view) -> {
            // Predictions and the pinned first page item are not stored.
            if (info != null && info.id != ItemInfo.NO_ID) {
                layout.add(List.of(info.id, info.container, info.screenId, info.cellX,
                        info.cellY, info.spanX, info.spanY));
            }
            return false;
        });
        return layout;
    }

    private record PagePlan(List<View> views, List<PageCompactor.Cell> cells,
            List<PageCompactor.Move> moves) {}

    /** What an undo needs of one page: the ids and former cells of its items, and the moves. */
    private record TidiedPage(int screenId, int[] ids, List<PageCompactor.Cell> cells,
            List<PageCompactor.Move> moves) {}

    private boolean isMovableByCompaction(View view, CellLayoutLayoutParams lp) {
        return view instanceof Reorderable
                && view.getTag() instanceof ItemInfo info
                && (info instanceof WorkspaceItemInfo || info instanceof FolderInfo
                        || info instanceof AppPairInfo)
                && info.container == CONTAINER_DESKTOP
                && info.spanX == 1 && info.spanY == 1
                && lp.cellHSpan == 1 && lp.cellVSpan == 1;
    }

    /**
     * For opposite operation. See {@link #addInScreen}.
     */
    public void removeWorkspaceItem(View v) {
        if (v != null) {
            mLauncher.onWorkspaceItemRemoving(v);
        }
        detachWorkspaceItem(v);
    }

    // Moving an existing view must unregister its old drop target without a delete animation.
    void detachWorkspaceItem(View v) {
        CellLayout parentCell = getParentCellLayoutForView(v);
        if (parentCell != null) {
            parentCell.removeView(v);
        } else if (FeatureFlags.IS_STUDIO_BUILD) {
            // When an app is uninstalled using the drop target, we wait until resume to remove
            // the icon. We also remove all the corresponding items from the workspace at
            // {@link Launcher#bindComponentsRemoved}. That call can come before or after
            // {@link Launcher#mOnResumeCallbacks} depending on how busy the worker thread is.
            Log.e(TAG, "mDragInfo.cell has null parent");
        }
        if (v instanceof DropTarget) {
            mDragController.removeDropTarget((DropTarget) v);
        }
    }

    // The slot, including any temporary reorder coordinates, belongs to both views.
    void replaceStack(WidgetStackView stack, LauncherAppWidgetHostView plain) {
        CellLayout layout = getParentCellLayoutForView(stack);
        if (layout == null) return;
        ShortcutAndWidgetContainer children = layout.getShortcutsAndWidgets();
        layout.mPreviousSolution = null;
        plain.setId(((ItemInfo) plain.getTag()).getViewId());
        plain.setHapticFeedbackEnabled(false);
        plain.setOnLongClickListener(getWorkspaceChildOnLongClickListener());
        children.addView(plain, children.indexOfChild(stack), stack.getLayoutParams());
        stack.giveFocusTo(plain);
        children.removeView(stack);
        stack.release();
        mLauncher.getWorkspaceSelection().bind(plain);
    }

    /**
     * Removed widget from workspace by appWidgetId
     *
     * @param appWidgetId
     */
    public void removeWidget(int appWidgetId) {
        if (mDragInfo != null && mDragInfo.cell instanceof WidgetStackView stack
                && removeStackWidget(stack, appWidgetId)) return;
        mapOverItems((info, view) -> {
            if (view instanceof WidgetStackView stack) {
                return removeStackWidget(stack, appWidgetId);
            }
            if (info instanceof LauncherAppWidgetInfo) {
                LauncherAppWidgetInfo appWidgetInfo = (LauncherAppWidgetInfo) info;
                if (appWidgetInfo.appWidgetId == appWidgetId) {
                    mLauncher.removeSingleWidget(view, appWidgetInfo,
                            "widget is removed in response to widget remove broadcast");
                    return true;
                }
            }
            return false;
        });
    }

    private boolean removeStackWidget(WidgetStackView stack, int appWidgetId) {
        LauncherAppWidgetInfo member = stack.memberForId(appWidgetId);
        if (member == null) return false;
        mLauncher.removeSingleWidget(stack, member,
                "widget is removed in response to widget remove broadcast");
        return true;
    }

    private static int calculateCenteredResizeStart(
            int currentCell,
            int currentSpan,
            int targetSpan,
            int rangeStart,
            int rangeSize) {
        int centeredStart = currentCell + (currentSpan - targetSpan) / 2;
        return Utilities.boundToRange(
                centeredStart,
                rangeStart,
                rangeStart + rangeSize - targetSpan);
    }

    private static int calculateResizeDirection(
            int currentStart,
            int currentSpan,
            int targetStart,
            int targetSpan) {
        int startDelta = targetStart - currentStart;
        int endDelta = targetStart + targetSpan - (currentStart + currentSpan);

        if (startDelta == 0 && endDelta == 0) return 0;
        return Math.abs(endDelta) >= Math.abs(startDelta) ? 1 : -1;
    }

    private static boolean isFolderResizeTargetWithinBounds(
            CellAndSpan target,
            Rect bounds) {
        return target.cellX >= bounds.left
                && target.cellY >= bounds.top
                && target.cellX + target.spanX <= bounds.right
                && target.cellY + target.spanY <= bounds.bottom;
    }

    private static Rect getFolderResizeBounds(
            CellLayout cellLayout,
            CellLayoutLayoutParams lp) {
        int panelStartX = 0;
        int panelWidth = cellLayout.getCountX();

        if (cellLayout instanceof MultipageCellLayout) {
            panelWidth /= 2;
            if (lp.getCellX() >= panelWidth) {
                panelStartX = panelWidth;
            }
        }

        return new Rect(
            panelStartX,
            0,
            panelStartX + panelWidth,
            cellLayout.getCountY());
    }

    @Nullable
    private Point findAutoShrinkFolderSize(FolderIcon folderIcon) {
        if (folderIcon == null) return null;
        if (!(folderIcon.getLayoutParams() instanceof CellLayoutLayoutParams lp)) return null;
        if (!(folderIcon.getTag() instanceof FolderInfo folderInfo)) return null;
        if (folderInfo.container != CONTAINER_DESKTOP
                || folderInfo.getContents().size()
                        <= (folderInfo.getSourceId() == null ? 1 : 0)) return null;

        CellLayout cellLayout = getParentCellLayoutForView(folderIcon);
        if (cellLayout == null) return null;

        Rect currentBounds = new Rect();
        cellLayout.cellToRect(
                lp.getCellX(),
                lp.getCellY(),
                lp.cellHSpan,
                lp.cellVSpan,
                currentBounds);

        FolderPreviewLayout.GridUsage usage =
                folderIcon.calculateWorkspacePreviewGridUsage(
                        currentBounds.width(),
                        currentBounds.height(),
                        lp.cellHSpan,
                        lp.cellVSpan);

        boolean canShrinkX = lp.cellHSpan > 1 && usage.getHasEmptyColumns();
        boolean canShrinkY = lp.cellVSpan > 1 && usage.getHasEmptyRows();
        if (!canShrinkX && !canShrinkY) return null;

        Point bestSize = null;
        int bestArea = -1;
        int bestSpanReduction = Integer.MAX_VALUE;

        for (Point candidate : getAllowedFolderSizes(folderIcon)) {
            boolean grows =
                    candidate.x > lp.cellHSpan || candidate.y > lp.cellVSpan;
            boolean shrinksX = candidate.x < lp.cellHSpan;
            boolean shrinksY = candidate.y < lp.cellVSpan;
            boolean unchanged = !shrinksX && !shrinksY;
            boolean shrinksUsedAxis =
                    (shrinksX && !canShrinkX) || (shrinksY && !canShrinkY);

            if (grows || unchanged || shrinksUsedAxis) continue;

            int area = candidate.x * candidate.y;
            int spanReduction =
                    lp.cellHSpan - candidate.x + lp.cellVSpan - candidate.y;

            if (area > bestArea
                    || (area == bestArea && spanReduction < bestSpanReduction)) {
                bestSize = candidate;
                bestArea = area;
                bestSpanReduction = spanReduction;
            }
        }
        return bestSize;
    }

    public List<Point> getAllowedFolderSizes(FolderIcon folderIcon) {
        if (folderIcon == null) return List.of();
        if (!(folderIcon.getLayoutParams() instanceof CellLayoutLayoutParams lp)) return List.of();
        if (!(folderIcon.getTag() instanceof FolderInfo folderInfo)) return List.of();
        if (folderInfo.container != CONTAINER_DESKTOP) return List.of();

        CellLayout cellLayout = getParentCellLayoutForView(folderIcon);
        if (cellLayout == null) return List.of();

        Rect resizeBounds = getFolderResizeBounds(cellLayout, lp);
        List<Point> allowedSizes = new ArrayList<>();

        for (int spanY = 1; spanY <= resizeBounds.height(); spanY++) {
            for (int spanX = 1; spanX <= resizeBounds.width(); spanX++) {
                allowedSizes.add(new Point(spanX, spanY));
            }
        }

        return allowedSizes;
    }

    public boolean canResizeFolderTo(
            FolderIcon folderIcon,
            int cellX,
            int cellY,
            int spanX,
            int spanY) {
        if (folderIcon == null || spanX <= 0 || spanY <= 0) return false;
        if (!(folderIcon.getLayoutParams() instanceof CellLayoutLayoutParams lp)) return false;
        if (!(folderIcon.getTag() instanceof FolderInfo folderInfo)) return false;
        if (folderInfo.container != CONTAINER_DESKTOP) return false;

        CellLayout cellLayout = getParentCellLayoutForView(folderIcon);
        if (cellLayout == null) return false;

        CellAndSpan target = new CellAndSpan(cellX, cellY, spanX, spanY);
        Rect resizeBounds = getFolderResizeBounds(cellLayout, lp);
        return isFolderResizeTargetWithinBounds(target, resizeBounds);
    }

    public boolean autoShrinkFolder(FolderIcon folderIcon) {
        Point targetSize = findAutoShrinkFolderSize(folderIcon);
        if (targetSize == null) return false;
        AppWidgetResizeFrameBase resizeFrame = AbstractFloatingView.getOpenView(
                mLauncher, AbstractFloatingView.TYPE_WIDGET_RESIZE_FRAME);
        if (resizeFrame != null && resizeFrame.getViewForAccessibility() == folderIcon) {
            resizeFrame.close(false);
        }
        if (!(folderIcon.getLayoutParams() instanceof CellLayoutLayoutParams lp)) return false;

        int targetCellX =
                Utilities.isRtl(folderIcon.getResources())
                        ? lp.getCellX() + lp.cellHSpan - targetSize.x
                        : lp.getCellX();
        int targetCellY = lp.getCellY();

        CellAndSpan target = new CellAndSpan(
                targetCellX,
                targetCellY,
                targetSize.x,
                targetSize.y);

        int[] direction = {
            calculateResizeDirection(
                    lp.getCellX(),
                    lp.cellHSpan,
                    target.cellX,
                    target.spanX),
            calculateResizeDirection(
                    lp.getCellY(),
                    lp.cellVSpan,
                    target.cellY,
                    target.spanY),
        };

        return resizeFolder(folderIcon, target, direction);
    }

    public boolean resizeFolderToSize(
            FolderIcon folderIcon,
            int targetSpanX,
            int targetSpanY) {
        if (folderIcon == null || targetSpanX <= 0 || targetSpanY <= 0) return false;
        if (!(folderIcon.getLayoutParams() instanceof CellLayoutLayoutParams lp)) return false;

        CellLayout cellLayout = getParentCellLayoutForView(folderIcon);
        if (cellLayout == null) return false;

        Rect resizeBounds = getFolderResizeBounds(cellLayout, lp);

        if (targetSpanX > resizeBounds.width()
                || targetSpanY > resizeBounds.height()) return false;

        int targetCellX =
                calculateCenteredResizeStart(
                    lp.getCellX(),
                    lp.cellHSpan,
                    targetSpanX,
                    resizeBounds.left,
                    resizeBounds.width());

        int targetCellY =
                calculateCenteredResizeStart(
                    lp.getCellY(),
                    lp.cellVSpan,
                    targetSpanY,
                    resizeBounds.top,
                    resizeBounds.height());

        int[] direction = {
                calculateResizeDirection(
                    lp.getCellX(),
                    lp.cellHSpan,
                    targetCellX,
                    targetSpanX),

                calculateResizeDirection(
                    lp.getCellY(),
                    lp.cellVSpan,
                    targetCellY,
                    targetSpanY),
        };

        CellAndSpan target = new CellAndSpan(
                targetCellX,
                targetCellY,
                targetSpanX,
                targetSpanY);

        return resizeFolder(folderIcon, target, direction);
    }

    /**
     * Gives an app icon on a home page {@code size} x {@code size} cells. Items around it only move
     * when there is no room otherwise.
     *
     * @param origin where the icon was, and its size there, before the user began to resize it
     * @param others the cells of the other items at that time, which they return to if they can, or
     *     null to leave them where they are now
     * @return false when the size does not fit or the icon cannot be resized
     */
    public boolean resizeHomeIcon(BubbleTextView icon, int size, CellAndSpan origin,
            @Nullable Map<View, CellAndSpan> others) {
        if (mLauncher.isWorkspaceLocked()
                || !(icon.getTag() instanceof WorkspaceItemInfo info)
                || !(icon.getLayoutParams() instanceof CellLayoutLayoutParams lp)) {
            return false;
        }
        CellLayout cellLayout = getParentCellLayoutForView(icon);
        if (cellLayout == null) return false;
        if (mLauncher.getUndoDeleteController().hasPending()) {
            // The offer to undo a deletion drops all that is written after it.
            mLauncher.getUndoDeleteController().commit();
            AbstractFloatingView.closeOpenViews(mLauncher, false,
                    AbstractFloatingView.TYPE_SNACKBAR);
        }
        // An item that was moved back can share cells with the old area of the icon.
        boolean moved = others != null && cellLayout.moveItemsTo(others, icon);
        Point cell = HomeIconSpan.resize(mLauncher, mLauncher.getModelWriter(), info, size,
                getCellLayoutId(cellLayout), origin.cellX, origin.cellY,
                cellLayout.getOccupiedByOthers(icon), getFolderResizeBounds(cellLayout, lp),
                origin.spanX);
        if (cell != null) {
            lp.setCellX(cell.x);
            lp.setTmpCellX(cell.x);
            lp.setCellY(cell.y);
            lp.setTmpCellY(cell.y);
            lp.cellHSpan = size;
            lp.cellVSpan = size;
        }
        cellLayout.rebuildOccupiedFromChildren();
        boolean resized = cell != null;
        if (!resized && HomeIconSpan.canResize(mLauncher, info)) {
            CellAndSpan target = getHomeIconTarget(cellLayout, lp, size, origin);
            resized = target != null && cellLayout.resizeView(icon, target,
                    getResizeDirection(origin, target));
        }
        if (resized) {
            icon.requestLayout();
        } else if (moved && !resizeHomeIcon(icon, lp.cellHSpan, origin, others)) {
            // The other items could not make way for the current size again. All fit as they were.
            resizeHomeIcon(icon, origin.spanX, origin, others);
        }
        return resized;
    }

    /** The cells for a new size of a home icon if other items make room, or null. */
    @Nullable
    private static CellAndSpan getHomeIconTarget(CellLayout cellLayout, CellLayoutLayoutParams lp,
            int size, CellAndSpan origin) {
        Rect bounds = getFolderResizeBounds(cellLayout, lp);
        if (size < 1 || size > HomeIconSpan.MAX
                || size > bounds.width() || size > bounds.height()) {
            return null;
        }
        return new CellAndSpan(
                Math.min(origin.cellX, bounds.right - size),
                Math.min(origin.cellY, bounds.bottom - size), size, size);
    }

    private static int[] getResizeDirection(CellAndSpan from, CellAndSpan to) {
        return new int[] {
                calculateResizeDirection(from.cellX, from.spanX, to.cellX, to.spanX),
                calculateResizeDirection(from.cellY, from.spanY, to.cellY, to.spanY)};
    }

    /** Whether there is room for {@link #resizeHomeIcon} from the current size of the icon. */
    public boolean canResizeHomeIcon(BubbleTextView icon, int size) {
        CellLayout cellLayout = getParentCellLayoutForView(icon);
        if (cellLayout == null || !HomeIconSpan.canResize(mLauncher, icon.getTag())
                || !(icon.getLayoutParams() instanceof CellLayoutLayoutParams lp)) {
            return false;
        }
        if (HomeIconSpan.place(lp.getCellX(), lp.getCellY(), lp.cellHSpan, size,
                cellLayout.getOccupiedByOthers(icon),
                getFolderResizeBounds(cellLayout, lp)) != null) {
            return true;
        }
        CellAndSpan current =
                new CellAndSpan(lp.getCellX(), lp.getCellY(), lp.cellHSpan, lp.cellVSpan);
        CellAndSpan target = getHomeIconTarget(cellLayout, lp, size, current);
        return target != null
                && cellLayout.canResizeView(icon, target, getResizeDirection(current, target));
    }

    public boolean resizeFolder(FolderIcon folderIcon, CellAndSpan target, int[] direction) {
        if (folderIcon == null
                || target == null
                || direction == null
                || direction.length != 2) return false;

        if (!canResizeFolderTo(
                folderIcon,
                target.cellX,
                target.cellY,
                target.spanX,
                target.spanY)) return false;

        CellLayout cellLayout = getParentCellLayoutForView(folderIcon);
        if (cellLayout == null) return false;
        if (!(folderIcon.getTag() instanceof FolderInfo folderInfo)) return false;

        int oldSpanX = folderInfo.spanX;
        int oldSpanY = folderInfo.spanY;
        int oldMinSpanX = folderInfo.minSpanX;
        int oldMinSpanY = folderInfo.minSpanY;

        folderInfo.spanX = target.spanX;
        folderInfo.spanY = target.spanY;
        folderInfo.minSpanX = target.spanX;
        folderInfo.minSpanY = target.spanY;

        boolean resized = false;
        try {
            resized = cellLayout.resizeView(folderIcon, target, direction);
            if (resized) {
                mLauncher.getModelWriter().updateItemInDatabase(folderInfo);
            }
            return resized;
        } finally {
            if (!resized) {
                folderInfo.spanX = oldSpanX;
                folderInfo.spanY = oldSpanY;
                folderInfo.minSpanX = oldMinSpanX;
                folderInfo.minSpanY = oldMinSpanY;
            }
        }
    }

    public boolean isDropEnabled() {
        return true;
    }

    @Override
    protected void dispatchRestoreInstanceState(SparseArray<Parcelable> container) {
        // We don't dispatch restoreInstanceState to our children using this code path.
        // Some pages will be restored immediately as their items are bound immediately, and
        // others we will need to wait until after their items are bound.
        mSavedStates = container;
    }

    public void restoreInstanceStateForChild(int child) {
        if (mSavedStates != null) {
            mRestoredPages.add(child);
            CellLayout cl = (CellLayout) getChildAt(child);
            if (cl != null) {
                cl.restoreInstanceState(mSavedStates);
            }
        }
    }

    public void restoreInstanceStateForRemainingPages() {
        int count = getChildCount();
        for (int i = 0; i < count; i++) {
            if (!mRestoredPages.contains(i)) {
                restoreInstanceStateForChild(i);
            }
        }
        mRestoredPages.clear();
        mSavedStates = null;
    }

    @Override
    public boolean scrollLeft() {
        boolean result = false;
        if (!mIsSwitchingState && workspaceInScrollableState()) {
            result = super.scrollLeft();
        }
        Folder openFolder = Folder.getOpen(mLauncher);
        if (openFolder != null) {
            openFolder.completeDragExit();
        }
        return result;
    }

    @Override
    public boolean scrollRight() {
        boolean result = false;
        if (!mIsSwitchingState && workspaceInScrollableState()) {
            result = super.scrollRight();
        }
        Folder openFolder = Folder.getOpen(mLauncher);
        if (openFolder != null) {
            openFolder.completeDragExit();
        }
        return result;
    }

    /** Returns the workspace or hotseat layout containing the view, or null if it is detached. */
    @Nullable
    public CellLayout getParentCellLayoutForView(View v) {
        for (CellLayout layout : getWorkspaceAndHotseatCellLayouts()) {
            if (layout.getShortcutsAndWidgets().indexOfChild(v) > -1) {
                return layout;
            }
        }
        return null;
    }

    /**
     * Returns a list of all the CellLayouts on the Homescreen.
     */
    private CellLayout[] getWorkspaceAndHotseatCellLayouts() {
        int screenCount = getChildCount();
        final CellLayout[] layouts;
        if (mLauncher.getHotseat() != null) {
            layouts = new CellLayout[screenCount + 1];
            layouts[screenCount] = mLauncher.getHotseat();
        } else {
            layouts = new CellLayout[screenCount];
        }
        for (int screen = 0; screen < screenCount; screen++) {
            layouts[screen] = (CellLayout) getChildAt(screen);
        }
        return layouts;
    }

    public LauncherAppWidgetHostView getWidgetForAppWidgetId(final int appWidgetId) {
        View result = mapOverItems((info, v) -> v instanceof WidgetStackView stack
                ? stack.memberForId(appWidgetId) != null
                : (info instanceof LauncherAppWidgetInfo lawi) && lawi.appWidgetId == appWidgetId);
        return result instanceof WidgetStackView stack ? stack.viewForId(appWidgetId)
                : (LauncherAppWidgetHostView) result;
    }

    void clearDropTargets() {
        mapOverItems(new ItemOperator() {
            @Override
            public boolean evaluate(ItemInfo info, View v) {
                if (v instanceof DropTarget) {
                    mDragController.removeDropTarget((DropTarget) v);
                }
                // not done, process all the shortcuts
                return false;
            }
        });
    }

    /**
     * Removes items that match the {@param matcher}. When applications are removed
     * as a part of an update, this is called to ensure that other widgets and application
     * shortcuts are not removed.
     *
     * @param persistChanges if true, any dependent changes will be persisted to the DB
     */
    public void removeItemsByMatcher(final Predicate<ItemInfo> matcher, boolean persistChanges) {
        if (persistChanges && mDragInfo != null && mDragInfo.cell instanceof WidgetStackView) {
            mLauncher.modelCallbacks.cancelChangingStackDrag(List.of(), matcher);
        }
        for (CellLayout layout : getWorkspaceAndHotseatCellLayouts()) {
            ShortcutAndWidgetContainer container = layout.getShortcutsAndWidgets();
            // Iterate in reverse order as we are removing items
            for (int i = container.getChildCount() - 1; i >= 0; i--) {
                View child = container.getChildAt(i);
                ItemInfo info = (ItemInfo) child.getTag();

                if (child instanceof WidgetStackView stack
                        && (persistChanges || !matcher.test(info))) {
                    if (stack.getStoredMembers().stream().anyMatch(matcher)) {
                        mLauncher.modelCallbacks.refreshStack(stack, List.of(), persistChanges);
                    }
                    continue;
                }
                if (matcher.test(info)) {
                    mLauncher.onWorkspaceItemRemoving(child);
                    layout.removeViewInLayout(child);
                    if (child instanceof DropTarget) {
                        mDragController.removeDropTarget((DropTarget) child);
                    }
                } else if (child instanceof FolderIcon folderIcon) {
                    FolderInfo folderInfo = (FolderInfo) info;
                    ItemInfo[] matches = folderInfo.getContents().stream()
                            .filter(item -> matcher.test(item)
                                    || (item instanceof AppPairInfo pair && pair.anyMatch(matcher)))
                            .toArray(ItemInfo[]::new);
                    if (matches.length > 0) {
                        if (persistChanges) {
                            for (ItemInfo match : matches) {
                                if (match instanceof AppPairInfo pair && !matcher.test(pair)) {
                                    mLauncher.getModelWriter()
                                            .deleteCollectionAndContentsFromDatabase(pair);
                                }
                            }
                        }
                        folderIcon.getFolder().removeFolderContent(false, matches);
                        if (folderIcon.getFolder().isOpen()) {
                            folderIcon.getFolder().close(false /* animate */);
                        }
                    }
                } else if (info instanceof AppPairInfo api) {
                    // If an app pair's member apps are being removed, delete the whole app pair.
                    if (api.anyMatch(matcher)) {
                        mLauncher.removeItem(child, info, persistChanges);
                    }
                }
            }
        }

        if (persistChanges) {
            mLauncher.getWorkspaceSelection().refresh();
            stripEmptyScreens();
        }
    }

    @Nullable
    @Override
    public CellInfo getCellInfoForView(@NonNull View view) {
        ViewParent parent = view.getParent();
        if (parent != null
                && parent.getParent() instanceof CellLayout cl
                && view.getLayoutParams() instanceof CellLayoutLayoutParams lp) {
            int container = mLauncher.isHotseatLayout(cl) ? CONTAINER_HOTSEAT : CONTAINER_DESKTOP;
            CellPos pos = getCellPosMapper().mapPresenterToModel(
                    lp.getCellX(), lp.getCellY(), getCellLayoutId(cl), container);
            return new CellInfo(view,
                    pos.screenId, container, pos.cellX, pos.cellY, lp.cellHSpan, lp.cellVSpan);
        }
        return null;
    }

    @Override
    public boolean isContainerSupported(int container) {
        return container == CONTAINER_DESKTOP
                || container == CONTAINER_HOTSEAT
                || container == CONTAINER_ALL_APPS_PREDICTION
                || container == CONTAINER_HOTSEAT_PREDICTION;
    }

    @Override
    public View mapOverItems(@NonNull ItemOperator op) {
        return mapOverCellLayouts(getWorkspaceAndHotseatCellLayouts(), op);
    }

    @Override
    public View mapOverVisibleItems(@NonNull ItemOperator op) {
        for (int index : getVisiblePageIndices()) {
            CellLayout page = (CellLayout) getChildAt(index);
            // The first page pinned item has no ItemInfo tag.
            View result = page.mapOverItems((info, view) -> info != null && op.evaluate(info, view));
            if (result != null) return result;
        }
        return null;
    }

    /**
     * Perform {param op} over all the items in the provided {param layouts} until a match is found
     */
    public static View mapOverCellLayouts(CellLayout[] layouts, ItemOperator op) {
        for (CellLayout layout : layouts) {
            // TODO(b/128460496) Potential race condition where layout is not yet loaded
            View result = layout == null ? null : layout.mapOverItems(op);
            if (result != null) return result;
        }
        return null;
    }

    /**
     * Remove workspace icons & widget information related to items in matcher.
     *
     * @param matcher the matcher generated by the caller.
     */
    public void persistRemoveItemsByMatcher(Predicate<ItemInfo> matcher,
                                            @Nullable final String reason) {
        mLauncher.getModelWriter().deleteItemsFromDatabase(matcher, reason);
        removeItemsByMatcher(matcher, true);
    }

    public boolean isOverlayShown() {
        return mOverlayShown;
    }

    public int getDefaultPage() {
        return mLauncher.getHomePageActions().mainPageIndex();
    }

    /** Returns the folders that scroll in place to their first app. */
    void resetFolderScroll() {
        mapOverItems((info, view) -> {
            if (view instanceof FolderIcon folderIcon) folderIcon.resetItemScroll();
            return false;
        });
    }

    /** Moves to the default page and requests focus on it, or runs the action if already there. */
    public void moveToDefaultScreen() {
        int page = getDefaultPage();
        if (workspaceInModalState()) {
            cancelLoop();
        } else if (mLoopPage != null || hasPendingWrap()) {
            // Go directly home without first settling on the outgoing edge.
            forceFinishScroller();
            setCurrentPage(page);
        } else {
            cancelLoop();
            if (getNextPage() != page) {
                snapToPage(page);
            } else {
                GestureActions.execute(mLauncher, mLauncher,
                        GestureActions.getHomeButtonAction(mLauncher),
                        LauncherPrefs.HOME_BUTTON_APP);
            }
        }
        View child = getChildAt(page);
        if (child != null) {
            child.requestFocus();
        }
    }

    /**
     * Set the given view's pivot point to match the workspace's, so that it scales together. Since
     * both this view and workspace can move, transform the point manually instead of using
     * dragLayer.getDescendantCoordRelativeToSelf and related methods.
     */
    public void setPivotToScaleWithSelf(View sibling) {
        sibling.setPivotY(getPivotY() + getTop()
                - sibling.getTop() - sibling.getTranslationY());
        sibling.setPivotX(getPivotX() + getLeft()
                - sibling.getLeft() - sibling.getTranslationX());
    }

    @Override
    public int getExpectedHeight() {
        return getMeasuredHeight() <= 0 || !mIsLayoutValid
                ? mLauncher.getDeviceProfile().getDeviceProperties().getHeightPx() : getMeasuredHeight();
    }

    @Override
    public int getExpectedWidth() {
        return getMeasuredWidth() <= 0 || !mIsLayoutValid
                ? mLauncher.getDeviceProfile().getDeviceProperties().getWidthPx() : getMeasuredWidth();
    }

    @Override
    protected boolean canAnnouncePageDescription() {
        return Float.compare(mOverlayProgress, 0f) == 0;
    }

    @Override
    protected void announcePageForAccessibility() {
        // Talkback focuses on AccessibilityActionView by default, so we need to modify the state
        // description there in order for the change in page scroll to be announced.
        updateAccessibilityViewPageDescription();
    }

    /**
     * Updates the state description that is set on the accessibility actions view for the
     * workspace.
     * <p>The updated value is called out when talkback focuses on the view and is not disruptive.
     * </p>
     */
    protected void updateAccessibilityViewPageDescription() {
        // Set the state description on accessibility action view so that when it is focused,
        // talkback describes the correct state of home screen pages.
        ViewCompat.setStateDescription(mLauncher.getAccessibilityActionView(),
                getCurrentPageDescription());
    }

    @Override
    protected String getCurrentPageDescription() {
        int pageIndex = (mNextPage != INVALID_PAGE) ? mNextPage : mCurrentPage;
        return getPageDescription(pageIndex);
    }

    private String getDropPageDescription() {
        int page = indexOfChild(mDragTargetLayout);
        return page < 0 ? getCurrentPageDescription() : getPageDescription(page);
    }

    /**
     * @param page page index.
     * @return Description of the page at the given page index.
     */
    @Override
    public String getPageDescription(int page) {
        int nScreens = getChildCount();
        int extraScreenId = mScreenOrder.indexOf(EXTRA_EMPTY_SCREEN_ID);
        if (extraScreenId >= 0 && nScreens > 1) {
            if (page == extraScreenId || (isTwoPanelEnabled() && page == extraScreenId + 1)) {
                return getContext().getString(R.string.workspace_new_page);
            }
        }
        if (nScreens == 0) {
            // When the workspace is not loaded, we do not know how many screen will be bound.
            return getContext().getString(R.string.home_screen);
        }
        int panelCount = getPanelCount();
        int currentPage = (page / panelCount) + 1;
        int totalPages = nScreens / panelCount + nScreens % panelCount;

        // When dragging, a blank screen is added. This increases the total page count, but we still
        // want to describe the original page count where icons are currently pinned
        if (extraScreenId > 0) totalPages--;

        return getContext().getString(R.string.workspace_scroll_format, currentPage, totalPages);
    }

    @Override
    protected boolean isSignificantMove(float absoluteDelta, int pageOrientedSize) {
        DeviceProfile deviceProfile = mLauncher.getDeviceProfile();
        if (!deviceProfile.getDeviceProperties().isLargeScreen()) {
            return super.isSignificantMove(absoluteDelta, pageOrientedSize);
        }

        return absoluteDelta
                > deviceProfile.getDeviceProperties().getAvailableWidthPx() * SIGNIFICANT_MOVE_SCREEN_WIDTH_PERCENTAGE;
    }

    @Override
    public CellPosMapper getCellPosMapper() {
        return mLauncher.getCellPosMapper();
    }

    private class StateTransitionListener extends AnimatorListenerAdapter
            implements AnimatorUpdateListener {

        @Override
        public void onAnimationUpdate(ValueAnimator anim) {
            mTransitionProgress = anim.getAnimatedFraction();
        }

        @Override
        public void onAnimationStart(Animator animation) {
            onStartStateTransition();
        }

        @Override
        public void onAnimationEnd(Animator animation) {
            onEndStateTransition();
        }
    }

    private void runOnFirstFailure(List<CompletableFuture<Boolean>> futures, Runnable runnable) {
        final AtomicBoolean failure = new AtomicBoolean(false);
        for (final CompletableFuture<Boolean> future : futures) {
            future.whenComplete((result, throwable) -> {
                if ((throwable != null || !result) && failure.compareAndSet(false, true)) {
                    runnable.run();
                }
            });
        }
    }

    private void runOnLauncherState(LauncherState state, Runnable block) {
        final StateManager<LauncherState, Launcher> stateManager = mLauncher.getStateManager();
        if (stateManager.getState() == state) {
            block.run();
            return;
        }
        stateManager.addStateListener(new StateManager.StateListener<>() {
            @Override
            public void onStateTransitionComplete(LauncherState finalState) {
                if (finalState == state) {
                    block.run();
                    stateManager.removeStateListener(this);
                }
            }
        });
    }

    /** Interface implemented by a view to indicate that it can scroll horizontally */
    public interface ScrollableContent {

        /** Returns true if the view can scroll horizontally and thur prevent workspace scroll */
        boolean canScrollHorizontally();
    }
}
