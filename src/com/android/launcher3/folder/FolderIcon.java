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

package com.android.launcher3.folder;

import static com.android.launcher3.UtilitiesKt.drawWorkspaceItemSelectionHighlight;
import static com.android.launcher3.folder.ClippedFolderIconLayoutRule.ICON_OVERLAP_FACTOR;
import static com.android.launcher3.folder.ClippedFolderIconLayoutRule.MAX_NUM_ITEMS_IN_PREVIEW;
import static com.android.launcher3.folder.FolderGridOrganizer.createFolderGridOrganizer;
import static com.android.launcher3.folder.PreviewItemManager.INITIAL_ITEM_ANIMATION_DURATION;
import static com.android.launcher3.icons.IconNormalizer.ICON_VISIBLE_AREA_FACTOR;
import static com.android.launcher3.logging.StatsLogManager.LauncherEvent.LAUNCHER_FOLDER_AUTO_LABELED;
import static com.android.launcher3.logging.StatsLogManager.LauncherEvent.LAUNCHER_FOLDER_AUTO_LABELING_SKIPPED_EMPTY_PRIMARY;
import static com.android.launcher3.logging.StatsLogManager.LauncherEvent.LAUNCHER_FOLDER_AUTO_LABELING_SKIPPED_EMPTY_SUGGESTIONS;
import static com.android.launcher3.model.data.FolderInfo.willAcceptItemType;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.text.Layout;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.Property;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewDebug;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityEvent;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;

import com.android.app.animation.Interpolators;
import com.android.launcher3.Alarm;
import com.android.launcher3.BubbleTextView;
import com.android.launcher3.CellLayout;
import com.android.launcher3.CheckLongPressHelper;
import com.android.launcher3.DeviceProfile;
import com.android.launcher3.DropTarget.DragObject;
import com.android.launcher3.Flags;
import com.android.launcher3.FreeIconTransformHost;
import com.android.launcher3.Launcher;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.LauncherSettings;
import com.android.launcher3.LauncherState;
import com.android.launcher3.OnAlarmListener;
import com.android.launcher3.R;
import com.android.launcher3.Reorderable;
import com.android.launcher3.Utilities;
import com.android.launcher3.Workspace;
import com.android.launcher3.WorkspaceFreeMode;
import com.android.launcher3.allapps.ActivityAllAppsContainerView;
import com.android.launcher3.anim.AnimatedFloat;
import com.android.launcher3.celllayout.CellLayoutLayoutParams;
import com.android.launcher3.dot.FolderDotInfo;
import com.android.launcher3.dot.NotificationBadgeCounter;
import com.android.launcher3.dragndrop.BaseItemDragListener;
import com.android.launcher3.dragndrop.DragLayer;
import com.android.launcher3.dragndrop.DragView;
import com.android.launcher3.dragndrop.DraggableView;
import com.android.launcher3.flowerpot.Flowerpot;
import com.android.launcher3.graphics.ThemeManager;
import com.android.launcher3.homeedit.SelectionMark;
import com.android.launcher3.homescreenfiles.HomeScreenFilesUtils;
import com.android.launcher3.icons.DotRenderer;
import com.android.launcher3.logger.LauncherAtom.FromState;
import com.android.launcher3.logger.LauncherAtom.ToState;
import com.android.launcher3.logging.InstanceId;
import com.android.launcher3.logging.StatsLogManager;
import com.android.launcher3.model.data.AppPairInfo;
import com.android.launcher3.model.data.FolderInfo;
import com.android.launcher3.model.data.FolderInfo.LabelState;
import com.android.launcher3.model.data.ItemInfo;
import com.android.launcher3.model.data.WorkspaceItemFactory;
import com.android.launcher3.model.data.WorkspaceItemInfo;
import com.android.launcher3.popup.IconViewController;
import com.android.launcher3.popup.Poppable;
import com.android.launcher3.popup.PoppableType;
import com.android.launcher3.touch.CustomActionsListener;
import com.android.launcher3.touch.CustomEventsTouchHandler;
import com.android.launcher3.touch.CustomTouchDelegate;
import com.android.launcher3.touch.ItemClickHandler;
import com.android.launcher3.touch.WorkspaceItemCustomActionsListener;
import com.android.launcher3.util.MultiPropertyFactory;
import com.android.launcher3.util.MultiTranslateDelegate;
import com.android.launcher3.util.Themes;
import com.android.launcher3.util.Thunk;
import com.android.launcher3.views.ActivityContext;
import com.android.launcher3.views.FloatingIconViewCompanion;
import com.android.launcher3.widget.PendingAddShortcutInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * An icon that can appear on in the workspace representing an {@link Folder}.
 */
