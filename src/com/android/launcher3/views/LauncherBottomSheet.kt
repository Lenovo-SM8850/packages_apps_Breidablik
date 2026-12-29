/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.views

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.WindowInsets
import com.android.launcher3.BaseActivity
import com.android.launcher3.Launcher
import com.android.launcher3.Utilities
import com.android.launcher3.util.SystemUiController
import kotlin.math.max

/**
 * A sheet over the home screen that goes on behind the navigation bar. The buttons of a taskbar
 * device are beside the dock at home, so they move to the bottom like for the widget sheet.
 */
abstract class LauncherBottomSheet<T : BaseActivity>
@JvmOverloads
constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int = 0) :
    AbstractSlideInView<T>(context, attrs, defStyleAttr) {

    /** The space of the navigation bar. The insets of the device profile leave out the taskbar. */
    protected val navigationInset: Int
        get() =
            max(
                mActivityContext.deviceProfile.insets.bottom,
                rootWindowInsets?.getInsets(WindowInsets.Type.navigationBars())?.bottom ?: 0,
            )

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        setNavigationColor(
            if (Utilities.isDarkTheme(context)) SystemUiController.FLAG_DARK_NAV
            else SystemUiController.FLAG_LIGHT_NAV
        )
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        setNavigationColor(0)
        (mActivityContext as? Launcher)?.onWidgetsTransition(0f)
    }

    /** Blurs what is behind the sheet, if popups do that too. */
    protected fun applySheetBlur() {
        val helper = mActivityContext.activityComponent.getBlurBackgroundHelper()
        if (!helper.isPopupBlurEnabled()) return
        // The surface of a menu is too clear for the smaller texts of a sheet.
        (mContent.background as? GradientDrawable)?.let {
            helper.applyOptionsCardBackground(mContent, it.mutate() as GradientDrawable)
        }
    }

    private fun setNavigationColor(flags: Int) {
        mActivityContext.systemUiController?.updateUiState(
            SystemUiController.UI_STATE_WIDGET_BOTTOM_SHEET,
            flags,
        )
    }

    override fun setTranslationShift(translationShift: Float) {
        super.setTranslationShift(translationShift)
        if (isAttachedToWindow) {
            (mActivityContext as? Launcher)?.onWidgetsTransition(1 - translationShift)
        }
    }
}
