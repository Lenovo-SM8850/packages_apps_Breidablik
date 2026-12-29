/*
 * Copyright (C) 2025 The Android Open Source Project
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
import android.util.SparseArray
import androidx.core.util.putAll
import androidx.core.util.valueIterator
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.Utilities.firstPagePinnedItemEnabled
import com.android.launcher3.Workspace
import com.android.launcher3.model.HomePages
import com.android.launcher3.model.WidgetStackRows
import com.android.launcher3.util.IntArray
import com.android.launcher3.util.IntSet
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.Stream
import java.util.stream.StreamSupport

/**
 * An immutable representation of all the workspace items (shortcuts, folders, widgets and predicted
 * items)
 */
sealed class WorkspaceData : Iterable<ItemInfo> {

    /** Desktop widget id to ordered member row ids, excluding the anchor itself. */
    abstract val widgetStacks: Map<Int, List<Int>>

    internal open val awaitingLoad: Boolean
        get() = false

    fun isStackWidget(widget: LauncherAppWidgetInfo): Boolean =
        widget.id in widgetStacks || widgetStacks[widget.container]?.contains(widget.id) == true

    /** Stack members keep their old coordinates. Only the anchor places them on the workspace. */
    fun widgetPlacement(widget: LauncherAppWidgetInfo): LauncherAppWidgetInfo =
        if (widget.container > 0 && isStackWidget(widget))
            get(widget.container) as? LauncherAppWidgetInfo ?: widget
        else widget

    protected fun collectWidgetStacks(): Map<Int, List<Int>> {
        val members = mutableMapOf<Int, MutableList<LauncherAppWidgetInfo>>()
        for (item in this) {
            if (item !is LauncherAppWidgetInfo || item.container <= 0) continue
            val anchor = get(item.container) as? LauncherAppWidgetInfo ?: continue
            if (anchor.container != CONTAINER_DESKTOP) continue
            members.getOrPut(anchor.id) { mutableListOf() }.add(item)
        }
        return buildMap {
            for ((anchor, items) in members) {
                items.sortWith(compareBy({ WidgetStackRows.position(it.options) }, { it.id }))
                put(anchor, buildList { items.mapTo(this) { it.id } })
            }
        }
    }

    /** Creates an array of valid workspace screens: those with items and the kept ones. */
    fun collectWorkspaceScreens(context: Context): IntArray {
        val screenSet = IntSet()
        forEach { if (it.container == CONTAINER_DESKTOP) screenSet.add(it.screenId) }
        if (firstPagePinnedItemEnabled(context) || screenSet.isEmpty) {
            screenSet.add(Workspace.FIRST_SCREEN_ID)
        }
        screenSet.addAll(HomePages(context).kept())
        return screenSet.array
    }

    /** Returns the [ItemInfo] associated with the [id] or null */
    abstract operator fun get(id: Int): ItemInfo?

    fun stream(): Stream<ItemInfo> = StreamSupport.stream(spliterator(), false)

    /** Version determines the uniqueness per model load cycle */
    abstract val version: Int
    /** Number of times, this data has been modified */
    abstract val modificationId: Int

    /**
     * Returns the predicted items for the provided [containerId] or an empty list id no such
     * container exists
     */
    fun getPredictedContents(containerId: Int): List<ItemInfo> =
        get(containerId).let { if (it is PredictedContainerInfo) it.getContents() else null }
            ?: emptyList()

    /** Returns an immutable copy of the dataset */
    abstract fun copy(): WorkspaceData

    override fun equals(other: Any?): Boolean {
        return other is WorkspaceData &&
            other.version == version &&
            other.modificationId == modificationId
    }

    /** A mutable implementation of [WorkspaceData] */
    class MutableWorkspaceData : WorkspaceData() {

        val itemsIdMap = SparseArray<ItemInfo>()

        internal override var awaitingLoad = false
            private set

        @Volatile
        override var widgetStacks: Map<Int, List<Int>> = emptyMap()
            private set

        override var version: Int = VERSION_COUNTER.incrementAndGet()

        override var modificationId: Int = 0

        override fun iterator() = itemsIdMap.valueIterator()

        override fun get(id: Int): ItemInfo? = itemsIdMap.get(id)

        /** Keep the published stacks even if the loader stops and queued writes follow. */
        internal fun clearForReload() {
            awaitingLoad = true
            itemsIdMap.clear()
            version = VERSION_COUNTER.incrementAndGet()
            modificationId = 0
        }

        /** Replaces the existing dataset with [items] */
        fun replaceDataMap(items: SparseArray<ItemInfo>) {
            clearForReload()
            itemsIdMap.putAll(items)
            widgetStacks = collectWidgetStacks()
            awaitingLoad = false
        }

        /** Performs some modification on the dataset and updates the [modificationId] */
        fun modifyItems(block: SparseArray<ItemInfo>.() -> Unit) {
            block.invoke(itemsIdMap)
            if (!awaitingLoad) widgetStacks = collectWidgetStacks()
            modificationId++
        }

        override fun copy(): WorkspaceData =
            ImmutableWorkspaceData(version, modificationId, itemsIdMap)
    }

    /** An immutable implementation of [WorkspaceData] */
    class ImmutableWorkspaceData(
        override val version: Int,
        override val modificationId: Int,
        items: SparseArray<ItemInfo>,
    ) : WorkspaceData() {

        private val itemsIdMap = items.clone()

        override val widgetStacks = collectWidgetStacks()

        override fun iterator() = itemsIdMap.valueIterator()

        override fun get(id: Int): ItemInfo? = itemsIdMap.get(id)

        override fun copy(): WorkspaceData = this
    }

    companion object {
        private val VERSION_COUNTER = AtomicInteger(1)
    }
}
