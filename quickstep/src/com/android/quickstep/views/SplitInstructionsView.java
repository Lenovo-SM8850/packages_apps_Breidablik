/*
 * Copyright 2022 The Android Open Source Project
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

package com.android.quickstep.views;

import static com.android.launcher3.logging.StatsLogManager.LauncherEvent.LAUNCHER_SPLIT_SELECTION_EXIT_CANCEL_BUTTON;
import static com.android.settingslib.widget.theme.R.dimen.settingslib_preferred_minimum_touch_target;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.content.Context;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.util.FloatProperty;
import android.view.TouchDelegate;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import com.android.app.animation.Interpolators;
import com.android.launcher3.R;
import com.android.launcher3.Utilities;
import com.android.launcher3.allapps.AllAppsStore;
import com.android.launcher3.anim.PendingAnimation;
import com.android.launcher3.model.data.WorkspaceItemInfo;
import com.android.launcher3.statemanager.StateManager;
import com.android.launcher3.uioverrides.QuickstepLauncher;
import com.android.quickstep.util.ViewUtils;
import com.android.quickstep.util.AnimUtils;
import com.android.quickstep.split.SplitSelectStateController;
import com.android.systemui.shared.recents.model.Task;
import com.android.wm.shell.shared.TypefaceUtils;
import com.android.wm.shell.shared.TypefaceUtils.FontFamily;

import java.util.Collections;
import java.util.List;

/**
 * A rounded rectangular component containing a single TextView.
 * Appears when a split is in progress, and tells the user to select a second app to initiate
 * splitscreen. Offers the apps that the first one is saved with in app pairs.
 *
 * Appears and disappears concurrently with a FloatingTaskView.
 */
public class SplitInstructionsView extends LinearLayout {
    private static final int BOUNCE_DURATION = 250;
    private static final float BOUNCE_HEIGHT = 20;

    private final RecentsViewContainer mContainer;
    public boolean mIsCurrentlyAnimating = false;

    private final AllAppsStore.OnUpdateListener mAppsListener = this::updatePartners;
    @Nullable
    private AllAppsStore mAppsStore;
    private LinearLayout mPartners;
    private boolean mIsPartnerChosen;

    public static final FloatProperty<SplitInstructionsView> UNFOLD =
            new FloatProperty<>("SplitInstructionsUnfold") {
                @Override
                public void setValue(SplitInstructionsView splitInstructionsView, float v) {
                    splitInstructionsView.setScaleY(v);
                }

                @Override
                public Float get(SplitInstructionsView splitInstructionsView) {
                    return splitInstructionsView.getScaleY();
                }
            };

    public static final FloatProperty<SplitInstructionsView> TRANSLATE_Y =
            new FloatProperty<>("SplitInstructionsTranslateY") {
                @Override
                public void setValue(SplitInstructionsView splitInstructionsView, float v) {
                    splitInstructionsView.setTranslationY(v);
                }

                @Override
                public Float get(SplitInstructionsView splitInstructionsView) {
                    return splitInstructionsView.getTranslationY();
                }
            };

    public SplitInstructionsView(Context context) {
        this(context, null);
    }

