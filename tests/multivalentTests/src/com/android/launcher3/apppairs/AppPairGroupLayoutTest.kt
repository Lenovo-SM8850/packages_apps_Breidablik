/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.apppairs

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.R
import com.android.launcher3.apppairs.AppPairIconDrawingParams.Companion.BIG_RADIUS_SCALE
import com.android.launcher3.apppairs.AppPairIconDrawingParams.Companion.CENTER_CHANNEL_SCALE
import com.android.launcher3.apppairs.AppPairIconDrawingParams.Companion.INNER_PADDING_SCALE
import com.android.launcher3.apppairs.AppPairIconDrawingParams.Companion.MEMBER_ICON_SCALE
import com.android.launcher3.apppairs.AppPairIconDrawingParams.Companion.OUTER_PADDING_SCALE
import com.android.launcher3.apppairs.AppPairIconDrawingParams.Companion.SMALL_RADIUS_SCALE
import com.android.launcher3.apppairs.AppPairIconDrawingParams.Companion.STANDARD_ICON_PADDING
import com.android.launcher3.model.data.AppPairInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.util.TestActivityContext
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.junit.runner.RunWith

/** Tests for the panels behind the icons of [AppPairIconDrawable]. */
@SmallTest
@RunWith(AndroidJUnit4::class)
class AppPairGroupLayoutTest {

    private fun panels(count: Int, shape: Int, leftRight: Boolean, size: Int) =
        AppPairGroupLayout.getPanels(
            count,
            shape,
            leftRight,
            size,
            inset(size),
            size * CENTER_CHANNEL_SCALE,
            size * BIG_RADIUS_SCALE,
            size * SMALL_RADIUS_SCALE,
        )

    private fun inset(size: Int) = size * STANDARD_ICON_PADDING + size * OUTER_PADDING_SCALE

    /** Describes a panel by the halves it covers, e.g. "LT" or "LRB". */
    private fun AppPairGroupLayout.Panel.position(size: Int) = buildString {
        if (rect.left < size / 2f) append('L')
        if (rect.right > size / 2f) append('R')
        if (rect.top < size / 2f) append('T')
        if (rect.bottom > size / 2f) append('B')
    }

    private fun positions(count: Int, shape: Int, leftRight: Boolean) =
        panels(count, shape, leftRight, 100).map { it.position(100) }

    @Test
    fun panels_areInsideBoundsWithGapAndRoomForPairSizedIcons() {
        for (size in SIZES) for ((count, shape) in GROUPS) for (leftRight in BOTH) {
            val label = "size=$size shape=$shape leftRight=$leftRight"
            val panels = panels(count, shape, leftRight, size)
            val inset = inset(size)
            val gap = size * CENTER_CHANNEL_SCALE
            val needed = size * (MEMBER_ICON_SCALE + 2 * INNER_PADDING_SCALE) - TOLERANCE

            assertWithMessage(label).that(panels).hasSize(count)
            panels.forEachIndexed { i, panel ->
                val rect = panel.rect
                assertWithMessage(label).that(rect.left).isAtLeast(inset)
                assertWithMessage(label).that(rect.top).isAtLeast(inset)
                assertWithMessage(label).that(rect.right).isAtMost(size - inset)
                assertWithMessage(label).that(rect.bottom).isAtMost(size - inset)
                assertWithMessage(label).that(rect.width()).isAtLeast(needed)
                assertWithMessage(label).that(rect.height()).isAtLeast(needed)
                panels.drop(i + 1).forEach { other ->
                    val distance =
                        maxOf(
                            maxOf(other.rect.left - rect.right, rect.left - other.rect.right),
                            maxOf(other.rect.top - rect.bottom, rect.top - other.rect.bottom),
                        )
                    assertWithMessage(label).that(distance).isAtLeast(gap - TOLERANCE)
                }
            }
        }
    }

