/*
 * SPDX-FileCopyrightText: VoltageOS
 * SPDX-FileCopyrightText: DerpFest AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.allapps;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.util.Size;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.android.launcher3.BubbleTextView;
import com.android.launcher3.DeviceProfile;
import com.android.launcher3.LauncherPrefs;
import com.android.launcher3.PagedView;
import com.android.launcher3.R;
import com.android.launcher3.Utilities;
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem;
import com.android.launcher3.deviceprofile.AllAppsProfile;
import com.android.launcher3.deviceprofile.GridSizeRange;
import com.android.launcher3.pageindicators.PageIndicatorDots;
import com.android.launcher3.testing.shared.ResourceUtils;
import com.android.launcher3.touch.CustomActionsListener;
import com.android.launcher3.views.ActivityContext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Horizontally paged, fullscreen All Apps grid (One UI style). Every page is a non-scrolling
 * {@link AllAppsRecyclerView} holding {@code rows x columns} folders and apps.
 */
public class OneUiPagedAllAppsView extends PagedView<PageIndicatorDots> {

    /** Notified when the visible page changes. */
    public interface OnActivePageChangedListener {
        void onActivePageChanged(@Nullable AllAppsRecyclerView recyclerView, int page);
    }

    /**
     * Notified when page recycler views are replaced, so the owner can keep icon-update
     * registrations (AllAppsStore icon containers) in sync.
     */
    public interface OnRecyclerViewsChangedListener {
        void onRecyclerViewsChanged(@NonNull List<AllAppsRecyclerView> removed,
                @NonNull List<AllAppsRecyclerView> added);
    }

    private static final int RECYCLED_VIEW_POOL_SIZE = 64;

    // The room of a page at the last layout, for the settings.
    private static Size sLastScreen;
    private static int sLastPageHeight;

    private final ActivityContext mActivityContext;
    private final LayoutInflater mLayoutInflater;
    private final ArrayList<AdapterItem> mItems = new ArrayList<>();
    private final ArrayList<AllAppsRecyclerView> mPageRecyclerViews = new ArrayList<>();
    private final Rect mPagePadding = new Rect();

    private final RecyclerView.RecycledViewPool mSharedPool = new RecyclerView.RecycledViewPool();

    @Nullable private OnActivePageChangedListener mOnActivePageChangedListener;
    @Nullable private OnRecyclerViewsChangedListener mOnRecyclerViewsChangedListener;
    private int mLastItemsPerPage = -1;
    private int mLastSpanCount = -1;
    private int mLastCellHeight = -1;
    private boolean mItemsDirty = true;

    private boolean mLayersEnabled = false;

    private final Runnable mRebuildRunnable = () -> rebuildPages(true);

    public OneUiPagedAllAppsView(Context context) {
        this(context, null);
    }

    public OneUiPagedAllAppsView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public OneUiPagedAllAppsView(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        mActivityContext = ActivityContext.lookupContext(context);
        mLayoutInflater = LayoutInflater.from(context);
        setClipToPadding(false);
        setClipChildren(false);
        setPageSpacing(0);
        setMotionEventSplittingEnabled(false);

        mSharedPool.setMaxRecycledViews(
                BaseAllAppsAdapter.VIEW_TYPE_ICON, RECYCLED_VIEW_POOL_SIZE);
    }

    public void setPageIndicator(@Nullable PageIndicatorDots pageIndicator) {
        mPageIndicator = pageIndicator;
        if (mPageIndicator != null) {
            mPageIndicator.setMarkersCount(Math.max(1, getChildCount()));
            mPageIndicator.setActiveMarker(getNextPage());
        }
    }

    public void setOnActivePageChangedListener(@Nullable OnActivePageChangedListener listener) {
        mOnActivePageChangedListener = listener;
    }

    public void setOnRecyclerViewsChangedListener(
            @Nullable OnRecyclerViewsChangedListener listener) {
        mOnRecyclerViewsChangedListener = listener;
    }

