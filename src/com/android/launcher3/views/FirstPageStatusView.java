/*
 * Copyright (C) 2026 The Android Open Source Project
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

package com.android.launcher3.views;

import static com.android.launcher3.LauncherState.NORMAL;

import android.appwidget.AppWidgetHostView;
import android.content.Context;
import android.graphics.Rect;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.Nullable;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.PagerSnapHelper;
import androidx.recyclerview.widget.RecyclerView;

import com.android.launcher3.AbstractFloatingView;
import com.android.launcher3.CheckLongPressHelper;
import com.android.launcher3.Launcher;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.R;
import com.android.launcher3.Utilities;
import com.android.launcher3.logging.StatsLogManager.LauncherEvent;
import com.android.launcher3.pageindicators.PageIndicatorDots;
import com.android.launcher3.popup.PopupCategory;
import com.android.launcher3.popup.PopupContainer;
import com.android.launcher3.popup.PopupData;
import com.android.launcher3.popup.WorkspaceLongPressOptions;
import com.android.launcher3.util.ApiWrapper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import kotlin.Unit;

/**
 * Container for swipeable first-page status content.
 */
public class FirstPageStatusView extends FrameLayout
        implements FirstPageCardView.HostListener {

    private final ArrayList<View> mPages = new ArrayList<>();
    private final PagerAdapter mAdapter = new PagerAdapter();
    private final FirstPageCompactStatusView mCompactStatusView;
    private final FirstPageMediaStatusView mMediaStatusView;
    @Nullable
    private final ApiWrapper.MediaDataProvider mMediaDataProvider;
    /** Null in the preview, which shows no cards. */
    @Nullable
    private final ApiWrapper.CardDataProvider mCardDataProvider;
    /** Null in the preview. */
    @Nullable
    private final Launcher mLauncher;
    private final CheckLongPressHelper mLongPressHelper;

    /** The cards by id, in page order. */
    private LinkedHashMap<String, FirstPageCardView> mCardViews = new LinkedHashMap<>();
    @Nullable
    private String mShownCardId;
    private boolean mIsVisible;
    private boolean mRebuildPending;

    private RecyclerView mPager;
    private LinearLayoutManager mLayoutManager;
    private PageIndicatorDots mPageIndicator;
    private PagerSnapHelper mSnapHelper;
    private int mCurrentPage;
    private final int mTouchSlop;
    private float mDownX;
    private float mDownY;
    private boolean mGestureSettled;
    private boolean mPassTouchToParent;
    private boolean mForwardingToPager;
    private boolean mLongPressHandled;

    public FirstPageStatusView(Context context) {
        this(context, null);
    }

    public FirstPageStatusView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public FirstPageStatusView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        LayoutInflater.from(context).inflate(R.layout.first_page_status_view, this, true);
        mCompactStatusView = new FirstPageCompactStatusView(context);
        mMediaStatusView = new FirstPageMediaStatusView(context);
        mMediaDataProvider = ApiWrapper.INSTANCE.get(context).createMediaDataProvider();
        ActivityContext activityContext = ActivityContext.lookupContextNoThrow(context);
        mLauncher = activityContext instanceof Launcher launcher ? launcher : null;
        mCardDataProvider = mLauncher != null
                ? ApiWrapper.INSTANCE.get(context).createCardDataProvider() : null;
        mLongPressHelper = new CheckLongPressHelper(this, v -> onLongPress());
        bindViews();
        // Touches go through mLongPressHelper. These are for accessibility services.
        OnLongClickListener showOptions =
                v -> showOptions(v, v.getWidth() / 2f, v.getHeight() / 2f);
        mCompactStatusView.findViewById(R.id.first_page_status_date_container)
                .setOnLongClickListener(showOptions);
        mCompactStatusView.findViewById(R.id.first_page_status_weather_container)
                .setOnLongClickListener(showOptions);
        mMediaStatusView.setOnLongClickListener(showOptions);
        rebuildPages();
    }

    private void bindViews() {
        mPager = findViewById(R.id.first_page_status_pager);
        mPageIndicator = findViewById(R.id.first_page_status_page_indicator);
        mLayoutManager = new LinearLayoutManager(getContext(), RecyclerView.HORIZONTAL, false);
        mPager.setLayoutManager(mLayoutManager);
        mPager.setAdapter(mAdapter);
        mPager.setItemAnimator(null);
        mPager.setOverScrollMode(OVER_SCROLL_NEVER);
        mPager.setNestedScrollingEnabled(false);

        mSnapHelper = new PagerSnapHelper();
        mSnapHelper.attachToRecyclerView(mPager);
        mPager.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                int totalScroll = recyclerView.computeHorizontalScrollRange()
                        - recyclerView.computeHorizontalScrollExtent();
                if (totalScroll > 0) {
                    mPageIndicator.setScroll(
                            recyclerView.computeHorizontalScrollOffset(), totalScroll);
                }
            }

            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    updateCurrentPage(findSnappedPage());
                    if (mRebuildPending) {
                        mPager.post(FirstPageStatusView.this::rebuildPages);
                    }
                }
            }
        });
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            mLongPressHandled = false;
            mDownX = ev.getX();
            mDownY = ev.getY();
        }
        if (mLongPressHandled) {
            return true;
        }
        mLongPressHelper.onTouchEvent(ev);
        if (mLongPressHandled) {
            // A right click opens the menu at once.
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN
                || (action == MotionEvent.ACTION_MOVE
                && Math.hypot(ev.getX() - mDownX, ev.getY() - mDownY) > mTouchSlop)) {
            mLongPressHelper.cancelLongPress();
        }
        boolean handled = super.dispatchTouchEvent(ev);
        if (action == MotionEvent.ACTION_DOWN && !handled) {
            // The rest of the gesture goes to WorkspaceTouchListener.
            mLongPressHelper.cancelLongPress();
        }
        return handled;
    }

    private boolean onLongPress() {
        if (!showOptions(this, mDownX, mDownY)) {
            return false;
        }
        mLongPressHandled = true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS,
                HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
        getParent().requestDisallowInterceptTouchEvent(true);
        // Keep the pressed page from also handling the end of this gesture as a tap.
        long now = SystemClock.uptimeMillis();
        MotionEvent cancel = MotionEvent.obtain(
                now, now, MotionEvent.ACTION_CANCEL, mDownX, mDownY, 0 /* metaState */);
        super.dispatchTouchEvent(cancel);
        cancel.recycle();
        return true;
    }

    /**
     * Opens the At a Glance menu.
     *
     * @param x horizontal position of the menu in {@code anchor}
     * @param y vertical position of the menu in {@code anchor}
     * @return whether the menu was opened
     */
    private boolean showOptions(View anchor, float x, float y) {
        if (mLauncher == null || !mLauncher.isInState(NORMAL)
                || AbstractFloatingView.getTopOpenView(mLauncher) != null) {
            return false;
        }
        float[] position = {x, y};
        mLauncher.getDragLayer().getDescendantCoordRelativeToSelf(anchor, position);
        return showOptionsAt(position[0], position[1]);
    }

    /**
     * Opens the At a Glance menu if the given position, in drag layer coordinates, is on this view.
     */
    private boolean showOptionsAt(float x, float y) {
        if (mLauncher == null) {
            return false;
        }
        Rect bounds = new Rect();
        mLauncher.getDragLayer().getDescendantRectRelativeToSelf(this, bounds);
        if (!bounds.contains((int) x, (int) y)) {
            return false;
        }
        List<PopupData> options = new ArrayList<>();
        if (Utilities.isWorkspaceEditAllowed(mLauncher)) {
            options.add(createRemoveOption());
        }
        WorkspaceLongPressOptions.getAll(mLauncher).stream()
                .filter(option -> option.getLabelResId() == R.string.settings_button_text)
                .map(FirstPageStatusView::closeMenuOnClick)
                .forEach(options::add);
        Rect target = new Rect((int) x, (int) y, (int) x, (int) y);
        target.inset(-20, -20);
        return PopupContainer.Companion.showForMenuItems(mLauncher, this, options, target) != null;
    }

    /** Turns At a Glance off, as its switch in the home settings does. */
    private static PopupData createRemoveOption() {
        return new PopupData(R.drawable.ic_remove_no_shadow, R.string.remove_system_shortcut_label,
                PopupCategory.SYSTEM_SHORTCUT_FIXED, LauncherEvent.IGNORE,
                (activityContext, itemInfo, view) -> {
            AbstractFloatingView.closeAllOpenViews(activityContext);
            LauncherPrefs.get(view.getContext()).put(LauncherPrefs.SHOW_AT_A_GLANCE, false);
            return Unit.INSTANCE;
        });
    }

    /** The workspace options leave closing to the menu they were made for. */
    private static PopupData closeMenuOnClick(PopupData option) {
        return new PopupData(option.getIconResId(), option.getLabelResId(), option.getCategory(),
                option.getEventId(), (activityContext, itemInfo, view) -> {
            AbstractFloatingView.closeAllOpenViews(activityContext);
            option.getPopupAction().invoke(activityContext, itemInfo, view);
            return Unit.INSTANCE;
        });
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (mPages.size() <= 1) {
            return false;
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mDownX = ev.getX();
                mDownY = ev.getY();
                mGestureSettled = false;
                mPassTouchToParent = false;
                mForwardingToPager = false;
                // Claim the gesture before Workspace, which otherwise wins the touch-slop race
                // and turns this swipe into a home-screen or Google Now page change.
                requestDisallowInterceptTouchEvent(true);
                break;
            case MotionEvent.ACTION_MOVE:
                if (!mGestureSettled) {
                    settleGesture(ev);
                }
                if (mPassTouchToParent) {
                    if (mForwardingToPager) {
                        forwardCancelToPager(ev);
                        mForwardingToPager = false;
                    }
                    requestDisallowInterceptTouchEvent(false);
                    return true;
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mPassTouchToParent = false;
                mForwardingToPager = false;
                break;
            default:
                break;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (mPages.size() <= 1) {
            return super.onTouchEvent(ev);
        }
        // Empty parts of the cell never hit the pager, so this view keeps the gesture. Settle it
        // here as well: once a child misses ACTION_DOWN, later moves skip onInterceptTouchEvent.
        if (ev.getActionMasked() == MotionEvent.ACTION_MOVE && !mGestureSettled) {
            settleGesture(ev);
        }
        if (mPassTouchToParent) {
            if (mForwardingToPager) {
                forwardCancelToPager(ev);
                mForwardingToPager = false;
            }
            requestDisallowInterceptTouchEvent(false);
            return true;
        }
        // Touches that miss the text still belong to this row. Send them to the pager so the
        // whole cell, not only the date and weather, changes pages.
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            mForwardingToPager = false;
        } else {
            mForwardingToPager = true;
        }
        return forwardToPager(ev);
    }

    private void settleGesture(MotionEvent ev) {
        float dx = ev.getX() - mDownX;
        float dy = ev.getY() - mDownY;
        if (Math.hypot(dx, dy) < mTouchSlop) {
            return;
        }
        mGestureSettled = true;
        boolean horizontal = Math.abs(dx) > Math.abs(dy);
        mPassTouchToParent = !horizontal || !pagerCanScroll(dx);
    }

    private boolean pagerCanScroll(float dx) {
        boolean towardEnd = dx < 0;
        if (mPager.canScrollHorizontally(towardEnd ? 1 : -1)) {
            return true;
        }
        boolean towardNext = towardEnd != (getLayoutDirection() == LAYOUT_DIRECTION_RTL);
        return towardNext ? mCurrentPage < mPages.size() - 1 : mCurrentPage > 0;
    }

    private boolean forwardToPager(MotionEvent ev) {
        if (mPager.getWidth() <= 0 || mPager.getHeight() <= 0) {
            return false;
        }
        int[] parentLocation = new int[2];
        int[] pagerLocation = new int[2];
        getLocationInWindow(parentLocation);
        mPager.getLocationInWindow(pagerLocation);
        float localX = ev.getX() + parentLocation[0] - pagerLocation[0];
        float localY = ev.getY() + parentLocation[1] - pagerLocation[1];
        localX = Math.max(0f, Math.min(localX, mPager.getWidth() - 1));
        localY = Math.max(0f, Math.min(localY, mPager.getHeight() - 1));
        MotionEvent forwarded = MotionEvent.obtain(ev);
        forwarded.setLocation(localX, localY);
        boolean handled = mPager.dispatchTouchEvent(forwarded);
        forwarded.recycle();
        return handled;
    }

    private void forwardCancelToPager(MotionEvent ev) {
        MotionEvent cancel = MotionEvent.obtain(ev);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        forwardToPager(cancel);
        cancel.recycle();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mMediaDataProvider != null) {
            mMediaDataProvider.setCallback(this::onMediaInfoUpdated);
            mMediaDataProvider.start();
        }
        if (mCardDataProvider != null) {
            mCardDataProvider.setCallback(this::onCardsUpdated);
            mCardDataProvider.start();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (mMediaDataProvider != null) {
            mMediaDataProvider.setCallback(null);
            mMediaDataProvider.stop();
        }
        if (mCardDataProvider != null) {
            mCardDataProvider.setCallback(null);
            mCardDataProvider.stop();
        }
        mLongPressHelper.cancelLongPress();
    }

    @Override
    public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        if (mIsVisible == isVisible || mCardDataProvider == null || mLauncher == null) {
            return;
        }
        mIsVisible = isVisible;
        if (isVisible) {
            mCardDataProvider.onSurfaceVisibilityChanged(true);
            updateShownCard();
        } else {
            updateShownCard();
            mCardDataProvider.onSurfaceVisibilityChanged(false);
        }
    }

    /** Reports which card is on screen. */
    private void updateShownCard() {
        View page = mIsVisible && mCurrentPage < mPages.size() ? mPages.get(mCurrentPage) : null;
        String cardId = page instanceof FirstPageCardView cardView
                ? cardView.getCard().getId() : null;
        if (mCardDataProvider == null || Objects.equals(cardId, mShownCardId)) {
            return;
        }
        if (mShownCardId != null) {
            mCardDataProvider.onCardHidden(mShownCardId);
        }
        mShownCardId = cardId;
        if (cardId != null) {
            mCardDataProvider.onCardShown(cardId);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != oldw || h != oldh) {
            updatePagerHeight();
        }
    }

    private void setPages(List<View> pages) {
        // Stay on the same page when others come or go before it.
        int previousPage = mCurrentPage < mPages.size()
                ? pages.indexOf(mPages.get(mCurrentPage)) : -1;
        if (previousPage < 0) {
            previousPage = Math.min(mCurrentPage, Math.max(0, pages.size() - 1));
        }
        mPages.clear();
        mPages.addAll(pages);
        mAdapter.notifyDataSetChanged();
        updatePagerUi();
        updatePagerHeight();
        if (!mPages.isEmpty()) {
            mPager.scrollToPosition(previousPage);
            updateCurrentPage(previousPage);
            mPageIndicator.stopAllAnimations();
        }
    }

    private void updatePagerUi() {
        int pageCount = mPages.size();
        mPageIndicator.setMarkersCount(pageCount);
        mPageIndicator.setVisibility(pageCount > 1 ? VISIBLE : GONE);
        mPager.setHorizontalScrollBarEnabled(pageCount > 1);
    }

    private int findSnappedPage() {
        View snapView = mSnapHelper.findSnapView(mLayoutManager);
        if (snapView == null) {
            return mCurrentPage;
        }
        int position = mLayoutManager.getPosition(snapView);
        return position == RecyclerView.NO_POSITION ? mCurrentPage : position;
    }

    private void updateCurrentPage(int page) {
        int clampedPage = Math.max(0, Math.min(page, Math.max(0, mPages.size() - 1)));
        mCurrentPage = clampedPage;
        mPageIndicator.setActiveMarker(clampedPage);
        updateShownCard();
    }

    private void onMediaInfoUpdated(@Nullable ApiWrapper.MediaInfo mediaInfo) {
        boolean hadMedia = mMediaStatusView.hasMedia();
        mMediaStatusView.setMediaInfo(mediaInfo);
        updateCompactLayout();
        updatePagerHeight();
        if (hadMedia != mMediaStatusView.hasMedia()) {
            rebuildPages();
        }
    }

    private void onCardsUpdated(List<ApiWrapper.CardInfo> cards) {
        LinkedHashMap<String, FirstPageCardView> cardViews = new LinkedHashMap<>();
        Set<Object> shownContents = new HashSet<>();
        for (ApiWrapper.CardInfo card : cards) {
            FirstPageCardView cardView = mCardViews.get(card.getId());
            if (cardView == null) {
                cardView = createCardView();
            }
            cardView.bind(card);
            // A provider can send one event several times. The text of a layout that came with a
            // card is only known once it is applied.
            CharSequence content = cardView.getContentDescription();
            if (!TextUtils.isEmpty(content)
                    && !shownContents.add(Arrays.asList(card.getUser(), content.toString()))) {
                continue;
            }
            cardViews.put(card.getId(), cardView);
        }
        mCardViews = cardViews;
        updateCompactLayout();
        rebuildPages();
    }

    private FirstPageCardView createCardView() {
        FirstPageCardView cardView = new FirstPageCardView(getContext(), this);
        cardView.setOnClickListener(v -> {
            // Cards cannot take part in a split screen.
            if (mLauncher != null && mLauncher.handleIncorrectSplitTargetSelection()) return;
            if (mLauncher != null && mCardDataProvider != null && !cardView.performHostedTap()) {
                mCardDataProvider.onCardTapped(cardView.getCard().getId());
                cardView.open(mLauncher);
            }
        });
        cardView.setOnLongClickListener(
                v -> showOptions(v, v.getWidth() / 2f, v.getHeight() / 2f));
        return cardView;
    }

    @Override
    public void onHostViewCreated(@NonNull FirstPageCardView cardView,
            @NonNull AppWidgetHostView hostView) {
        if (mLauncher != null && mCardDataProvider != null) {
            mCardDataProvider.setTapHandler(hostView, mLauncher, cardView,
                    () -> mCardDataProvider.onCardTapped(cardView.getCard().getId()));
        }
    }

    @Override
    public void onHostViewFailed() {
        mPager.post(() -> {
            updateCompactLayout();
            rebuildPages();
        });
    }

    private void updateCompactLayout() {
        mCompactStatusView.setForceTwoLineLayout(mMediaStatusView.hasMedia()
                || mCardViews.values().stream().anyMatch(FirstPageCardView::canShow));
    }

    private void rebuildPages() {
        // Do not move the pages under the finger.
        mRebuildPending = mPager.getScrollState() != RecyclerView.SCROLL_STATE_IDLE;
        if (mRebuildPending) {
            return;
        }
        ArrayList<View> pages = new ArrayList<>();
        pages.add(mCompactStatusView);
        if (mMediaStatusView.hasMedia()) {
            pages.add(mMediaStatusView);
        }
        mCardViews.values().stream().filter(FirstPageCardView::canShow).forEach(pages::add);
        if (pages.equals(mPages)) {
            updatePagerHeight();
            return;
        }
        setPages(pages);
    }

    private void updatePagerHeight() {
        mPager.post(() -> {
            int availableWidth = mPager.getWidth();
            if (availableWidth <= 0) {
                return;
            }
            int widthSpec = View.MeasureSpec.makeMeasureSpec(
                    availableWidth, View.MeasureSpec.EXACTLY);
            int heightSpec = View.MeasureSpec.makeMeasureSpec(
                    0, View.MeasureSpec.UNSPECIFIED);
            int maxHeight = 0;
            int maxHostedHeight = 0;
            for (View page : mPages) {
                page.measure(widthSpec, heightSpec);
                if (page instanceof FirstPageCardView cardView && cardView.isHosted()) {
                    maxHostedHeight = Math.max(maxHostedHeight, page.getMeasuredHeight());
                } else {
                    maxHeight = Math.max(maxHeight, page.getMeasuredHeight());
                }
            }
            // The layouts of card providers can have any height, so keep them inside this view.
            maxHeight = Math.max(maxHeight, Math.min(maxHostedHeight, getMaxPagerHeight()));
            ViewGroup.LayoutParams layoutParams = mPager.getLayoutParams();
            if (layoutParams.height != maxHeight && maxHeight > 0) {
                layoutParams.height = maxHeight;
                mPager.setLayoutParams(layoutParams);
            }
        });
    }

    /** Returns the height that is left for the pages above the page indicator. */
    private int getMaxPagerHeight() {
        int height = getHeight() - getPaddingTop() - getPaddingBottom();
        if (mPageIndicator.getVisibility() == VISIBLE) {
            int unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            mPageIndicator.measure(unspecified, unspecified);
            MarginLayoutParams indicatorParams =
                    (MarginLayoutParams) mPageIndicator.getLayoutParams();
            height -= mPageIndicator.getMeasuredHeight() + indicatorParams.topMargin;
        }
        return height;
    }

    private final class PagerAdapter extends RecyclerView.Adapter<PageViewHolder> {

        @NonNull
        @Override
        public PageViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            FrameLayout container = new FrameLayout(parent.getContext());
            container.setLayoutParams(new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            return new PageViewHolder(container);
        }

        @Override
        public void onBindViewHolder(@NonNull PageViewHolder holder, int position) {
            View page = mPages.get(position);
            if (page.getParent() instanceof ViewGroup) {
                ((ViewGroup) page.getParent()).removeView(page);
            }
            holder.container.removeAllViews();
            holder.container.addView(page);
        }

        @Override
        public int getItemCount() {
            return mPages.size();
        }
    }

    private static final class PageViewHolder extends RecyclerView.ViewHolder {

        private final FrameLayout container;

        private PageViewHolder(@NonNull FrameLayout container) {
            super(container);
            this.container = container;
        }
    }
}
