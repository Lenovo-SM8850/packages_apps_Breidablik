/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import android.content.Context
import android.content.pm.LauncherApps
import android.content.res.ThemeEngine
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.os.Process
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.InvariantDeviceProfile.OnIDPChangeListener
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.icons.cache.CacheLookupFlag
import com.android.launcher3.model.HiddenApps
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Shows some apps with the icon and font size of the home screen. */
class IconPreviewView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val idp = InvariantDeviceProfile.INSTANCE.get(context)
    private val idpListener = OnIDPChangeListener { updateSizes() }
    private val themeEngine = ThemeEngine.getInstance(context)
    private val themeListener =
        ThemeEngine.ThemeChangeListener { category ->
            if (category == null || category == ThemeEngine.CATEGORY_ICON_PACK) {
                // The icon cache is told on this thread too, and then clears itself in a new task.
                MODEL_EXECUTOR.post { MODEL_EXECUTOR.post { load() } }
            }
        }

    private val textPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = context.getColor(R.color.materialColorOnSurface)
            textAlign = Paint.Align.CENTER
        }
    private val gap = resources.getDimensionPixelSize(R.dimen.picture_option_gap)

    private var icons: List<Drawable> = emptyList()
    private var names: List<String> = emptyList()
    /** The names of the shown icons, as far as they fit. */
    private var labels: List<String> = emptyList()

    private var iconSize = 0
    private var cellWidth = 1
    private var textHeight = 0
    /** The height with the largest sizes, so that the sliders below stay in place. */
    private var contentHeight = 0

    init {
        updateSizes()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        idp.addOnChangeListener(idpListener)
        themeEngine?.addThemeChangeListener(themeListener)
        updateSizes()
        MODEL_EXECUTOR.post { load() }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        idp.removeOnChangeListener(idpListener)
        themeEngine?.removeThemeChangeListener(themeListener)
    }

    /** Runs on the model thread. */
    private fun load() {
        val app = context.applicationContext
        val user = Process.myUserHandle()
        val hiddenApps = HiddenApps.INSTANCE.get(app)
        val iconCache = LauncherAppState.getInstance(app).iconCache
        // The first ones are the apps of the system.
        val apps =
            app.getSystemService(LauncherApps::class.java)!!
                .getActivityList(null, user)
                .filter { !hiddenApps.isHidden(it.componentName.packageName, user) }
                .sortedWith(compareBy({ it.firstInstallTime }, { it.componentName }))
                .take(MAX_APPS)
                .map { activity ->
                    AppInfo(app, activity, user).also {
                        iconCache.getTitleAndIcon(it, activity, CacheLookupFlag.DEFAULT_LOOKUP_FLAG)
                    }
                }
        MAIN_EXECUTOR.execute {
            icons = apps.map { it.newIcon(context) }
            names = apps.map { it.title?.toString().orEmpty() }
            layoutIcons()
        }
    }

    private fun updateSizes() {
        val prefs = LauncherPrefs.get(context)
        val profile = idp.getDeviceProfile(context)
        val workspace = profile.workspaceProfile
        iconSize = workspace.iconSizePx
        // The home screen can be without labels.
        textPaint.textSize =
            if (workspace.iconTextSizePx > 0) workspace.iconTextSizePx.toFloat()
            else profile.allAppsProfile.iconTextSizePx
        textHeight = ceil(textPaint.descent() - textPaint.ascent()).toInt()
        val largestIcon = iconSize * getGrowth(prefs.get(LauncherPrefs.ICON_SIZE))
        val largestText = textHeight * getGrowth(prefs.get(LauncherPrefs.FONT_SIZE))
        cellWidth = max(cellWidth, (largestIcon * CELL_WIDTH).roundToInt())
        val height = max(contentHeight, (largestIcon + gap + largestText).roundToInt())
        if (height != contentHeight) {
            contentHeight = height
            requestLayout()
        }
        layoutIcons()
    }

    /** How much larger the size of [percent] can become. */
    private fun getGrowth(percent: Int): Float = max(1f, MAX_PERCENT / percent.coerceAtLeast(1))

    /** Places as many icons as fit, and cuts their names to the width of a cell. */
    private fun layoutIcons() {
        val space = width - paddingLeft - paddingRight
        // A narrow view has one cell, which is as wide as the view then.
        val count = if (space > 0) min(icons.size, max(1, space / cellWidth)) else 0
        val step = space.toFloat() / max(1, count)
        val size = min(iconSize, space)
        val top = paddingTop + (contentHeight - iconSize - gap - textHeight) / 2
        val isRtl = layoutDirection == LAYOUT_DIRECTION_RTL
        for (i in 0 until count) {
            val cell = if (isRtl) count - 1 - i else i
            val left = (paddingLeft + (cell + .5f) * step - size / 2f).roundToInt()
            icons[i].setBounds(left, top, left + size, top + size)
        }
        val room = max(0f, step - gap)
        labels =
            names.take(count).map {
                TextUtils.ellipsize(it, textPaint, room, TextUtils.TruncateAt.END).toString()
            }
        invalidate()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        layoutIcons()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            getDefaultSize(suggestedMinimumWidth, widthMeasureSpec),
            resolveSize(contentHeight + paddingTop + paddingBottom, heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        val baseline =
            paddingTop + (contentHeight - iconSize - gap - textHeight) / 2 + iconSize + gap -
                textPaint.ascent()
        for (i in labels.indices) {
            val icon = icons[i]
            icon.draw(canvas)
            canvas.drawText(labels[i], icon.bounds.exactCenterX(), baseline, textPaint)
        }
    }

    private companion object {
        const val MAX_APPS = 6
        /** The end of the sliders. */
        const val MAX_PERCENT = 150f
        /** Width of a cell compared to the largest icon. */
        const val CELL_WIDTH = 1.3f
    }
}