    /**
     * Replaces the folders and apps by those of the app list. Pages are rebuilt (keeping the
     * current page when possible) once the view has a size.
     */
    public void setItems(@NonNull List<AdapterItem> listItems) {
        List<AdapterItem> items = getShownItems(listItems);
        boolean canKeepPages =
                !mItemsDirty && !mPageRecyclerViews.isEmpty() && areSameItems(mItems, items);
        mItems.clear();
        mItems.addAll(items);
        if (canKeepPages) {
            // Same items in same order: only rebind so icon/label/badge changes are picked up.
            List<List<AdapterItem>> pages = cutIntoPages(mItems, mLastItemsPerPage);
            for (int i = 0; i < mPageRecyclerViews.size(); i++) {
                if (mPageRecyclerViews.get(i).getAdapter() instanceof PageAdapter adapter) {
                    adapter.updateItems(pages.get(i));
                }
            }
            // Grid shape (columns/rows) may still have changed, e.g. after a profile change.
            if (getMeasuredWidth() > 0 && getMeasuredHeight() > 0) {
                rebuildPages(true);
            }
            return;
        }
        mItemsDirty = true;

        removeCallbacks(mRebuildRunnable);
        if (getMeasuredWidth() > 0 && getMeasuredHeight() > 0) {
            rebuildPages(true);
        } else {
            post(mRebuildRunnable);
        }
    }

    /** Makes the next {@link #setItems} build new pages, for icons of another size. */
    public void invalidatePages() {
        mItemsDirty = true;
    }

    /**
     * Folders and regular (personal + work) apps in list order. Private space apps are left out:
     * they stay reachable through search ("Private space"), which keeps the locked/unlocked flow
     * intact.
     */
    @VisibleForTesting
    static List<AdapterItem> getShownItems(List<AdapterItem> listItems) {
        List<AdapterItem> items = new ArrayList<>();
        for (AdapterItem item : listItems) {
            if ((item.viewType == BaseAllAppsAdapter.VIEW_TYPE_ICON && item.itemInfo != null)
                    || (item.viewType == BaseAllAppsAdapter.VIEW_TYPE_FOLDER
                            && item.folderInfo != null)) {
                items.add(item);
            }
        }
        return items;
    }

    /** Cuts {@code items} into full pages and a last one with the rest. There is always one. */
    @VisibleForTesting
    static List<List<AdapterItem>> cutIntoPages(List<AdapterItem> items, int itemsPerPage) {
        List<List<AdapterItem>> pages = new ArrayList<>();
        int start = 0;
        do {
            int end = Math.min(start + itemsPerPage, items.size());
            pages.add(new ArrayList<>(items.subList(start, end)));
            start = end;
        } while (start < items.size());
        return pages;
    }

    @VisibleForTesting
    static boolean areSameItems(List<AdapterItem> items, List<AdapterItem> others) {
        if (items.size() != others.size()) {
            return false;
        }
        for (int i = 0; i < items.size(); i++) {
            if (!items.get(i).isSameAs(others.get(i))) {
                return false;
            }
        }
        return true;
    }

    public void setPagePadding(@NonNull Rect padding) {
        if (mPagePadding.equals(padding)) {
            return;
        }
        boolean verticalChanged = mPagePadding.top != padding.top
                || mPagePadding.bottom != padding.bottom;
        mPagePadding.set(padding);
        applyPaddingToPages();
        if (verticalChanged && !mPageRecyclerViews.isEmpty()) {
            // Cell height depends on the available vertical space.
            removeCallbacks(mRebuildRunnable);
            post(mRebuildRunnable);
        }
    }

    @Nullable
    public AllAppsRecyclerView getCurrentRecyclerView() {
        int page = getNextPage();
        return page >= 0 && page < mPageRecyclerViews.size() ? mPageRecyclerViews.get(page) : null;
    }

    @NonNull
    public List<AllAppsRecyclerView> getRecyclerViews() {
        return Collections.unmodifiableList(mPageRecyclerViews);
    }

    /** Jumps back to the first page without animation. */
    public void resetToFirstPage() {
        if (getChildCount() > 0 && getNextPage() != 0) {
            setCurrentPage(0);
            if (mPageIndicator != null) {
                mPageIndicator.setActiveMarker(0);
            }
            dispatchActivePageChanged();
        }
    }

    @Override
    protected void notifyPageSwitchListener(int prevPage) {
        super.notifyPageSwitchListener(prevPage);
        dispatchActivePageChanged();
    }

    @Override
    protected void onPageBeginTransition() {
        super.onPageBeginTransition();
        enableHardwareLayers();
    }

    @Override
    protected void onPageEndTransition() {
        super.onPageEndTransition();
        disableHardwareLayers();
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        boolean intercepted = super.onInterceptTouchEvent(ev);
        if (intercepted) {
            enableHardwareLayers();
        }
        return intercepted;
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        boolean handled = super.onTouchEvent(ev);
        if (ev.getActionMasked() == MotionEvent.ACTION_MOVE) {
            enableHardwareLayers();
        }
        return handled;
    }

