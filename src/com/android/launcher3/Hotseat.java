/*
 * Copyright (C) 2011 The Android Open Source Project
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

import static android.view.View.MeasureSpec.makeMeasureSpec;

import static com.android.launcher3.LauncherAnimUtils.VIEW_TRANSLATE_X;
import static com.android.launcher3.LauncherState.ALL_APPS;
import static com.android.launcher3.LauncherState.NORMAL;
import static com.android.launcher3.logging.StatsLogManager.LauncherEvent.LAUNCHER_TASKBAR_ALLAPPS_BUTTON_TAP;
import static com.android.launcher3.util.MultiTranslateDelegate.INDEX_BUBBLE_ADJUSTMENT_ANIM;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences.OnSharedPreferenceChangeListener;
import android.content.res.ColorStateList;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewDebug;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.ColorInt;
import androidx.annotation.IntDef;
import androidx.annotation.Nullable;

import com.android.launcher3.ShortcutAndWidgetContainer.TranslationProvider;
import com.android.launcher3.anim.AlphaUpdateListener;
import com.android.launcher3.celllayout.CellLayoutLayoutParams;
import com.android.launcher3.dagger.LauncherComponentProvider;
import com.android.launcher3.dragndrop.SystemDragItemInfo;
import com.android.launcher3.homescreenfiles.HomeScreenFilesUtilsKt;
import com.android.launcher3.model.data.ItemInfo;
import com.android.launcher3.model.data.LauncherAppWidgetInfo;
import com.android.launcher3.util.HorizontalInsettableView;
import com.android.launcher3.util.LauncherBindableItemsContainer.ItemOperator;
import com.android.launcher3.util.MultiPropertyFactory;
import com.android.launcher3.util.MultiPropertyFactory.MultiProperty;
import com.android.launcher3.util.MultiTranslateDelegate;
import com.android.launcher3.util.MultiValueAlpha;
import com.android.launcher3.util.Themes;
import com.android.launcher3.views.ActivityContext;
import com.android.launcher3.views.IconButtonView;
import com.android.launcher3.widget.PendingAddWidgetInfo;

import java.io.PrintWriter;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * View class that represents the bottom row of the home screen.
 */
public class Hotseat extends CellLayout implements Insettable {

    public static final int ALPHA_CHANNEL_TASKBAR_ALIGNMENT = 0;
    public static final int ALPHA_CHANNEL_PREVIEW_RENDERER = 1;
    public static final int ALPHA_CHANNEL_TASKBAR_STASH = 2;
    public static final int ALPHA_CHANNEL_ASSISTANT_VISIBILITY = 3;
    public static final int ALPHA_CHANNEL_CHANNELS_COUNT = 4;

    @Retention(RetentionPolicy.RUNTIME)
    @IntDef({ALPHA_CHANNEL_TASKBAR_ALIGNMENT, ALPHA_CHANNEL_PREVIEW_RENDERER,
            ALPHA_CHANNEL_TASKBAR_STASH, ALPHA_CHANNEL_ASSISTANT_VISIBILITY})
    public @interface HotseatQsbAlphaId {
    }

    public static final int ICONS_TRANSLATION_X_NAV_BAR_ALIGNMENT = 0;
    public static final int ICONS_TRANSLATION_X_CHANNELS_COUNT = 1;

    @Retention(RetentionPolicy.RUNTIME)
    @IntDef({ICONS_TRANSLATION_X_NAV_BAR_ALIGNMENT})
    public @interface IconsTranslationX {
    }

    // Ratio of empty space, qsb should take up to appear visually centered.
    public static final float QSB_CENTER_FACTOR = .325f;
    private static final int BUBBLE_BAR_ADJUSTMENT_ANIMATION_DURATION_MS = 250;

    /** Below this the wallpaper decides whether something is readable on the background. */
    private static final int MIN_OPACITY_FOR_BACKGROUND_COLORS = 50;

    @ViewDebug.ExportedProperty(category = "launcher")
    private boolean mHasVerticalHotseat;
    private Workspace<?> mWorkspace;
    private boolean mSendTouchToWorkspace;
    private final MultiValueAlpha mIconsAlphaChannels;
    private final MultiValueAlpha mQsbAlphaChannels;

