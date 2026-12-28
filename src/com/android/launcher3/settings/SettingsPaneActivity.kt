/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.settings

import android.content.Intent
import android.os.Bundle
import androidx.window.embedding.ActivityEmbeddingController
import androidx.window.embedding.RuleController
import androidx.window.embedding.SplitAttributes.SplitType.Companion.SPLIT_TYPE_EXPAND
import androidx.window.embedding.SplitController
import androidx.window.embedding.SplitInfo
import com.android.launcher3.R
import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** A page of the settings. The first one stays beside the others where there is room for both. */
abstract class SettingsPaneActivity : CollapsingToolbarBaseActivity() {

    private var scope: CoroutineScope? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        if (!hasRules) {
            hasRules = true
            RuleController.getInstance(this)
                .setRules(RuleController.parseRules(this, R.xml.split_configuration))
        }
        super.onCreate(savedInstanceState)
        activities += this
    }

    override fun onStart() {
        super.onStart()
        val splits = SplitController.getInstance(this).splitInfoList(this)
        scope =
            CoroutineScope(Job() + Dispatchers.Main.immediate).apply {
                launch { splits.collect { onSplitsChanged(it) } }
            }
    }

    override fun onStop() {
        scope?.cancel()
        scope = null
        super.onStop()
    }

    override fun onDestroy() {
        activities -= this
        super.onDestroy()
    }

    private fun onSplitsChanged(splits: List<SplitInfo>) {
        val split =
            splits.lastOrNull {
                it.splitAttributes.splitType != SPLIT_TYPE_EXPAND &&
                    activities.any { page ->
                        page is SettingsActivity && page in it.primaryActivityStack
                    }
            }
        if (this is SettingsActivity) {
            onPagesBesideChanged(
                activities
                    .filter { split != null && it in split.secondaryActivityStack }
                    .map { it.javaClass.name }
            )
        } else if (isOpenedFromFirstPage()) {
            // The first page is still there, so there is nothing to go back to.
            val isBeside = split != null && this in split.secondaryActivityStack
            actionBar?.setDisplayHomeAsUpEnabled(!isBeside)
            actionBar?.setHomeButtonEnabled(!isBeside)
        }
    }

    /** Opens a page from a link, in the place of this one as its entry on the first page does. */
    fun openPage(intent: Intent) {
        // Started from here it would be on top of this page, with both marked as open.
        val firstPage =
            if (isInPane()) activities.find { it is SettingsActivity && it.taskId == taskId }
            else null
        (firstPage ?: this).startActivity(intent)
    }

    /** Tells the first page the class names of the pages that are open beside it. */
    protected open fun onPagesBesideChanged(pages: List<String>) {}

    /** Whether the first page has an entry for this one. */
    protected open fun isOpenedFromFirstPage() = true

    /** Whether this shares its window with another activity, which can be of another app. */
    protected fun isInPane() =
        ActivityEmbeddingController.getInstance(this).isActivityEmbedded(this)

    override fun startActivity(intent: Intent, options: Bundle?) {
        // Other apps would get the narrow pane of this page.
        if (isInPane() && intent.component?.packageName != packageName) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        super.startActivity(intent, options)
    }

    companion object {
        // The rules belong to the process. Both are only used on the main thread.
        private var hasRules = false
        private val activities = mutableListOf<SettingsPaneActivity>()
    }
}
