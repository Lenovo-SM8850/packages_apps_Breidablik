/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.flowerpot.rules

import android.content.Intent
import android.content.pm.ApplicationInfo
import com.android.launcher3.flowerpot.Flowerpot
import java.util.Locale

/**
 * Decides on the one category of an app from the rules of all pots. An exact package rule comes
 * before what the app declares, that before the intents it handles, and those before the words in
 * its package name. Of several pots at the same level the first one in [ORDER] wins, but words
 * decide only if they all are of one pot.
 */
class CategoryRules(pots: Collection<Flowerpot>) {
    private val packages = mutableMapOf<String, String>()
    private val code = mutableListOf<Pair<CodeRules, String>>()
    private val words = mutableMapOf<String, MutableSet<String>>()

    /** The intents to find apps with and their categories, the one that wins first. */
    val intents: List<Pair<Intent, String>>

    init {
        val found = mutableListOf<Pair<Intent, String>>()
        for (pot in pots.sortedWith(compareBy({ rank(it.name) }, { it.name }))) {
            pot.ensureLoaded()
            for (rule in pot.rules) {
                when (rule) {
                    is Rules.Package -> packages.putIfAbsent(rule.filter, pot.name)
                    is Rules.CodeRule -> code.add(CodeRules.get(rule.rule, *rule.args) to pot.name)
                    is Rules.IntentAction -> found.add(Intent(rule.action) to pot.name)
                    is Rules.IntentCategory ->
                        found.add(Intent(Intent.ACTION_MAIN).addCategory(rule.category) to pot.name)
                    is Rules.Word -> words.getOrPut(rule.word) { mutableSetOf() }.add(pot.name)
                    is Rules.None,
                    is Rules.Version -> {}
                }
            }
        }
        intents = found
    }

    /** Whether the package name alone decides, whatever else is known about the app. */
    fun isListed(packageName: String): Boolean = packageName in packages

    /**
     * The name of the pot of [packageName], or null if it has none. [info] and [intentCategory],
     * the category of the first of [intents] that the app handles, are null while unknown.
     */
    fun categoryOf(
        packageName: String,
        info: ApplicationInfo? = null,
        intentCategory: String? = null,
    ): String? =
        packages[packageName]
            ?: info?.let { code.firstOrNull { (rule, _) -> rule.matches(it) }?.second }
            ?: intentCategory
            ?: categoryByWords(packageName)

    /**
     * Only whole words count, as in `org.example.MusicPlayer` or `org.example.music_player`. The
     * first two segments name the vendor, whose other apps can be anything, so they count only in a
     * name that has no more.
     */
    private fun categoryByWords(packageName: String): String? {
        val segments = packageName.split('.')
        val own = if (segments.size > 2) segments.drop(2) else segments
        return own.flatMap { it.split(WORD_BREAK) }
            .flatMapTo(mutableSetOf()) { words[it.lowercase(Locale.ROOT)].orEmpty() }
            .singleOrNull()
    }

    companion object {
        private val WORD_BREAK = Regex("[_-]|(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")

        /**
         * All pots, the most specific first: a game is more than entertainment, and a shop more
         * than lifestyle. A pot that is not listed comes last.
         */
        val ORDER =
            listOf(
                "GAME",
                "DATING",
                "COMICS",
                "WEATHER",
                "SPORTS",
                "PARENTING",
                "MEDICAL",
                "AUTO_AND_VEHICLES",
                "EVENTS",
                "FOOD_AND_DRINK",
                "HOUSE_AND_HOME",
                "BEAUTY",
                "SHOPPING",
                "FINANCE",
                "MAPS_AND_NAVIGATION",
                "TRAVEL_AND_LOCAL",
                "MUSIC",
                "VIDEO",
                "PHOTOGRAPHY",
                "ART_AND_DESIGN",
                "NEWS",
                "BOOKS_AND_REFERENCE",
                "EDUCATION",
                "SOCIAL",
                "COMMUNICATION",
                "HEALTH_AND_FITNESS",
                "BUSINESS",
                "PRODUCTIVITY",
                "ENTERTAINMENT",
                "LIFESTYLE",
                "PERSONALIZATION",
                "TOOLS",
                "LIBRARIES_AND_DEMO",
            )

        private fun rank(name: String): Int =
            ORDER.indexOf(name).let { if (it < 0) ORDER.size else it }
    }
}
