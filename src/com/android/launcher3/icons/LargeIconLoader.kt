/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.icons

import android.content.Context
import android.content.pm.LauncherApps
import android.os.UserHandle
import androidx.annotation.WorkerThread
import com.android.launcher3.Flags
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.Utilities
import com.android.launcher3.graphics.ThemeManager
import com.android.launcher3.icons.BaseIconFactory.IconOptions
import com.android.launcher3.icons.cache.IconLoadRequest
import com.android.launcher3.icons.cache.LauncherActivityCachingLogic
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.shortcuts.ShortcutKey
import com.android.launcher3.shortcuts.ShortcutRequest
import com.android.launcher3.util.CancellableTask
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.Themes
import java.util.function.Consumer

/**
 * Makes the icon of an item at a size above that of the icon cache. The result belongs to the
 * caller: the cache and its database only hold one size.
 */
object LargeIconLoader {

    /** Calls [callback] on the main thread, with null when only the cached icon is available. */
    @JvmStatic
    fun load(
        context: Context,
        info: WorkspaceItemInfo,
        sizePx: Int,
        callback: Consumer<BitmapInfo?>,
    ): CancellableTask<BitmapInfo?> {
        val task =
            CancellableTask<BitmapInfo?>({ load(context, info, sizePx) }, MAIN_EXECUTOR, callback)
        // Icon packs and dynamic icons can only be read on the thread of the icon cache.
        MODEL_EXECUTOR.execute(task)
        return task
    }

    @WorkerThread
    private fun load(context: Context, info: WorkspaceItemInfo, sizePx: Int): BitmapInfo? {
        val badge = info.bitmap.badgeInfo
        val density = LauncherAppState.getIDP(context).getLauncherIconDensity(sizePx)
        val icon =
            Factory(context, density, sizePx).use {
                when (info.itemType) {
                    Favorites.ITEM_TYPE_APPLICATION -> loadApp(context, info, it)
                    Favorites.ITEM_TYPE_DEEP_SHORTCUT -> loadShortcut(context, info, it)
                    else -> null
                }
            }
        return icon?.takeIf { !it.isLowRes }?.withBadgeInfo(badge)
    }

    // Like LauncherActivityCachingLogic, which always uses the factory of the cache.
    private fun loadApp(
        context: Context,
        info: WorkspaceItemInfo,
        factory: BaseIconFactory,
    ): BitmapInfo? {
        val activity =
            context
                .getSystemService(LauncherApps::class.java)
                ?.resolveActivity(info.intent, info.user) ?: return null
        val request =
            IconLoadRequest(
                context,
                activity,
                LauncherActivityCachingLogic,
                LauncherAppState.getInstance(context).iconCache,
                factory.fullResIconDpi,
            )
        val icon = request.getIcon(activity.activityInfo)
        if (request.isDefaultApplicationIcon(icon)) return null
        return factory.createBadgedIconBitmap(
            icon,
            IconOptions()
                .setUser(activity.user)
                .assumeFullBleedIcon(Utilities.ATLEAST_V && activity.activityInfo.isArchived)
                .setSourceHint(request.sourceHint),
        )
    }

    // Like CacheableShortcutCachingLogic.
    private fun loadShortcut(
        context: Context,
        info: WorkspaceItemInfo,
        factory: BaseIconFactory,
    ): BitmapInfo? {
        val shortcut =
            ShortcutKey.fromItemInfo(info)
                .buildRequest(context)
                .query(ShortcutRequest.ALL)
                .firstOrNull() ?: return null
        val icon =
            CacheableShortcutInfo.getIcon(context, shortcut, factory.fullResIconDpi) ?: return null
        val request =
            IconLoadRequest(
                context,
                CacheableShortcutInfo(shortcut, context),
                CacheableShortcutCachingLogic,
                LauncherAppState.getInstance(context).iconCache,
                factory.fullResIconDpi,
            )
        return factory.createBadgedIconBitmap(
            icon,
            IconOptions()
                .setExtractedColor(Themes.getColorAccent(context))
                .setSourceHint(request.sourceHint),
        )
    }

    private class Factory(context: Context, density: Int, sizePx: Int) :
        BaseIconFactory(
            context,
            density,
            sizePx,
            Flags.enableLauncherIconShapes(),
            ThemeManager.INSTANCE[context].themeController,
        ) {
        override fun getUserInfo(user: UserHandle) = UserCache.INSTANCE[context].getUserInfo(user)
    }
}
