package com.android.launcher3.folder;

import androidx.annotation.Nullable;

import com.android.launcher3.Flags;

import java.util.ArrayList;
import java.util.List;

public class ClippedFolderIconLayoutRule {

    public static final int MAX_NUM_ITEMS_IN_PREVIEW = 4;
    private static final int MIN_NUM_ITEMS_IN_PREVIEW = 2;

    // Leave room for the full drawable bounds inside the circular folder background.
    public static final float MIN_SCALE = 0.38f;
    public static final float MAX_SCALE = 0.43f;

    private static final float MAX_RADIUS_DILATION = 0.25f;
    // The max amount of overlap the preview items can go outside of the background bounds.
    public static final float ICON_OVERLAP_FACTOR = 1 + (MAX_RADIUS_DILATION / 2f);
    private static final float ITEM_RADIUS_SCALE_FACTOR = 0.95f;
    private static final float ITEM_RADIUS_SCALE_FACTOR_SHAPES = 1.0f;

    public static final int EXIT_INDEX = -2;
    public static final int ENTER_INDEX = -3;

    private float[] mTmpPoint = new float[2];
    private final float[] mTmpCenter = new float[2];

    private float mAvailableSpace;
    private float mRadius;
    private float mIconSize;
    private boolean mIsRtl;
    private float mBaselineIconScale;
    private int mNumFolderColumns;
    @Nullable
    private PreviewBackground mBackground;

    /**
     * initialize the layout rule
     */
    public void init(int availableSpace, float intrinsicIconSize, boolean rtl,
            int numFolderColumns) {
        mAvailableSpace = availableSpace;
        mRadius = (
                Flags.enableLauncherIconShapes()
                        ? ITEM_RADIUS_SCALE_FACTOR_SHAPES
                        : ITEM_RADIUS_SCALE_FACTOR) * availableSpace / 2f;
        mIconSize = intrinsicIconSize;
        mIsRtl = rtl;
        mBaselineIconScale = availableSpace / intrinsicIconSize;
        mNumFolderColumns = numFolderColumns;
    }

    /** Keeps the icons inside the shape of {@code background}, which can change later. */
    void setBackground(PreviewBackground background) {
        mBackground = background;
    }

    private ShapeFit.Fit getFit(int numItems) {
        if (mBackground == null || mAvailableSpace <= 0) return ShapeFit.UNCHANGED;
        int count = Math.max(1, Math.min(numItems, MAX_NUM_ITEMS_IN_PREVIEW));
        List<Float> centers = new ArrayList<>(2 * count);
        for (int i = 0; i < count; i++) {
            getCenter(i, count, mTmpCenter);
            centers.add(mTmpCenter[0]);
            centers.add(mTmpCenter[1]);
        }
        return mBackground.fitIcons(mAvailableSpace, mAvailableSpace, centers,
                mAvailableSpace * unfittedScaleForItem(count, 0), 0f);
    }

    /**
     * Computes positions for icons in Preview.
     *
     * @param index       index of icon in folder
     * @param curNumItems current number of preview items
     * @param params      params to update for icon
     */
    public PreviewItemDrawingParams computePreviewItemDrawingParams(int index, int curNumItems,
            PreviewItemDrawingParams params) {
        float totalScale = scaleForItem(curNumItems, 0);
        float transX;
        float transY;

        if (index == EXIT_INDEX) {
            // 0 1 * <-- Exit position (row 0, col 2)
            // 2 3
            getGridPosition(0, 2, mTmpPoint);
        } else if (index == ENTER_INDEX) {
            // 0 1
            // 2 3 * <-- Enter position (row 1, col 2)
            getGridPosition(1, 2, mTmpPoint);
        } else if (index >= MAX_NUM_ITEMS_IN_PREVIEW) {
            // Items beyond those displayed in the preview are animated to the center
            mTmpPoint[0] = mTmpPoint[1] = mAvailableSpace / 2 - (mIconSize * totalScale) / 2;
        } else {
            getPosition(index, curNumItems, mTmpPoint);
        }

        transX = mTmpPoint[0];
        transY = mTmpPoint[1];

        if (params == null) {
            params = new PreviewItemDrawingParams(transX, transY, totalScale);
        } else {
            params.update(transX, transY, totalScale);
        }
        return params;
    }

    /**
     * Computes positions for icons in folder as part of spring animation. Here both preview icons
     * and the rest of the content icons are animated along the same grid.
     *
     * @param index          index of icon in folder
     * @param numItemsInPage current number of items in page
     * @param params         params to update for icon
     */
    public PreviewItemDrawingParams computeSpringAnimationItemParams(int index, int numItemsInPage,
            int page, int numFolderColumns, PreviewItemDrawingParams params) {
        float totalScale = scaleForItem(numItemsInPage, page);
        float transX;
        float transY;

        if (numItemsInPage <= MAX_NUM_ITEMS_IN_PREVIEW && page == 0) {
            getPosition(index, numItemsInPage, mTmpPoint);
        } else {
            getGridPosition(index / numFolderColumns, index % numFolderColumns, mTmpPoint);
        }

        transX = mTmpPoint[0];
        transY = mTmpPoint[1];

        if (params == null) {
            params = new PreviewItemDrawingParams(transX, transY, totalScale);
        } else {
            params.update(transX, transY, totalScale);
        }
        return params;
    }


