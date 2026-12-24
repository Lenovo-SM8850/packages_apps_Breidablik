/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.views

import android.appwidget.AppWidgetHostView
import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RemoteViews
import android.widget.TextView
import com.android.launcher3.R
import com.android.launcher3.util.Themes
import kotlin.math.min

/** Draws an At a Glance card from the layout that its provider sent. */
class FirstPageHostedCardView(context: Context, private val onFailed: () -> Unit) :
    AppWidgetHostView(createWallpaperContext(context)) {

    /** Whether the layout could not be shown. It can also fail after it was inflated. */
    var hasFailed = false
        private set

    init {
        setOnLightBackground(hasDarkText(context))
        // All cards share the unset widget id, which is the key of the saved state.
        isSaveFromParentEnabled = false
    }

    override fun getErrorView(): View {
        onLayoutFailed()
        return View(context)
    }

    override fun prepareView(view: View) {
        super.prepareView(view)
        (view.layoutParams as FrameLayout.LayoutParams).gravity = Gravity.START or Gravity.TOP
    }

    override fun updateAppWidget(remoteViews: RemoteViews?) {
        super.updateAppWidget(remoteViews)
        forEachVisibleLeaf(this) { view ->
            if (view is TextView) {
                val text = view.text.toString()
                val fixedText = DayPeriodOrder.fix(text, resources.configuration.locales[0])
                if (fixedText != text) view.text = fixedText
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        alignContentStart()
    }

    /** Removes the inset of the provider, so that all pages and the page indicator line up. */
    private fun alignContentStart() {
        val content = getChildAt(0) ?: return
        val isRtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val bounds = Rect()
        var inset = Int.MAX_VALUE
        forEachVisibleLeaf(content) { view ->
            if ((view is TextView || view is ImageView) && view.width > 0) {
                bounds.set(0, 0, view.width, view.height)
                (content as? ViewGroup)?.offsetDescendantRectToMyCoords(view, bounds)
                inset = min(inset, if (isRtl) content.width - bounds.right else bounds.left)
            }
        }
        // A larger inset is a part of the design, like centered content.
        val maxInset = resources.getDimensionPixelSize(R.dimen.first_page_status_max_card_inset)
        val shift = if (inset in 1..maxInset) inset else 0
        content.translationX = (if (isRtl) shift else -shift).toFloat()
    }

    private fun forEachVisibleLeaf(view: View, action: (View) -> Unit) {
        if (view.visibility != VISIBLE) return
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                forEachVisibleLeaf(view.getChildAt(index), action)
            }
        } else {
            action(view)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        try {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        } catch (e: RuntimeException) {
            onLayoutFailed()
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), 0)
        }
    }

    private fun onLayoutFailed() {
        if (!hasFailed) {
            hasFailed = true
            Log.w(TAG, "Dropped a card whose layout failed")
            onFailed()
        }
    }

    /** Returns the text of the card for accessibility services, null if it has none. */
    fun describeContent(): CharSequence? = describe(this)

    /** Returns the parts of the card that handle taps themselves. */
    fun findTapTargets(): List<View> = ArrayList<View>().also { addTapTargets(this, it) }

    private fun describe(view: View): String? {
        if (view.visibility != VISIBLE) {
            return null
        }
        val text = view.contentDescription ?: (view as? TextView)?.text
        if (!text.isNullOrBlank()) {
            return text.toString()
        }
        if (view !is ViewGroup) {
            return null
        }
        return (0 until view.childCount)
            .mapNotNull { describe(view.getChildAt(it)) }
            .joinToString(", ")
            .ifEmpty { null }
    }

    private fun addTapTargets(parent: ViewGroup, targets: MutableList<View>) {
        for (index in 0 until parent.childCount) {
            val child = parent.getChildAt(index)
            if (child.visibility != VISIBLE) {
                continue
            }
            if (child.isClickable && child.hasOnClickListeners()) {
                targets.add(child)
            }
            if (child is ViewGroup) {
                addTapTargets(child, targets)
            }
        }
    }

    private companion object {
        const val TAG = "FirstPageHostedCardView"

        fun hasDarkText(context: Context): Boolean =
            Themes.getAttrBoolean(context, R.attr.isWorkspaceDarkText)

        /**
         * Hosted layouts load their own resources, but in the night mode of this context. The text
         * color on the home screen follows the wallpaper instead of the system theme.
         */
        fun createWallpaperContext(context: Context): Context {
            val override = Configuration()
            override.uiMode =
                if (hasDarkText(context)) Configuration.UI_MODE_NIGHT_NO
                else Configuration.UI_MODE_NIGHT_YES
            return ContextThemeWrapper(context, 0).apply { applyOverrideConfiguration(override) }
        }
    }
}
