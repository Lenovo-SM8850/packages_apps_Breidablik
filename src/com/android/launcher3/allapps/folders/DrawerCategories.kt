/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.Context
import com.android.launcher3.R
import com.android.launcher3.flowerpot.Flowerpot
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.util.AppsListUtils

/** The categories that automatic folders of the app list are made of. */
interface CategorySource {
    /** The apps that have a category, by its key, which is the same in every language. */
    fun sort(apps: List<AppInfo>): Map<String, List<AppInfo>>

    /** The name of the category of [key] in the current language. */
    fun label(key: String): String
}

class DrawerCategories(private val context: Context) : CategorySource {

    override fun sort(apps: List<AppInfo>): Map<String, List<AppInfo>> {
        val others = context.getString(R.string.others_category_label)
        val pots = Flowerpot.Manager.getInstance(context)
        // The rules keep their last result, and both the app list and the model sort apps.
        return synchronized(pots) { AppsListUtils.categorizeAppsWithSystemAndGoogle(context, apps) }
            // Never fold leftovers into an "Others" folder.
            .filterKeys { it != others }
            .mapKeys { keyOf(it.key) }
    }

    override fun label(key: String): String =
        when (key) {
            SYSTEM_APPS -> context.getString(R.string.system_apps_category_label)
            GOOGLE_APPS -> context.getString(R.string.google_apps_category_label)
            else -> Flowerpot.Manager.getInstance(context).getPot(key, false)?.displayName ?: key
        }

    private fun keyOf(label: String): String =
        when (label) {
            context.getString(R.string.system_apps_category_label) -> SYSTEM_APPS
            context.getString(R.string.google_apps_category_label) -> GOOGLE_APPS
            else -> Flowerpot.Manager.getInstance(context).nameOf(label) ?: label
        }

    companion object {
        private const val SYSTEM_APPS = "system_apps"
        private const val GOOGLE_APPS = "google_apps"

        /** Whether [id] is one of an automatic folder, and of a category that exists. */
        fun isFolderId(context: Context, id: String): Boolean {
            val category = DrawerFolder.unchanged(id)?.category ?: return false
            return category == SYSTEM_APPS ||
                category == GOOGLE_APPS ||
                Flowerpot.Manager.getInstance(context).getPot(category, false) != null
        }
    }
}
