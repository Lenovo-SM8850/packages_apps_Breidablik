/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.flowerpot.rules

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import com.android.launcher3.flowerpot.Flowerpot
import com.android.launcher3.flowerpot.parser.FlowerpotReader
import com.android.launcher3.util.LauncherMultivalentJUnit
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(LauncherMultivalentJUnit::class)
class CategoryRulesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun pot(name: String, vararg lines: String) =
        Flowerpot(context, name) {
            val text = (listOf("$1") + lines).joinToString("\n")
            rules.addAll(FlowerpotReader(text.byteInputStream()).readRules())
        }

    private fun info(declared: Int, flags: Int = 0) =
        ApplicationInfo().apply {
            category = declared
            this.flags = flags
        }

    private val shipped by lazy {
        CategoryRules(Flowerpot.Manager.getInstance(context).getAllPots())
    }

    @Test
    fun strongerKindOfRuleWins() {
        val rules =
            CategoryRules(
                listOf(pot("TOOLS", "org.app"), pot("NEWS", "&category|news"), pot("MUSIC"))
            )
        val news = info(ApplicationInfo.CATEGORY_NEWS)
        assertThat(rules.categoryOf("org.app", news, "MUSIC")).isEqualTo("TOOLS")
        assertThat(rules.categoryOf("org.other", news, "MUSIC")).isEqualTo("NEWS")
        assertThat(rules.categoryOf("org.other", info(-1), "MUSIC")).isEqualTo("MUSIC")
        assertThat(rules.categoryOf("org.other", info(-1), null)).isNull()
        assertThat(rules.categoryOf("org.other")).isNull()
    }

    @Test
    fun specificPotWins_unknownPotsLastByName() {
        val names = listOf("A_NEW", "ENTERTAINMENT", "TOOLS", "VIDEO", "B_NEW", "GAME")
        fun best(vararg pots: String) =
            CategoryRules(names.filter { it in pots }.map { pot(it, "org.app") })
                .categoryOf("org.app")
        assertThat(best("ENTERTAINMENT", "VIDEO", "GAME")).isEqualTo("GAME")
        assertThat(best("ENTERTAINMENT", "VIDEO")).isEqualTo("VIDEO")
        assertThat(best("A_NEW", "TOOLS")).isEqualTo("TOOLS")
        assertThat(best("B_NEW", "A_NEW")).isEqualTo("A_NEW")
    }

    @Test
    fun wordsAreTheWeakestRule() {
        val rules = CategoryRules(listOf(pot("NEWS", "&category|news"), pot("MUSIC", "~music")))
        val news = info(ApplicationInfo.CATEGORY_NEWS)
        assertThat(rules.categoryOf("org.example.music")).isEqualTo("MUSIC")
        assertThat(rules.categoryOf("org.example.music", news)).isEqualTo("NEWS")
        assertThat(rules.categoryOf("org.example.music", info(-1), "TOOLS")).isEqualTo("TOOLS")
    }

    @Test
    fun shippedRules_words() {
        fun word(name: String) = shipped.categoryOf("org.example.$name")
        assertThat(word("bank")).isEqualTo("FINANCE")
        assertThat(word("mobile.MyBankApp")).isEqualTo("FINANCE")
        assertThat(word("my_bank")).isEqualTo("FINANCE")
        assertThat(word("my-bank")).isEqualTo("FINANCE")
        assertThat(word("XYZBank")).isEqualTo("FINANCE")
        assertThat(word("BANK")).isEqualTo("FINANCE")
        assertThat(word("bankrupt")).isNull()
        assertThat(word("databank")).isNull()
        assertThat(word("photoshop")).isNull()
        // Two words of one category, and words of different ones.
        assertThat(word("music.radio")).isEqualTo("MUSIC")
        assertThat(word("music.news")).isNull()
        assertThat(word("file.browser")).isNull()
        // The part of the vendor counts only if there is no other.
        assertThat(shipped.categoryOf("ru.mail.something")).isNull()
        assertThat(shipped.categoryOf("org.weather")).isEqualTo("WEATHER")
    }

    @Test
    fun intentsAreInTheOrderOfPots() {
        val rules =
            CategoryRules(listOf(pot("TOOLS", ":action.A"), pot("COMMUNICATION", ";category.B")))
        assertThat(rules.intents.map { it.second })
            .containsExactly("COMMUNICATION", "TOOLS")
            .inOrder()
        assertThat(rules.intents[0].first.categories).containsExactly("category.B")
        assertThat(rules.intents[1].first.action).isEqualTo("action.A")
    }

    @Test
    fun orderHasEveryShippedPot() {
        assertThat(CategoryRules.ORDER)
            .containsExactlyElementsIn(context.assets.list(Flowerpot.ASSETS_PATH)!!.toList())
        fun assertBefore(first: String, second: String) =
            assertThat(CategoryRules.ORDER.indexOf(first))
                .isLessThan(CategoryRules.ORDER.indexOf(second))
        assertBefore("GAME", "VIDEO")
        assertBefore("VIDEO", "ENTERTAINMENT")
        assertBefore("SOCIAL", "COMMUNICATION")
        assertBefore("SHOPPING", "LIFESTYLE")
        assertBefore("BEAUTY", "LIFESTYLE")
        assertBefore("MEDICAL", "HEALTH_AND_FITNESS")
        assertBefore("PHOTOGRAPHY", "PERSONALIZATION")
    }

    @Test
    fun shippedRules_declaredCategories() {
        fun declared(category: Int) = shipped.categoryOf("org.example", info(category))
        assertThat(declared(ApplicationInfo.CATEGORY_GAME)).isEqualTo("GAME")
        assertThat(declared(ApplicationInfo.CATEGORY_AUDIO)).isEqualTo("MUSIC")
        assertThat(declared(ApplicationInfo.CATEGORY_VIDEO)).isEqualTo("VIDEO")
        assertThat(declared(ApplicationInfo.CATEGORY_IMAGE)).isEqualTo("PHOTOGRAPHY")
        assertThat(declared(ApplicationInfo.CATEGORY_SOCIAL)).isEqualTo("SOCIAL")
        assertThat(declared(ApplicationInfo.CATEGORY_NEWS)).isEqualTo("NEWS")
        assertThat(declared(ApplicationInfo.CATEGORY_MAPS)).isEqualTo("MAPS_AND_NAVIGATION")
        assertThat(declared(ApplicationInfo.CATEGORY_PRODUCTIVITY)).isEqualTo("PRODUCTIVITY")
        assertThat(declared(ApplicationInfo.CATEGORY_ACCESSIBILITY)).isEqualTo("TOOLS")
        assertThat(declared(ApplicationInfo.CATEGORY_UNDEFINED)).isNull()
        val game = info(ApplicationInfo.CATEGORY_VIDEO, ApplicationInfo.FLAG_IS_GAME)
        assertThat(shipped.categoryOf("org.example", game)).isEqualTo("GAME")
    }

    @Test
    fun shippedRules_intents() {
        fun action(name: String) =
            shipped.intents.filter { it.first.action == name }.map { it.second }
        fun category(name: String) =
            shipped.intents.filter { it.first.hasCategory(name) }.map { it.second }
        assertThat(category("android.intent.category.APP_BROWSER")).containsExactly("COMMUNICATION")
        assertThat(action("android.intent.action.WEB_SEARCH")).containsExactly("TOOLS")
        assertThat(action("android.intent.action.SET_WALLPAPER")).isEmpty()
        assertThat(action("android.intent.action.SEARCH")).isEmpty()
        assertThat(action("android.intent.action.OPEN_DOCUMENT")).isEmpty()
    }
}
