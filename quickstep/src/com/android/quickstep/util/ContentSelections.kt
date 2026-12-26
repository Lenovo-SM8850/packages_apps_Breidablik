/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.util

import android.app.contentsuggestions.ContentSuggestionsManager
import android.app.contentsuggestions.SelectionsRequest
import android.content.ComponentName
import android.content.Context
import android.graphics.RectF
import android.os.Bundle
import androidx.annotation.UiThread
import androidx.annotation.VisibleForTesting
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import com.android.systemui.shared.recents.model.Task

/**
 * A word or an image on the snapshot of a task.
 *
 * @property text the word, with the space before it, or null for an image.
 * @property line the line of the word. Words of one line follow each other.
 * @property bounds the position in pixels of the snapshot.
 */
data class SelectableContent(val text: String?, val line: Int, val bounds: RectF) {
    val isImage: Boolean
        get() = text == null
}

/** Asks the content suggestions service of the system what is on the snapshot of a task. */
object ContentSelections {
    /** The service drops requests that it cannot handle without an answer. */
    private const val TIMEOUT_MS = 5000L

    private const val IMAGE_VERSION = 1
    private const val REQUEST_VERSION = 4
    private const val BUNDLE_VERSION = 3
    private const val INTERACTION_VERSION = 1
    private const val INTERACTION_SELECT_MODE = 6
    private const val CONTENT_TYPE_TEXT = 1
    private const val CONTENT_TYPE_IMAGE = 2

    /**
     * Finds the words and images on the stored snapshot of [task].
     *
     * @param callback called once on the main thread, with an empty list if nothing was found.
     */
    @UiThread
    fun request(context: Context, task: Task, callback: (List<SelectableContent>) -> Unit) {
        var isDone = false
        val finish = { contents: List<SelectableContent> ->
            if (!isDone) {
                isDone = true
                callback(contents)
            }
        }
        MAIN_EXECUTOR.handler.postDelayed({ finish(emptyList()) }, TIMEOUT_MS)

        val manager = context.getSystemService(ContentSuggestionsManager::class.java)
        val component = task.topActivity ?: task.key.component
        if (manager == null || component == null) {
            finish(emptyList())
            return
        }
        val taskId = task.key.id
        // The service matches the request to the image by this time.
        val time = System.currentTimeMillis()
        UI_HELPER_EXECUTOR.execute {
            manager.provideContextImage(taskId, createImageExtras(component, time))
            manager.suggestContentSelections(
                SelectionsRequest.Builder(taskId)
                    .setExtras(createRequestExtras(taskId, component, time))
                    .build(),
                UI_HELPER_EXECUTOR,
            ) { _, selections ->
                val contents = selections?.flatMap { parse(it.extras) }?.distinct() ?: emptyList()
                MAIN_EXECUTOR.execute { finish(contents) }
            }
        }
    }

    private fun createImageExtras(component: ComponentName, time: Long) =
        Bundle().apply {
            putInt("CONTEXT_IMAGE_BUNDLE_VERSION_KEY", IMAGE_VERSION)
            putBoolean("CONTEXT_IMAGE_PRIMARY_TASK_KEY", true)
            putString("CONTEXT_IMAGE_PACKAGE_NAME_KEY", component.packageName)
            putString("CONTEXT_IMAGE_ACTIVITY_NAME_KEY", component.className)
            putLong("CONTEXT_IMAGE_CAPTURE_TIME_MS_KEY", time)
            putLong("CAPTURE_TIME_MS", time)
        }

    private fun createRequestExtras(taskId: Int, component: ComponentName, time: Long) =
        Bundle().apply {
            putInt("Version", REQUEST_VERSION)
            putInt("BundleTypedVersion", BUNDLE_VERSION)
            putInt("TaskId", taskId)
            putString("PackageName", component.packageName)
            putString("ActivityName", component.className)
            putLong("CaptureTimestampMs", time)
            putBundle(
                "InteractionContext",
                Bundle().apply {
                    putInt("versionCode", INTERACTION_VERSION)
                    putBoolean("isPrimaryTask", true)
                    putBundle(
                        "interactionType",
                        Bundle().apply { putInt("value", INTERACTION_SELECT_MODE) },
                    )
                },
            )
        }

    /** Reads the words and images of an answer. The same words can be in several groups. */
    @VisibleForTesting
    fun parse(extras: Bundle): List<SelectableContent> =
        extras
            .getBundle("Contents")
            .getBundles("contentGroups")
            .flatMap { it.getBundles("contentRects") }
            .mapNotNull(::parseContent)
            .distinct()

    private fun parseContent(content: Bundle): SelectableContent? {
        val rect = content.getBundle("rect") ?: return null
        val left = rect.getFloat("left")
        val top = rect.getFloat("top")
        val bounds = RectF(left, top, left + rect.getFloat("width"), top + rect.getFloat("height"))
        if (bounds.isEmpty) return null
        return when (content.getBundle("contentType")?.getInt("value")) {
            CONTENT_TYPE_TEXT -> {
                val text = content.getString("text")
                if (text.isNullOrBlank()) null
                else SelectableContent(text, content.getInt("lineId"), bounds)
            }
            CONTENT_TYPE_IMAGE -> SelectableContent(null, 0, bounds)
            else -> null
        }
    }

    private fun Bundle?.getBundles(key: String): List<Bundle> =
        this?.getParcelableArrayList(key, Bundle::class.java) ?: emptyList()

    /** Joins words in reading order, with a line break where the line changes. */
    fun joinText(words: List<SelectableContent>): String = buildString {
        words.forEachIndexed { index, word ->
            val text = word.text ?: return@forEachIndexed
            val isLineStart = index == 0 || words[index - 1].line != word.line
            if (isLineStart && isNotEmpty()) append('\n')
            append(if (isLineStart) text.trimStart() else text)
        }
    }
}
