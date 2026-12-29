/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.os.VibrationEffect
import android.util.AttributeSet
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.R
import com.android.launcher3.deviceprofile.GridSizeRange
import com.android.launcher3.logging.FileLog
import com.android.launcher3.model.GridChangePlanner
import com.android.launcher3.support.util.VibrationUtils
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.google.android.material.slider.Slider
import java.lang.ref.WeakReference
import java.text.NumberFormat
import kotlin.math.min

/** Picks the columns and rows of the home screen. */
open class GridSizeDialog : DialogFragment() {

    @get:StringRes protected open val title = R.string.grid_size_title
    @get:StringRes protected open val message: Int? = R.string.grid_size_message

    private var columns = 0
    private var rows = 0

    /** Whether a slider was moved, as the size in use can be one that it cannot show. */
    protected var hasChangedColumns = false
        private set

    protected var hasChangedRows = false
        private set

    /** The size in use, with the columns as the width. */
    protected open fun getSize(idp: InvariantDeviceProfile) = Size(idp.numColumns, idp.numRows)

    protected open fun canPickRows(context: Context) = true

    protected open fun hasPickedSize(idp: InvariantDeviceProfile) = idp.hasCustomGridSize

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        val idp = InvariantDeviceProfile.INSTANCE[context]
        val range = GridSizeRange.get(idp)
        val size = getSize(idp)
        columns =
            (savedInstanceState?.getInt(STATE_COLUMNS) ?: size.width).coerceIn(range.columns)
        rows = (savedInstanceState?.getInt(STATE_ROWS) ?: size.height).coerceIn(range.rows)
        hasChangedColumns = savedInstanceState?.getBoolean(STATE_CHANGED_COLUMNS) == true
        hasChangedRows = savedInstanceState?.getBoolean(STATE_CHANGED_ROWS) == true

        val builder = AlertDialog.Builder(context)
        val content = LayoutInflater.from(builder.context).inflate(R.layout.grid_size_dialog, null)
        val preview = content.requireViewById<GridSizePreview>(R.id.grid_size_preview)
        val deviceProperties = idp.getDeviceProfile(context).deviceProperties
        preview.aspectRatio =
            deviceProperties.widthPx.toFloat() / deviceProperties.heightPx.coerceAtLeast(1)
        preview.setGridSize(columns, rows)
        bindRow(
            content.requireViewById(R.id.grid_size_columns),
            R.string.grid_size_columns,
            range.columns,
            columns,
        ) {
            columns = it
            hasChangedColumns = true
            preview.setGridSize(columns, rows)
        }
        val rowsView = content.requireViewById<View>(R.id.grid_size_rows)
        rowsView.isVisible = canPickRows(context)
        bindRow(
            rowsView,
            R.string.grid_size_rows,
            range.rows,
            rows,
        ) {
            rows = it
            hasChangedRows = true
            preview.setGridSize(columns, rows)
        }

        val messageView = content.requireViewById<TextView>(R.id.grid_size_message)
        message?.let { messageView.setText(it) } ?: run { messageView.isVisible = false }