    public SplitInstructionsView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public SplitInstructionsView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        mContainer = RecentsViewContainer.containerFromContext(context);
    }

    public static SplitInstructionsView getSplitInstructionsView(RecentsViewContainer container) {
        ViewGroup dragLayer = container.getDragLayer();
        final SplitInstructionsView splitInstructionsView =
                (SplitInstructionsView) container.getLayoutInflater().inflate(
                        R.layout.split_instructions_view,
                        dragLayer,
                        false
                );
        splitInstructionsView.init();

        // Since textview overlays base view, and we sometimes manipulate the alpha of each
        // simultaneously, force overlapping rendering to false prevents redrawing of pixels,
        // improving performance at the cost of some accuracy.
        splitInstructionsView.forceHasOverlappingRendering(false);

        dragLayer.addView(splitInstructionsView);
        return splitInstructionsView;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        fitPartners(MeasureSpec.getSize(widthMeasureSpec));
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        ensureProperRotation();
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        // The cancel button moves when partners appear.
        expandCancelTouchTarget();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mAppsStore = getSplitSelectController().getAppPairsController().getAppsStore();
        if (mAppsStore != null) {
            mAppsStore.addUpdateListener(mAppsListener);
        }
        updatePartners();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (mAppsStore != null) {
            mAppsStore.removeUpdateListener(mAppsListener);
            mAppsStore = null;
        }
    }

    private SplitSelectStateController getSplitSelectController() {
        return ((RecentsView) mContainer.getOverviewPanel()).getSplitSelectController();
    }

    private void updatePartners() {
        getSplitSelectController().findSplitPartners(this::setPartners);
    }

    private void setPartners(List<WorkspaceItemInfo> partners) {
        if (!isAttachedToWindow()) {
            return;
        }
        int size = getResources().getDimensionPixelSize(R.dimen.split_instructions_partner_size);
        int padding = getResources()
                .getDimensionPixelSize(R.dimen.split_instructions_partner_padding);
        mPartners.removeAllViews();
        for (WorkspaceItemInfo app : partners) {
            ImageView icon = new ImageView(getContext());
            icon.setImageDrawable(app.newIcon(getContext()));
            icon.setPadding(padding, padding, padding, padding);
            icon.setContentDescription(app.title);
            icon.setTag(app);
            icon.setOnClickListener(this::choosePartner);
            mPartners.addView(icon, size, size);
        }
        requestLayout();
    }

    /** Shows as many partners as fit beside the text and the cancel button. */
    private void fitPartners(int width) {
        int count = mPartners.getChildCount();
        int available = width - getPaddingLeft() - getPaddingRight()
                - ((MarginLayoutParams) mPartners.getLayoutParams()).getMarginStart();
        if (count > 0) {
            int unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (child == mPartners || child.getVisibility() == GONE) continue;
                MarginLayoutParams lp = (MarginLayoutParams) child.getLayoutParams();
                child.measure(unspecified, unspecified);
                available -= child.getMeasuredWidth() + lp.getMarginStart() + lp.getMarginEnd();
            }
        }
        int size = getResources().getDimensionPixelSize(R.dimen.split_instructions_partner_size);
        int fitting = Math.max(0, Math.min(count, available / size));
        for (int i = 0; i < count; i++) {
            mPartners.getChildAt(i).setVisibility(i < fitting ? VISIBLE : GONE);
        }
        mPartners.setVisibility(fitting > 0 ? VISIBLE : GONE);
    }

    /** Confirms the partner as the second app, as if it had been tapped where the user is. */
    private void choosePartner(View view) {
        WorkspaceItemInfo app = (WorkspaceItemInfo) view.getTag();
        SplitSelectStateController controller = getSplitSelectController();
        if (mIsPartnerChosen || !controller.isSplitSelectActive()
                || controller.isBothSplitAppsConfirmed()
                || controller.isStagingAnimationRunning()) {
            return;
        }
        if (!controller.getAppPairsController().isUsablePartner(app)) {
            updatePartners();
            return;
        }
        if (mContainer instanceof QuickstepLauncher launcher
                && !launcher.getStateManager().getState().isRecentsViewVisible) {
            launcher.getSplitToWorkspaceController().handleSecondAppSelectionForSplit(view);
            return;
        }
        mIsPartnerChosen = true;
        controller.findLastActiveTasksAndRunCallback(
                Collections.singletonList(app.getResolvedTargetInfo()),
                false /* findExactPairMatch */,
                foundTasks -> {
                    if (!isAttachedToWindow()) {
                        return;
                    }
                    Task task = foundTasks[0];
                    RecentsView recentsView = mContainer.getOverviewPanel();
                    recentsView.confirmSplitSelect(
                            null /* containerTaskView */,
                            task,
                            app.newIcon(getContext()),
                            view,
                            task != null && task.thumbnail != null
                                    ? task.thumbnail.getThumbnail() : null,
                            task == null ? app.intent : null,
                            task == null ? app.user : null,
                            app);
                    // It refuses a task that cannot be split; the others can still be chosen.
                    mIsPartnerChosen = controller.isBothSplitAppsConfirmed();
                });
    }

    private void expandCancelTouchTarget() {
        TextView cancelTextView = findViewById(R.id.split_instructions_text_cancel);
        // Expand touch target of cancel button to meet minimum a11y measurements.
        int minTouchSize = getResources()
                .getDimensionPixelSize(settingslib_preferred_minimum_touch_target);
        Rect r = new Rect();
        cancelTextView.getHitRect(r);

        if (r.width() < minTouchSize) {
            // add 1 to ensure ceiling on int division
            int expandAmount = (minTouchSize + 1 - r.width()) / 2;
            r.left -= expandAmount;
            r.right += expandAmount;
        }
        if (r.height() < minTouchSize) {
            int expandAmount = (minTouchSize + 1 - r.height()) / 2;
            r.top -= expandAmount;
            r.bottom += expandAmount;
        }

        setTouchDelegate(new TouchDelegate(r, cancelTextView));
    }

    private void init() {
        mPartners = findViewById(R.id.split_instructions_partners);
        TextView cancelTextView = findViewById(R.id.split_instructions_text_cancel);
        TextView instructionTextView = findViewById(R.id.split_instructions_text);

        cancelTextView.setVisibility(VISIBLE);
        cancelTextView.setOnClickListener((v) -> exitSplitSelection());
        instructionTextView.setText(R.string.toast_contextual_split_select_app);
        TypefaceUtils.setTypeface(instructionTextView, FontFamily.GSF_BODY_MEDIUM);

        // Set accessibility title, will be announced by a11y tools.
        ViewUtils.doOnWindowFocusOnce(
                this,
                () -> {
                    instructionTextView.setAccessibilityPaneTitle(
                        instructionTextView.getText());
                });
    }

    private void exitSplitSelection() {
        RecentsView recentsView = mContainer.getOverviewPanel();
        SplitSelectStateController splitSelectController = recentsView.getSplitSelectController();
        StateManager stateManager = recentsView.getStateManager();

        AnimUtils.goToNormalStateWithSplitDismissal(stateManager, mContainer,
                LAUNCHER_SPLIT_SELECTION_EXIT_CANCEL_BUTTON,
                splitSelectController.getSplitAnimationController(), /* onEndCallback= */ null);
    }

    void ensureProperRotation() {
        ((RecentsView) mContainer.getOverviewPanel()).getPagedOrientationHandler()
                .setSplitInstructionsParams(
                        this,
                        mContainer.getDeviceProfile(),
                        getMeasuredHeight(),
                        getMeasuredWidth()
                );
    }

    /**
     * Draws attention to the split instructions view by bouncing it up and down.
     */
    public void goBoing() {
        if (mIsCurrentlyAnimating) {
            return;
        }

        float restingY = getTranslationY();
        float bounceToY = restingY - Utilities.dpToPx(BOUNCE_HEIGHT);
        PendingAnimation anim = new PendingAnimation(BOUNCE_DURATION);
        // Animate the view lifting up to a higher position
        anim.addFloat(this, TRANSLATE_Y, restingY, bounceToY, Interpolators.STANDARD);

        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationStart(Animator animation) {
                mIsCurrentlyAnimating = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                // Create a low stiffness, medium bounce spring centering at the rest position
                SpringForce spring = new SpringForce(restingY)
                        .setDampingRatio(SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY)
                        .setStiffness(SpringForce.STIFFNESS_LOW);
                // Animate the view getting pulled back to rest position by the spring
                SpringAnimation springAnim = new SpringAnimation(SplitInstructionsView.this,
                        DynamicAnimation.TRANSLATION_Y).setSpring(spring).setStartValue(bounceToY);

                springAnim.addEndListener((a, b, c, d) -> mIsCurrentlyAnimating = false);
                springAnim.start();
            }
        });

        anim.buildAnim().start();
    }
}
