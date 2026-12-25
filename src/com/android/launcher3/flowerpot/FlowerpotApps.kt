/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.flowerpot

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Handler
import android.os.UserHandle
import android.util.Log
import androidx.annotation.WorkerThread
import com.android.launcher3.flowerpot.rules.CategoryRules
import com.android.launcher3.util.PackageUserKey
import com.android.launcher3.util.SafeCloseable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The categories of the installed apps of every user. What only the system knows about an app is
 * looked up on the [model] thread and kept until its package changes. Safe to use on any thread.
 */
class FlowerpotApps(
    private val rules: CategoryRules,
    private val launcherApps: LauncherApps,
    private val packageManager: PackageManager,
    private val model: Handler,
) {
    /** [category] is null for an app that no rule matches. */
    private class Result(val category: String?)

    private val results: MutableMap<PackageUserKey, Result> = ConcurrentHashMap()
    private val listeners = CopyOnWriteArrayList<Runnable>()

    // The apps to look up, and whether to do that even if they have a result.
    private val requested = mutableMapOf<PackageUserKey, Boolean>()
    // Only used on the model thread.
    private var watching = false

    private val packageCallback =
        object : LauncherApps.Callback() {
            override fun onPackageAdded(packageName: String, user: UserHandle) =
                refresh(user, packageName)

            override fun onPackageChanged(packageName: String, user: UserHandle) =
                refresh(user, packageName)

            override fun onPackagesAvailable(
                vararg packageNames: String,
                user: UserHandle,
                replacing: Boolean,
            ) = refresh(user, *packageNames)

            override fun onPackageRemoved(packageName: String, user: UserHandle) {
                results.remove(PackageUserKey(packageName, user))
            }

            override fun onPackagesUnavailable(
                packageNames: Array<String>,
                user: UserHandle,
                replacing: Boolean,
            ) {}
        }

    /** Runs [listener] on the model thread after the category of an app has changed. */
    fun addListener(listener: Runnable): SafeCloseable {
        listeners.add(listener)
        return SafeCloseable { listeners.remove(listener) }
    }

    /** The category of the app as far as it is known now, or null. */
    fun categoryOf(app: PackageUserKey): String? {
        val result = results[app]
        return if (result != null) result.category else rules.categoryOf(app.mPackageName)
    }

    /** Looks up those of [apps] without a result: now on the model thread, or else soon on it. */
    fun load(apps: Collection<PackageUserKey>) {
        val missing = apps.filterTo(mutableSetOf(), ::isMissing)
        if (missing.isEmpty()) return
        if (model.looper.isCurrentThread) update(missing)
        else request(missing.associateWith { false })
    }

    /** Looks up all apps of [users], so that their categories come at once. */
    @WorkerThread
    fun loadAll(users: List<UserHandle>) {
        load(users.flatMap { user -> infos(null, user).keys.map { PackageUserKey(it, user) } })
    }

    private fun isMissing(app: PackageUserKey) =
        app !in results && !rules.isListed(app.mPackageName)

    private fun refresh(user: UserHandle, vararg packageNames: String) {
        request(
            packageNames
                .filterNot(rules::isListed)
                .associate { PackageUserKey(it, user) to true }
        )
    }

    private fun request(apps: Map<PackageUserKey, Boolean>) {
        if (apps.isEmpty()) return
        synchronized(requested) {
            val posted = requested.isNotEmpty()
            apps.forEach { (app, again) -> requested.merge(app, again, Boolean::or) }
            if (posted) return
        }
        // Never inline: a burst of package events ends in one update.
        model.post {
            val next =
                synchronized(requested) { requested.toMap().also { requested.clear() } }
            update(next.filter { (app, again) -> again || isMissing(app) }.keys)
        }
    }

    @WorkerThread
    private fun update(apps: Set<PackageUserKey>) {
        if (apps.isEmpty()) return
        if (!watching) {
            // Before the first lookup, so that no change after it is missed.
            watching = true
            launcherApps.registerCallback(packageCallback, model)
        }
        val found = mutableMapOf<PackageUserKey, Result>()
        for ((user, keys) in apps.groupBy { it.mUser }) {
            val only = keys.singleOrNull()?.mPackageName
            val infos = infos(only, user)
            val intents = intentCategories(only, user)
            for (key in keys) {
                val name = key.mPackageName
                // A disabled app keeps its category for the time when it is enabled again.
                if (name !in infos && key in results) continue
                found[key] = Result(rules.categoryOf(name, infos[name], intents[name]))
            }
        }
        val changed = found.any { (key, result) -> categoryOf(key) != result.category }
        results.putAll(found)
        if (changed) listeners.forEach { it.run() }
    }

    /** The launchable apps of [user] by their package names, or just the one of [packageName]. */
    private fun infos(packageName: String?, user: UserHandle): Map<String, ApplicationInfo> =
        lookUp(user, emptyList()) { launcherApps.getActivityList(packageName, user) }
            .associate { it.componentName.packageName to it.applicationInfo }

    /** The category by intent of the apps of [user], or just of the one of [packageName]. */
    private fun intentCategories(packageName: String?, user: UserHandle): Map<String, String> {
        val categories = mutableMapOf<String, String>()
        for ((intent, category) in rules.intents) {
            val query = Intent(intent).setPackage(packageName)
            lookUp(user, emptyList()) {
                    packageManager.queryIntentActivitiesAsUser(query, MATCH_FLAGS, user)
                }
                // An activity below the default priority only stands in for a real handler, such as
                // the home screen that Settings shows until the user is unlocked.
                .filter { it.priority >= 0 }
                .mapNotNull { it.activityInfo?.packageName }
                .forEach { categories.putIfAbsent(it, category) }
        }
        return categories
    }

    private inline fun <T> lookUp(user: UserHandle, otherwise: T, query: () -> T): T =
        try {
            query()
        } catch (e: SecurityException) {
            // The profile can be gone by now.
            Log.e(TAG, "Failed to look up the apps of $user", e)
            otherwise
        }

    private companion object {
        const val TAG = "FlowerpotApps"

        // The apps of a locked profile count as well.
        const val MATCH_FLAGS =
            PackageManager.MATCH_DIRECT_BOOT_AWARE or PackageManager.MATCH_DIRECT_BOOT_UNAWARE
    }
}
