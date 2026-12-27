/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.util

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.UserHandle
import com.android.launcher3.R
import com.android.launcher3.model.HiddenApps
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.pm.UserCache

/** The app that a home screen gesture opens, with the serial number of its user. */
data class GestureApp(val component: ComponentName, val serial: Long) {

    fun encode(): String = component.flattenToString() + SEPARATOR + serial

    companion object {
        // Neither a package nor a class name can have it.
        private const val SEPARATOR = '#'

        fun decode(value: String): GestureApp? {
            val component =
                ComponentName.unflattenFromString(value.substringBeforeLast(SEPARATOR, ""))
            val serial = value.substringAfterLast(SEPARATOR, "").toLongOrNull()
            return if (component == null || serial == null) null else GestureApp(component, serial)
        }

        /**
         * Returns the app stored as [value], or null if it cannot be opened now: it is not
         * installed, disabled or hidden from the launcher, or its profile is private, absent or
         * paused.
         */
        @JvmStatic
        fun find(context: Context, value: String): AppInfo? {
            val app = decode(value) ?: return null
            val packageName = app.component.packageName
            val users = UserCache.INSTANCE.get(context).userManagerState
            val user =
                users.userProfiles.find { users.getUserInfo(it).userSerial == app.serial }
                    ?: return null
            if (
                users.getUserInfo(user).isPrivate ||
                    users.isUserQuiet(user) ||
                    HiddenApps.INSTANCE.get(context).isHidden(packageName, user)
            ) {
                return null
            }
            val activities =
                context
                    .getSystemService(LauncherApps::class.java)
                    ?.getActivityList(packageName, user) ?: return null
            // An update can rename the only activity of an app. A disabled one is still in the
            // package, and no other one takes its place.
            val activity =
                activities.find { it.componentName == app.component }
                    ?: activities.singleOrNull()?.takeUnless {
                        isInPackage(context, app.component, user)
                    }
                    ?: return null
            return AppInfo(context, activity, user).apply {
                title = CustomAppNameStore.getCustomName(context, this) ?: activity.label
            }
        }

        /** Whether the package of [component] still has it, enabled or not. */
        private fun isInPackage(
            context: Context,
            component: ComponentName,
            user: UserHandle,
        ): Boolean =
            try {
                context
                    .createContextAsUser(user, 0)
                    .packageManager
                    .getActivityInfo(
                        component,
                        PackageManager.MATCH_DISABLED_COMPONENTS or
                            PackageManager.MATCH_DIRECT_BOOT_AWARE or
                            PackageManager.MATCH_DIRECT_BOOT_UNAWARE,
                    )
                true
            } catch (e: PackageManager.NameNotFoundException) {
                false
            }

        /** The name of the app stored as [value], or that it is not available. */
        @JvmStatic
        fun getName(context: Context, value: String): String =
            find(context, value)?.title?.toString()
                ?: context.getString(R.string.activity_not_available)
    }
}
