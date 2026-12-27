/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.RadioButton
import android.widget.TextView
import androidx.preference.ListPreference
import androidx.preference.PreferenceViewHolder
import com.android.launcher3.R
import kotlin.math.max

/** A list whose entries are drawn on the page and picked there, without a dialog. */
open class PictureListPreference(context: Context, attrs: AttributeSet?) :
    ListPreference(context, attrs) {

    private val scene: Int

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.LauncherPreviewView)
        scene = a.getInt(R.styleable.LauncherPreviewView_previewScene, 0)
        a.recycle()
        layoutResource = R.layout.preference_picture_list
        // The pictures take the clicks and the focus.
        isSelectable = false
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val options = holder.findViewById(R.id.picture_options) as? PictureOptionsLayout ?: return
        val values = entryValues.orEmpty()
        val names = entries.orEmpty()
        // A row can come from another preference of this type.
        while (options.childCount > values.size) options.removeViewAt(options.childCount - 1)
        while (options.childCount < values.size) {
            LayoutInflater.from(options.context).inflate(R.layout.picture_option, options)
        }
        values.forEachIndexed { index, option ->
            bindOption(options.getChildAt(index), option.toString(), names.getOrNull(index))
        }
    }

    private fun bindOption(view: View, option: String, name: CharSequence?) {
        val isChosen = option == value
        val preview = view.requireViewById<LauncherPreviewView>(R.id.picture_option_preview)
        preview.scene = scene
        preview.option = option
        view.requireViewById<TextView>(R.id.picture_option_label).text = name
        // Also reaches the picture and the label.
        view.isSelected = isChosen
        view.isEnabled = isEnabled
        view.contentDescription = name
        view.accessibilityDelegate =
            object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfo,
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = RadioButton::class.java.name
                    info.isCheckable = true
                    info.isChecked = isChosen
                    // Checked says it.
                    info.isSelected = false
                }
            }
        view.setOnClickListener {
            if (option != value && callChangeListener(option)) value = option
        }
    }
}

/** The two pictures of a setting that is stored as on or off. The entry values are booleans. */
class PictureSwitchPreference(context: Context, attrs: AttributeSet?) :
    PictureListPreference(context, attrs) {

    override fun persistString(value: String?): Boolean = persistBoolean(value.toBoolean())

    override fun getPersistedString(defaultReturnValue: String?): String =
        getPersistedBoolean(defaultReturnValue.toBoolean()).toString()
}

/** Lays out its children in rows of equal cells, as few of them empty as possible. */
class PictureOptionsLayout
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null) : ViewGroup(context, attrs) {

    private val gap = resources.getDimensionPixelSize(R.dimen.picture_option_gap)
    private val minCellWidth =
        (resources.getDimensionPixelSize(R.dimen.picture_option_min_width) *
                resources.configuration.fontScale.coerceIn(1f, MAX_CELL_SCALE))
            .toInt()

    private var columns = 1

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        columns = pickColumns(width)
        val cellWidth = max(0, (width - gap * (columns - 1)) / columns)
        val widthSpec = MeasureSpec.makeMeasureSpec(cellWidth, MeasureSpec.EXACTLY)
        val heightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (i in 0 until childCount) getChildAt(i).measure(widthSpec, heightSpec)
        var height = 0
        for (first in 0 until childCount step columns) height += getRowHeight(first)
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    private fun pickColumns(width: Int): Int {
        val count = childCount
        val most = ((width + gap) / (minCellWidth + gap)).coerceIn(1, max(1, count))
        if (most < 3) return most
        return (most downTo 2).minBy { (it - count % it) % it }
    }

    private fun getRowHeight(first: Int): Int {
        var height = 0
        for (i in first until minOf(first + columns, childCount)) {
            height = max(height, getChildAt(i).measuredHeight)
        }
        return height
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val isRtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var top = 0
        for (first in 0 until childCount step columns) {
            for (i in first until minOf(first + columns, childCount)) {
                val child = getChildAt(i)
                val start = (i - first) * (child.measuredWidth + gap)
                val left = if (isRtl) width - start - child.measuredWidth else start
                child.layout(
                    left,
                    top,
                    left + child.measuredWidth,
                    top + child.measuredHeight,
                )
            }
            top += getRowHeight(first)
        }
    }

    private companion object {
        /** Above this the labels wrap or end early instead of leaving one picture to a row. */
        const val MAX_CELL_SCALE = 1.4f
    }
}
