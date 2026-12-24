/*
 * Copyright (C) 2021 The Android Open Source Project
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
package com.android.quickstep.util

import android.content.Context
import android.graphics.Rect
import android.os.UserHandle
import com.android.launcher3.icons.BitmapInfo
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.AppPairInfo
import com.android.launcher3.model.data.TaskItemInfo
import com.android.launcher3.model.data.WorkspaceItemFactory
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.views.ActivityContext
import com.android.quickstep.views.TaskViewType
import com.android.systemui.shared.recents.model.Task
import com.android.wm.shell.shared.split.SplitBounds
import java.util.Objects

/**
 * An abstract class for creating [Task] containers that can be [SingleTask]s, [SplitTask]s, or
 * [DesktopTask]s in the recent tasks list.
 */
abstract class GroupTask(
    val tasks: List<Task>,
    val displayId: Int,
    @JvmField val taskViewType: TaskViewType,
) {

    /** Icons for each of the [tasks]. */
    val bitmapInfos = MutableList<BitmapInfo?>(tasks.size) { null }

    fun containsTask(taskId: Int) = tasks.any { it.key.id == taskId }

    /**
     * Returns true if a task in this group has a package name that matches the given `packageName`.
     */
    fun containsPackage(packageName: String?) = tasks.any { it.key.packageName == packageName }

    /** Returns true if a task in this group has the given displayId. */
    fun matchesDisplayId(displayId: Int) = displayId == this.displayId.safeDisplayId

    /**
     * Returns true if a task in this group has a package name that matches the given `packageName`,
     * and its user ID matches the given `userId`.
     */
    fun containsPackage(packageName: String?, userId: Int) =
        tasks.any { it.key.packageName == packageName && it.key.userId == userId }

    fun isEmpty() = tasks.isEmpty()

    /** Creates a copy of this instance */
    abstract fun copy(): GroupTask

    override fun equals(o: Any?): Boolean {
        if (this === o) return true
        if (o !is GroupTask) return false
        return taskViewType == o.taskViewType && tasks == o.tasks
    }

    override fun hashCode() = Objects.hash(tasks, taskViewType)
}

/** A [Task] container that must contain exactly one task in the recent tasks list. */
class SingleTask(task: Task) :
    GroupTask(listOf(task), task.key.displayId, TaskViewType.SINGLE), WorkspaceItemFactory {

    val task: Task
        get() = tasks[0]

    override fun copy() = SingleTask(task)

    override fun toString() = "type=$taskViewType task=$task"

    override fun equals(o: Any?): Boolean {
        if (this === o) return true
        if (o !is SingleTask) return false
        return super.equals(o)
    }

    companion object {
        /** Creates a [TaskItemInfo] using the information of the SingleTask */
        fun createTaskItemInfo(task: SingleTask, wif: WorkspaceItemInfo): TaskItemInfo {
            // TODO: b/344657629 - Support GroupTask in addition to SingleTask.
            return TaskItemInfo(task.task.key.id, wif)
        }
    }

    override fun hashCode() = super.hashCode()

    override fun makeWorkspaceItem(context: Context): WorkspaceItemInfo? {
        val activityContext: ActivityContext = ActivityContext.lookupContext(context)
        val allApps: Array<AppInfo> = activityContext.activityComponent.appsStore.apps
        val taskUser = UserHandle.of(task.key.userId)
        val taskComponentName = task.key.component

        val foundAppInfo =
            allApps.firstOrNull { it.user == taskUser && it.targetComponent == taskComponentName }
                ?: allApps.firstOrNull {
                    it.user == taskUser && it.targetPackage == taskComponentName.packageName
                }

        return foundAppInfo?.makeWorkspaceItem(context)
    }
}

