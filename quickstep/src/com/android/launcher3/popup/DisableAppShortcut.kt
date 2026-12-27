/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.popup

import android.Manifest
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.location.LocationManager
import android.os.SystemConfigManager
import android.os.UserManager
import android.provider.Telephony
import android.service.euicc.EuiccService
import android.telecom.TelecomManager
import android.util.Log
import android.view.View
import android.widget.Toast
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.R
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import com.android.launcher3.views.ActivityContext
import com.android.settingslib.Utils

/** A menu item, "Disable app", for apps of the system image that cannot be uninstalled. */
class DisableAppShortcut<T>
private constructor(
    target: T,
    itemInfo: ItemInfo,
    originalView: View,
    private val app: ApplicationInfo,
) :
    SystemShortcut<T>(
        R.drawable.ic_block_no_shadow,
        R.string.disable_app_label,
        target,
        itemInfo,
        originalView,
    ) where T : Context, T : ActivityContext {

    override fun isAppState() = true

    override fun onClick(view: View) {
        dismissTaskMenuView()
        AlertDialog.Builder(mTarget)
            .setTitle(mItemInfo.title)
            .setMessage(R.string.disable_app_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.disable_app_label) { _, _ -> disable() }
            .show()
    }

    private fun disable() {
        val context = mTarget.applicationContext
        val user = mItemInfo.user
        UI_HELPER_EXECUTOR.execute {
            try {
                context
                    .createContextAsUser(user, 0)
                    .packageManager
                    .setApplicationEnabledSetting(
                        app.packageName,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
                        0,
                    )
            } catch (e: RuntimeException) {
                // The system protects some packages, and the app may be gone by now.
                Log.w(TAG, "Cannot disable ${app.packageName}", e)
                MAIN_EXECUTOR.execute {
                    Toast.makeText(context, R.string.disable_app_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    companion object {
        private const val TAG = "DisableAppShortcut"
        private const val SETTINGS_PACKAGE = "com.android.settings"

        /** Returns null for items whose app is not offered for disabling in its app info either. */
        @JvmStatic
        fun <T> create(target: T, itemInfo: ItemInfo, originalView: View): SystemShortcut<T>?
            where T : Context, T : ActivityContext {
            val packageName = itemInfo.targetPackage
            if (itemInfo.itemType != ITEM_TYPE_APPLICATION || packageName == null) return null
            val app =
                try {
                    target
                        .getSystemService(LauncherApps::class.java)
                        ?.getApplicationInfo(packageName, 0, itemInfo.user)
                } catch (e: PackageManager.NameNotFoundException) {
                    null
                } ?: return null
            if (
                (app.flags and ApplicationInfo.FLAG_SYSTEM) == 0 ||
                    !app.enabled ||
                    app.enabledSetting ==
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED ||
                    !canDisable(target, app, itemInfo)
            ) {
                return null
            }
            return DisableAppShortcut(target, itemInfo, originalView, app)
        }

        private fun canDisable(
            context: Context,
            app: ApplicationInfo,
            itemInfo: ItemInfo,
        ): Boolean {
            val name = app.packageName
            val restrictions =
                context
                    .getSystemService(UserManager::class.java)!!
                    .getUserRestrictions(itemInfo.user)
            if (
                restrictions.getBoolean(UserManager.DISALLOW_APPS_CONTROL) ||
                    restrictions.getBoolean(UserManager.DISALLOW_UNINSTALL_APPS)
            ) {
                return false
            }
            val pm = context.createContextAsUser(itemInfo.user, 0).packageManager
            val packageInfo =
                try {
                    @Suppress("DEPRECATION") pm.getPackageInfo(name, PackageManager.GET_SIGNATURES)
                } catch (e: PackageManager.NameNotFoundException) {
                    return false
                }
            @Suppress("DEPRECATION")
            if (Utils.isSystemPackage(context.resources, pm, packageInfo)) return false
            if (
                context
                    .getSystemService(DevicePolicyManager::class.java)
                    ?.packageHasActiveAdmins(name, itemInfo.user.identifier) == true
            ) {
                return false
            }
            val telecom = context.getSystemService(TelecomManager::class.java)
            val inUse =
                setOf(
                    telecom?.defaultDialerPackage,
                    telecom?.systemDialerPackage,
                    Telephony.Sms.getDefaultSmsPackage(context),
                    pm.wellbeingPackageName,
                    context
                        .getSystemService(LocationManager::class.java)
                        ?.extraLocationControllerPackage,
                )
            if (name in inUse || providesEuicc(pm, name)) return false
            if (name == settingsIntelligence(context)) return false
            val homeApps = ArrayList<ResolveInfo>().also { pm.getHomeActivities(it) }
            if (homeApps.any { it.activityInfo.packageName == name }) return false
            return name !in
                context
                    .getSystemService(SystemConfigManager::class.java)!!
                    .preventUserDisablePackages
        }

        private fun providesEuicc(pm: PackageManager, name: String): Boolean =
            pm.checkPermission(Manifest.permission.WRITE_EMBEDDED_SUBSCRIPTIONS, name) ==
                PackageManager.PERMISSION_GRANTED &&
                pm.queryIntentServices(
                        Intent(EuiccService.EUICC_SERVICE_INTERFACE).setPackage(name),
                        PackageManager.MATCH_SYSTEM_ONLY,
                    )
                    .isNotEmpty()

        /** Read once, as it opens the resources of the settings app. */
        private var settingsIntelligence: String? = null

        private fun settingsIntelligence(context: Context): String? =
            settingsIntelligence
                ?: settingsIntelligencePackage(context).also { settingsIntelligence = it }

        /** The search of the settings app stops working without it. */
        private fun settingsIntelligencePackage(context: Context): String? =
            try {
                val res = context.packageManager.getResourcesForApplication(SETTINGS_PACKAGE)
                val id =
                    res.getIdentifier(
                        "config_settingsintelligence_package_name",
                        "string",
                        SETTINGS_PACKAGE,
                    )
                if (id == 0) null else res.getString(id)
            } catch (e: PackageManager.NameNotFoundException) {
                null
            }
    }
}
