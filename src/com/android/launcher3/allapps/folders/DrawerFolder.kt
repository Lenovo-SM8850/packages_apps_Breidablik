/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.ComponentName
import com.android.launcher3.model.data.FolderInfo
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

enum class UserType {
    MAIN,
    WORK,
    CLONE,
}

data class FolderApp(val component: ComponentName, val serial: Long, val type: UserType)

/**
 * A user folder, or what the user changed about the automatic folder of [category]. The latter
 * holds the apps added by hand in [apps] and has no [title] unless the user typed one.
 */
data class DrawerFolder(
    val id: String,
    val title: String?,
    val manualTitle: Boolean,
    val color: Int,
    val work: Boolean,
    val apps: List<FolderApp>,
    val category: String? = null,
    val excluded: List<FolderApp> = emptyList(),
    val shape: Int = FolderInfo.SHAPE_DEFAULT,
) {
    /** Whether something would be lost without this entry. */
    internal val isKept: Boolean
        get() =
            apps.isNotEmpty() ||
                category != null &&
                    (manualTitle ||
                        color != FolderInfo.COLOR_DEFAULT ||
                        shape != FolderInfo.SHAPE_DEFAULT ||
                        excluded.isNotEmpty())

    companion object {
        private const val AUTOMATIC_PREFIX = "auto:"
        private const val WORK_SUFFIX = ":work"

        fun automaticId(category: String, work: Boolean): String =
            AUTOMATIC_PREFIX + category + if (work) WORK_SUFFIX else ""

        fun isAutomaticId(id: String): Boolean = id.startsWith(AUTOMATIC_PREFIX)

        /**
         * [text] if it is a well-formed id of an automatic or a user folder, or null. This does not
         * tell whether there is such a folder.
         */
        @JvmStatic
        fun idOrNull(text: String?): String? =
            text?.takeIf { unchanged(it) != null || isUserId(it) }

        private fun isUserId(text: String): Boolean =
            runCatching { UUID.fromString(text).toString() == text }.getOrDefault(false)

        /** The automatic folder of [id] without any change, or null if [id] is not one. */
        fun unchanged(id: String): DrawerFolder? {
            if (!isAutomaticId(id)) return null
            val category = id.removePrefix(AUTOMATIC_PREFIX).removeSuffix(WORK_SUFFIX)
            if (category.isEmpty()) return null
            return DrawerFolder(
                id,
                null,
                false,
                FolderInfo.COLOR_DEFAULT,
                id.endsWith(WORK_SUFFIX),
                emptyList(),
                category,
            )
        }
    }
}

object FolderJson {
    fun encode(folders: List<DrawerFolder>): String {
        val entries = JSONArray()
        for (folder in folders) {
            val entry =
                JSONObject()
                    .put("id", folder.id)
                    .put("title", folder.title ?: JSONObject.NULL)
                    .put("manual", folder.manualTitle)
                    .put("color", folder.color)
                    .put("work", folder.work)
                    .put("apps", encodeApps(folder.apps))
            folder.category?.let { entry.put("category", it) }
            if (folder.shape != FolderInfo.SHAPE_DEFAULT) entry.put("shape", folder.shape)
            if (folder.excluded.isNotEmpty()) entry.put("excluded", encodeApps(folder.excluded))
            entries.put(entry)
        }
        return JSONObject().put("format", 1).put("folders", entries).toString()
    }

    private fun encodeApps(apps: List<FolderApp>): JSONArray {
        val items = JSONArray()
        for (app in apps) {
            items.put(
                JSONObject()
                    .put("c", app.component.flattenToString())
                    .put("u", app.serial)
                    .put("t", app.type.name.lowercase())
            )
        }
        return items
    }

    fun decode(text: String, onSkipped: () -> Unit): List<DrawerFolder>? {
        if (text.isEmpty()) return emptyList()
        return runCatching {
                val tokens = JSONTokener(text)
                val root = JSONObject(tokens)
                require(tokens.nextClean() == '\u0000' && root.get("format") == 1)
                val entries = root.getJSONArray("folders")
                val ids = mutableSetOf<String>()
                buildList<DrawerFolder> {
                        for (i in 0 until entries.length()) {
                            val entry = entries.optJSONObject(i) ?: continue
                            val id = entry.opt("id") as? String ?: continue
                            if (id.isBlank() || id in ids) continue
                            val work = entry.opt("work") as? Boolean ?: continue
                            val manual = entry.opt("manual") as? Boolean ?: continue
                            val color =
                                (entry.opt("color") as? Int)?.takeIf {
                                    it in 0 until FolderInfo.COLOR_COUNT
                                } ?: FolderInfo.COLOR_DEFAULT
                            val shape =
                                (entry.opt("shape") as? Int)?.takeIf {
                                    it in 0..FolderInfo.SHAPE_MAX
                                } ?: FolderInfo.SHAPE_DEFAULT
                            val category = entry.opt("category") as? String
                            if (category != null && id != DrawerFolder.automaticId(category, work))
                                continue
                            val items = entry.optJSONArray("apps") ?: continue
                            val apps = decodeApps(items, work).distinct()
                            if (apps.size != items.length()) onSkipped()
                            val removed = entry.optJSONArray("excluded")
                            val excluded = removed?.let { decodeApps(it, work) }.orEmpty()
                            if (removed != null && excluded.size != removed.length()) onSkipped()
                            val title = entry.opt("title") as? String
                            val folder =
                                DrawerFolder(
                                    id,
                                    title.takeIf { category == null || manual },
                                    manual,
                                    color,
                                    work,
                                    apps,
                                    category,
                                    excluded,
                                    shape,
                                )
                            if (!folder.isKept) continue
                            ids.add(id)
                            add(folder)
                        }
                    }
                    .also { if (it.size != entries.length()) onSkipped() }
            }
            .getOrNull()
    }

    private fun decodeApps(items: JSONArray, work: Boolean): List<FolderApp> =
        (0 until items.length()).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            val component =
                ComponentName.unflattenFromString(item.optString("c")) ?: return@mapNotNull null
            val serial = item.opt("u")?.toString()?.toLongOrNull() ?: return@mapNotNull null
            val type =
                UserType.values().find { it.name.equals(item.optString("t"), true) }
                    ?: return@mapNotNull null
            if (serial < 0 || work != (type == UserType.WORK)) return@mapNotNull null
            FolderApp(component, serial, type)
        }
}
