/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.app.AxSandboxManager
import android.content.Context
import android.database.ContentObserver
import android.os.UserHandle
import android.provider.Settings
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.pm.UserCache
import com.android.launcher3.util.DaggerSingletonObject
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.SafeCloseable
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/** Apps that the user hides from the launcher in Sandbox. */
@LauncherAppSingleton
class HiddenApps
@Inject
constructor(@ApplicationContext private val context: Context, private val userCache: UserCache) {

    private val packages = ConcurrentHashMap<UserHandle, Set<String>>()

    fun getPackages(user: UserHandle): Set<String> = packages.computeIfAbsent(user, ::query)

    fun isHidden(packageName: String?, user: UserHandle): Boolean =
        packageName != null && packageName in getPackages(user)

    /** Calls [onChanged] on the model thread whenever an app was hidden or shown again. */
    fun observe(onChanged: () -> Unit): SafeCloseable {
        val observer =
            object : ContentObserver(MODEL_EXECUTOR.handler) {
                override fun onChange(selfChange: Boolean) {
                    // The configuration holds unrelated Sandbox state too.
                    val users = userCache.userProfiles
                    val changed = users.filter { packages.put(it, query(it)) != packages[it] }
                    if (changed.isNotEmpty()) onChanged()
                }
            }
        val resolver = context.contentResolver
        resolver.registerContentObserver(
            Settings.Secure.getUriFor(AxSandboxManager.SETTING_SANDBOX_CONFIG),
            false, /* notifyForDescendants */
            observer,
            UserHandle.USER_SYSTEM,
        )
        return SafeCloseable { resolver.unregisterContentObserver(observer) }
    }

    private fun query(user: UserHandle): Set<String> {
        val manager = context.getSystemService(AxSandboxManager::class.java) ?: return emptySet()
        return manager.getHiddenPackages(user.identifier).toSet() +
            manager.getHiddenFromLauncherPackages(user.identifier)
    }

    companion object {
        @JvmField val INSTANCE = DaggerSingletonObject(LauncherAppComponent::getHiddenApps)
    }
}