/** The first two tasks are the launch targets for the outer split branches. */
class SplitTask
private constructor(tasks: List<Task>, val splitBounds: SplitBounds?, val leafBounds: List<Rect>) :
    GroupTask(tasks, tasks.first().key.displayId, TaskViewType.GROUPED) {
    constructor(
        task1: Task,
        task2: Task,
        splitBounds: SplitBounds?,
    ) : this(listOf(task1, task2), splitBounds, emptyList())

    val isMultiSplit: Boolean
        get() = tasks.size > 2

    companion object {
        fun fromLeaves(tasks: List<Task>, split: SplitBounds?, bounds: List<Rect>): SplitTask? {
            if (split == null || tasks.size < 3 || tasks.size != bounds.size) return null
            val ids = tasks.map { it.key.id }
            if (ids[0] != split.leftTopTaskId || ids[1] != split.rightBottomTaskId) return null
            val expected = split.leftTopTaskIds + split.rightBottomTaskIds
            if (expected.size != ids.size || expected.toSet() != ids.toSet()) return null
            if (ids.distinct().size != ids.size) return null
            bounds.forEachIndexed { i, rect ->
                val branch =
                    when (ids[i]) {
                        in split.leftTopTaskIds -> split.leftTopBounds
                        in split.rightBottomTaskIds -> split.rightBottomBounds
                        else -> return null
                    }
                if (rect.isEmpty || !branch.contains(rect)) return null
                if ((0 until i).any { Rect.intersects(bounds[it], rect) }) return null
            }
            return SplitTask(tasks.toList(), split, bounds.map { Rect(it) })
        }
    }

    // The card keeps both outer representatives first. Shell launches in leaf order.
    val leafIndices: List<Int>
        get() {
            if (!isMultiSplit || splitBounds == null) return tasks.indices.toList()
            return (splitBounds.leftTopTaskIds + splitBounds.rightBottomTaskIds).map { id ->
                tasks.indexOfFirst { it.key.id == id }
            }
        }

    val savedShape: Int?
        get() {
            val split = splitBounds ?: return null
            if (split.threeColumnGroup && tasks.size == 3) return AppPairInfo.THREE_COLUMNS
            return when (split.leftTopTaskIds.size to split.rightBottomTaskIds.size) {
                2 to 2 -> AppPairInfo.FOUR
                2 to 1 -> AppPairInfo.FIRST_HALF_SPLIT
                1 to 2 -> AppPairInfo.SECOND_HALF_SPLIT
                else -> null
            }
        }

    fun matchesRepresentatives(ids: IntArray): Boolean =
        isMultiSplit &&
            ids.size == 2 &&
            ids.contains(tasks[0].key.id) &&
            ids.contains(tasks[1].key.id)

    val topLeftTask: Task
        get() =
            when {
                splitBounds == null -> tasks[0]
                splitBounds.leftTopTaskId == tasks[0].key.id -> tasks[0]
                else -> tasks[1]
            }

    val bottomRightTask: Task
        get() = if (topLeftTask == tasks[0]) tasks[1] else tasks[0]

    override fun copy() = SplitTask(tasks, splitBounds, leafBounds.map { Rect(it) })

    override fun toString() =
        "type=$taskViewType topLeftTask=$topLeftTask bottomRightTask=$bottomRightTask"

    override fun equals(o: Any?): Boolean {
        if (this === o) return true
        if (o !is SplitTask) return false
        if (splitBounds != o.splitBounds || leafBounds != o.leafBounds) return false
        return super.equals(o)
    }

    override fun hashCode() = Objects.hash(super.hashCode(), splitBounds, leafBounds)

    /**
     * Converts the task to an [AppPairInfo] instance.
     *
     * The result is the minimum data needed to utilize `AppPairIcon` for this task.
     */
    fun toAppPairInfo(): AppPairInfo {
        val shape = if (isMultiSplit) savedShape else null
        return AppPairInfo(
            leafIndices.mapIndexed { position, index ->
                val task = tasks[index]
                WorkspaceItemInfo().apply {
                    // The icon reads the shape from the rank, as it does for saved groups.
                    if (shape != null) rank = (position shl 16) + shape
                    intent = task.key.baseIntent
                    user = UserHandle.of(task.key.userId)
                    title = task.title
                    this@SplitTask.bitmapInfos[index]?.let { bitmap = it }
                }
            }
        )
    }
}