    @Test
    fun panels_followTheSplit() {
        assertThat(positions(3, AppPairInfo.FIRST_HALF_SPLIT, true))
            .containsExactly("LT", "LB", "RTB")
            .inOrder()
        assertThat(positions(3, AppPairInfo.FIRST_HALF_SPLIT, false))
            .containsExactly("LT", "RT", "LRB")
            .inOrder()
        assertThat(positions(3, AppPairInfo.SECOND_HALF_SPLIT, true))
            .containsExactly("LTB", "RT", "RB")
            .inOrder()
        assertThat(positions(3, AppPairInfo.SECOND_HALF_SPLIT, false))
            .containsExactly("LRT", "LB", "RB")
            .inOrder()
        assertThat(positions(4, AppPairInfo.FOUR, true))
            .containsExactly("LT", "LB", "RT", "RB")
            .inOrder()
        assertThat(positions(4, AppPairInfo.FOUR, false))
            .containsExactly("LT", "RT", "LB", "RB")
            .inOrder()
        for (leftRight in BOTH) {
            assertThat(positions(3, AppPairInfo.THREE_COLUMNS, leftRight))
                .containsExactly("LT", "RT", "LRB")
                .inOrder()
        }
    }

    @Test
    fun panels_haveLargeRadiusOnlyAtIconCorners() {
        for ((count, shape) in GROUPS) for (leftRight in BOTH) {
            val size = 100
            val big = size * BIG_RADIUS_SCALE
            val radii = panels(count, shape, leftRight, size).flatMap { it.radii.asList() }

            assertThat(radii.count { it == big }).isEqualTo(8)
            assertThat(radii.count { it == size * SMALL_RADIUS_SCALE }).isEqualTo(count * 8 - 8)
        }
    }

    @Test
    fun pair_drawsTheSameTwoPanelsAsBefore() {
        for (leftRight in BOTH) {
            val params = params(leftRight)
            val start = params.standardIconPadding + params.outerPadding
            val end = params.iconSize - start
            val before = params.iconSize / 2f - params.centerChannelSize / 2f
            val after = params.iconSize / 2f + params.centerChannelSize / 2f

            val expected =
                if (leftRight) {
                    listOf(RectF(start, start, before, end), RectF(after, start, end, end))
                } else {
                    listOf(RectF(start, start, end, before), RectF(start, after, end, end))
                }
            assertPanels(drawnPanels(params, List(2) { 0 }), expected)
        }
    }

    @Test
    fun group_drawsOnePanelForEachApp() {
        for ((count, shape) in GROUPS) for (leftRight in BOTH) {
            val params = params(leftRight)
            val expected =
                AppPairGroupLayout.getPanels(
                        count,
                        shape,
                        leftRight,
                        params.iconSize,
                        params.standardIconPadding + params.outerPadding,
                        params.centerChannelSize,
                        params.bigRadius,
                        params.smallRadius,
                    )
                    .map { it.rect }
            assertPanels(drawnPanels(params, List(count) { (it shl 16) + shape }), expected)
        }
    }

    private fun assertPanels(actual: List<RectF>, expected: List<RectF>) {
        assertThat(actual).hasSize(expected.size)
        actual.zip(expected).forEach { (panel, wanted) ->
            assertThat(panel.left).isWithin(TOLERANCE).of(wanted.left)
            assertThat(panel.top).isWithin(TOLERANCE).of(wanted.top)
            assertThat(panel.right).isWithin(TOLERANCE).of(wanted.right)
            assertThat(panel.bottom).isWithin(TOLERANCE).of(wanted.bottom)
        }
    }

    private fun params(leftRight: Boolean): AppPairIconDrawingParams {
        val context = TestActivityContext(themeResId = R.style.LauncherTheme)
        return AppPairIconDrawingParams(context, CONTAINER_DESKTOP).apply {
            isLeftRightSplit = leftRight
        }
    }

    private fun drawnPanels(params: AppPairIconDrawingParams, ranks: List<Int>): List<RectF> {
        val info = AppPairInfo(ranks.map { WorkspaceItemInfo().apply { rank = it } })
        val size = params.iconSize
        val drawn = mutableListOf<RectF>()
        val canvas =
            object : Canvas(Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)) {
                override fun drawDoubleRoundRect(
                    outer: RectF,
                    outerRadii: FloatArray,
                    inner: RectF,
                    innerRadii: FloatArray,
                    paint: Paint,
                ) {
                    drawn.add(RectF(outer))
                }
            }
        AppPairIconGraphic.composeDrawable(info, params).draw(canvas)
        return drawn
    }

    companion object {
        private const val TOLERANCE = 0.01f
        private val BOTH = listOf(true, false)
        private val SIZES = listOf(24, 45, 90, 157, 270, 405)
        private val GROUPS =
            listOf(
                3 to AppPairInfo.FIRST_HALF_SPLIT,
                3 to AppPairInfo.SECOND_HALF_SPLIT,
                3 to AppPairInfo.THREE_COLUMNS,
                4 to AppPairInfo.FOUR,
            )
    }
}
