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

import android.content.Context
import android.content.pm.LauncherApps
import android.os.Process
import android.os.UserHandle
import com.android.launcher3.flowerpot.parser.FlowerpotReader
import com.android.launcher3.flowerpot.rules.CategoryRules
import com.android.launcher3.flowerpot.rules.Rules
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.PackageUserKey
import java.io.InputStream
import java.util.Locale

/**
 * A ruleset for an app category. Ported from Lawnchair; drives the category folders of the app
 * list. Rule files ship as APK assets under `assets/flowerpot/<CODENAME>`.
 */
class Flowerpot(
    private val context: Context,
    val name: String,
    private val loader: Flowerpot.() -> Unit,
) {

    private val labelId by lazy {
        context.resources.getIdentifier(
            "category_${name.lowercase(Locale.ROOT)}",
            "string",
            context.packageName,
        )
    }

    /** The name in the current language, which can change while the process lives. */
    val displayName: String
        get() = if (labelId != 0) context.getString(labelId) else beautifyName(name)

    private var loaded = false
    val rules: MutableSet<Rules> = mutableSetOf()
    val size get() = rules.size

    @Synchronized
    fun ensureLoaded() {
        if (!loaded) {
            loader(this)
            loaded = true
        }
    }

    private fun loadFromInputStream(inputStream: InputStream) {
        rules.addAll(FlowerpotReader(inputStream).readRules())
    }

    companion object {
        /** Load a flowerpot from an assets file. */
        fun fromAssets(context: Context, path: String, name: String): Flowerpot =
            Flowerpot(context, name) {
                context.assets.open(path).use { loadFromInputStream(it) }
            }

        /** The current Flowerpot format version. */
        const val VERSION_CURRENT = Version.AZALEA

        /** List of all currently supported versions. */
        val SUPPORTED_VERSIONS = arrayOf(VERSION_CURRENT)

        /** Path relative to assets/ to the directory containing the shipped flowerpot files. */
        const val ASSETS_PATH = "flowerpot"

        private fun beautifyName(name: String): String =
            name.replace('_', ' ').lowercase(Locale.getDefault())
                .split(" ")
                .joinToString(" ") { word ->
                    word.replaceFirstChar {
                        if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
                    }
                }
    }

    object Version {
        /**
         * Azalea - the very first version of the format.
         */
        const val AZALEA = 1
    }

    /** Loads all pots from assets. */
    class Manager private constructor(private val context: Context) {

        private val pots = mutableMapOf<String, Flowerpot>()

        init {
            loadAssets()
        }

        private fun loadAssets() {
            context.assets.list(ASSETS_PATH)?.forEach {
                pots.getOrPut(it) {
                    fromAssets(context, "$ASSETS_PATH/$it", it)
                }
            }
        }

        fun getPot(name: String, forceLoad: Boolean = true) = pots[name]?.apply {
            if (forceLoad) ensureLoaded()
        }

        fun getAllPots() = pots.values

        /** The categories of the installed apps. The first use loads all pots. */
        val apps by lazy {
            FlowerpotApps(
                CategoryRules(pots.values),
                context.getSystemService(LauncherApps::class.java)!!,
                context.packageManager,
                MODEL_EXECUTOR.handler,
            )
        }

        /** The name of the category of [packageName] as far as it is known now, or null. */
        fun categoryOf(
            packageName: String,
            user: UserHandle = Process.myUserHandle(),
        ): String? =
            apps.categoryOf(PackageUserKey(packageName, user))?.let { pots[it]?.displayName }

        companion object {
            @Volatile
            private var instance: Manager? = null

            @JvmStatic
            fun getInstance(context: Context): Manager =
                instance ?: synchronized(this) {
                    instance ?: Manager(context.applicationContext).also { instance = it }
                }
        }
    }
}