    private void enableHardwareLayers() {
        if (mLayersEnabled) {
            return;
        }
        int count = getChildCount();
        for (int i = 0; i < count; i++) {
            View child = getChildAt(i);
            if (child.getLayerType() != LAYER_TYPE_HARDWARE) {
                child.setLayerType(LAYER_TYPE_HARDWARE, null);
            }
        }
        mLayersEnabled = true;
    }

    private void disableHardwareLayers() {
        if (!mLayersEnabled) {
            return;
        }
        int count = getChildCount();
        for (int i = 0; i < count; i++) {
            View child = getChildAt(i);
            if (child.getLayerType() != LAYER_TYPE_NONE) {
                child.setLayerType(LAYER_TYPE_NONE, null);
            }
        }
        mLayersEnabled = false;
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        boolean isLargeScreen =
                mActivityContext.getDeviceProfile().getDeviceProperties().isLargeScreen();
        if (isLargeScreen && (mPagePadding.left > 0 || mPagePadding.right > 0)) {
            // Keep neighbouring pages from bleeding into the side margins on tablets.
            int saveCount = canvas.save();
            canvas.clipRect(
                    getScrollX() + mPagePadding.left,
                    getScrollY(),
                    getScrollX() + getWidth() - mPagePadding.right,
                    getScrollY() + getHeight());
            super.dispatchDraw(canvas);
            canvas.restoreToCount(saveCount);
        } else {
            super.dispatchDraw(canvas);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != oldw || h != oldh) {
            removeCallbacks(mRebuildRunnable);
            post(mRebuildRunnable);
        }
    }

    @Override
    protected boolean canScroll(float absVScroll, float absHScroll) {
        // Only claim clearly horizontal drags; vertical ones close the drawer.
        return absHScroll > absVScroll && super.canScroll(absVScroll, absHScroll);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(mRebuildRunnable);
    }

    private void rebuildPages(boolean preservePage) {
        int itemsPerPage = getItemsPerPage();
        if (itemsPerPage <= 0) {
            return;
        }
        int spanCount = getColumns();
        int adjustedCellHeight = getAdjustedCellHeight();

        if (!mItemsDirty
                && itemsPerPage == mLastItemsPerPage
                && spanCount == mLastSpanCount
                && adjustedCellHeight == mLastCellHeight
                && !mPageRecyclerViews.isEmpty()) {
            applyPaddingToPages();
            return;
        }
        mItemsDirty = false;
        mLastItemsPerPage = itemsPerPage;
        mLastSpanCount = spanCount;
        mLastCellHeight = adjustedCellHeight;

        int pageToRestore = preservePage ? Math.max(0, getNextPage()) : 0;
        boolean hadFocus = hasFocus();

        disableHardwareLayers();

        List<AllAppsRecyclerView> removed = new ArrayList<>(mPageRecyclerViews);
        removeAllViews();
        mPageRecyclerViews.clear();

        for (List<AdapterItem> pageItems : cutIntoPages(mItems, itemsPerPage)) {
            AllAppsRecyclerView recyclerView = createPageRecyclerView(spanCount, itemsPerPage,
                    adjustedCellHeight, pageItems);
            mPageRecyclerViews.add(recyclerView);
            addView(recyclerView);
        }

        applyPaddingToPages();
        setCurrentPage(Math.min(pageToRestore, Math.max(0, getChildCount() - 1)));
        if (mPageIndicator != null) {
            mPageIndicator.setMarkersCount(getChildCount());
            mPageIndicator.setActiveMarker(getNextPage());
        }
        if (mOnRecyclerViewsChangedListener != null) {
            mOnRecyclerViewsChangedListener.onRecyclerViewsChanged(removed,
                    Collections.unmodifiableList(mPageRecyclerViews));
        }
        dispatchActivePageChanged();
        AllAppsRecyclerView currentPage = getCurrentRecyclerView();
        if (hadFocus && currentPage != null) {
            // The page passes the focus on to its first cell once it is laid out.
            currentPage.requestFocus();
        }
    }

