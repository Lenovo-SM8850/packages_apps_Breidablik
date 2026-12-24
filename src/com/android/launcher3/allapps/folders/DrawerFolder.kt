/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.ComponentName
import com.android.launcher3.model.data.FolderInfo
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

enum class UserType {
    MAIN,
    WORK,
    CLONE,
}

data class FolderApp(val component: ComponentName, val serial: Long, val type: UserType)

data class DrawerFolder(
    val id: String,
    val title: String?,
    val manualTitle: Boolean,
    val color: Int,
    val work: Boolean,
    val apps: List<FolderApp>,
)

internal object FolderJson {
    fun encode(folders: List<DrawerFolder>): String {
        val entries = JSONArray()
        for (folder in folders) {
            val apps = JSONArray()
            for (app in folder.apps) {
                apps.put(
                    JSONObject()
                        .put("c", app.component.flattenToString())
                        .put("u", app.serial)
                        .put("t", app.type.name.lowercase())
                )
            }
            entries.put(
                JSONObject()
                    .put("id", folder.id)
                    .put("title", folder.title ?: JSONObject.NULL)
                    .put("manual", folder.manualTitle)
                    .put("color", folder.color)
                    .put("work", folder.work)
                    .put("apps", apps)
            )
        }
        return JSONObject().put("format", 1).put("folders", entries).toString()
    }

    fun decode(text: String, onSkipped: () -> Unit): List<DrawerFolder>? {
        if (text.isEmpty()) return emptyList()
        return runCatching {
                val tokens = JSONTokener(text)
                val root = JSONObject(tokens)
                require(tokens.nextClean() == '\u0000' && root.get("format") == 1)
                val entries = root.getJSONArray("folders")
                val ids = mutableSetOf<String>()
                val seen = mutableSetOf<FolderApp>()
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
                            val items = entry.optJSONArray("apps") ?: continue
                            val apps =
                                (0 until items.length()).mapNotNull { index ->
                                    val item = items.optJSONObject(index) ?: return@mapNotNull null
                                    val component =
                                        ComponentName.unflattenFromString(item.optString("c"))
                                            ?: return@mapNotNull null
                                    val serial =
                                        item.opt("u")?.toString()?.toLongOrNull()
                                            ?: return@mapNotNull null
                                    val type =
                                        UserType.values().find {
                                            it.name.equals(item.optString("t"), true)
                                        } ?: return@mapNotNull null
                                    if (serial < 0 || work != (type == UserType.WORK))
                                        return@mapNotNull null
                                    FolderApp(component, serial, type).takeIf(seen::add)
                                }
                            if (apps.size != items.length()) onSkipped()
                            if (apps.isEmpty()) continue
                            ids.add(id)
                            add(
                                DrawerFolder(
                                    id,
                                    entry.opt("title") as? String,
                                    manual,
                                    color,
                                    work,
                                    apps,
                                )
                            )
                        }
                    }
                    .also { if (it.size != entries.length()) onSkipped() }
            }
            .getOrNull()
    }
}