    /**
     * Builds a grid based on the positioning of the items when there are
     * {@link #MAX_NUM_ITEMS_IN_PREVIEW} in the preview.
     *
     * Positions in the grid: 0 1  // 0 is row 0, col 1
     * 2 3  // 3 is row 1, col 1`
     */
    private void getGridPosition(int row, int col, float[] result) {
        // We use position 0 and 3 to calculate the x and y distances between items.
        getPosition(0, 4, result);
        float left = result[0];
        float top = result[1];

        getPosition(3, 4, result);
        float dx = result[0] - left;
        float dy = result[1] - top;

        result[0] = left + (col * dx);
        result[1] = top + (row * dy);
    }

    private void getPosition(int index, int curNumItems, float[] result) {
        ShapeFit.Fit fit = getFit(curNumItems);
        float halfIconSize = (mIconSize * scaleForItem(curNumItems, 0)) / 2;
        getCenter(index, curNumItems, result);

        // Offset the coordinates to be based from the top / left of the preview area.
        result[0] = mAvailableSpace / 2 + result[0] * fit.getScale() + fit.getDx() - halfIconSize;
        result[1] = mAvailableSpace / 2 + result[1] * fit.getScale() + fit.getDy() - halfIconSize;
    }

    /** The center of an icon from the center of the preview, in a shape that has room for it. */
    private void getCenter(int index, int curNumItems, float[] result) {
        if (curNumItems <= 1 && index == 0) {
            result[0] = result[1] = 0;
            return;
        }
        curNumItems = Math.max(curNumItems, 2);

        // We model the preview as a circle of items starting in the appropriate piece of the
        // upper left quadrant (to achieve horizontal and vertical symmetry).
        double theta0 = mIsRtl ? 0 : Math.PI;

        // In RTL we go counterclockwise
        int direction = mIsRtl ? 1 : -1;

        double thetaShift = 0;
        if (curNumItems == 3) {
            thetaShift = Math.PI / 2;
        } else if (curNumItems == 4) {
            thetaShift = Math.PI / 4;
        }
        theta0 += direction * thetaShift;

        // We want the items to appear in reading order. For the case of 1, 2 and 3 items, this
        // is natural for the circular model. With 4 items, however, we need to swap the 3rd and
        // 4th indices to achieve reading order.
        if (curNumItems == 4 && index == 3) {
            index = 2;
        } else if (curNumItems == 4 && index == 2) {
            index = 3;
        }

        float radius = getRadius(curNumItems);
        double theta = theta0 + index * (2 * Math.PI / curNumItems) * direction;

        // Map the location along the circle. The y component is inverted to match the coordinate
        // system.
        result[0] = (float) (radius * Math.cos(theta) / 2);
        result[1] = (float) (-radius * Math.sin(theta) / 2);
    }

    private float getRadius(int numItems) {
        float radiusDilation = Flags.enableLauncherIconShapes() ? radiusDilationForItems(numItems)
                : MAX_RADIUS_DILATION;
        if (Flags.enableLauncherIconShapes()) {
            // Just give custom radius weights for each # of icons.
            return mRadius * (1 + radiusDilation);
        } else {
            // Increase radius from 0 up to MAX_RADIUS_DILATION as the number of items increases.
            return mRadius * (1 + radiusDilation * (numItems - MIN_NUM_ITEMS_IN_PREVIEW)
                    / (MAX_NUM_ITEMS_IN_PREVIEW - MIN_NUM_ITEMS_IN_PREVIEW));
        }
    }

    /**
     * Calculate Scale for Preview Icons based on current page and number of items in page.
     * @param numItems number of items in page
     * @param page current page of Folder
     * @return scale for icons in Folder
     */
    public float scaleForItem(int numItems, int page) {
        return unfittedScaleForItem(numItems, page) * mBaselineIconScale
                * getFit(page > 0 ? MAX_NUM_ITEMS_IN_PREVIEW : numItems).getScale();
    }

    private static float unfittedScaleForItem(int numItems, int page) {
        float scale;
        if (page > 0) {
            scale = MIN_SCALE;
        } else if (numItems <= 3) {
            scale = MAX_SCALE;
        } else {
            scale = MIN_SCALE;
        }
        return scale;
    }

    private float radiusDilationForItems(int numItems) {
        if (numItems == 3) {
            return 0.15f;
        } else if (numItems == MAX_NUM_ITEMS_IN_PREVIEW) {
            return 0.12f;
        } else {
            return 0;
        }
    }

    public float getIconSize() {
        return mIconSize;
    }
}
