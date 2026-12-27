/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.customization

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.util.AttributeSet
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import androidx.annotation.StringRes
import androidx.core.graphics.withTranslation
import androidx.core.view.ViewCompat
import com.android.launcher3.R
import com.android.launcher3.graphics.ThemeManager
import java.text.NumberFormat
import kotlin.math.min
import kotlin.math.pow

/** Shows a photo below the current icon shape, and lets the user move and zoom it. */
class IconPhotoView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    /** Called with every change, also with those by [changeCrop]. */
    var onCropChanged: ((IconCrop) -> Unit)? = null

    var crop: IconCrop? = null
        private set

    private var photo: Bitmap? = null

    private val margin = resources.getDimensionPixelSize(R.dimen.icon_photo_shape_margin)
    private var side = 1f
    private var shapeLeft = 0f
    private var shapeTop = 0f
    private val shape = Path()
    private val outside = Path()

    private val photoPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val backingPaint = Paint().apply { color = Color.WHITE }
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = DIM_COLOR }
    private val outlinePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = resources.getDimension(R.dimen.icon_photo_shape_outline)
            color = Color.WHITE
        }

    /** The middle of all fingers at the last event. */
    private var lastX = 0f
    private var lastY = 0f
    /** What [scaleDetector] found in the current event. */
    private var pinchFactor = 1f

    private val scaleDetector =
        ScaleGestureDetector(
                context,
                object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    override fun onScale(detector: ScaleGestureDetector): Boolean {
                        pinchFactor = detector.scaleFactor
                        return true
                    }
                },
            )
            // It would zoom and move at once with a single finger.
            .apply { isQuickScaleEnabled = false }

    init {
        isFocusable = true
        contentDescription = context.getText(R.string.icon_photo_description)
        addAction(R.string.icon_photo_zoom_in) { it.zoomBy(ZOOM_STEP) }
        addAction(R.string.icon_photo_zoom_out) { it.zoomBy(1 / ZOOM_STEP) }
        addAction(R.string.icon_photo_move_left) { it.moveBy(-MOVE_STEP, 0f) }
        addAction(R.string.icon_photo_move_right) { it.moveBy(MOVE_STEP, 0f) }
        addAction(R.string.icon_photo_move_up) { it.moveBy(0f, -MOVE_STEP) }
        addAction(R.string.icon_photo_move_down) { it.moveBy(0f, MOVE_STEP) }
    }

    private fun addAction(@StringRes label: Int, change: (IconCrop) -> IconCrop) {
        ViewCompat.addAccessibilityAction(this, context.getText(label)) { _, _ ->
            changeCrop(change)
        }
    }

    fun setPhoto(photo: Bitmap, crop: IconCrop) {
        this.photo = photo
        this.crop = null
        changeCrop(crop)
    }

    /** Returns whether [change] was possible. */
    fun changeCrop(change: (IconCrop) -> IconCrop): Boolean =
        crop?.let { changeCrop(change(it)) } ?: false

    private fun changeCrop(newCrop: IconCrop): Boolean {
        if (newCrop == crop) return false
        crop = newCrop
        stateDescription = NumberFormat.getPercentInstance().format(newCrop.zoom)
        invalidate()
        onCropChanged?.invoke(newCrop)
        return true
    }

    private fun zoomAt(factor: Float, x: Float, y: Float, moveX: Float = 0f, moveY: Float = 0f) =
        changeCrop {
            it.zoomBy(
                factor,
                (x - shapeLeft) / side,
                (y - shapeTop) / side,
                moveX / side,
                moveY / side,
            )
        }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        side = (min(w, h) - 2 * margin).coerceAtLeast(1).toFloat()
        shapeLeft = (w - side) / 2
        shapeTop = (h - side) / 2
        shape.set(ThemeManager.INSTANCE[context].iconShape.getPath(side))
        shape.offset(shapeLeft, shapeTop)
        outside.rewind()
        outside.addRect(0f, 0f, w.toFloat(), h.toFloat(), Path.Direction.CW)
        outside.op(shape, Path.Op.DIFFERENCE)
        // The photo can be moved from the edges of the screen too.
        systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
    }

    override fun onDraw(canvas: Canvas) {
        val photo = photo ?: return
        val crop = crop ?: return
        canvas.withTranslation(shapeLeft, shapeTop) {
            concat(crop.toMatrix(side))
            // For photos with transparent parts, as in the icon.
            drawRect(0f, 0f, photo.width.toFloat(), photo.height.toFloat(), backingPaint)
            drawBitmap(photo, 0f, 0f, photoPaint)
        }
        canvas.drawPath(outside, dimPaint)
        canvas.drawPath(shape, outlinePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (crop == null || !isEnabled) return super.onTouchEvent(event)
        pinchFactor = 1f
        scaleDetector.onTouchEvent(event)

        val lifted =
            if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) event.actionIndex else -1
        val fingers = (0 until event.pointerCount).filter { it != lifted }
        val x = fingers.map { event.getX(it) }.average().toFloat()
        val y = fingers.map { event.getY(it) }.average().toFloat()
        // The middle jumps when a finger is added or lifted.
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            zoomAt(pinchFactor, lastX, lastY, x - lastX, y - lastY)
        }
        lastX = x
        lastY = y
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (
            event.actionMasked == MotionEvent.ACTION_SCROLL &&
                event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)
        ) {
            val scroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (scroll != 0f && crop != null && isEnabled) {
                zoomAt(WHEEL_STEP.pow(scroll), event.x, event.y)
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val handled =
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> changeCrop { it.moveBy(-MOVE_STEP, 0f) }
                KeyEvent.KEYCODE_DPAD_RIGHT -> changeCrop { it.moveBy(MOVE_STEP, 0f) }
                KeyEvent.KEYCODE_DPAD_UP -> changeCrop { it.moveBy(0f, -MOVE_STEP) }
                KeyEvent.KEYCODE_DPAD_DOWN -> changeCrop { it.moveBy(0f, MOVE_STEP) }
                KeyEvent.KEYCODE_PLUS,
                KeyEvent.KEYCODE_EQUALS,
                KeyEvent.KEYCODE_NUMPAD_ADD -> changeCrop { it.zoomBy(ZOOM_STEP) }
                KeyEvent.KEYCODE_MINUS,
                KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> changeCrop { it.zoomBy(1 / ZOOM_STEP) }
                else -> false
            }
        // Without a change, such as at the edge of the photo, an arrow key moves the focus.
        return handled || super.onKeyDown(keyCode, event)
    }

    private companion object {
        const val ZOOM_STEP = 1.25f
        const val WHEEL_STEP = 1.15f
        const val MOVE_STEP = 0.05f
        const val DIM_COLOR = 0x99000000.toInt()
    }
}
