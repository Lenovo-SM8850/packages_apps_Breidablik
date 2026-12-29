/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.InvariantDeviceProfile.OnIDPChangeListener
import com.android.launcher3.Item
import com.android.launcher3.LauncherPrefChangeListener
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.allapps.AppDrawerStyle
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A small drawn picture of the launcher in the proportions of the display. The [scene] is what it
 * shows, and [option] the value of the setting that it stands for. The rest comes from the present
 * settings. A selected picture of an option has a ring.
 */
class LauncherPreviewView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var scene = SCENE_HOME_GRID
        set(value) {
            if (field == value) return
            field = value
            reload()
            requestLayout()
        }

    var option = ""
        set(value) {
            if (field == value) return
            field = value
            reload()
        }

    private val maxWidth: Int
    private val maxHeight: Int

    private val idp = InvariantDeviceProfile.INSTANCE.get(context)
    private val idpListener = OnIDPChangeListener { onSettingsChanged() }
    private val prefListener = LauncherPrefChangeListener { onSettingsChanged() }

    private val ringWidth = resources.getDimension(R.dimen.picture_ring_width)
    private val pageColor = context.getColor(R.color.materialColorSecondaryContainer)
    private val surfaceColor = context.getColor(R.color.materialColorSurface)
    private val accentColor = context.getColor(R.color.materialColorPrimary)
    private val contentColor = context.getColor(R.color.materialColorOnSurfaceVariant)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val pagePath = Path()

    // Read before drawing.
    private var aspectRatio = 1f
    private var columns = 1
    private var rows = 1
    private var dockIcons = 0
    private var drawerStyle = AppDrawerStyle.NORMAL
    private var sheetColor = surfaceColor
    private var iconColor = accentColor
    private var textColor = contentColor

    // The size of the page, whose content is drawn from its own corner.
    private var w = 0f
    private var h = 0f
    private var unit = 0f

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.LauncherPreviewView)
        maxWidth =
            a.getDimensionPixelSize(R.styleable.LauncherPreviewView_android_maxWidth, Int.MAX_VALUE)
        maxHeight =
            a.getDimensionPixelSize(
                R.styleable.LauncherPreviewView_android_maxHeight,
                resources.getDimensionPixelSize(R.dimen.picture_option_max_height),
            )
        scene = a.getInt(R.styleable.LauncherPreviewView_previewScene, SCENE_HOME_GRID)
        a.recycle()
        reload()
    }

    /** Whether the picture stands for an option, and so needs room for the ring. */
    private val isOption: Boolean
        get() = scene != SCENE_HOME_GRID && scene != SCENE_DRAWER_GRID

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        idp.addOnChangeListener(idpListener)
        LauncherPrefs.get(context).addListener(prefListener, *ITEMS)
        onSettingsChanged()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        idp.removeOnChangeListener(idpListener)
        LauncherPrefs.get(context).removeListener(prefListener, *ITEMS)
    }

    private fun onSettingsChanged() {
        val oldRatio = aspectRatio
        reload()
        if (aspectRatio != oldRatio) requestLayout()
    }

    private fun reload() {
        val display = idp.getDeviceProfile(context).deviceProperties
        val width = display.widthPx.coerceAtLeast(1).toFloat()
        val height = display.heightPx.coerceAtLeast(1).toFloat()
        aspectRatio =
            if (scene == SCENE_TASKBAR_ALIGNMENT) max(width, height) / min(width, height)
            else width / height

        drawerStyle = if (scene == SCENE_DRAWER_STYLE) option else AppDrawerStyle.get(context)
        sheetColor = surfaceColor
        iconColor = accentColor
        textColor = contentColor
        when (scene) {
            SCENE_HOME_GRID -> {
                columns = idp.numColumns
                rows = idp.numRows
                dockIcons = idp.getShownHotseatIcons(context)
            }
            SCENE_DRAWER_GRID -> {
                val size = DrawerGridDialog.getDrawerGridSize(context, idp)
                columns = size.width
                rows = size.height
            }
            SCENE_DRAWER_STYLE,
            SCENE_DRAWER_BACKGROUND -> {
                columns = if (aspectRatio > 1f) 6 else 4
                rows = if (aspectRatio > 1f) 3 else 5
            }
        }
        if (scene == SCENE_DRAWER_BACKGROUND) {
            val color =
                if (option == LauncherPrefs.DRAWER_BACKGROUND_DEFAULT) {
                    ColorUtils.compositeColors(
                        context.getColor(R.color.blur_shade_panel_fg),
                        context.getColor(R.color.blur_shade_panel_bg),
                    )
                } else {
                    AppDrawerStyle.getCustomBackgroundColor(context, option)
                }
            sheetColor = AppDrawerStyle.applyDrawerOpacity(context, color)
            val isDark =
                ColorUtils.calculateLuminance(ColorUtils.compositeColors(sheetColor, pageColor)) <
                    DARK_LUMINANCE
            iconColor = if (isDark) Color.WHITE else Color.BLACK
            textColor = iconColor
        }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val inset = 2 * getInset()
        val spaceX = getSpace(widthMeasureSpec, maxWidth) - inset
        val spaceY = getSpace(heightMeasureSpec, maxHeight) - inset
        val pageWidth = min(spaceX, spaceY * aspectRatio).coerceAtLeast(0f)
        setMeasuredDimension(
            resolveSize((pageWidth + inset).roundToInt(), widthMeasureSpec),
            resolveSize((pageWidth / aspectRatio + inset).roundToInt(), heightMeasureSpec),
        )
    }

    private fun getSpace(measureSpec: Int, max: Int): Int =
        if (MeasureSpec.getMode(measureSpec) == MeasureSpec.UNSPECIFIED) max
        else min(MeasureSpec.getSize(measureSpec), max)

    private fun getInset(): Float = if (isOption) 2 * ringWidth else 0f

    override fun onDraw(canvas: Canvas) {
        val inset = getInset()
        val spaceX = min(width, maxWidth) - 2 * inset
        val spaceY = min(height, maxHeight) - 2 * inset
        w = min(spaceX, spaceY * aspectRatio)
        h = w / aspectRatio
        if (w <= 0 || h <= 0) return
        unit = min(w, h) / 100
        val left = (width - w) / 2
        val top = (height - h) / 2
        val radius = PAGE_RADIUS * unit

        canvas.save()
        canvas.translate(left, top)
        rect.set(0f, 0f, w, h)
        fill.color = pageColor
        canvas.drawRoundRect(rect, radius, radius, fill)
        pagePath.rewind()
        pagePath.addRoundRect(rect, radius, radius, Path.Direction.CW)

        canvas.save()
        canvas.clipPath(pagePath)
        if (layoutDirection == LAYOUT_DIRECTION_RTL) canvas.scale(-1f, 1f, w / 2, 0f)
        when (scene) {
            SCENE_DRAWER_STYLE,
            SCENE_DRAWER_BACKGROUND,
            SCENE_DRAWER_GRID -> drawDrawer(canvas)
            SCENE_RECENTS_STYLE -> drawRecents(canvas, isLarge = false)
            SCENE_RECENTS_STYLE_LARGE -> drawRecents(canvas, isLarge = true)
            SCENE_TASKBAR_ALIGNMENT -> drawTaskbar(canvas, option.toBoolean())
            else -> drawHome(canvas)
        }
        canvas.restore()

        if (isOption && isSelected) {
            stroke.color = accentColor
            stroke.strokeWidth = ringWidth
            rect.set(0f, 0f, w, h)
            rect.inset(-1.5f * ringWidth, -1.5f * ringWidth)
            val ringRadius = radius + 1.5f * ringWidth
            canvas.drawRoundRect(rect, ringRadius, ringRadius, stroke)
        }
        canvas.restore()
    }

    private fun drawHome(canvas: Canvas) {
        fill.color = accentColor
        drawIcons(canvas, w * .06f, h * .05f, w * .94f, h * .8f, columns, rows)
        fill.color = surfaceColor
        drawPill(canvas, w * .04f, h * .83f, w * .96f, h * .96f)
        fill.color = accentColor
        drawIcons(canvas, w * .06f, h * .83f, w * .94f, h * .96f, dockIcons, 1)
    }

    private fun drawDrawer(canvas: Canvas) {
        val isFullscreen = AppDrawerStyle.isFullscreen(drawerStyle)
        val isPaged = AppDrawerStyle.isVerticalPaged(drawerStyle)
        val sheetTop = if (isFullscreen) 0f else h * .16f
        val radius = if (isFullscreen) 0f else 12 * unit
        fill.color = sheetColor
        rect.set(0f, sheetTop, w, h + radius)
        canvas.drawRoundRect(rect, radius, radius, fill)
        var top = sheetTop + 6 * unit
        if (!isFullscreen) {
            fill.color = ColorUtils.setAlphaComponent(textColor, FAINT_ALPHA)
            drawPill(canvas, w / 2 - 10 * unit, top - 2 * unit, w / 2 + 10 * unit, top)
            top += 5 * unit
        }
        fill.color = ColorUtils.setAlphaComponent(textColor, FAINT_ALPHA)
        drawPill(canvas, w * .08f, top, w * .92f, top + 11 * unit)
        top += 16 * unit

        if (AppDrawerStyle.isHorizontalList(drawerStyle)) {
            drawList(canvas, top)
            return
        }
        // Only pages end above the edge, the others scroll.
        val bottom = if (isPaged) h - 10 * unit else h + (h - top) / (2 * rows)
        fill.color = iconColor
        drawIcons(canvas, w * .06f, top, w * .94f, bottom, columns, rows)
        if (isPaged) {
            val y = h - 5 * unit
            canvas.drawCircle(w / 2 - 6 * unit, y, 1.8f * unit, fill)
            fill.color = ColorUtils.setAlphaComponent(textColor, FAINT_ALPHA)
            canvas.drawCircle(w / 2, y, 1.8f * unit, fill)
            canvas.drawCircle(w / 2 + 6 * unit, y, 1.8f * unit, fill)
        }
    }

    private fun drawList(canvas: Canvas, top: Float) {
        val step = 17 * unit
        var y = top + step / 2
        var isLong = true
        while (y - step / 2 < h) {
            fill.color = iconColor
            canvas.drawCircle(w * .08f + 6 * unit, y, 6 * unit, fill)
            fill.color = ColorUtils.setAlphaComponent(textColor, TEXT_ALPHA)
            val left = w * .08f + 18 * unit
            val right = left + (w * .92f - left) * if (isLong) .8f else .55f
            drawPill(canvas, left, y - 2 * unit, right, y + 2 * unit)
            isLong = !isLong
            y += step
        }
    }

    /** Newer tasks are at the end. */
    private fun drawRecents(canvas: Canvas, isLarge: Boolean) {
        val gap = .04f
        val next = CARD + gap
        when {
            isLarge && option == "default" -> drawTaskGrid(canvas, size = .36f, gap)
            option == "small_grid" -> drawTaskGrid(canvas, size = .27f, gap)
            option == "stock" -> {
                drawTask(canvas, .5f - next + .03f, .5f, CARD * .8f)
                drawTask(canvas, .5f + next - .03f, .5f, CARD * .8f)
                drawTask(canvas, .5f, .5f, CARD)
            }
            option == "staple" -> {
                drawTask(canvas, .5f - .34f, .5f, CARD * .72f)
                drawTask(canvas, .5f + .34f, .5f, CARD * .72f)
                drawTask(canvas, .5f - .2f, .5f, CARD * .86f)
                drawTask(canvas, .5f + .2f, .5f, CARD * .86f)
                drawTask(canvas, .5f, .5f, CARD)
            }
            option == "ios" -> {
                drawTask(canvas, .5f - .28f, .5f, CARD * .76f)
                drawTask(canvas, .5f - .16f, .5f, CARD * .88f)
                drawTask(canvas, .5f, .5f, CARD)
                drawTask(canvas, .5f + next, .5f, CARD)
            }
            option == "oxygen" -> {
                drawTask(canvas, .5f - .56f, .5f, CARD * .92f)
                drawTask(canvas, .5f - .3f, .5f, CARD * .92f)
                drawTask(canvas, .5f, .5f, CARD)
                drawTask(canvas, .5f + next, .5f, CARD * .92f)
            }
            else -> {
                drawTask(canvas, .5f - next, .5f, CARD)
                drawTask(canvas, .5f, .5f, CARD)
                drawTask(canvas, .5f + next, .5f, CARD)
            }
        }
    }

    /** Two rows of tasks that go on past the start of the screen. */
    private fun drawTaskGrid(canvas: Canvas, size: Float, gap: Float) {
        val y = (size + gap) / 2
        var x = 1 - 2 * gap - size / 2
        while (x + size / 2 > 0) {
            drawTask(canvas, x, .5f - y, size)
            drawTask(canvas, x, .5f + y, size)
            x -= size + gap
        }
    }

    /** Draws a task with its center and size in parts of the page. */
    private fun drawTask(canvas: Canvas, x: Float, y: Float, size: Float) {
        rect.set(
            (x - size / 2) * w,
            (y - size / 2) * h,
            (x + size / 2) * w,
            (y + size / 2) * h,
        )
        val radius = PAGE_RADIUS * unit * size
        fill.color = surfaceColor
        canvas.drawRoundRect(rect, radius, radius, fill)
        stroke.color = accentColor
        stroke.strokeWidth = 1.5f * unit
        canvas.drawRoundRect(rect, radius, radius, stroke)
        fill.color = accentColor
        canvas.drawCircle(rect.centerX(), rect.top + 9 * unit * size, 5 * unit * size, fill)
    }

    private fun drawTaskbar(canvas: Canvas, isStartAligned: Boolean) {
        val top = h - 18 * unit
        val y = (top + h) / 2
        fill.color = surfaceColor
        canvas.drawRect(0f, top, w, h, fill)
        fill.color = accentColor
        val step = 14 * unit
        val first = if (isStartAligned) 12 * unit else w / 2 - 2 * step
        for (i in 0 until TASKBAR_ICONS) canvas.drawCircle(first + i * step, y, 5 * unit, fill)
        // The navigation buttons.
        stroke.color = contentColor
        stroke.strokeWidth = 1.2f * unit
        for (i in 0..2) canvas.drawCircle(w - (8 + i * 9) * unit, y, 2.4f * unit, stroke)
    }

    /** Draws a grid of app icons in the color of [fill]. */
    private fun drawIcons(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        columns: Int,
        rows: Int,
    ) {
        if (columns <= 0 || rows <= 0) return
        val stepX = (right - left) / columns
        val stepY = (bottom - top) / rows
        val radius = min(min(stepX, stepY) * .34f, 6.5f * unit)
        for (row in 0 until rows) {
            for (column in 0 until columns) {
                val x = left + (column + .5f) * stepX
                canvas.drawCircle(x, top + (row + .5f) * stepY, radius, fill)
            }
        }
    }

    private fun drawPill(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        val radius = (bottom - top) / 2
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, fill)
    }

    companion object {
        // The values of the previewScene attribute.
        const val SCENE_DRAWER_STYLE = 0
        const val SCENE_DRAWER_BACKGROUND = 1
        const val SCENE_DRAWER_GRID = 2
        const val SCENE_RECENTS_STYLE = 3
        const val SCENE_RECENTS_STYLE_LARGE = 4
        const val SCENE_HOME_GRID = 5
        const val SCENE_TASKBAR_ALIGNMENT = 6

        /** Radius of the page in hundredths of its shorter side. */
        private const val PAGE_RADIUS = 9
        /** Size of a task compared to the screen. */
        private const val CARD = .56f
        private const val TASKBAR_ICONS = 5
        private const val FAINT_ALPHA = 56
        private const val TEXT_ALPHA = 140
        /** Below this white has more contrast than black. */
        private const val DARK_LUMINANCE = .18

        // The profile reports the changes of the others.
        private val ITEMS =
            arrayOf<Item>(
                LauncherPrefs.APP_DRAWER_STYLE,
                LauncherPrefs.APP_DRAWER_BACKGROUND,
                LauncherPrefs.APP_DRAWER_CUSTOM_COLOR_LIGHT,
                LauncherPrefs.APP_DRAWER_CUSTOM_COLOR_DARK,
                LauncherPrefs.APP_DRAWER_OPACITY,
            )
    }
}
