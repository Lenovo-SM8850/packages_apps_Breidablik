/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.homeedit

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Process
import android.util.AttributeSet
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherPrefChangeListener
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.ENABLE_MINUS_ONE
import com.android.launcher3.R
import com.android.launcher3.Utilities.GSA_PACKAGE
import com.android.launcher3.icons.cache.CacheLookupFlag.Companion.DEFAULT_LOOKUP_FLAG
import com.android.launcher3.model.HiddenApps
import com.android.launcher3.model.data.PackageItemInfo
import com.android.launcher3.util.ApplicationInfoWrapper
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.google.android.material.materialswitch.MaterialSwitch

/** Stands for the page of the Google app, which another process draws, with its switch. */
class SidePageCard(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {

    lateinit var switch: MaterialSwitch
        private set

    private lateinit var card: View
    private lateinit var icon: ImageView
    private lateinit var name: TextView

    /** Whether the app is there. False until it was looked up. */
    var isAvailable = false
        private set

    var onAvailabilityChanged: () -> Unit = {}

    private val prefListener = LauncherPrefChangeListener { key ->
        if (key == ENABLE_MINUS_ONE.sharedPrefKey) showEnabled(animate = true)
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        switch = requireViewById(R.id.home_edit_card_switch)
        card = requireViewById(R.id.home_edit_card)
        icon = requireViewById(R.id.home_edit_card_icon)
        name = requireViewById(R.id.home_edit_card_name)
        switch.setOnCheckedChangeListener { _, checked ->
            val prefs = LauncherPrefs.get(context)
            if (prefs.get(ENABLE_MINUS_ONE) != checked) prefs.put(ENABLE_MINUS_ONE, checked)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        LauncherPrefs.get(context).addListener(prefListener, ENABLE_MINUS_ONE)
        showEnabled(animate = false)
        loadApp()
    }

    override fun onDetachedFromWindow() {
        LauncherPrefs.get(context).removeListener(prefListener, ENABLE_MINUS_ONE)
        super.onDetachedFromWindow()
    }

    fun setCornerRadius(radius: Float) {
        (card.background.mutate() as GradientDrawable).cornerRadius = radius
    }

    fun loadApp() {
        val appContext = context.applicationContext
        MODEL_EXECUTOR.execute {
            val app = findApp(appContext)
            MAIN_EXECUTOR.execute { if (isAttachedToWindow) showApp(app) }
        }
    }

    private fun showApp(app: PackageItemInfo?) {
        if (app != null) {
            icon.setImageDrawable(app.newIcon(context))
            name.text = app.title
            switch.contentDescription = context.getString(R.string.left_page_switch, app.title)
        }
        if (isAvailable == (app != null)) return
        isAvailable = app != null
        onAvailabilityChanged()
    }

    private fun showEnabled(animate: Boolean) {
        val enabled = LauncherPrefs.get(context).get(ENABLE_MINUS_ONE)
        switch.isChecked = enabled
        if (!animate) switch.jumpDrawablesToCurrentState()
        val alpha = if (enabled) 1f else DISABLED_ALPHA
        card.animate().cancel()
        if (animate) card.animate().alpha(alpha).setDuration(FADE_MS) else card.alpha = alpha
    }

    private companion object {
        const val DISABLED_ALPHA = 0.38f
        const val FADE_MS = 150L

        fun findApp(context: Context): PackageItemInfo? {
            val user = Process.myUserHandle()
            if (
                !ApplicationInfoWrapper(context, GSA_PACKAGE, user).isInstalled() ||
                    HiddenApps.INSTANCE.get(context).isHidden(GSA_PACKAGE, user)
            ) {
                return null
            }
            return PackageItemInfo(GSA_PACKAGE, user).also {
                LauncherAppState.getInstance(context)
                    .iconCache
                    .getTitleAndIconForApp(it, DEFAULT_LOOKUP_FLAG)
            }
        }
    }
}