    private AllAppsRecyclerView createPageRecyclerView(int spanCount, int itemsPerPage,
            int cellHeight, List<AdapterItem> pageItems) {
        AllAppsRecyclerView recyclerView = new AllAppsRecyclerView(getContext()) {
            @Override
            public void scrollToTop() {
                // Pages never scroll; avoid touching the (unbound) fast scroller.
                RecyclerView.LayoutManager layoutManager = getLayoutManager();
                if (layoutManager instanceof GridLayoutManager glm) {
                    glm.scrollToPositionWithOffset(0, 0);
                }
            }

            @Override
            public boolean shouldContainerScroll(MotionEvent ev, View eventSource) {
                // Pages can't scroll vertically, so vertical drags always belong to the container.
                return true;
            }

            @Override
            public boolean supportsFastScrolling() {
                return false;
            }
        };
        recyclerView.setId(View.generateViewId());
        recyclerView.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT));
        recyclerView.setClipToPadding(true);
        recyclerView.setOverScrollMode(OVER_SCROLL_NEVER);
        recyclerView.setVerticalScrollBarEnabled(false);
        recyclerView.setHorizontalScrollBarEnabled(false);
        recyclerView.setHasFixedSize(true);
        recyclerView.setItemAnimator(null);
        recyclerView.setNestedScrollingEnabled(false);
        recyclerView.setItemViewCacheSize(itemsPerPage);
        recyclerView.setRecycledViewPool(mSharedPool);

        GridLayoutManager lm = new GridLayoutManager(getContext(), spanCount) {
            @Override
            public boolean canScrollVertically() {
                return false;
            }

            @Override
            public boolean canScrollHorizontally() {
                return false;
            }

            @Override
            public boolean supportsPredictiveItemAnimations() {
                return false;
            }
        };
        lm.setItemPrefetchEnabled(false);
        recyclerView.setLayoutManager(lm);
        recyclerView.setAdapter(new PageAdapter(pageItems, cellHeight));
        return recyclerView;
    }

    private void applyPaddingToPages() {
        for (AllAppsRecyclerView recyclerView : mPageRecyclerViews) {
            if (recyclerView.getPaddingLeft() != mPagePadding.left
                    || recyclerView.getPaddingTop() != mPagePadding.top
                    || recyclerView.getPaddingRight() != mPagePadding.right
                    || recyclerView.getPaddingBottom() != mPagePadding.bottom) {
                recyclerView.setPadding(mPagePadding.left, mPagePadding.top,
                        mPagePadding.right, mPagePadding.bottom);
            }
        }
    }

    private void dispatchActivePageChanged() {
        if (mPageIndicator != null) {
            mPageIndicator.setActiveMarker(getNextPage());
        }
        if (mOnActivePageChangedListener != null) {
            mOnActivePageChangedListener.onActivePageChanged(getCurrentRecyclerView(),
                    getNextPage());
        }
    }

    private int getColumns() {
        return Math.max(1,
                mActivityContext.getDeviceProfile().getAllAppsProfile()
                        .getNumShownAllAppsColumns());
    }

    private int getRowsPerPage() {
        DeviceProfile grid = mActivityContext.getDeviceProfile();
        int available = getMeasuredHeight() - mPagePadding.top - mPagePadding.bottom;
        if (available > 0) {
            sLastScreen = getScreen(grid);
            sLastPageHeight = available;
        }
        return getRowsPerPage(grid, available, getResources());
    }

    /**
     * Returns the rows a page has on the current screen, or 0 if the drawer has not been laid out
     * on it yet.
     */
    public static int getShownRows(DeviceProfile grid, Resources res) {
        return getScreen(grid).equals(sLastScreen)
                ? getRowsPerPage(grid, sLastPageHeight, res) : 0;
    }

    private static Size getScreen(DeviceProfile grid) {
        return new Size(grid.getDeviceProperties().getWidthPx(),
                grid.getDeviceProperties().getHeightPx());
    }

    private static int getRowsPerPage(DeviceProfile grid, int available, Resources res) {
        boolean isChosen = grid.inv.numDrawerRows != 0;
        int rows = Math.max(1, isChosen ? grid.inv.numDrawerRows : grid.inv.baseNumRows);
        // Never squeeze cells below the regular all apps cell height (e.g. landscape), or chosen
        // rows below the icon and its label.
        int minCell = isChosen ? getCellContentHeight(grid, res)
                : grid.getAllAppsProfile().getCellHeightPx();
        if (available > 0 && minCell > 0) {
            rows = Math.max(1, Math.min(rows, available / minCell));
        }
        return rows;
    }

    private static int getCellContentHeight(DeviceProfile grid, Resources res) {
        AllAppsProfile profile = grid.getAllAppsProfile();
        int lines = grid.inv.enableTwoLinesInAllApps ? 2 : 1;
        return profile.getIconSizePx() + profile.getIconDrawablePaddingPx()
                + lines * Utilities.calculateTextHeight(profile.getIconTextSizePx())
                + ResourceUtils.pxFromDp(
                        GridSizeRange.LABEL_PADDING_DP, res.getDisplayMetrics());
    }

    private int getAdjustedCellHeight() {
        int baseCellHeight = Math.max(1,
                mActivityContext.getDeviceProfile().getAllAppsProfile().getCellHeightPx());
        int height = getMeasuredHeight();
        if (height <= 0) {
            return baseCellHeight;
        }
        int availableHeight = Math.max(0, height - mPagePadding.top - mPagePadding.bottom);
        return Math.max(1, availableHeight / getRowsPerPage());
    }

    private int getItemsPerPage() {
        if (getMeasuredWidth() <= 0 || getMeasuredHeight() <= 0) {
            return 0;
        }
        return getRowsPerPage() * getColumns();
    }

    private class PageAdapter extends RecyclerView.Adapter<BaseAllAppsAdapter.ViewHolder> {
        private final List<AdapterItem> mPageItems;
        private final int mCellHeight;
        private final boolean mOverrideTextColor;
        private final int mTextColor;
        private final int mLayoutRes;
        private final View.OnClickListener mClickListener;
        private final View.OnLongClickListener mLongClickListener;
        private final CustomActionsListener mCustomActionsListener;
        private final AllAppsFolderBinder mFolderBinder;

        PageAdapter(List<AdapterItem> pageItems, int cellHeight) {
            mPageItems = pageItems;
            mCellHeight = cellHeight;
            Context ctx = mActivityContext.asContext();
            mOverrideTextColor = AppDrawerStyle.overridesContentColor(ctx);
            mTextColor = mOverrideTextColor ? AppDrawerStyle.getContentColor(ctx) : 0;
            mLayoutRes = LauncherPrefs.ENABLE_TWOLINE_ALLAPPS_TOGGLE.get(ctx)
                    ? R.layout.all_apps_icon_twoline : R.layout.all_apps_icon;
            mClickListener = mActivityContext.getItemOnClickListener();
            mLongClickListener = mActivityContext.getAllAppsItemLongClickListener();
            mCustomActionsListener = mActivityContext.getAllAppsItemCustomActionsListener();
            mFolderBinder =
                    new AllAppsFolderBinder(mActivityContext, mOverrideTextColor, mTextColor);
        }

        /** Takes the new state of the items that this page has already. */
        void updateItems(List<AdapterItem> pageItems) {
            for (int i = 0; i < pageItems.size(); i++) {
                AdapterItem item = pageItems.get(i);
                boolean changed = !mPageItems.set(i, item).isContentSame(item);
                if (changed) {
                    notifyItemChanged(i);
                }
            }
        }

        @Override
        public int getItemCount() {
            return mPageItems.size();
        }

        @Override
        public int getItemViewType(int position) {
            return mPageItems.get(position).viewType;
        }

        @NonNull
        @Override
        public BaseAllAppsAdapter.ViewHolder onCreateViewHolder(
                @NonNull ViewGroup parent, int viewType) {
            if (viewType == BaseAllAppsAdapter.VIEW_TYPE_FOLDER) {
                return new BaseAllAppsAdapter.ViewHolder(mFolderBinder.createCell(mCellHeight));
            }
            BubbleTextView icon = (BubbleTextView) mLayoutInflater.inflate(mLayoutRes, parent,
                    false);
            icon.setLongPressTimeoutFactor(1f);
            icon.setOnClickListener(mClickListener);
            icon.setOnLongClickListener(mLongClickListener);
            icon.setCustomActionsListener(mCustomActionsListener);
            ViewGroup.LayoutParams lp = icon.getLayoutParams();
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = mCellHeight;
            return new BaseAllAppsAdapter.ViewHolder(icon);
        }

        @Override
        public void onBindViewHolder(
                @NonNull BaseAllAppsAdapter.ViewHolder holder, int position) {
            AdapterItem item = mPageItems.get(position);
            ViewGroup.LayoutParams lp = holder.itemView.getLayoutParams();
            if (lp != null && lp.height != mCellHeight) {
                lp.height = mCellHeight;
                holder.itemView.setLayoutParams(lp);
            }
            if (item.viewType == BaseAllAppsAdapter.VIEW_TYPE_FOLDER) {
                mFolderBinder.bind((ViewGroup) holder.itemView, item.folderInfo,
                        /* horizontalList= */ false);
                return;
            }
            BubbleTextView icon = (BubbleTextView) holder.itemView;
            icon.reset();
            if (mOverrideTextColor) {
                icon.setTextColor(mTextColor);
            }
            icon.applyFromApplicationInfo(item.itemInfo);
        }

        @Override
        public void onViewRecycled(@NonNull BaseAllAppsAdapter.ViewHolder holder) {
            super.onViewRecycled(holder);
            if (holder.itemView instanceof BubbleTextView icon) {
                icon.reset();
            }
        }
    }
}
