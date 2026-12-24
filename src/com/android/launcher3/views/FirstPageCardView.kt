/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.views

import android.appwidget.AppWidgetHostView
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.os.Process
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import android.widget.Toast
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.util.ApiWrapper.CardInfo
import com.android.launcher3.util.Themes
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** An At a Glance card, shown as a page next to the date and weather. */
class FirstPageCardView(context: Context, private val hostListener: HostListener) :
    FrameLayout(context) {

    /** Follows the views that show the layouts of card providers. */
    interface HostListener {

        /** Called before the layout is applied. */
        fun onHostViewCreated(cardView: FirstPageCardView, hostView: AppWidgetHostView)

        /** Called when [canShow] turns false, also while a layout pass is running. */
        fun onHostViewFailed()
    }

    private val iconTint =
        ColorStateList.valueOf(Themes.getAttrColor(context, R.attr.workspaceTextColor))
    private val iconSize = resources.getDimensionPixelSize(R.dimen.first_page_status_icon_size)
    private val textLayout: View
    private val titleView: TextView
    private val subtitleView: TextView

    /** Set while the card comes with its own layout. */
    private var hostView: FirstPageHostedCardView? = null

    lateinit var card: CardInfo
        private set

    val isHosted: Boolean
        get() = hostView != null

    init {
        LayoutInflater.from(context).inflate(R.layout.first_page_status_card, this, true)
        textLayout = getChildAt(0)
        titleView = requireViewById(R.id.first_page_status_card_title)
        subtitleView = requireViewById(R.id.first_page_status_card_subtitle)
        isFocusable = true
    }

    /** Returns false if the layout that the card came with cannot be shown. */
    fun canShow(): Boolean = hostView?.hasFailed != true

    fun bind(card: CardInfo) {
        val previousCard = if (this::card.isInitialized) this.card else null
        this.card = card
        val remoteViews = card.remoteViews
        if (remoteViews == null) {
            bindText(card)
        } else if (remoteViews !== previousCard?.remoteViews) {
            // Nothing tells whether new views have the same content and tap actions.
            bindRemoteViews(remoteViews)
        }
    }

    private fun bindRemoteViews(remoteViews: RemoteViews) {
        hostView?.let { removeView(it) }
        // Never apply a layout over the previous one. Providers that generate their layouts use the
        // same layout id for different contents, which would leave old text or tap actions behind.
        val newHostView = FirstPageHostedCardView(context) { hostListener.onHostViewFailed() }
        hostView = newHostView
        textLayout.visibility = GONE
        addView(
            newHostView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.TOP,
            ),
        )
        hostListener.onHostViewCreated(this, newHostView)
        newHostView.updateAppWidget(remoteViews)
        contentDescription = newHostView.describeContent()
        // This view speaks for the card, unless there is more than one thing to tap.
        newHostView.importantForAccessibility =
            if (newHostView.findTapTargets().size > (if (opensItself()) 0 else 1))
                IMPORTANT_FOR_ACCESSIBILITY_AUTO
            else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private fun bindText(card: CardInfo) {
        hostView?.let { removeView(it) }
        hostView = null
        textLayout.visibility = VISIBLE
        val hasSubtitle = !card.subtitle.isNullOrEmpty()
        titleView.text = card.title
        subtitleView.text = card.subtitle
        subtitleView.visibility = if (hasSubtitle) VISIBLE else GONE
        // The icon leads the second line, like the weather icon.
        setIcon(titleView, if (hasSubtitle) null else card)
        setIcon(subtitleView, if (hasSubtitle) card else null)
        contentDescription = if (hasSubtitle) "${card.title}, ${card.subtitle}" else card.title
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val hostView = hostView
        if (hostView == null) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val width = MeasureSpec.getSize(widthMeasureSpec)
        hostView.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        val fullHeight = hostView.measuredHeight
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            setMeasuredDimension(width, fullHeight)
            return
        }
        // Large fonts can make the layout higher than the page. Shrink it before cutting it off.
        val height = min(fullHeight, MeasureSpec.getSize(heightMeasureSpec))
        val scale =
            if (height < fullHeight) max(height.toFloat() / fullHeight, MIN_HOSTED_SCALE) else 1f
        hostView.measure(
            MeasureSpec.makeMeasureSpec((width / scale).roundToInt(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((height / scale).roundToInt(), MeasureSpec.EXACTLY),
        )
        hostView.pivotX =
            if (layoutDirection == LAYOUT_DIRECTION_RTL) hostView.measuredWidth.toFloat() else 0f
        hostView.pivotY = 0f
        hostView.scaleX = scale
        hostView.scaleY = scale
        setMeasuredDimension(width, height)
    }

    /**
     * Passes a tap next to the hosted content on to it, if the card itself opens nothing.
     *
     * @return whether the hosted content handled the tap
     */
    fun performHostedTap(): Boolean {
        if (opensItself()) {
            return false
        }
        return hostView?.findTapTargets()?.firstOrNull()?.performClick() == true
    }

    private fun opensItself() = card.pendingIntent != null || card.intent != null

    /** Opens what the card points to. */
    fun open(launcher: Launcher) {
        val pendingIntent = card.pendingIntent
        val intent = card.intent
        if (pendingIntent != null) {
            launcher.sendPendingIntentWithAnimation(this, pendingIntent, null)
        } else if (intent != null && card.user == Process.myUserHandle()) {
            launcher.startActivitySafely(this, Intent(intent), null)
        } else if (intent != null) {
            try {
                launcher.startActivityAsUser(
                    Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    launcher.getActivityLaunchOptions(this, null).toBundle(),
                    card.user,
                )
            } catch (e: ActivityNotFoundException) {
                showNotFound()
            } catch (e: SecurityException) {
                showNotFound()
            }
        }
    }

    private fun showNotFound() =
        Toast.makeText(context, R.string.activity_not_found, Toast.LENGTH_SHORT).show()

    private fun setIcon(view: TextView, card: CardInfo?) {
        val icon = card?.icon?.mutate()?.apply { fitIconSize() }
        view.compoundDrawableTintList = if (card?.shouldTintIcon() == true) iconTint else null
        view.setCompoundDrawablesRelative(icon, null, null, null)
    }

    private fun Drawable.fitIconSize() {
        val longSide = max(intrinsicWidth, intrinsicHeight)
        if (intrinsicWidth > 0 && intrinsicHeight > 0) {
            val width = iconSize * intrinsicWidth / longSide
            val height = iconSize * intrinsicHeight / longSide
            setBounds(0, 0, width, height)
        } else {
            setBounds(0, 0, iconSize, iconSize)
        }
    }

    private companion object {
        const val MIN_HOSTED_SCALE = 0.7f
    }
}
