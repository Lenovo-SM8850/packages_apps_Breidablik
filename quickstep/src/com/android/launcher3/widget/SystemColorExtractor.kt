// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3.widget

import android.app.WallpaperColors
import android.appwidget.AppWidgetHostView
import android.content.Context
import android.content.res.Configuration
import android.util.SparseIntArray
import android.widget.RemoteViews.ColorResources
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppSingleton
import javax.inject.Inject

@LauncherAppSingleton
class SystemColorExtractor @Inject constructor(@ApplicationContext private val context: Context) :
    LocalColorExtractor() {

    private data class Palette(val seeds: List<Int>, val style: Int, val night: Int)

    // Retain only the last palette in this component. Active renderers retain their loaders.
    private var cached: Pair<Palette, ColorResources>? = null

    @Synchronized
    private fun resourcesFor(base: Context, seeds: IntArray, style: Int): ColorResources? {
        if (seeds.isEmpty()) return null
        val night = base.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val key = Palette(seeds.toList(), style, night)
        cached?.let { if (it.first == key) return it.second }
        return ColorResources.createWithOverlay(base, seeds, style)
            ?.takeIf { it.colorMapping.size() > 0 }
            ?.also { cached = key to it }
    }

    override fun generateColorsOverride(colors: WallpaperColors?): SparseIntArray? {
        if (colors == null) return null
        return try {
            resourcesFor(context, intArrayOf(colors.primaryColor.toArgb()), -1)
                ?.colorMapping
                ?.clone()
        } catch (_: RuntimeException) {
            null
        }
    }

    override fun applyColorsOverride(base: Context, colors: WallpaperColors?): ColorsOverride? {
        if (colors == null) return null
        return applyPreview(base) {
            resourcesFor(base, intArrayOf(colors.primaryColor.toArgb()), -1)
        }
    }

    override fun applyColorsOverride(base: Context, override: SparseIntArray?): ColorsOverride? {
        if (override == null || override.size() == 0) return null
        return applyPreview(base) { ColorResources.createWithOverlay(base, override) }
    }

    override fun applyColorOverlay(
        base: Context,
        seedColors: IntArray,
        style: Int,
    ): ColorsOverride? = applyPreview(base) { resourcesFor(base, seedColors, style) }

    private inline fun applyPreview(base: Context, create: () -> ColorResources?): ColorsOverride? {
        return try {
            val resources = create() ?: return null
            PreviewColors(resources).also { it.applyTo(base) }
        } catch (_: RuntimeException) {
            null
        }
    }

    private class PreviewColors(private val resources: ColorResources) : ColorsOverride {
        override fun applyTo(context: Context) = resources.apply(context)

        override fun applyTo(widget: AppWidgetHostView) = widget.setColorResources(resources)
    }
}