public class FolderIcon extends FrameLayout implements FloatingIconViewCompanion,
        DraggableView, Reorderable, Poppable, IconViewController, CustomTouchDelegate,
        FreeIconTransformHost, SelectionMark.Host {

    private final MultiTranslateDelegate mTranslateDelegate = new MultiTranslateDelegate(this);
    @Thunk ActivityContext mActivity;
    @Thunk Folder mFolder;
    public FolderInfo mInfo;

    private final CheckLongPressHelper mLongPressHelper;
    // TODO(b/465247812): Remove this and overridden functions in favor of Kotlin interface
    //  delegation, upon file conversion to Kotlin.
    private final CustomEventsTouchHandler mCustomEventsTouchHandler;

    static final int DROP_IN_ANIMATION_DURATION = 400;

    // Flag whether the folder should open itself when an item is dragged over is enabled.
    public static final boolean SPRING_LOADING_ENABLED = true;

    // Delay when drag enters until the folder opens, in miliseconds.
    private static final int ON_OPEN_DELAY = 800;

    /** Radius of the dot next to the name, relative to the size of the text. */
    private static final float NAME_DOT_RADIUS_FACTOR = 0.22f;
    private static final int NAME_DOT_SHADOW_COLOR = 0x66000000;

    @Thunk BubbleTextView mFolderName;

    PreviewBackground mBackground = new PreviewBackground(getContext());
    private boolean mBackgroundIsVisible = true;

    FolderGridOrganizer mPreviewVerifier;
    final ClippedFolderIconLayoutRule mPreviewLayoutRule;
    private final PreviewItemManager mPreviewItemManager;
    private final FolderIconScroll mItemScroll = new FolderIconScroll(this);
    /** Only while the folder scrolls in place. */
    @Nullable
    private FolderIconItemAccess mItemAccess;
    private boolean mIsScrollResetPending;
    private PreviewItemDrawingParams mTmpParams = new PreviewItemDrawingParams(0, 0, 0);
    private final List<ItemInfo> mCurrentPreviewItems = new ArrayList<>();

    boolean mAnimating = false;

    private final Alarm mOpenAlarm = new Alarm(getContext().getMainLooper());

    private boolean mForceHideDot;
    @ViewDebug.ExportedProperty(category = "launcher", deepExport = true)
    private final FolderDotInfo mDotInfo = new FolderDotInfo();
    private DotRenderer mDotRenderer;
    private final NotificationBadgeCounter mNotificationBadgeCounter =
            new NotificationBadgeCounter();
    private final int mDotColor;
    private int mBadgeCount;
    private String mBadgeStyle = LauncherPrefs.FOLDER_BADGE_NUMBER;
    private final Paint mNameDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    @ViewDebug.ExportedProperty(category = "launcher", deepExport = true)
    private final DotRenderer.DrawParams mDotParams;
    private float mDotScale;
    private Animator mDotScaleAnim;

    private Rect mTouchArea = new Rect();

    @Nullable
    private SelectionMark mSelectionMark;

    @Nullable
    private FolderPreviewLayout.ItemPlacement mPressedPreviewItem;
    /** Where the finger was lifted from {@link #mPressedPreviewItem}. */
    private float mTapX;
    private float mTapY;
    /** The finger only stops the moving apps, unless it goes on to drag or is held. */
    private boolean mIsTapIgnored;

    private int mDefaultLabelPaddingLeft = -1;
    private int mDefaultLabelPaddingRight = -1;
    private int mDefaultLabelPaddingTop = -1;
    private int mDefaultLabelPaddingBottom = -1;

    @Nullable
    private PreviewItemLaunchSource mPreviewItemLaunchSource;

    private float mScaleForReorderBounce = 1f;

    private static final Property<FolderIcon, Float> DOT_SCALE_PROPERTY
            = new Property<FolderIcon, Float>(Float.TYPE, "dotScale") {
        @Override
        public Float get(FolderIcon folderIcon) {
            return folderIcon.mDotScale;
        }

        @Override
        public void set(FolderIcon folderIcon, Float value) {
            folderIcon.mDotScale = value;
            folderIcon.invalidate();
        }
    };

    private boolean mRequestedTextVisible = true;
    private boolean mIsResizing;

    public void setIsResizing(boolean isResizing) {
        boolean started = isResizing && !mIsResizing;
        mIsResizing = isResizing;
        // A live resize applies the new span immediately. Drop the in-flight preview
        // animation so the pill and icons don't ease in behind the finger.
        if (started) {
            mBackground.cancelBoundsAnimation();
            mPreviewItemManager.updatePreviewItems(false);
        }
        if (mFolderName == null) return;
        if (!isResizing) {
            updateTextVisibility();
        }
        layoutFolderName();
    }

    public boolean isResizing() {
        return mIsResizing;
    }

    public boolean shouldShowFolderName() {
        return mFolderName != null && mRequestedTextVisible
                && mFolderName.shouldShowLabel();
    }

    public int getFolderLabelHeight() {
        if (shouldShowFolderName() && mFolderName != null) {
            Paint.FontMetrics fm = mFolderName.getPaint().getFontMetrics();
            return mFolderName.getCompoundDrawablePadding() + (int) Math.ceil(fm.bottom - fm.top);
        }
        return 0;
    }

    int getCurrentSpanX() {
        if (!usesWorkspacePreviewLayout()) return 1;

        return getLayoutParams() instanceof CellLayoutLayoutParams lp
                ? lp.cellHSpan
                : mInfo.spanX;
    }

    int getCurrentSpanY() {
        if (!usesWorkspacePreviewLayout()) return 1;

        return getLayoutParams() instanceof CellLayoutLayoutParams lp
                ? lp.cellVSpan
                : mInfo.spanY;
    }

    public boolean usesWorkspacePreviewLayout() {
        if (mInfo == null
                || mInfo.container != LauncherSettings.Favorites.CONTAINER_DESKTOP) {
            return false;
        }
        // A 1x1 desktop folder keeps the classic clipped preview. The grid preview is only
        // for a folder that actually spans more than one cell, including while it is resizing.
        int spanX;
        int spanY;
        if (getLayoutParams() instanceof CellLayoutLayoutParams lp) {
            spanX = lp.cellHSpan;
            spanY = lp.cellVSpan;
        } else {
            spanX = mInfo.spanX;
            spanY = mInfo.spanY;
        }
        return spanX > 1 || spanY > 1;
    }

    private void updateTextVisibility() {
        if (mFolderName == null || mActivity == null || mInfo == null) return;
        mFolderName.setVisibility(shouldShowFolderName() ? VISIBLE : INVISIBLE);
        if (isListRow()) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mFolderName.getLayoutParams();
        lp.gravity = android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL;
        mFolderName.setCompoundDrawables(null, null, null, null);
        mFolderName.setSingleLineLabel(isMultiSpanFolder());

        // On both sides, so that the name stays in the center.
        int dotSpace = showsDotNextToName() && (hasDot() || mDotScale > 0)
                ? getNameDotGap() + 2 * getNameDotRadius() : 0;
        if (isMultiSpanFolder()) {
            lp.height = FrameLayout.LayoutParams.WRAP_CONTENT;
            lp.topMargin = 0;
            mFolderName.setGravity(Gravity.CENTER_HORIZONTAL);
            mFolderName.setPadding(dotSpace, 0, dotSpace, 0);
        } else {
            DeviceProfile grid = mActivity.getDeviceProfile();
            boolean isAllAppsFolder = mInfo.container == ItemInfo.NO_ID;
            lp.height = isAllAppsFolder
                    ? FrameLayout.LayoutParams.WRAP_CONTENT : FrameLayout.LayoutParams.MATCH_PARENT;
            lp.topMargin = isAllAppsFolder
                    ? grid.getAllAppsProfile().getIconSizePx()
                            + grid.getAllAppsProfile().getIconDrawablePaddingPx()
                    : grid.getWorkspaceProfile().getIconSizePx()
                            + grid.getWorkspaceProfile().getIconDrawablePaddingPx();
            mFolderName.setPadding(mDefaultLabelPaddingLeft + dotSpace, mDefaultLabelPaddingTop,
                    mDefaultLabelPaddingRight + dotSpace, mDefaultLabelPaddingBottom);
        }
        mFolderName.setLayoutParams(lp);
    }

    public FolderIcon(Context context) {
        this(context, null);
    }

    public FolderIcon(Context context, AttributeSet attrs) {
        super(context, attrs);

        mLongPressHelper = new CheckLongPressHelper(this);
        mCustomEventsTouchHandler = new CustomEventsTouchHandler(this, (event) -> {
            trackPressedPreviewItem(event);
            // Call the superclass onTouchEvent first, because sometimes it changes the state to
            // isPressed() on an ACTION_UP
            super.onTouchEvent(event);
            mLongPressHelper.onTouchEvent(event);
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                post(() -> {
                    mPressedPreviewItem = null;
                    mIsTapIgnored = false;
                });
            }
            // Keep receiving the rest of the events
            return true;
        }, this::shouldIgnoreTouchDown);
        mPreviewLayoutRule = new ClippedFolderIconLayoutRule();
        mPreviewItemManager = new PreviewItemManager(this);

        mDotParams = new DotRenderer.DrawParams();
        mDotColor = Themes.getAttrColor(context, R.attr.notificationDotColor);
        mDotParams.setDotColor(mDotColor);
        int outlineColor = ThemeManager.INSTANCE.get(context).isIconThemeEnabled()
                ? context.getColor(R.color.notification_dot_outline_themed) : Color.WHITE;
        mDotParams.setOutlineColor(outlineColor);
        mDotParams.shapeInfo = ThemeManager.INSTANCE.get(context).getIconState().getIconShapeInfo();
    }

    public static <T extends Context & ActivityContext> FolderIcon inflateFolderAndIcon(int resId,
            T activityContext, ViewGroup group, FolderInfo folderInfo) {
        Folder folder = Folder.fromXml(activityContext);

        FolderIcon icon = inflateIcon(resId, activityContext, group, folderInfo);
        folder.setFolderIcon(icon);
        folder.bind(folderInfo);

        icon.setFolder(folder);
        return icon;
    }

    /**
     * Builds a FolderIcon to be added to the activity.
     * This method doesn't add any listeners to the FolderInfo, and hence any changes to the info
     * will not be reflected in the folder.
     */
    public static FolderIcon inflateIcon(int resId, ActivityContext activity,
            @Nullable ViewGroup group, FolderInfo folderInfo) {
        @SuppressWarnings("all") // suppress dead code warning
        final boolean error = INITIAL_ITEM_ANIMATION_DURATION >= DROP_IN_ANIMATION_DURATION;
        if (error) {
            throw new IllegalStateException("DROP_IN_ANIMATION_DURATION must be greater than " +
                    "INITIAL_ITEM_ANIMATION_DURATION, as sequencing of adding first two items " +
                    "is dependent on this");
        }

        DeviceProfile grid = activity.getDeviceProfile();
        LayoutInflater inflater = (group != null)
                ? LayoutInflater.from(group.getContext())
                : activity.getLayoutInflater();
        FolderIcon icon = (FolderIcon) inflater.inflate(resId, group, false);

        icon.setClipToPadding(false);
        icon.mFolderName = icon.findViewById(R.id.folder_icon_name);
        icon.mDefaultLabelPaddingLeft = icon.mFolderName.getPaddingLeft();
        icon.mDefaultLabelPaddingRight = icon.mFolderName.getPaddingRight();
        icon.mDefaultLabelPaddingTop = icon.mFolderName.getPaddingTop();
        icon.mDefaultLabelPaddingBottom = icon.mFolderName.getPaddingBottom();
        // Like iOS, a folder is never left without a name.
        if (TextUtils.isEmpty(folderInfo.title)
                && folderInfo.getLabelState() == LabelState.UNLABELED
                && activity instanceof Launcher launcher) {
            CharSequence name = categoryName(launcher, folderInfo);
            if (name != null) folderInfo.setTitle(name, launcher.getModelWriter());
        }
        icon.mFolderName.applyLabel(folderInfo.title);
        if (icon.isListRow()) {
            // Leaves the space of an app icon in front of the label, for the preview.
            icon.mFolderName.setIconVisible(false);
        } else {
            icon.mFolderName.setCompoundDrawablePadding(0);
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) icon.mFolderName.getLayoutParams();
        if (folderInfo.container == ItemInfo.NO_ID) {
            lp.topMargin = icon.isListRow() ? 0 : grid.getAllAppsProfile().getIconSizePx()
                    + grid.getAllAppsProfile().getIconDrawablePaddingPx();
            icon.mBackground = new PreviewBackground(activity.getDragLayer().getContext());
        } else {
            lp.topMargin = grid.getWorkspaceProfile().getIconSizePx()
                    + grid.getWorkspaceProfile().getIconDrawablePaddingPx();
        }

        icon.setTag(folderInfo);
        icon.setOnClickListener(icon::handleClick);
        icon.setCustomActionsListener(WorkspaceItemCustomActionsListener.INSTANCE);
        icon.mInfo = folderInfo;
        icon.mActivity = activity;
        icon.mDotRenderer = new DotRenderer(
                icon.isListRow()
                        ? grid.getAllAppsProfile().getIconSizePx()
                        : grid.getWorkspaceProfile().getIconSizePx()
        );

        icon.updateDotInfo();
        icon.setContentDescription(icon.getAccessiblityTitle(folderInfo.title));

        icon.setAccessibilityDelegate(activity.getAccessibilityDelegate());

        icon.mPreviewVerifier = createFolderGridOrganizer(activity.getDeviceProfile());
        icon.mPreviewVerifier.setFolderInfo(folderInfo);
        icon.updatePreviewItems(false);

        return icon;
    }

    public void animateBgShadowAndStroke() {
        mBackground.fadeInBackgroundShadow();
        mBackground.animateBackgroundStroke();
    }

    /** Scales the name. The parent calls this right before it measures the view. */
    public void setLabelScale(float scale) {
        float oldSize = mFolderName.getTextSize();
        mFolderName.setLabelScale(scale);
        if (mFolderName.getTextSize() != oldSize) forceLayout();
    }

    public BubbleTextView getFolderName() {
        return mFolderName;
    }

    /** Whether this is a row of the app drawer list, with the label beside the preview. */
    boolean isListRow() {
        return mFolderName != null && mFolderName.isLayoutHorizontal();
    }

    /** Bounds of the preview in a list row: the visible area of the app icon it stands for. */
    void getListRowPreviewBounds(Rect outBounds) {
        mFolderName.getIconBounds(outBounds);
        int size = Math.round(outBounds.width() * ICON_VISIBLE_AREA_FACTOR);
        int inset = (outBounds.width() - size) / 2;
        int left = mFolderName.getLeft() + outBounds.left + inset;
        int top = mFolderName.getTop() + outBounds.top + inset;
        outBounds.set(left, top, left + size, top + size);
    }

    public void getFolderBackgroundBounds(Rect outBounds) {
        mPreviewItemManager.recomputePreviewDrawingParams();
        mBackground.getBounds(outBounds);
    }

    public void getPreviewBounds(Rect outBounds) {
        mPreviewItemManager.recomputePreviewDrawingParams();
        mBackground.getBounds(outBounds);
        // The preview items go outside of the bounds of the background.
        Utilities.scaleRectAboutCenter(outBounds, ICON_OVERLAP_FACTOR);
    }

    public void getPreviewBackgroundPath(Path outPath) {
        mPreviewItemManager.recomputePreviewDrawingParams();
        mBackground.getDrawnShapePath(outPath);
    }

    public boolean isPreviewBackgroundAnimating() {
        return mBackground.isBoundsAnimating();
    }

    public float getBackgroundStrokeWidth() {
        return mBackground.getStrokeWidth();
    }

    public float getPreviewBackgroundCornerRadius() {
        return mBackground.getFrameCornerRadius();
    }

    public Folder getFolder() {
        return mFolder;
    }

    private void setFolder(Folder folder) {
        mFolder = folder;
    }

    public boolean isMultiSpanFolder() {
        return getCurrentSpanX() > 1 || getCurrentSpanY() > 1;
    }

    private boolean willAcceptItem(ItemInfo item) {
        return (willAcceptItemType(item.itemType) && item != mInfo && !mFolder.isOpen())
                && (mInfo.getSourceId() == null
                        || LinkedFolderActions.accepts(mActivity, mInfo, item));
    }

    public boolean acceptDrop(ItemInfo dragInfo) {
        return !mFolder.isDestroyed() && willAcceptItem(dragInfo);
    }

    public boolean isPointInBackground(float x, float y) {
        mBackground.getBounds(mTouchArea);
        return mTouchArea.contains((int) x, (int) y);
    }

    public void onDragEnter(ItemInfo dragInfo) {
        if (mFolder.isDestroyed() || !willAcceptItem(dragInfo)) return;
        CellLayoutLayoutParams lp = (CellLayoutLayoutParams) getLayoutParams();
        CellLayout cl = (CellLayout) getParent().getParent();

        mBackground.animateToAccept(cl, lp.getCellX(), lp.getCellY());
        mOpenAlarm.setOnAlarmListener(mOnOpenListener);
        if (SPRING_LOADING_ENABLED &&
                ((dragInfo instanceof WorkspaceItemFactory)
                        || (dragInfo instanceof PendingAddShortcutInfo)
                        || Folder.willAccept(dragInfo))) {
            mOpenAlarm.setAlarm(ON_OPEN_DELAY);
        }
    }

    OnAlarmListener mOnOpenListener = new OnAlarmListener() {
        public void onAlarm(Alarm alarm) {
            mFolder.beginExternalDrag();
        }
    };

    public Drawable prepareCreateAnimation(final View destView) {
        return mPreviewItemManager.prepareCreateAnimation(destView);
    }

    public void performCreateAnimation(final ItemInfo destInfo, final View destView,
            final ItemInfo srcInfo, final DragObject d, Rect dstRect,
            float scaleRelativeToDragLayer) {
        prepareCreateAnimation(destView);
        getFolder().addFolderContent(destInfo);

        if (!usesWorkspacePreviewLayout()) {
            mPreviewItemManager.createFirstItemAnimation(false /* reverse */, null)
                    .start();
        }

        // This will animate the dragView (srcView) into the new folder
        onDrop(srcInfo, d, dstRect, scaleRelativeToDragLayer, 1,
                false /* itemReturnedOnFailedDrop */);
    }

    public void performDestroyAnimation(Runnable onCompleteRunnable) {
        // This will animate the final item in the preview to be full size.
        mPreviewItemManager.createFirstItemAnimation(true /* reverse */, onCompleteRunnable)
                .start();
    }

    public void onDragExit() {
        mBackground.animateToRest();
        mOpenAlarm.cancelAlarm();
    }

    private void onDrop(final ItemInfo item, DragObject d, Rect finalRect,
            float scaleRelativeToDragLayer, int index, boolean itemReturnedOnFailedDrop) {
        item.cellX = -1;
        item.cellY = -1;
        DragView animateView = d.dragView;

        // Typically, the animateView corresponds to the DragView; however, if this is being done
        // after a configuration activity (ie. for a Shortcut being dragged from AllApps) we
        // will not have a view to animate
        if (animateView != null && mActivity instanceof Launcher) {
            final Launcher launcher = (Launcher) mActivity;
            DragLayer dragLayer = launcher.getDragLayer();
            Rect to = finalRect;

            if (to == null) {
                to = new Rect();
                Workspace<?> workspace = launcher.getWorkspace();
                // Set cellLayout and this to it's final state to compute final animation locations
                workspace.setFinalTransitionTransform();
                float scaleX = getScaleX();
                float scaleY = getScaleY();
                setScaleX(1.0f);
                setScaleY(1.0f);
                scaleRelativeToDragLayer = dragLayer.getDescendantRectRelativeToSelf(this, to);
                // Finished computing final animation locations, restore current state
                setScaleX(scaleX);
                setScaleY(scaleY);
                workspace.resetTransitionTransform();
            }

            boolean usesWorkspacePreview = usesWorkspacePreviewLayout();
            PreviewDropAnimationTarget target = usesWorkspacePreview
                    ? prepareWorkspacePreviewDrop(item, index)
                    : prepareLegacyPreviewDrop(
                            item, index, itemReturnedOnFailedDrop);

            int centerX = Math.round(
                    scaleRelativeToDragLayer * target.centerX);
            int centerY = Math.round(
                    scaleRelativeToDragLayer * target.centerY);

            to.offset(centerX - animateView.getMeasuredWidth() / 2,
                    centerY - animateView.getMeasuredHeight() / 2);

            float finalScale =
                    target.scale * scaleRelativeToDragLayer;

            // Account for potentially different icon sizes with non-default grid settings
            if (d.dragSource instanceof ActivityAllAppsContainerView) {
                DeviceProfile grid = mActivity.getDeviceProfile();
                float containerScale = (1f * grid.getWorkspaceProfile().getIconSizePx()
                        / grid.getAllAppsProfile().getIconSizePx());
                finalScale *= containerScale;
            }

            dragLayer.animateView(animateView, to, target.alpha,
                    finalScale, finalScale, DROP_IN_ANIMATION_DURATION,
                    Interpolators.DECELERATE_2,
                    () -> completePreviewDropAnimation(
                            item, target.index, usesWorkspacePreview),
                    DragLayer.ANIMATION_END_DISAPPEAR, null);

            mFolder.hideItem(item);

            if (!target.itemAdded) {
                mPreviewItemManager.hidePreviewItem(target.index, true);
            }

            d.folderNameSuggestionLoader.getSuggestedFolderName(mInfo.getAppContents(),
                    folderNameInfos -> postDelayed(() -> {
                        setLabelSuggestion(folderNameInfos, d.logInstanceId);
                        invalidate();
                    }, DROP_IN_ANIMATION_DURATION));

        } else {
            getFolder().addFolderContent(item);
        }
    }

    private static final class PreviewDropAnimationTarget {
        final int centerX;
        final int centerY;
        final float scale;
        final float alpha;
        final int index;
        final boolean itemAdded;

        PreviewDropAnimationTarget(
                int centerX, int centerY, float scale, float alpha,
                int index, boolean itemAdded) {
            this.centerX = centerX;
            this.centerY = centerY;
            this.scale = scale;
            this.alpha = alpha;
            this.index = index;
            this.itemAdded = itemAdded;
        }
    }

    private PreviewDropAnimationTarget prepareWorkspacePreviewDrop(
            ItemInfo item, int index) {
        FolderPreviewLayout.Snapshot oldSnapshot =
                mPreviewItemManager.calculateWorkspacePreviewSnapshot();

        getFolder().addFolderContent(item, index, false);

        FolderPreviewLayout.Snapshot newSnapshot =
                mPreviewItemManager.calculateWorkspacePreviewSnapshot();
        mPreviewItemManager.animateWorkspacePreviewSnapshot(
                oldSnapshot, newSnapshot, item);

        FolderPreviewLayout.ItemPlacement placement =
                mPreviewItemManager.findWorkspacePreviewPlacement(
                        newSnapshot, item);

        RectF targetBounds;
        float targetScale;
        float targetAlpha;

        if (placement != null) {
            targetBounds = placement.getBounds();
            targetScale = targetBounds.width()
                    / mPreviewItemManager.getIntrinsicIconSize();
            targetAlpha = 1f;
        } else {
            targetBounds = newSnapshot.getOverviewBounds();
            targetAlpha = 0f;
            targetScale = calculateTargetScale(newSnapshot);
            if (targetBounds == null) {
                targetBounds = newSnapshot.getBackgroundBounds();
            }
        }

        return new PreviewDropAnimationTarget(
                Math.round(targetBounds.centerX()),
                Math.round(targetBounds.centerY()),
                targetScale,
                targetAlpha,
                index,
                true);
    }

    private PreviewDropAnimationTarget prepareLegacyPreviewDrop(
            ItemInfo item, int index,
            boolean itemReturnedOnFailedDrop) {
        int numItemsInPreview =
                Math.min(MAX_NUM_ITEMS_IN_PREVIEW, index + 1);
        boolean itemAdded = false;

        if (itemReturnedOnFailedDrop
                || index >= MAX_NUM_ITEMS_IN_PREVIEW) {
            List<ItemInfo> oldPreviewItems =
                    new ArrayList<>(mCurrentPreviewItems);
            getFolder().addFolderContent(item, index, false);
            mCurrentPreviewItems.clear();
            mCurrentPreviewItems.addAll(getPreviewItemsOnPage(0));

            if (!oldPreviewItems.equals(mCurrentPreviewItems)) {
                int newIndex = mCurrentPreviewItems.indexOf(item);
                if (newIndex >= 0) {
                    index = newIndex;
                }

                mPreviewItemManager.hidePreviewItem(index, true);
                mPreviewItemManager.onDrop(
                        oldPreviewItems, mCurrentPreviewItems, item);
                itemAdded = true;
            } else {
                getFolder().removeFolderContent(false, item);
            }
        }

        if (!itemAdded) {
            getFolder().addFolderContent(item, index, true);
        }

        int[] center = new int[2];
        float scale = getLocalCenterForIndex(
                index, numItemsInPreview, center);
        float alpha =
                index < MAX_NUM_ITEMS_IN_PREVIEW ? 1f : 0f;
        return new PreviewDropAnimationTarget(
                center[0], center[1], scale, alpha, index, itemAdded);
    }

    private float calculateTargetScale(
            FolderPreviewLayout.Snapshot snapshot) {
        for (FolderPreviewLayout.ItemPlacement candidate
                : snapshot.getItems()) {
            if (candidate.getRole()
                    == FolderPreviewLayout.ItemRole.OVERVIEW) {
                return candidate.getBounds().width()
                        / mPreviewItemManager.getIntrinsicIconSize();
            }
        }
        return 0f;
    }

    private void completePreviewDropAnimation(
            ItemInfo item, int index,
            boolean usesWorkspacePreview) {
        if (usesWorkspacePreview) {
            mPreviewItemManager.setWorkspacePreviewItemHidden(
                    item, false);
        } else {
            mPreviewItemManager.hidePreviewItem(index, false);
        }

        mFolder.showItem(item);
    }

    private final class PreviewItemLaunchSource extends BubbleTextView {

        @Nullable
        private ItemInfo mItem;
        private boolean mIsAppCloseSource;
        /** Another view stands for the icon, which must stay where it is until that has ended. */
        private boolean mIsIconHidden;
        private int mPreparedScrollPosition;

        PreviewItemLaunchSource(Context context) {
            super(context);
            setWillNotDraw(true);
            setClickable(false);
            setFocusable(false);
            setImportantForAccessibility(
                    IMPORTANT_FOR_ACCESSIBILITY_NO);
            setVisibility(INVISIBLE);
        }

        void prepare(ItemInfo item, RectF bounds) {
            // The app that takes the place needs the folder as it is.
            mIsScrollResetPending = false;
            resetLaunchSource();

            mItem = item;
            applyFromWorkspaceItem((WorkspaceItemInfo) item);

            int left = Math.round(bounds.left);
            int top = Math.round(bounds.top);
            int width = Math.max(1, Math.round(bounds.right) - left);
            int height = Math.max(1, Math.round(bounds.bottom) - top);

            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) getLayoutParams();
            lp.width = width;
            lp.height = height;
            lp.leftMargin = left - FolderIcon.this.getPaddingLeft();
            lp.topMargin = top - FolderIcon.this.getPaddingTop();
            setLayoutParams(lp);

            layout(left, top, left + width, top + height);
            setVisibility(VISIBLE);
        }

        void prepare(FolderPreviewLayout.ItemPlacement placement) {
            prepare(placement.getItem(), placement.getBounds());
        }

        @Override
        public void setIconVisible(boolean visible) {
            if (mItem == null) return;

            if (!visible) {
                mIsIconHidden = true;
                // A reset since the place of the icon was looked up has to wait as well.
                if (mIsAppCloseSource && mItemScroll.restorePosition(mPreparedScrollPosition)) {
                    mIsScrollResetPending = true;
                }
                mPreviewItemManager.setWorkspacePreviewItemHidden(
                        mItem, true);
            } else if (mIsAppCloseSource) {
                resetLaunchSource();
            } else {
                mPreviewItemManager.setWorkspacePreviewItemHidden(
                        mItem, false);
                onIconShown();
            }
        }

        private void onIconShown() {
            mIsIconHidden = false;
            if (mIsScrollResetPending) resetItemScroll();
        }

        @Override
        public void setForceHideDot(boolean hide) {
        }

        @Override
        public void onDraw(Canvas canvas) {
        }

        @Override
        public void getIconBounds(Rect outBounds) {
            outBounds.set(0, 0, getWidth(), getHeight());
        }

        private void resetLaunchSource() {
            if (mItem != null) {
                mPreviewItemManager.setWorkspacePreviewItemHidden(
                        mItem, false);
            }

            mItem = null;
            mIsAppCloseSource = false;
            super.reset();
            setVisibility(INVISIBLE);
            onIconShown();
        }

        void prepareForAppClose(
                ItemInfo item, RectF bounds) {
            prepare(item, bounds);
            mIsAppCloseSource = true;
            mPreparedScrollPosition = mItemScroll.getPosition();
        }
    }

    private View preparePreviewItemLaunchSource(
            FolderPreviewLayout.ItemPlacement placement) {
        if (mPreviewItemLaunchSource == null) {
            mPreviewItemLaunchSource =
                    new PreviewItemLaunchSource(getContext());
            addView(mPreviewItemLaunchSource,
                    new FrameLayout.LayoutParams(0, 0));
        }

        mPreviewItemLaunchSource.prepare(placement);
        return mPreviewItemLaunchSource;
    }

    @Nullable
    public View getPreviewItemLaunchSourceForAppClose(
            Predicate<ItemInfo> matcher) {
        if (!usesWorkspacePreviewLayout() || !isLaidOut()
                || mPreviewItemManager.getIntrinsicIconSize() <= 0) {
            return null;
        }
        mPreviewItemManager.recomputePreviewDrawingParams();
        ItemInfo item = null;
        for (ItemInfo candidate : mInfo.getContents()) {
            if (candidate instanceof WorkspaceItemInfo && matcher.test(candidate)) {
                item = candidate;
                break;
            }
        }

        if (item == null) return null;

        FolderPreviewLayout.Snapshot snapshot =
                mPreviewItemManager.calculateWorkspacePreviewSnapshot();
        FolderPreviewLayout.ItemPlacement placement =
                mPreviewItemManager.findWorkspacePreviewPlacement(
                        snapshot, item);

        RectF targetBounds;
        if (placement != null) {
            targetBounds = placement.getBounds();
            // An app that is scrolled out of view returns to the folder.
            if (mItemScroll.isOn() && !mItemScroll.isShownAt(
                    targetBounds.centerX(), targetBounds.centerY())) {
                return null;
            }
        } else {
            RectF overviewBounds = snapshot.getOverviewBounds();
            if (overviewBounds == null) return null;

            targetBounds = new RectF(
                overviewBounds.centerX(),
                overviewBounds.centerY(),
                overviewBounds.centerX(),
                overviewBounds.centerY());
        }

        if (mPreviewItemLaunchSource == null) {
            mPreviewItemLaunchSource =
                    new PreviewItemLaunchSource(getContext());
            addView(mPreviewItemLaunchSource,
                    new FrameLayout.LayoutParams(0, 0));
        }

        mPreviewItemLaunchSource.prepareForAppClose(
                item, targetBounds);
        return mPreviewItemLaunchSource;
    }

    private void handleClick(View view) {
        if (mIsTapIgnored) return;
        if (mPressedPreviewItem != null) {
            // The apps can have changed or moved since the finger came down.
            FolderPreviewLayout.ItemPlacement placement =
                    mPreviewItemManager.findDirectItemAt(mTapX, mTapY);
            if (placement == null || !PreviewItemManager.isSameItem(
                    placement.getItem(), mPressedPreviewItem.getItem())) {
                return;
            }
            if (launchPreviewItem(placement)) return;
        }
        mActivity.getItemOnClickListener().onClick(view);
    }

    private boolean launchPreviewItem(FolderPreviewLayout.ItemPlacement placement) {
        if (placement.getItem() instanceof WorkspaceItemInfo item
                && mActivity instanceof Launcher launcher
                && mFolder != null
                && !mFolder.isOpen()
                && !mFolder.isDestroyed()
                && launcher.getWorkspace().isFinishedSwitchingState()
                && !launcher.isInState(LauncherState.EDIT_MODE)
                && !launcher.getDragController().isDragging()) {
            View launchSource = preparePreviewItemLaunchSource(placement);
            ItemClickHandler.onClickAppShortcut(launchSource, item, launcher);
            return true;
        }
        return false;
    }

    public FolderIconScroll getItemScroll() {
        return mItemScroll;
    }

    /** Whether the apps of a folder that scrolls in place can be scrolled and launched now. */
    boolean canUseItemsInPlace() {
        return mItemScroll.isOn()
                && mActivity instanceof Launcher launcher
                && mFolder != null
                && !mFolder.isOpen()
                && !mFolder.isDestroyed()
                && launcher.isInState(LauncherState.NORMAL)
                && launcher.getWorkspace().isFinishedSwitchingState()
                && !launcher.getWorkspaceSelection().isActive()
                && !launcher.getDragController().isDragging();
    }

    /** Launches the app at {@code index}, or opens the folder for an item that is no app. */
    boolean launchItemInPlace(int index) {
        List<ItemInfo> items = mInfo.getContents();
        if (index < 0 || index >= items.size() || !canUseItemsInPlace()) return false;
        mItemScroll.revealNow(index);
        FolderPreviewLayout.ItemPlacement placement =
                mPreviewItemManager.findWorkspacePreviewPlacement(
                        mPreviewItemManager.calculateWorkspacePreviewSnapshot(), items.get(index));
        if (placement == null) return false;
        if (!launchPreviewItem(placement)) mActivity.getItemOnClickListener().onClick(this);
        return true;
    }

    /** Applies a change of {@link FolderInfo#FLAG_SCROLL_APPS} or its names. */
    void onScrollOptionsChanged() {
        updatePreviewItems(false);
        invalidate();
    }

    /** Gives accessibility services and the keyboard the apps while the folder scrolls in place. */
    void updateItemAccess() {
        boolean isOn = mItemScroll.isOn();
        if (isOn == (mItemAccess != null)) {
            if (isOn) mItemAccess.onItemsChanged();
            return;
        }
        if (isOn) {
            mItemAccess = new FolderIconItemAccess(this, mActivity.getAccessibilityDelegate());
            ViewCompat.setAccessibilityDelegate(this, mItemAccess);
        } else {
            mItemAccess = null;
            setAccessibilityDelegate(mActivity.getAccessibilityDelegate());
        }
    }

    void onItemScrollSettled() {
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED);
        if (mItemAccess != null) mItemAccess.invalidateRoot();
    }

    void drawItemFocus(Canvas canvas) {
        if (mItemAccess != null) mItemScroll.drawFocus(canvas, mItemAccess.getFocusedIndex());
    }

    /** Scrolls back to the first app, after an app that is returning to its icon has arrived. */
    public void resetItemScroll() {
        mIsScrollResetPending = mPreviewItemLaunchSource != null
                && mPreviewItemLaunchSource.mIsIconHidden;
        if (!mIsScrollResetPending) mItemScroll.scrollToTop();
    }

    /** Scrolls to apps of a page of the open folder, which closes to where they are. */
    void showFolderPage(int page) {
        if (!mItemScroll.isOn()) return;
        List<View> views = mFolder.getItemsOnPage(page);
        if (views.isEmpty()) return;
        int first = mInfo.getContents().indexOf(views.get(0).getTag());
        int last = mInfo.getContents().indexOf(views.get(views.size() - 1).getTag());
        if (first >= 0 && last >= first) mItemScroll.jumpToAny(first, last);
    }

    @Override
    public void computeScroll() {
        super.computeScroll();
        mItemScroll.computeScroll();
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        return mItemScroll.onGenericMotionEvent(event) || super.onGenericMotionEvent(event);
    }

    @Override
    protected boolean dispatchHoverEvent(MotionEvent event) {
        return (mItemAccess != null && mItemAccess.dispatchHoverEvent(event))
                || super.dispatchHoverEvent(event);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        return (mItemAccess != null && mItemAccess.onKeyEvent(event))
                || super.dispatchKeyEvent(event);
    }

    @Override
    protected void onFocusChanged(boolean gainFocus, int direction,
            @Nullable Rect previouslyFocusedRect) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
        if (!gainFocus && mItemAccess != null) mItemAccess.clearItemFocus();
    }

    /**
     * Set the suggested folder name.
     */
    public void setLabelSuggestion(FolderNameInfos nameInfos, InstanceId instanceId) {
        if (!mInfo.getLabelState().equals(LabelState.UNLABELED)) {
            return;
        }
        // Without a suggestion, fall back to the apps' category, as the App Library groups them.
        CharSequence newTitle = nameInfos != null && nameInfos.hasPrimary()
                ? nameInfos.getLabels()[0]
                : categoryName(getContext(), mInfo);
        if (newTitle == null) {
            StatsLogManager.newInstance(getContext()).logger()
                    .withInstanceId(instanceId)
                    .withItemInfo(mInfo)
                    .log(nameInfos == null || !nameInfos.hasSuggestions()
                            ? LAUNCHER_FOLDER_AUTO_LABELING_SKIPPED_EMPTY_SUGGESTIONS
                            : LAUNCHER_FOLDER_AUTO_LABELING_SKIPPED_EMPTY_PRIMARY);
            return;
        }
        FromState fromState = mInfo.getFromLabelState();

        mInfo.setTitle(newTitle, mActivity.getModelWriter());
        onTitleChanged(mInfo.title);
        mFolder.getFolderName().setText(mInfo.title);

        // Logging for folder creation flow
        StatsLogManager.newInstance(getContext()).logger()
                .withInstanceId(instanceId)
                .withItemInfo(mInfo)
                .withFromState(fromState)
                .withToState(ToState.TO_SUGGESTION0)
                // When LAUNCHER_FOLDER_LABEL_UPDATED event.edit_text does not have delimiter,
                // event is assumed to be folder creation on the server side.
                .withEditText(newTitle.toString())
                .log(LAUNCHER_FOLDER_AUTO_LABELED);
    }


    public void onDrop(DragObject d, boolean itemReturnedOnFailedDrop) {
        if (mInfo.getSourceId() != null && mActivity instanceof Launcher launcher) {
            LinkedFolderActions.drop(launcher, mInfo, LinkedFolderActions.draggedItem(d));
            if (d.dragView != null) animateIntoBackground(launcher, d.dragView);
            return;
        }
        ItemInfo item;
        if (d.dragInfo instanceof WorkspaceItemFactory) {
            // Came from all apps -- make a copy
            item = ((WorkspaceItemFactory) d.dragInfo).makeWorkspaceItem(getContext());
        } else if (d.dragSource instanceof BaseItemDragListener){
            // Came from a different window -- make a copy
            if (d.dragInfo instanceof AppPairInfo) {
                // dragged item is app pair
                item = new AppPairInfo((AppPairInfo) d.dragInfo);
            } else {
                // dragged item is WorkspaceItemInfo
                item = new WorkspaceItemInfo((WorkspaceItemInfo) d.dragInfo);
            }
        } else {
            item = LinkedFolderActions.draggedItem(d);
        }
        mFolder.notifyDrop();
        onDrop(item, d, null, 1.0f,
                itemReturnedOnFailedDrop ? item.rank : mInfo.getContents().size(),
                itemReturnedOnFailedDrop
        );
    }

    /** For an item that gets its place in the preview only later, or is there already. */
    private void animateIntoBackground(Launcher launcher, DragView dragView) {
        Rect to = new Rect();
        Workspace<?> workspace = launcher.getWorkspace();
        workspace.setFinalTransitionTransform();
        float scale = launcher.getDragLayer().getDescendantRectRelativeToSelf(this, to);
        workspace.resetTransitionTransform();

        Rect background = new Rect();
        mBackground.getBounds(background);
        to.offset(Math.round(scale * background.exactCenterX()) - dragView.getMeasuredWidth() / 2,
                Math.round(scale * background.exactCenterY()) - dragView.getMeasuredHeight() / 2);
        float finalScale = scale * background.width() / (2f * dragView.getMeasuredWidth());
        launcher.getDragLayer().animateView(dragView, to, 0f, finalScale, finalScale,
                DROP_IN_ANIMATION_DURATION, Interpolators.DECELERATE_2, null,
                DragLayer.ANIMATION_END_DISAPPEAR, null);
    }

    /** Keep the notification dot up to date with the sum of all the content's dots. */
    public void updateDotInfo() {
        String badgeStyle = LauncherPrefs.FOLDER_BADGE_STYLE.get(getContext());
        boolean styleChanged = !badgeStyle.equals(mBadgeStyle);
        mBadgeStyle = badgeStyle;
        boolean hadDot = mDotInfo.hasDot();
        mDotInfo.reset();
        for (ItemInfo si : mInfo.getContents()) {
            mDotInfo.addDotInfo(mActivity.getDotInfoForItem(si));
        }
        boolean isDotted = mDotInfo.hasDot();
        if (isDotted) {
            mBadgeCount = mDotInfo.getNotificationCount();
        }
        float newDotScale = isDotted ? 1f : 0f;
        // Animate when a dot is first added or when it is removed.
        if ((hadDot ^ isDotted) && isShown()) {
            animateDotScale(newDotScale);
        } else {
            cancelDotScaleAnim();
            mDotScale = newDotScale;
            invalidate();
        }
        if (hadDot != isDotted || styleChanged) updateNameDotSpace();
    }

    /** Makes space for the dot next to the name, or frees it once the dot is gone. */
    private void updateNameDotSpace() {
        updateTextVisibility();
        invalidate();
    }

    public ClippedFolderIconLayoutRule getLayoutRule() {
        if (Flags.enableExpressiveFolderExpansion() && mPreviewLayoutRule.getIconSize() == 0) {
            // Make sure the layout rule is initialized
            mPreviewItemManager.recomputePreviewDrawingParams();
        }
        return mPreviewLayoutRule;
    }

    @Override
    public void setForceHideDot(boolean forceHideDot) {
        if (mForceHideDot == forceHideDot) {
            return;
        }
        mForceHideDot = forceHideDot;

        if (forceHideDot) {
            invalidate();
        } else if (hasDot()) {
            animateDotScale(0, 1);
        }
    }

    private void cancelDotScaleAnim() {
        if (mDotScaleAnim != null) {
            mDotScaleAnim.cancel();
        }
    }

    public void animateDotScale(float... dotScales) {
        cancelDotScaleAnim();
        mDotScaleAnim = ObjectAnimator.ofFloat(this, DOT_SCALE_PROPERTY, dotScales);
        mDotScaleAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                mDotScaleAnim = null;
                if (!hasDot()) updateNameDotSpace();
            }
        });
        mDotScaleAnim.start();
    }

    public boolean hasDot() {
        return mDotInfo != null && mDotInfo.hasDot();
    }

    private float getLocalCenterForIndex(int index, int curNumItems, int[] center) {
        mTmpParams = mPreviewItemManager.computePreviewItemDrawingParams(
                Math.min(MAX_NUM_ITEMS_IN_PREVIEW, index), curNumItems, mTmpParams);

        mTmpParams.transX += mBackground.getPreviewLeft();
        mTmpParams.transY += mBackground.getPreviewTop();

        float intrinsicIconSize = mPreviewItemManager.getIntrinsicIconSize();
        float offsetX = mTmpParams.transX + (mTmpParams.scale * intrinsicIconSize) / 2;
        float offsetY = mTmpParams.transY + (mTmpParams.scale * intrinsicIconSize) / 2;

        center[0] = Math.round(offsetX);
        center[1] = Math.round(offsetY);
        return mTmpParams.scale;
    }

    public void setFolderBackground(PreviewBackground bg) {
        mBackground = bg;
        mBackground.setInvalidateDelegate(this);
    }

    @Override
    public void setIconVisible(boolean visible) {
        mBackgroundIsVisible = visible;
        invalidate();
    }

    public boolean getIconVisible() {
        return mBackgroundIsVisible;
    }

    public PreviewBackground getFolderBackground() {
        return mBackground;
    }

    public PreviewItemManager getPreviewItemManager() {
        return mPreviewItemManager;
    }

    public FolderPreviewLayout.GridUsage calculateWorkspacePreviewGridUsage(
            int availableSpaceX,
            int availableSpaceY,
            int spanX,
            int spanY) {
        return mPreviewItemManager.calculateWorkspacePreviewGridUsage(
                availableSpaceX,
                availableSpaceY,
                spanX,
                spanY);
    }

    public boolean isPreviewTightlyWrapped(
            int availableSpaceX,
            int availableSpaceY,
            int spanX,
            int spanY) {
        return mPreviewItemManager.isPreviewTightlyWrapped(
            availableSpaceX,
            availableSpaceY,
            spanX,
            spanY);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        // Draw selection highlight before super.dispatchDraw() so that it appears behind the title
        // text.
        if (isSelected()) {
            if (isMultiSpanFolder()) {
                drawWorkspaceItemSelectionHighlight(canvas, this, getContentBounds());
            } else {
                drawWorkspaceItemSelectionHighlight(canvas, this);
            }
        }
        super.dispatchDraw(canvas);

        if (!mBackgroundIsVisible) return;

        mPreviewItemManager.recomputePreviewDrawingParams();

        if (!mBackground.drawingDelegated()) {
            mBackground.drawBackground(canvas);
        }

        if (mCurrentPreviewItems.isEmpty() && !mAnimating) {
            drawSelectionMark(canvas);
            return;
        }

        mPreviewItemManager.draw(canvas);

        if (!mBackground.drawingDelegated()) {
            mBackground.drawBackgroundStroke(canvas);
        }

        if (showsDotNextToName()) {
            drawNameDot(canvas);
        } else {
            drawDot(canvas);
        }
        drawSelectionMark(canvas);
    }

    /** Bounds of the background and the name, which can be much smaller than the cells. */
    private RectF getContentBounds() {
        Rect bounds = new Rect();
        mBackground.getBounds(bounds);
        if (shouldShowFolderName()) {
            bounds.union(mFolderName.getLeft(), mFolderName.getTop(),
                    mFolderName.getRight(), mFolderName.getBottom());
        }
        int padding = getNameGap();
        bounds.inset(-padding, -padding);
        RectF result = new RectF(bounds);
        result.intersect(0, 0, getWidth(), getHeight());
        return result;
    }

    /** Space between the background and the name of a folder that is larger than one cell. */
    private int getNameGap() {
        float density = mActivity.getDeviceProfile().getWorkspaceProfile().getIconSizePx() / 60.f;
        return Math.round(6f * density);
    }

    @Nullable
    @Override
    public SelectionMark getSelectionMark() {
        return mSelectionMark;
    }

    @Override
    public void setSelectionMark(@Nullable SelectionMark mark) {
        if (mSelectionMark == mark) return;
        mSelectionMark = mark;
        invalidate();
    }

    private void drawSelectionMark(Canvas canvas) {
        if (mSelectionMark == null) return;
        mBackground.getBounds(mSelectionMark.getIconBounds());
        mSelectionMark.draw(canvas);
    }

    @Override
    public void getFreeIconBounds(Rect out) {
        getPreviewBounds(out);
    }

    @Override
    public void setFreeIconTransform(float scale, float rotation) {
        Rect bounds = new Rect();
        getPreviewBounds(bounds);
        WorkspaceFreeMode.applyTransformToView(this, bounds, scale, rotation);
    }

    /** Draws the badge at the corner of the folder, unless the setting is for another one. */
    public void drawDot(Canvas canvas) {
        if (LauncherPrefs.FOLDER_BADGE_NONE.equals(mBadgeStyle) || showsDotNextToName()) return;
        if (!mForceHideDot && ((mDotInfo != null && mDotInfo.hasDot()) || mDotScale > 0)) {
            Rect iconBounds = mDotParams.iconBounds;
            // FolderIcon draws the icon to be top-aligned (with padding) & horizontally-centered
            int iconSize = mActivity.getDeviceProfile().getWorkspaceProfile().getIconSizePx();
            iconBounds.left = (getWidth() - iconSize) / 2;
            iconBounds.right = iconBounds.left + iconSize;
            iconBounds.top = getPaddingTop();
            iconBounds.bottom = iconBounds.top + iconSize;

            float iconScale = (float) mBackground.previewSize / iconSize;
            Utilities.scaleRectAboutCenter(iconBounds, iconScale);
            if (isMultiSpanFolder() || isListRow()) {
                mBackground.getBounds(iconBounds);
            }
            if (isMultiSpanFolder()) {
                // As large as on an app, at the corner of the folder.
                int badgeIconSize = Math.round(iconSize * ICON_VISIBLE_AREA_FACTOR);
                iconBounds.left = iconBounds.right - badgeIconSize;
                iconBounds.bottom = iconBounds.top + badgeIconSize;
            }

            // If we are animating to the accepting state, animate the dot out.
            mDotParams.scale = Math.max(0, mDotScale - mBackground.getAcceptScaleProgress());
            if (shouldShowNotificationCount()) {
                mNotificationBadgeCounter.draw(canvas, mDotParams, mDotColor, mBadgeCount);
            } else {
                mDotRenderer.draw(canvas, mDotParams);
            }
        }
    }

    /** Whether the dot is next to the name. Without a name it is at the corner of the folder. */
    private boolean showsDotNextToName() {
        return LauncherPrefs.FOLDER_BADGE_NAME_DOT.equals(mBadgeStyle)
                && !isListRow() && shouldShowFolderName()
                && !TextUtils.isEmpty(mFolderName.getText());
    }

    private int getNameDotRadius() {
        return Math.max(1, Math.round(mFolderName.getTextSize() * NAME_DOT_RADIUS_FACTOR));
    }

    private int getNameDotGap() {
        return 2 * getNameDotRadius();
    }

    private void drawNameDot(Canvas canvas) {
        Layout layout = mFolderName.getLayout();
        if (mForceHideDot || mDotScale <= 0 || layout == null || layout.getLineCount() == 0) {
            return;
        }
        int radius = getNameDotRadius();
        int distance = getNameDotGap() + radius;
        float textLeft = mFolderName.getLeft() + mFolderName.getTotalPaddingLeft();
        float x = textLeft + (layout.getParagraphDirection(0) == Layout.DIR_RIGHT_TO_LEFT
                ? layout.getLineRight(0) + distance : layout.getLineLeft(0) - distance);
        Paint.FontMetrics fm = mFolderName.getPaint().getFontMetrics();
        float y = mFolderName.getTop() + mFolderName.getBaseline() + (fm.ascent + fm.descent) / 2;
        float scale = Math.max(0, mDotScale - mBackground.getAcceptScaleProgress());
        mNameDotPaint.setColor(mDotColor);
        mNameDotPaint.setShadowLayer(radius, 0, 0, NAME_DOT_SHADOW_COLOR);
        canvas.drawCircle(x, y, radius * scale, mNameDotPaint);
    }

    private boolean shouldShowNotificationCount() {
        return mBadgeCount > 0 && LauncherPrefs.FOLDER_BADGE_NUMBER.equals(mBadgeStyle);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        updateTextVisibility();
        boolean shouldShowLabel = shouldShowFolderName();
        boolean shouldCenterIcon = mActivity.getDeviceProfile().getWorkspaceProfile()
                .getIconCenterVertically();
        if (!usesWorkspacePreviewLayout() && !isListRow()
                && (shouldCenterIcon || !shouldShowLabel)) {
            int iconSize = mActivity.getDeviceProfile().getWorkspaceProfile().getIconSizePx();
            Paint.FontMetrics fm = mFolderName.getPaint().getFontMetrics();
            int textHeight = shouldShowLabel ? (int) Math.ceil(fm.bottom - fm.top) : 0;
            int cellHeightPx = iconSize + mFolderName.getCompoundDrawablePadding() + textHeight;
            int availableHeight = MeasureSpec.getSize(heightMeasureSpec);
            if (isMultiSpanFolder()) {
                int rowGap = mActivity.getDeviceProfile().getWorkspaceProfile()
                        .getCellLayoutBorderSpacePx().y;
                availableHeight = (availableHeight - (getCurrentSpanY() - 1) * rowGap)
                        / getCurrentSpanY();
            }
            setPadding(getPaddingLeft(), (availableHeight
                    - cellHeightPx) / 2, getPaddingRight(), getPaddingBottom());
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        if (usesWorkspacePreviewLayout()) {
            mPreviewItemManager.recomputePreviewDrawingParams();
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        layoutFolderName();
    }

    public void layoutFolderName() {
        if (mFolderName == null || !usesWorkspacePreviewLayout() || !shouldShowFolderName()) {
            return;
        }
        mPreviewItemManager.recomputePreviewDrawingParams();
        Rect bgBounds = new Rect();
        mBackground.getBounds(bgBounds);
        // As wide as the name of an app icon with this span, which may be more than the folder.
        int textWidth = Math.max(bgBounds.width(), getMeasuredWidth());
        if (textWidth <= 0) {
            return;
        }

        int gap = getNameGap();

        // The name is measured against the whole folder during the parent measure pass.
        // TextView keeps that layout, so shrinking the view here leaves the glyphs offset
        // inside it. Measure again at the final width so gravity centers the title.
        mFolderName.measure(
                MeasureSpec.makeMeasureSpec(textWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int textHeight = mFolderName.getMeasuredHeight();
        if (textHeight <= 0) {
            Paint.FontMetrics fm = mFolderName.getPaint().getFontMetrics();
            textHeight = (int) Math.ceil(fm.bottom - fm.top);
        }

        int textLeft = bgBounds.centerX() - textWidth / 2;
        int textTop = bgBounds.bottom + gap;
        mFolderName.layout(textLeft, textTop, textLeft + textWidth, textTop + textHeight);
    }

    /** Sets the visibility of the icon's title text */
    public void setTextVisible(boolean visible) {
        mRequestedTextVisible = visible;
        updateTextVisibility();
        if (usesWorkspacePreviewLayout()) {
            mPreviewItemManager.recomputePreviewDrawingParams();
        }
    }

    @Override
    public int getIconHeight() {
        Rect rect = new Rect();
        getPreviewBounds(rect);
        return rect.height();
    }

    /**
     * Returns the list of items which should be visible in the preview
     */
    public List<ItemInfo> getPreviewItemsOnPage(int page) {
        return mPreviewVerifier.setFolderInfo(mInfo).previewItemsForPage(page, mInfo.getContents());
    }

    @Override
    protected boolean verifyDrawable(@NonNull Drawable who) {
        return mPreviewItemManager.verifyDrawable(who) || super.verifyDrawable(who);
    }

    private void updatePreviewItems(boolean animate) {
        mPreviewItemManager.updatePreviewItems(animate);
        mCurrentPreviewItems.clear();
        mCurrentPreviewItems.addAll(getPreviewItemsOnPage(0));
    }

    void syncPreviewItems() {
        updatePreviewItems(false);
    }

    /**
     * Updates the preview items which match the provided condition
     */
    public void updatePreviewItems(Predicate<ItemInfo> itemCheck) {
        mPreviewItemManager.updatePreviewItems(itemCheck);
    }

    public void onItemsChanged(boolean animate) {
        mBackground.updateBgColor();
        updatePreviewItems(false);
        updateDotInfo();
        setContentDescription(getAccessiblityTitle(mInfo.title));
        updatePreviewItems(animate);
        invalidate();
        requestLayout();
    }

    /** The category most of the folder's apps fall in, or null when none has one. */
    @Nullable
    private static CharSequence categoryName(Context context, FolderInfo info) {
        Flowerpot.Manager pots = Flowerpot.Manager.getInstance(context);
        Map<String, Integer> counts = new HashMap<>();
        String best = null;
        for (WorkspaceItemInfo item : info.getAppContents()) {
            String pkg = item.getTargetPackage();
            String category = pkg == null ? null : pots.categoryOf(pkg, item.user);
            if (category == null) continue;
            int count = counts.merge(category, 1, Integer::sum);
            if (best == null || count > counts.get(best)) best = category;
        }
        return best;
    }

    public void onTitleChanged(CharSequence title) {
        mFolderName.applyLabel(title);
        setContentDescription(getAccessiblityTitle(title));
        updateTextVisibility();
        mPreviewItemManager.recomputePreviewDrawingParams();
        layoutFolderName();
        invalidate();
        requestLayout();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        return onDelegateTouchEvent(event);
    }

    /**
     * Returns true if the touch down at the provided position be ignored
     */
    protected boolean shouldIgnoreTouchDown(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            mPressedPreviewItem = null;
        }
        return shouldIgnoreTouchDownAt(event.getX(), event.getY());
    }

    private boolean shouldIgnoreTouchDownAt(float x, float y) {
        if (isMultiSpanFolder()) {
            if (isPointInBackground(x, y)) {
                return false;
            }
            // The name sits under the preview and should still open the folder.
            if (mFolderName != null && shouldShowFolderName()
                    && x >= mFolderName.getLeft() && x < mFolderName.getRight()
                    && y >= mFolderName.getTop() && y < mFolderName.getBottom()) {
                return false;
            }
            return true;
        }

        mTouchArea.set(
                getPaddingLeft(),
                getPaddingTop(),
                getWidth() - getPaddingRight(),
                getHeight() - getPaddingBottom());
        return !mTouchArea.contains((int) x, (int) y);
    }

    /**
     * Tracks which workspace preview item (if any) the current touch gesture started on, so that a
     * click can launch that item directly instead of opening the folder.
     */
    private void trackPressedPreviewItem(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // A click with the mouse is meant for the app also right after the wheel.
                mIsTapIgnored = event.getSource() != InputDevice.SOURCE_MOUSE
                        && mItemScroll.stop();
                mPressedPreviewItem = mIsTapIgnored ? null
                        : mPreviewItemManager.findDirectItemAt(event.getX(), event.getY());
                if (mItemScroll.isOn() && mPressedPreviewItem != null) {
                    mPreviewItemManager.setPressedItem(mPressedPreviewItem.getItem());
                }
                break;

            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_UP:
                mTapX = event.getX();
                mTapY = event.getY();
                if (mPressedPreviewItem != null
                        && !mPreviewItemManager.isOnItem(
                                mPressedPreviewItem, event.getX(), event.getY())) {
                    mPressedPreviewItem = null;
                }
                if (mPressedPreviewItem == null
                        || event.getActionMasked() == MotionEvent.ACTION_UP) {
                    mPreviewItemManager.setPressedItem(null);
                }
                break;

            case MotionEvent.ACTION_CANCEL:
                mIsTapIgnored = false;
                mPressedPreviewItem = null;
                mPreviewItemManager.setPressedItem(null);
                break;
        }
    }

    @Override
    public void cancelLongPress() {
        super.cancelLongPress();
        mLongPressHelper.cancelLongPress();
    }

    private boolean isInHotseat() {
        return mInfo.container == LauncherSettings.Favorites.CONTAINER_HOTSEAT;
    }

    public void clearLeaveBehindIfExists() {
        if (isInAppDrawer()) return;
        if (getParent() instanceof FolderIconParent) {
            ((FolderIconParent) getParent()).clearFolderLeaveBehind(this);
        }
    }

    public void drawLeaveBehindIfExists() {
        if (isInAppDrawer()) return;
        if (getParent() instanceof FolderIconParent) {
            ((FolderIconParent) getParent()).drawFolderLeaveBehindForIcon(this);
        }
    }

    public boolean isInAppDrawer() {
        return mInfo != null && mInfo.container == ItemInfo.NO_ID;
    }

    public void onFolderClose(int currentPage) {
        mPreviewItemManager.onFolderClose(currentPage);
    }

    @Override
    public MultiTranslateDelegate getTranslateDelegate() {
        return mTranslateDelegate;
    }

    @Override
    public void setReorderBounceScale(float scale) {
        mScaleForReorderBounce = scale;
        if (getTag() instanceof ItemInfo info && WorkspaceFreeMode.hasIconTransform(info)) {
            return;
        }
        super.setScaleX(scale);
        super.setScaleY(scale);
    }

    @Override
    public float getReorderBounceScale() {
        return mScaleForReorderBounce;
    }

    public void resetScale() {
        setScaleX(mScaleForReorderBounce);
        setScaleY(mScaleForReorderBounce);
    }

    @Override
    public int getViewType() {
        return DRAGGABLE_ICON;
    }

    @Override
    public void getWorkspaceVisualDragBounds(Rect bounds) {
        getPreviewBounds(bounds);
    }

    /**
     * Returns a formatted accessibility title for folder
     */
    public String getAccessiblityTitle(CharSequence title) {
        if (title == null) {
            // Avoids "Talkback -> Folder: null" announcement.
            title = getContext().getString(R.string.unnamed_folder);
        }
        int size = mInfo.getContents().size();
        String folder_type = getContext().getString(
                HomeScreenFilesUtils.isFeatureEnabled() ? R.string.app_folder_type_name
                        : R.string.folder_type_name);
        if (size < MAX_NUM_ITEMS_IN_PREVIEW) {
            return getContext().getString(hasDot()
                            ? R.string.apps_folder_name_format_exact_with_dot
                            : R.string.apps_folder_name_format_exact,
                    folder_type, title, size);
        } else {
            return getContext().getString(hasDot()
                            ? R.string.apps_folder_name_format_overflow_with_dot
                            : R.string.apps_folder_name_format_overflow,
                    folder_type, title, MAX_NUM_ITEMS_IN_PREVIEW);
        }
    }

    @Override
    public void onHoverChanged(boolean hovered) {
        super.onHoverChanged(hovered);
        mBackground.setHovered(hovered);
    }

    @NonNull
    @Override
    public PoppableType getPoppableType() {
        return PoppableType.FOLDER;
    }

    @Override
    public MultiPropertyFactory<AnimatedFloat>.MultiProperty getFloatingViewTextAlpha() {
        return mFolderName.getFloatingViewTextAlpha();
    }

    @Override
    public boolean onDelegateTouchEvent(@NonNull MotionEvent event) {
        return mCustomEventsTouchHandler.onDelegateTouchEvent(event);
    }

    @Nullable
    @Override
    public CustomActionsListener getCustomActionsListener() {
        return mCustomEventsTouchHandler.getCustomActionsListener();
    }

    @Override
    public void setCustomActionsListener(@Nullable CustomActionsListener listener) {
        mCustomEventsTouchHandler.setCustomActionsListener(listener);
    }

    /**
     * Interface that provides callbacks to a parent ViewGroup that hosts this FolderIcon.
     */
    public interface FolderIconParent {
        /**
         * Tells the FolderIconParent to draw a "leave-behind" when the Folder is open and leaving a
         * gap where the FolderIcon would be when the Folder is closed.
         */
        void drawFolderLeaveBehindForIcon(FolderIcon child);
        /**
         * Tells the FolderIconParent to stop drawing the "leave-behind" as the Folder is closed.
         */
        void clearFolderLeaveBehind(FolderIcon child);
    }
}
