/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.google.common.truth.Truth.assertThat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class ShapeFitTest {

    private val square = floatArrayOf(-50f, -50f, 50f, -50f, 50f, 50f, -50f, 50f)
    private val triangle = floatArrayOf(-50f, -50f, 50f, -50f, 0f, 50f)
    private val circle =
        FloatArray(128) {
            val angle = it / 2 * 2 * PI / 64
            (50 * if (it % 2 == 0) cos(angle) else sin(angle)).toFloat()
        }

    private fun corners(offset: Float, radius: Float, corner: Float = radius) =
        ShapeFit.Icons(
            listOf(-offset, -offset, offset, -offset, -offset, offset, offset, offset),
            radius,
            corner,
            margin = 0f,
        )

    @Test
    fun iconsThatFit_stayUnchanged() {
        assertThat(ShapeFit.find(square, 100f, corners(30f, 15f))).isEqualTo(ShapeFit.UNCHANGED)
    }

    @Test
    fun circle_shrinksIconsUntilTheyAreInside() {
        val fit = ShapeFit.find(circle, 100f, corners(30f, 15f))

        assertThat(fit.scale).isLessThan(1f)
        val reach = hypot(30f, 30f) * fit.scale + 15f * fit.scale
        assertThat(reach).isWithin(1.5f).of(50f)
    }

    @Test
    fun squareIcons_shrinkMoreThanRoundOnes() {
        val round = ShapeFit.find(circle, 100f, corners(30f, 15f))
        val sharp = ShapeFit.find(circle, 100f, corners(30f, 15f, corner = 0f))

        assertThat(sharp.scale).isLessThan(round.scale)
    }

    @Test
    fun triangle_movesIconsToTheWideSide() {
        val fit = ShapeFit.find(triangle, 100f, corners(15f, 10f))

        assertThat(fit.dy).isLessThan(0f)
    }
}