        if (hasPickedSize(idp)) {
            builder.setNeutralButton(R.string.grid_size_default) { _, _ ->
                applySize(context, idp, null)
            }
        }
        return builder
            .setTitle(title)
            .setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val picked = Size(columns, rows)
                if (picked != getSize(idp) || latest != null && this !is DrawerGridDialog) {
                    applySize(context, idp, picked)
                }
            }
            .create()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_COLUMNS, columns)
        outState.putInt(STATE_ROWS, rows)
        outState.putBoolean(STATE_CHANGED_COLUMNS, hasChangedColumns)
        outState.putBoolean(STATE_CHANGED_ROWS, hasChangedRows)
    }

    @VisibleForTesting
    fun applySize(context: Context, idp: InvariantDeviceProfile, size: Size?) {
        if (!saveSize(idp, size)) {
            Toast.makeText(context, R.string.grid_size_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** Starts a home grid change. The drawer overrides this before any home work is scheduled. */
    protected open fun saveSize(idp: InvariantDeviceProfile, size: Size?): Boolean {
        // The picker dismisses on OK and Default. Its activity owns the follow-up dialog.
        val owner = requireActivity()
        val app = owner.applicationContext
        fun submit(approved: GridChangePlanner.Review?) {
            val request = Any()
            latest = request
            confirmation?.get()?.dismiss()
            confirmation = null
            MODEL_EXECUTOR.execute {
                val review =
                    try {
                        GridChangePlanner.change(app, idp, size, approved) { latest === request }
                    } catch (e: Exception) {
                        FileLog.e("GridSizeDialog", "Failed to change grid", e)
                        MAIN_EXECUTOR.execute {
                            if (latest === request) {
                                Toast.makeText(app, R.string.grid_size_failed, Toast.LENGTH_SHORT)
                                    .show()
                            }
                        }
                        null
                    }
                MAIN_EXECUTOR.execute show@{
                    if (latest !== request) return@show
                    if (review == null || owner.isFinishing || owner.isDestroyed) {
                        latest = null
                        return@show
                    }
                    val builder = AlertDialog.Builder(owner).setTitle(title)
                    val blocked = review.blocked
                    if (blocked.isEmpty()) {
                        builder
                            .setMessage(changeMessage(owner, review))
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(android.R.string.ok) { _, _ ->
                                if (latest === request) submit(review)
                            }
                    } else {
                        val label = blocked.first().label
                        val more = blocked.size - 1
                        val reason =
                            if (more == 0) owner.getString(R.string.grid_size_blocked, label)
                            else
                                owner.resources.getQuantityString(
                                    R.plurals.grid_size_blocked_more, more, label, more,
                                )
                        builder.setMessage(reason).setPositiveButton(android.R.string.ok, null)
                    }
                    val dialog = builder.create()
                    val observer = object : DefaultLifecycleObserver {
                        override fun onDestroy(owner: LifecycleOwner) = dialog.dismiss()
                    }
                    owner.lifecycle.addObserver(observer)
                    dialog.setOnDismissListener {
                        if (latest === request) {
                            latest = null
                            confirmation = null
                        }
                        owner.lifecycle.removeObserver(observer)
                    }
                    confirmation = WeakReference(dialog)
                    dialog.show()
                }
            }
        }
        submit(null)
        return true
    }

    private fun changeMessage(context: Context, review: GridChangePlanner.Review): String {
        val lines = mutableListOf<String>()
        fun addCount(@PluralsRes id: Int, count: Int) {
            if (count > 0) lines.add(context.resources.getQuantityString(id, count, count))
        }
        addCount(R.plurals.grid_size_moved, review.moved)
        addCount(R.plurals.grid_size_shrunk, review.shrunk)
        addCount(R.plurals.grid_size_grown, review.grown)
        return lines.joinToString("\n") + "\n\n" + context.getString(R.string.grid_size_backup)
    }

    private fun bindRow(
        row: View,
        @StringRes label: Int,
        range: IntRange,
        initial: Int,
        onChange: (Int) -> Unit,
    ) {
        row.requireViewById<TextView>(android.R.id.title).setText(label)
        val valueView = row.requireViewById<TextView>(R.id.value)
        val slider = row.requireViewById<Slider>(R.id.slider)
        val format = NumberFormat.getIntegerInstance()
        fun showValue(value: Int) {
            val text = format.format(value)
            valueView.text = text
            ViewCompat.setStateDescription(slider, text)
        }

        slider.contentDescription = row.resources.getText(label)
        slider.valueFrom = range.first.toFloat()
        // The slider throws on an empty range, so a single value gets a second, unreachable one.
        slider.valueTo = range.last.coerceAtLeast(range.first + 1).toFloat()
        slider.stepSize = 1f
        slider.value = initial.toFloat()
        slider.isEnabled = range.first < range.last
        showValue(initial)

        var current = initial
        slider.addOnChangeListener(
            Slider.OnChangeListener { _, newValue, fromUser ->
                val value = newValue.toInt()
                if (value == current) return@OnChangeListener
                current = value
                showValue(value)
                onChange(value)
                if (fromUser) {
                    VibrationUtils.doHapticFeedback(
                        slider.context,
                        VibrationEffect.EFFECT_TEXTURE_TICK,
                    )
                }
            }
        )
    }

    private companion object {
        // Successive picks come from different fragments. Only the model reads off main.
        @Volatile var latest: Any? = null
        var confirmation: WeakReference<AlertDialog>? = null

        const val STATE_COLUMNS = "columns"
        const val STATE_ROWS = "rows"
        const val STATE_CHANGED_COLUMNS = "changed_columns"
        const val STATE_CHANGED_ROWS = "changed_rows"
    }
}

/** Outline of a home screen page with its cells. */
class GridSizePreview @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    /** Width of the page divided by its height. */
    var aspectRatio = 1f

    private var columns = 1
    private var rows = 1

    private val pagePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = context.getColor(R.color.materialColorSecondaryContainer)
        }
    private val cellPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = context.getColor(R.color.materialColorPrimary)
        }
    private val pageRadius = resources.getDimension(R.dimen.grid_size_preview_page_radius)
    private val pagePadding = resources.getDimension(R.dimen.grid_size_preview_page_padding)
    private val cellRadius = resources.getDimension(R.dimen.grid_size_preview_cell_radius)
    private val cellGap = resources.getDimension(R.dimen.grid_size_preview_cell_gap)

    fun setGridSize(columns: Int, rows: Int) {
        this.columns = columns
        this.rows = rows
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val pageHeight = min(height.toFloat(), width / aspectRatio)
        val pageWidth = pageHeight * aspectRatio
        val pageLeft = (width - pageWidth) / 2
        val pageTop = (height - pageHeight) / 2
        canvas.drawRoundRect(
            pageLeft,
            pageTop,
            pageLeft + pageWidth,
            pageTop + pageHeight,
            pageRadius,
            pageRadius,
            pagePaint,
        )

        // Every cell has half a gap on each side.
        val inset = pagePadding - cellGap / 2
        val stepX = (pageWidth - 2 * inset) / columns
        val stepY = (pageHeight - 2 * inset) / rows
        val cellWidth = stepX - cellGap
        val cellHeight = stepY - cellGap
        if (cellWidth <= 0 || cellHeight <= 0) return
        val radius = min(cellRadius, min(cellWidth, cellHeight) / 2)
        for (row in 0 until rows) {
            val top = pageTop + pagePadding + row * stepY
            for (column in 0 until columns) {
                val left = pageLeft + pagePadding + column * stepX
                canvas.drawRoundRect(
                    left,
                    top,
                    left + cellWidth,
                    top + cellHeight,
                    radius,
                    radius,
                    cellPaint,
                )
            }
        }
    }
}