    private @Nullable MultiProperty mQsbTranslationX;

    private final MultiPropertyFactory mIconsTranslationXFactory;

    private final View mQsb;
    @Nullable
    private HotseatBackground mBackground;
    private final OnSharedPreferenceChangeListener mBackgroundPrefListener = (prefs, key) -> {
        if (LauncherPrefs.SHOW_HOTSEAT_BG.getSharedPrefKey().equals(key)
                || LauncherPrefs.DOCK_BG_OPACITY.getSharedPrefKey().equals(key)) {
            updateBackground();
        }
    };

    // Stands beside the icons as their container does, so it can carry the same alpha and
    // translation while the button inside keeps its own animations.
    private final FrameLayout mAllAppsButtonContainer;
    private @Nullable IconButtonView mAllAppsButton;

    public Hotseat(Context context) {
        this(context, null);
    }

    public Hotseat(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public Hotseat(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        mQsb = LauncherComponentProvider.get(context).getQsbWidgetFactory().createView(this);
        mQsb.setVisibility(LauncherPrefs.get(context).get(LauncherPrefs.SHOW_SEARCH_BAR)
                ? VISIBLE : GONE);
        addView(mQsb);
        mAllAppsButtonContainer = new FrameLayout(context);
        mAllAppsButtonContainer.setClipChildren(false);
        mAllAppsButtonContainer.setVisibility(GONE);
        addView(mAllAppsButtonContainer);
        mIconsAlphaChannels = new MultiValueAlpha(getShortcutsAndWidgets(),
                ALPHA_CHANNEL_CHANNELS_COUNT) {
            @Override
            protected void apply(float value) {
                super.apply(value);
                syncAllAppsButtonAlpha();
            }
        };
        mIconsAlphaChannels.setUpdateVisibility(true);
        if (mQsb instanceof Reorderable qsbReorderable) {
            mQsbTranslationX = qsbReorderable.getTranslateDelegate()
                    .getTranslationX(MultiTranslateDelegate.INDEX_NAV_BAR_ANIM);
        }
        mIconsTranslationXFactory = new MultiPropertyFactory<View>(getShortcutsAndWidgets(),
                VIEW_TRANSLATE_X, ICONS_TRANSLATION_X_CHANNELS_COUNT, Float::sum) {
            @Override
            protected void apply(float value) {
                super.apply(value);
                mAllAppsButtonContainer.setTranslationX(value);
            }
        };
        mQsbAlphaChannels = new MultiValueAlpha(mQsb, ALPHA_CHANNEL_CHANNELS_COUNT);
        mQsbAlphaChannels.setUpdateVisibility(true);
    }

    /** Shows the background as set by the user, and keeps it up to date from then on. */
    void updateBackground() {
        LauncherPrefs prefs = LauncherPrefs.get(getContext());
        if (!prefs.get(LauncherPrefs.SHOW_HOTSEAT_BG)) {
            mBackground = null;
        } else {
            if (mBackground == null) {
                mBackground = new HotseatBackground(getContext());
                updateBackgroundTop();
            }
            mBackground.setOpacity(prefs.get(LauncherPrefs.DOCK_BG_OPACITY));
        }
        if (getBackground() != mBackground) {
            setBackground(mBackground);
        }
        updateAllAppsButtonColor();
    }

    private void updateAllAppsButtonColor() {
        if (mAllAppsButton == null) {
            return;
        }
        mAllAppsButton.setForegroundTint(getAllAppsButtonColor());
        mAllAppsButton.invalidate();
    }

    /** The button has no background of its own, so it stands on the wallpaper or our background. */
    public @ColorInt int getAllAppsButtonColor() {
        boolean isOnBackground = mBackground != null
                && LauncherPrefs.get(getContext()).get(LauncherPrefs.DOCK_BG_OPACITY)
                        >= MIN_OPACITY_FOR_BACKGROUND_COLORS;
        return isOnBackground
                ? getContext().getColor(R.color.all_apps_button_color)
                : Themes.getAttrColor(getContext(), R.attr.workspaceTextColor);
    }

    /** Keeps some background above the search bar, which can be at the top of this view. */
    private void updateBackgroundTop() {
        if (mBackground == null) {
            return;
        }
        boolean isQsbAbove = !mActivity.getDeviceProfile().isVerticalBarLayout()
                && LauncherPrefs.get(getContext()).get(LauncherPrefs.SHOW_SEARCH_BAR);
        int margin = getResources().getDimensionPixelSize(R.dimen.hotseat_bg_qsb_margin);
        mBackground.setTopExtension(isQsbAbove ? Math.max(0, margin - mQsb.getTop()) : 0);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        LauncherPrefs.getPrefs(getContext())
                .registerOnSharedPreferenceChangeListener(mBackgroundPrefListener);
    }

    @Override
    protected void onDetachedFromWindow() {
        LauncherPrefs.getPrefs(getContext())
                .unregisterOnSharedPreferenceChangeListener(mBackgroundPrefListener);
        super.onDetachedFromWindow();
    }

    /** Provides translation X for hotseat icons for the channel. */
    public MultiProperty getIconsTranslationX(@IconsTranslationX int channelId) {
        return mIconsTranslationXFactory.get(channelId);
    }

    /** Provides translation X for hotseat Qsb. */
    @Nullable
    public MultiProperty getQsbTranslationX() {
        return mQsbTranslationX;
    }

    /**
     * Returns orientation specific cell X given invariant order in the hotseat
     */
    public int getCellXFromOrder(int rank) {
        return mHasVerticalHotseat ? 0 : rank;
    }

    /**
     * Returns orientation specific cell Y given invariant order in the hotseat
     */
    public int getCellYFromOrder(int rank) {
        return mHasVerticalHotseat ? (getCountY() - (rank + 1)) : 0;
    }

    boolean isHasVerticalHotseat() {
        return mHasVerticalHotseat;
    }

    /** Returns whether the hotseat is a valid drop target for the specified drag object. */
    public boolean isValidDropTarget(DropTarget.DragObject dragObject) {
        final ShortcutAndWidgetContainer shortcutAndWidgetContainer = getShortcutsAndWidgets();
        return shortcutAndWidgetContainer != null
                && shortcutAndWidgetContainer.getVisibility() == View.VISIBLE
                && isSupportedDrag(dragObject);
    }

    public void resetLayout(boolean hasVerticalHotseat) {
        ActivityContext activityContext = ActivityContext.lookupContext(getContext());
        boolean bubbleBarEnabled = activityContext.isBubbleBarEnabled();
        boolean hasBubbles = activityContext.hasBubbles();
        removeAllViewsInLayout();
        mHasVerticalHotseat = hasVerticalHotseat;
        DeviceProfile dp = mActivity.getDeviceProfile();

        if (bubbleBarEnabled) {
            if (dp.shouldAdjustHotseatForBubbleBar(getContext(), hasBubbles)) {
                getShortcutsAndWidgets().setTranslationProvider(
                        cellX -> dp.getHotseatAdjustedTranslation(getContext(), cellX));
                if (mQsb instanceof HorizontalInsettableView) {
                    HorizontalInsettableView insettableQsb = (HorizontalInsettableView) mQsb;
                    final float insetFraction =
                            (float) dp.getWorkspaceProfile().getIconSizePx()
                                    / dp.getHotseatProfile().getQsbWidth();
                    // post this to the looper so that QSB has a chance to redraw itself, e.g.
                    // after device rotation
                    mQsb.post(() -> insettableQsb.setHorizontalInsets(insetFraction));
                }
            } else {
                getShortcutsAndWidgets().setTranslationProvider(null);
                if (mQsb instanceof HorizontalInsettableView) {
                    ((HorizontalInsettableView) mQsb).setHorizontalInsets(0);
                }
            }
        }

        resetCellSize(dp);
        if (hasVerticalHotseat) {
            setGridSize(1, dp.getHotseatProfile().getNumShownIcons());
        } else {
            setGridSize(dp.getHotseatProfile().getNumShownIcons(), 1);
        }
        resetAllAppsButton(dp);
    }

    /** Recreates the all apps button, as its size and icon follow the device profile. */
    private void resetAllAppsButton(DeviceProfile dp) {
        mAllAppsButtonContainer.removeAllViews();
        mAllAppsButton = null;
        if (!dp.getHotseatProfile().getHasAllAppsButton()) {
            mAllAppsButtonContainer.setVisibility(GONE);
            return;
        }
        mAllAppsButton = createAllAppsButton(dp);
        updateAllAppsButtonColor();
        TranslationProvider translationProvider = getShortcutsAndWidgets().getTranslationProvider();
        if (translationProvider != null) {
            mAllAppsButton.getTranslateDelegate().getTranslationX(INDEX_BUBBLE_ADJUSTMENT_ANIM)
                    .setValue(translationProvider.getTranslationX(-1));
        }
        mAllAppsButtonContainer.addView(mAllAppsButton);
        mAllAppsButtonContainer.setVisibility(VISIBLE);
        syncAllAppsButtonAlpha();
    }

    private IconButtonView createAllAppsButton(DeviceProfile dp) {
        Context context = getContext();
        IconButtonView button = new IconButtonView(context);
        // Read by IconButtonView as the icon's background color.
        button.setBackgroundTintList(ColorStateList.valueOf(Color.TRANSPARENT));
        boolean isTransient = dp.getTaskbarProfile().isTransientTaskbar()
                || dp.getDeviceProperties().getDeviceConfiguration().isGestureMode();
        button.setIconDrawable(context.getDrawable(
                IconButtonView.getAllAppsButtonIcon(isTransient, false)).mutate());
        button.setContainerTextVisibility(false);
        // The label is only hidden, and would count for the centering.
        button.setCenterVertically(false);
        button.setCompoundDrawablePadding(0);
        String label = context.getString(R.string.all_apps_button_label);
        button.setContentDescription(label);
        button.setTooltipText(label);
        TypedArray a = context.obtainStyledAttributes(
                new int[] {android.R.attr.selectableItemBackgroundBorderless});
        button.setForeground(a.getDrawable(0));
        a.recycle();
        button.setFocusable(true);
        button.setOnClickListener(v -> onAllAppsButtonClick());
        return button;
    }

    private void onAllAppsButtonClick() {
        if (mActivity instanceof Launcher launcher
                && launcher.isInState(NORMAL)
                && !launcher.getDragController().isDragging()
                && !launcher.isSplitSelectionActive()) {
            launcher.getStatsLogManager().logger().log(LAUNCHER_TASKBAR_ALLAPPS_BUTTON_TAP);
            launcher.getStateManager().goToState(ALL_APPS);
        }
    }

    private void syncAllAppsButtonAlpha() {
        // GONE means the button is off, which the visibility update would undo.
        if (mAllAppsButtonContainer.getVisibility() == GONE) return;
        mAllAppsButtonContainer.setAlpha(getShortcutsAndWidgets().getAlpha());
        AlphaUpdateListener.updateVisibility(mAllAppsButtonContainer);
    }

    /** Returns the all apps button, or {@code null} if the hotseat does not show one. */
    @Nullable
    public View getAllAppsButton() {
        return mAllAppsButton;
    }

    /**
     * Adjust the hotseat icons for the bubble bar.
     *
     * <p>When the bubble bar becomes visible, if needed, this method animates the hotseat icons
     * to reduce the spacing between them and make room for the bubble bar. The QSB width is
     * animated as well to align with the hotseat icons.
     *
     * <p>When the bubble bar goes away, any adjustments that were previously made are reversed.
     */
    public void adjustForBubbleBar(boolean isBubbleBarVisible) {
        DeviceProfile dp = mActivity.getDeviceProfile();
        boolean shouldAdjust = isBubbleBarVisible
                && dp.shouldAdjustHotseatOrQsbForBubbleBar(getContext());
        boolean shouldAdjustHotseat = shouldAdjust
                && dp.shouldAlignBubbleBarWithHotseat();
        ShortcutAndWidgetContainer icons = getShortcutsAndWidgets();
        // update the translation provider for future layout passes of hotseat icons.
        if (shouldAdjustHotseat) {
            icons.setTranslationProvider(
                    cellX -> dp.getHotseatAdjustedTranslation(getContext(), cellX));
        } else {
            icons.setTranslationProvider(null);
        }
        AnimatorSet animatorSet = new AnimatorSet();
        for (int i = 0; i < icons.getChildCount(); i++) {
            View child = icons.getChildAt(i);
            if (child.getLayoutParams() instanceof CellLayoutLayoutParams lp) {
                float tx = shouldAdjustHotseat
                        ? dp.getHotseatAdjustedTranslation(getContext(), lp.getCellX()) : 0;
                if (child instanceof Reorderable) {
                    MultiTranslateDelegate mtd = ((Reorderable) child).getTranslateDelegate();
                    animatorSet.play(
                            mtd.getTranslationX(INDEX_BUBBLE_ADJUSTMENT_ANIM).animateToValue(tx));
                } else {
                    animatorSet.play(ObjectAnimator.ofFloat(child, VIEW_TRANSLATE_X, tx));
                }
            }
        }
        if (mAllAppsButton != null) {
            float tx = shouldAdjustHotseat
                    ? dp.getHotseatAdjustedTranslation(getContext(), -1) : 0;
            animatorSet.play(mAllAppsButton.getTranslateDelegate()
                    .getTranslationX(INDEX_BUBBLE_ADJUSTMENT_ANIM).animateToValue(tx));
        }
        //TODO(b/381109832) refactor & simplify adjustment logic
        boolean shouldAdjustQsb =
                shouldAdjustHotseat || (shouldAdjust && dp.shouldAlignBubbleBarWithQSB());
        if (mQsb instanceof HorizontalInsettableView horizontalInsettableQsb) {
            final float currentInsetFraction = horizontalInsettableQsb.getHorizontalInsets();
            final float targetInsetFraction = shouldAdjustQsb
                    ? (float) dp.getWorkspaceProfile().getIconSizePx() / dp.getHotseatProfile()
                    .getQsbWidth()
                    : 0;
            ValueAnimator qsbAnimator =
                    ValueAnimator.ofFloat(currentInsetFraction, targetInsetFraction);
            qsbAnimator.addUpdateListener(animation -> {
                float insetFraction = (float) animation.getAnimatedValue();
                horizontalInsettableQsb.setHorizontalInsets(insetFraction);
            });
            animatorSet.play(qsbAnimator);
        }
        animatorSet.setDuration(BUBBLE_BAR_ADJUSTMENT_ANIMATION_DURATION_MS).start();
    }

    @Override
    protected int getTranslationXForCell(int cellX, int cellY) {
        TranslationProvider translationProvider = getShortcutsAndWidgets().getTranslationProvider();
        if (translationProvider == null) return 0;
        return (int) translationProvider.getTranslationX(cellX);
    }

    @Override
    public void setInsets(Rect insets) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) getLayoutParams();
        DeviceProfile grid = mActivity.getDeviceProfile();

