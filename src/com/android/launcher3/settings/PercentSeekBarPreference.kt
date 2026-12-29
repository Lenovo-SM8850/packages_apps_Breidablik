/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import android.content.Context
import android.util.AttributeSet
import com.android.launcher3.support.preferences.ProperSeekBarPreference
import kotlin.math.roundToInt

/** Shows its value as a percentage of its range. The stored value stays as it is. */
class PercentSeekBarPreference(context: Context, attrs: AttributeSet?) :
    ProperSeekBarPreference(context, attrs) {

    override fun getTextValue(v: Int): String =
        "${((v - mMinValue) * 100f / (mMaxValue - mMinValue)).roundToInt()}$mUnits"
}
