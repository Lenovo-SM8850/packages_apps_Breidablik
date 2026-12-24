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

package com.android.launcher3.model.data

import android.content.Context
import android.icu.text.ListFormatter
import com.android.launcher3.LauncherSettings
import com.android.launcher3.LauncherSettings.Favorites.DESKTOP_ICON_FLAG
import com.android.launcher3.R
import com.android.launcher3.icons.IconCache
import com.android.launcher3.logger.LauncherAtom
import com.android.launcher3.util.ContentWriter
import com.android.launcher3.util.window.WindowManagerProxy.MIN_TABLET_WIDTH
import com.android.launcher3.views.ActivityContext

/** A type of app collection that launches multiple apps into split screen. */
class AppPairInfo() : CollectionInfo() {
    companion object {
        const val MIN_ITEMS = 2
        const val MAX_ITEMS = 4

        // Low 16 bits of a member rank. Keep these outside Shell's snap positions.
        const val FIRST_HALF_SPLIT = 0x100
        const val SECOND_HALF_SPLIT = 0x101
        const val THREE_COLUMNS = 0x102
        const val FOUR = 0x103

        private const val SHAPE_MASK = 0xFFFF

        /** Bit of [options]: the user chose the title, so it does not follow the app names. */
        private const val FLAG_CUSTOM_TITLE = 0x1

        @JvmStatic fun hasValidItemCount(count: Int) = count in MIN_ITEMS..MAX_ITEMS

        /** A pair starts on any display, a larger group only on a large one. */
        @JvmStatic
        fun fitsSmallestWidth(count: Int, smallestWidthDp: Int) =
            count <= MIN_ITEMS || smallestWidthDp >= MIN_TABLET_WIDTH
    }

    private var contents = mutableListOf<WorkspaceItemInfo>()

    /** The stored options of this app pair. */
    var options = 0

    val hasCustomTitle: Boolean
        get() = options and FLAG_CUSTOM_TITLE != 0 && !title.isNullOrBlank()

    init {
        itemType = LauncherSettings.Favorites.ITEM_TYPE_APP_GROUP
    }

    /** Convenience constructor, calls primary constructor and init block */
    constructor(apps: List<WorkspaceItemInfo>) : this() {
        apps.forEach(this::add)
    }

    /** Creates a new AppPairInfo that is a copy of the provided one. */
    constructor(appPairInfo: AppPairInfo) : this() {
        contents = appPairInfo.contents.toMutableList()
        options = appPairInfo.options
        copyFrom(appPairInfo)
    }

    /** Adds an element to the contents ArrayList. */
    override fun add(item: ItemInfo) {
        if (item !is WorkspaceItemInfo) {
            throw RuntimeException("tried to add an illegal type into an app pair")
        }

        contents.add(item)
        if (contents.size > 1 && contents[contents.lastIndex - 1].rank > item.rank) {
            contents.sortBy { it.rank }
        }
    }

    /** Returns the app pair's member apps as an ArrayList of [ItemInfo]. */
    override fun getContents(): List<ItemInfo> = contents.map { it }

    /** Returns the app pair's member apps as an ArrayList of [WorkspaceItemInfo]. */
    override fun getAppContents(): List<WorkspaceItemInfo> = contents

    /** Returns the first app in the pair. */
    fun getFirstApp() = contents[0]

    /** Returns the second app in the pair. */
    fun getSecondApp() = contents[1]

    /** One of the shape constants for three or four apps, or the snap position of a pair. */
    val groupShape: Int
        get() = getFirstApp().rank and SHAPE_MASK

    /** Returns if either of the app pair members is currently disabled. */
    override fun isDisabled() = anyMatch { it.isDisabled }

    /** Checks if member apps are launchable at the current screen size. */
    fun isLaunchable(context: Context): Pair<Boolean, Boolean> {
        return Pair(
            isMemberLaunchable(context, getFirstApp()),
            contents.drop(1).all { isMemberLaunchable(context, it) },
        )
    }

    /** Checks if one member app is launchable at the current screen size. */
    fun isMemberLaunchable(context: Context, app: WorkspaceItemInfo): Boolean {
        val smallestWidthDp = context.resources.configuration.smallestScreenWidthDp
        if (!fitsSmallestWidth(contents.size, smallestWidthDp)) return false
        val isTablet =
            (ActivityContext.lookupContext(context) as ActivityContext)
                .getDeviceProfile()
                .deviceProperties
                .isLargeScreen
        return isTablet || !app.isNonResizeable
    }

    /** Fetches high-res icons for member apps if needed. */
    fun fetchHiResIconsIfNeeded(iconCache: IconCache) {
        getAppContents()
            .filter { it.matchingLookupFlag.isVisuallyLessThan(DESKTOP_ICON_FLAG) }
            .forEach { iconCache.getTitleAndIcon(it, DESKTOP_ICON_FLAG) }
    }

    /**
     * App pairs will report itself as "disabled" (for accessibility) if either of the following is
     * true:
     * 1) One of the member WorkspaceItemInfos is disabled (i.e. the app software itself is paused
     *    or can't be launched for some other reason).
     * 2) One of the member apps can't be launched due to screen size requirements.
     */
    fun shouldReportDisabled(context: Context): Boolean {
        return isDisabled || isLaunchable(context).let { !it.first || !it.second }
    }

    fun formatTitle(context: Context, pattern: Int): String {
        val remaining =
            if (contents.size == 2) getSecondApp().title
            else
                ListFormatter.getInstance(context.resources.configuration.locales[0])
                    .format(contents.drop(1).map { it.title ?: "" })
        return context.getString(pattern, getFirstApp().title, remaining)
    }

    /** Sets the title that the user chose, or goes back to the app names if it is null. */
    fun setCustomTitle(context: Context, customTitle: String?) {
        if (customTitle != null) {
            options = options or FLAG_CUSTOM_TITLE
            title = customTitle
        } else {
            options = options and FLAG_CUSTOM_TITLE.inv()
            generateTitle(context)
        }
    }

    override fun onAddToDatabase(writer: ContentWriter) {
        super.onAddToDatabase(writer)
        writer.put(LauncherSettings.Favorites.OPTIONS, options)
    }

    fun generateTitle(context: Context): CharSequence? {
        if (hasCustomTitle) return title
        title =
            contents
                .map { it.title?.toString().orEmpty() }
                .reduce { names, name ->
                    context.getString(R.string.app_pair_default_title, names, name)
                }
        return title
    }

    /** Generates an ItemInfo for logging. */
    override fun buildProto(cInfo: CollectionInfo?, context: Context): LauncherAtom.ItemInfo {
        val appPairIcon = LauncherAtom.FolderIcon.newBuilder().setCardinality(contents.size)
        appPairIcon.setLabelInfo(title.toString())
        return getDefaultItemInfoBuilder(context)
            .setFolderIcon(appPairIcon)
            .setRank(rank)
            .setContainerInfo(getContainerInfo())
            .build()
    }
}