        int topOverlap = 0;
        if (grid.isVerticalBarLayout()) {
            mQsb.setVisibility(View.GONE);
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            if (grid.isSeascape()) {
                lp.gravity = Gravity.LEFT;
                lp.width = grid.getHotseatProfile().getBarSizePx() + insets.left;
            } else {
                lp.gravity = Gravity.RIGHT;
                lp.width = grid.getHotseatProfile().getBarSizePx() + insets.right;
            }
        } else {
            mQsb.setVisibility(LauncherPrefs.get(getContext()).get(LauncherPrefs.SHOW_SEARCH_BAR)
                    ? View.VISIBLE : View.GONE);
            lp.gravity = Gravity.BOTTOM;
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;

            // Since QSB is laid out relative to bottom, it expects a certain amount of available
            // space in its parent (hotseat). If hotseatBarSizePx is less than that, we let it go
            // beyond and offset the content accordingly.
            int totalHeightForQsb = grid.getQsbOffsetY() + grid.getHotseatProfile().getQsbHeight();
            topOverlap = Math.max(0, totalHeightForQsb - grid.getHotseatProfile().getBarSizePx());
            lp.height = grid.getHotseatProfile().getBarSizePx() + topOverlap;
        }

        Rect padding = grid.getHotseatLayoutPadding(getContext());
        setPadding(padding.left, padding.top + topOverlap, padding.right, padding.bottom);
        setLayoutParams(lp);
        InsettableFrameLayout.dispatchInsets(this, insets);
    }

    public void setWorkspace(Workspace<?> w) {
        mWorkspace = w;
        setCellLayoutContainer(w);
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        // We allow horizontal workspace scrolling from within the Hotseat. We do this by delegating
        // touch intercept the Workspace, and if it intercepts, delegating touch to the Workspace
        // for the remainder of the this input stream.
        int yThreshold = getMeasuredHeight() - getPaddingBottom();
        if (mWorkspace != null && ev.getY() <= yThreshold) {
            mSendTouchToWorkspace = mWorkspace.onInterceptTouchEvent(ev);
            return mSendTouchToWorkspace;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        // See comment in #onInterceptTouchEvent
        if (mSendTouchToWorkspace) {
            final int action = event.getAction();
            switch (action & MotionEvent.ACTION_MASK) {
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    mSendTouchToWorkspace = false;
            }
            return mWorkspace.onTouchEvent(event);
        }
        // Always let touch follow through to Workspace.
        return false;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);

        DeviceProfile dp = mActivity.getDeviceProfile();
        int horizontalPadding = getPaddingLeft() + getPaddingRight();
        if (dp.getHotseatProfile().getHasAllAppsButton()) {
            // The button must not change the width of the search bar.
            Rect iconsPadding = dp.getHotseatIconsPadding(getContext());
            horizontalPadding = iconsPadding.left + iconsPadding.right;
        }
        int availableWidth = Math.max(0, getMeasuredWidth() - horizontalPadding);
        int qsbEdgeMargin = getResources().getDimensionPixelSize(R.dimen.hotseat_qsb_edge_margin);
        int maxQsbWidth = Math.max(0, availableWidth - 2 * qsbEdgeMargin);
        int qsbWidth = dp.getHotseatProfile().getQsbWidth() > 0
                ? dp.getHotseatProfile().getQsbWidth() : maxQsbWidth;
        // An inline search bar lies beside the icons, in space the profile already took out of
        // theirs, so the width of the icons says nothing about the room it has.
        if (maxQsbWidth > 0 && !dp.getHotseatProfile().isQsbInline()) {
            qsbWidth = Math.min(qsbWidth, maxQsbWidth);
        }
        mQsb.measure(makeMeasureSpec(qsbWidth, MeasureSpec.EXACTLY),
                makeMeasureSpec(dp.getHotseatProfile().getQsbHeight(), MeasureSpec.EXACTLY));
        measureAllAppsButton(dp);
    }

    private void measureAllAppsButton(DeviceProfile dp) {
        if (mAllAppsButton == null) return;
        int iconSize = dp.getWorkspaceProfile().getIconSizePx();
        int minTouchSize = getResources()
                .getDimensionPixelSize(R.dimen.dock_all_apps_button_min_touch_size);
        int width = Math.max(getCellWidth(), minTouchSize);
        // BubbleTextView ignores touches above the icon, so the touch target starts there.
        int height = Math.max(getCellHeight(), 2 * minTouchSize - iconSize);
        mAllAppsButton.setPadding(0, Math.max(0, (height - iconSize) / 2), 0, 0);
        mAllAppsButtonContainer.measure(makeMeasureSpec(width, MeasureSpec.EXACTLY),
                makeMeasureSpec(height, MeasureSpec.EXACTLY));
    }

    /** Places the button where one more cell before the first icon would be. */
    private void layoutAllAppsButton(DeviceProfile dp) {
        if (mAllAppsButton == null) return;
        View icons = getShortcutsAndWidgets();
        int borderSpace = dp.getHotseatProfile().getBorderSpace();
        int centerX;
        int centerY;
        if (mHasVerticalHotseat) {
            centerX = (icons.getLeft() + icons.getRight()) / 2;
            centerY = icons.getBottom() + borderSpace + getCellHeight() / 2;
        } else {
            centerX = Utilities.isRtl(getResources())
                    ? icons.getRight() + borderSpace + getCellWidth() / 2
                    : icons.getLeft() - borderSpace - getCellWidth() / 2;
            centerY = (icons.getTop() + icons.getBottom()) / 2;
        }
        int width = mAllAppsButtonContainer.getMeasuredWidth();
        int height = mAllAppsButtonContainer.getMeasuredHeight();
        int left = centerX - width / 2;
        int top = centerY - height / 2;
        mAllAppsButtonContainer.layout(left, top, left + width, top + height);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);

        int qsbMeasuredWidth = mQsb.getMeasuredWidth();
        int left;
        DeviceProfile dp = mActivity.getDeviceProfile();
        if (dp.getHotseatProfile().isQsbInline()) {
            int qsbSpace = dp.getHotseatProfile().getBorderSpace();
            // The all apps button stays between the search bar and the icons.
            int buttonSlot = dp.getHotseatAllAppsSlotPx(getContext());
            left = Utilities.isRtl(getResources())
                    ? r - getPaddingRight() + buttonSlot + qsbSpace
                    : l + getPaddingLeft() - buttonSlot - qsbMeasuredWidth - qsbSpace;
        } else {
            left = (r - l - qsbMeasuredWidth) / 2;
        }
        int right = left + qsbMeasuredWidth;

        int bottom = b - t - dp.getQsbOffsetY();
        int top = bottom - dp.getHotseatProfile().getQsbHeight();
        mQsb.layout(left, top, right, bottom);
        updateBackgroundTop();
        layoutAllAppsButton(dp);
    }

    /**
     * Sets the alpha value of the specified alpha channel of just our ShortcutAndWidgetContainer.
     */
    public void setIconsAlpha(float alpha, @HotseatQsbAlphaId int channelId) {
        getIconsAlpha(channelId).setValue(alpha);
    }

    /**
     * Sets the alpha value of just our QSB.
     */
    public void setQsbAlpha(float alpha, @HotseatQsbAlphaId int channelId) {
        getQsbAlpha(channelId).setValue(alpha);
    }

    /** Returns the alpha channel for ShortcutAndWidgetContainer */
    public MultiProperty getIconsAlpha(@HotseatQsbAlphaId int channelId) {
        return mIconsAlphaChannels.get(channelId);
    }

    /** Returns the alpha channel for Qsb */
    public MultiProperty getQsbAlpha(@HotseatQsbAlphaId int channelId) {
        return mQsbAlphaChannels.get(channelId);
    }

    /**
     * Returns the QSB inside hotseat
     */
    public View getQsb() {
        return mQsb;
    }

    /** Returns the view around the button that opens the app list, gone while there is none. */
    public View getAllAppsButtonContainer() {
        return mAllAppsButtonContainer;
    }

    @Nullable
    @Override
    public View mapOverItems(ItemOperator op) {
        if (mQsb != null
                && mQsb.getTag() instanceof ItemInfo info
                && op.evaluate(info, mQsb)) {
            return mQsb;
        }
        return super.mapOverItems(op);
    }

    /** Dumps the Hotseat internal state */
    public void dump(String prefix, PrintWriter writer) {
        writer.println(prefix + "Hotseat:");
        mIconsAlphaChannels.dump(
                prefix + "\t",
                writer,
                "mIconsAlphaChannels",
                "ALPHA_CHANNEL_TASKBAR_ALIGNMENT",
                "ALPHA_CHANNEL_PREVIEW_RENDERER",
                "ALPHA_CHANNEL_TASKBAR_STASH");
        mQsbAlphaChannels.dump(
                prefix + "\t",
                writer,
                "mQsbAlphaChannels",
                "ALPHA_CHANNEL_TASKBAR_ALIGNMENT",
                "ALPHA_CHANNEL_PREVIEW_RENDERER",
                "ALPHA_CHANNEL_TASKBAR_STASH"
        );
    }

    // TODO(b/479881252): Determine whether it still makes sense to disallow all instances of
    //  `SystemDragItemInfo` once `SystemDragController` is supported in all `ActivityContext`s. The
    //  current assumption is that `SystemDragItemInfo` indicates files dragged from another app.
    private boolean isSupportedDrag(DropTarget.DragObject d) {
        return !(HomeScreenFilesUtilsKt.isFileSystemItem(d.dragInfo)
                || d.dragInfo instanceof LauncherAppWidgetInfo
                || d.dragInfo instanceof PendingAddWidgetInfo
                || d.dragInfo instanceof SystemDragItemInfo);
    }

}
