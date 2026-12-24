/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.util.FloatProperty
import android.view.View
import com.android.launcher3.R

/** Pushes the app drawer back while one of its folders is open. */
object DrawerFolderBackdrop {

    /** Opacity of the drawer content where blur is not available. */
    private const val FADED_ALPHA = 0.3f

    /** Returns the property that moves the drawer content between 0 (normal) and 1 (behind). */
    fun createProgressProperty(folder: Folder): FloatProperty<View> {
        val blurRadius = folder.resources.getDimension(R.dimen.folder_blur_radius)
        val blurHelper = folder.mActivityContext.activityComponent.getBlurBackgroundHelper()
        val canBlur = blurHelper.isBlurEnabled()
        return object : FloatProperty<View>("drawerFolderBackdrop") {
            private var progress = 0f

            override fun get(view: View): Float = progress

            override fun setValue(view: View, value: Float) {
                progress = value
                view.setRenderEffect(
                    when {
                        value <= 0f -> null
                        canBlur -> createBlur(value * blurRadius)
                        else -> createFade(1f - value.coerceAtMost(1f) * (1f - FADED_ALPHA))
                    }
                )
            }
        }
    }

    @JvmStatic
    fun reset(folder: Folder) {
        folder.mActivityContext.appsView?.setRenderEffect(null)
    }

    private fun createBlur(radius: Float) =
        RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL)

    private fun createFade(alpha: Float) =
        RenderEffect.createColorFilterEffect(
            BlendModeColorFilter(Color.argb(alpha, 0f, 0f, 0f), BlendMode.DST_IN)
        )
}
