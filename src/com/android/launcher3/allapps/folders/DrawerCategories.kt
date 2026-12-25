/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.Context
import androidx.annotation.WorkerThread
import com.android.launcher3.R
import com.android.launcher3.flowerpot.Flowerpot
import com.android.launcher3.flowerpot.FlowerpotApps
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_SYSTEM_YES
import com.android.launcher3.pm.UserCache
import com.android.launcher3.util.PackageUserKey
import com.android.launcher3.util.SafeCloseable

/** The categories that automatic folders of the app list are made of. */
interface CategorySource {
    /**
     * The apps that have a category, by its key, which is the same in every language. Off the model
     * thread this never waits for the system, so a new app can move once it has been looked up.
     */
    fun sort(apps: List<AppInfo>): Map<String, List<AppInfo>>

    /** The name of the category of [key] in the current language. */
    fun label(key: String): String

    /** Looks up all apps, so that the first [sort] after it has the final result. */
    @WorkerThread fun prepare() {}

    /** Runs [listener] on the model thread when [sort] can have a new result for the same apps. */
    @WorkerThread fun addListener(listener: Runnable): SafeCloseable = SafeCloseable {}
}

class DrawerCategories(
    private val context: Context,
    private val installed: () -> FlowerpotApps = { Flowerpot.Manager.getInstance(context).apps },
) : CategorySource {

    override fun sort(apps: List<AppInfo>): Map<String, List<AppInfo>> {
        val known = installed()
        val keys = apps.mapNotNull { app -> PackageUserKey.fromItemInfo(app)?.let { app to it } }
        known.load(keys.map { it.second })
        val sorted = mutableMapOf<String, MutableList<AppInfo>>()
        for ((app, key) in keys) {
            // An app without any category stays loose.
            val category = known.categoryOf(key) ?: leftoverCategory(app, key) ?: continue
            sorted.getOrPut(category) { mutableListOf() }.add(app)
        }
        return sorted
    }

    private fun leftoverCategory(app: AppInfo, key: PackageUserKey): String? =
        when {
            key.mPackageName.startsWith("com.google.") -> GOOGLE_APPS
            app.runtimeStatusFlags and FLAG_SYSTEM_YES != 0 -> SYSTEM_APPS
            else -> null
        }

    override fun label(key: String): String =
        when (key) {
            SYSTEM_APPS -> context.getString(R.string.system_apps_category_label)
            GOOGLE_APPS -> context.getString(R.string.google_apps_category_label)
            else -> Flowerpot.Manager.getInstance(context).getPot(key, false)?.displayName ?: key
        }

    override fun prepare() {
        val users = UserCache.INSTANCE.get(context).userManagerState
        // Apps of the private space are in no folder.
        installed().loadAll(users.userProfiles.filterNot { users.getUserInfo(it).isPrivate })
    }

    override fun addListener(listener: Runnable): SafeCloseable = installed().addListener(listener)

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
