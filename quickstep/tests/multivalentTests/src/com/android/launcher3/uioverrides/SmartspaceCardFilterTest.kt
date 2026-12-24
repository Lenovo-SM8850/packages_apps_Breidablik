/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.uioverrides

import android.app.smartspace.SmartspaceAction
import android.app.smartspace.SmartspaceTarget
import android.app.smartspace.uitemplatedata.BaseTemplateData
import android.app.smartspace.uitemplatedata.Text
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.UserHandle
import android.widget.RemoteViews
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class SmartspaceCardFilterTest {

    private val lockedUsers = mutableSetOf<UserHandle>()
    private val unavailableUsers = mutableSetOf<UserHandle>()
    private val hiddenPackages = mutableSetOf<String>()

    private fun select(vararg targets: SmartspaceTarget) =
        SmartspaceCardFilter.select(
                targets.toList(),
                NOW,
                isDeviceLocked = { it in lockedUsers },
                isUserAvailable = { it !in unavailableUsers },
                isAppHidden = { packageName, _ -> packageName in hiddenPackages },
            )
            .map { it.smartspaceTargetId }

    private fun target(
        id: String,
        title: String = "Title $id",
        feature: Int = SmartspaceTarget.FEATURE_CALENDAR,
        user: UserHandle = USER,
        configure: SmartspaceTarget.Builder.() -> Unit = {},
    ): SmartspaceTarget =
        SmartspaceTarget.Builder(id, ComponentName("provider", "Provider"), user)
            .setFeatureType(feature)
            .setHeaderAction(SmartspaceAction.Builder("header", title).build())
            .apply(configure)
            .build()

    /** A target with nothing to show but a layout, from a placeholder component. */
    private fun remoteViewsTarget(
        id: String,
        feature: Int = SmartspaceTarget.FEATURE_CALENDAR,
        user: UserHandle = USER,
        configure: SmartspaceTarget.Builder.() -> Unit = {},
    ): SmartspaceTarget =
        SmartspaceTarget.Builder(id, ComponentName("package_name", "class_name"), user)
            .setFeatureType(feature)
            .setRemoteViews(remoteViews())
            .apply(configure)
            .build()

    // RemoteViews can only be created for an installed package.
    private fun remoteViews() = RemoteViews(ownPackage, android.R.layout.simple_list_item_1)

    private val ownPackage: String
        get() = InstrumentationRegistry.getInstrumentation().targetContext.packageName

    private fun templateData(type: Int, title: String, subtitle: String) =
        BaseTemplateData.Builder(type)
            .setPrimaryItem(subItem(title))
            .setSubtitleItem(subItem(subtitle))
            .build()

    private fun subItem(text: String) =
        BaseTemplateData.SubItemInfo.Builder().setText(Text.Builder(text).build()).build()

    private fun openAction(packageName: String, user: UserHandle? = null) =
        SmartspaceAction.Builder("open", "Open")
            .setIntent(Intent().setComponent(ComponentName(packageName, "Main")))
            .setUserHandle(user)
            .build()

    @Test
    fun cardsKeepTheReceivedOrder() {
        val first = target("first") { setScore(0.1f) }
        val second = target("second") { setScore(0.9f) }

        assertThat(select(first, second)).containsExactly("first", "second").inOrder()
    }

    @Test
    fun repeatedCardIsShownOnce() {
        assertThat(select(target("a"), target("b"), target("a")))
            .containsExactly("a", "b")
            .inOrder()
    }

    @Test
    fun cardsWithTheSameContentAreShownOnce() {
        assertThat(
                select(
                    target("a", title = "Event"),
                    target("b", title = "Event"),
                    target("c", title = "Other"),
                    target("d", title = "Event", user = PROFILE),
                )
            )
            .containsExactly("a", "c", "d")
            .inOrder()
    }

    @Test
    fun contentOfOtherPagesIsSkipped() {
        assertThat(
                select(
                    target("weather", feature = SmartspaceTarget.FEATURE_WEATHER),
                    target("timer", feature = SmartspaceTarget.FEATURE_TIMER),
                    target("alarm", feature = SmartspaceTarget.FEATURE_UPCOMING_ALARM),
                    target("alert", feature = SmartspaceTarget.FEATURE_WEATHER_ALERT),
                )
            )
            .containsExactly("alert")
    }

    @Test
    fun cardWithoutTitleIsSkipped() {
        assertThat(select(target("blank", title = " "))).isEmpty()
    }

    @Test
    fun cardWithOwnLayoutIsSkipped() {
        val slice = target("slice") { setSliceUri(Uri.parse("content://provider/slice")) }
        val combined =
            target("combined") {
                setTemplateData(
                    templateData(SmartspaceTarget.UI_TEMPLATE_COMBINED_CARDS, "Title", "Subtitle")
                )
            }

        assertThat(select(slice, combined)).isEmpty()
    }

    @Test
    fun cardWithOnlyRemoteViewsIsKeptInOrder() {
        assertThat(
                select(
                    target("first"),
                    remoteViewsTarget("second"),
                    target("third"),
                    remoteViewsTarget("fourth"),
                    remoteViewsTarget("second"),
                )
            )
            .containsExactly("first", "second", "third", "fourth")
            .inOrder()
    }

    @Test
    fun cardWithTitleAndRemoteViewsIsShownOnce() {
        assertThat(select(target("both") { setRemoteViews(remoteViews()) })).containsExactly("both")
    }

    @Test
    fun remoteViewsOfOtherPagesAreSkipped() {
        assertThat(
                select(
                    remoteViewsTarget("weather", SmartspaceTarget.FEATURE_WEATHER),
                    remoteViewsTarget("date", SmartspaceTarget.FEATURE_STEP_DATE),
                    remoteViewsTarget("alarm", SmartspaceTarget.FEATURE_UPCOMING_ALARM),
                    remoteViewsTarget("timer", SmartspaceTarget.FEATURE_TIMER),
                    remoteViewsTarget("stopwatch", SmartspaceTarget.FEATURE_STOPWATCH),
                    remoteViewsTarget("remote", SmartspaceTarget.FEATURE_CROSS_DEVICE_TIMER),
                    remoteViewsTarget("media", SmartspaceTarget.FEATURE_MEDIA),
                )
            )
            .isEmpty()
    }

    @Test
    fun expiredOrFutureRemoteViewsAreSkipped() {
        assertThat(
                select(
                    remoteViewsTarget("expired") { setExpiryTimeMillis(NOW - 1) },
                    remoteViewsTarget("future") { setCreationTimeMillis(NOW + 1) },
                    remoteViewsTarget("active") {
                        setCreationTimeMillis(NOW - 1)
                        setExpiryTimeMillis(NOW + 1)
                    },
                )
            )
            .containsExactly("active")
    }

    @Test
    fun sensitiveRemoteViewsAreSkippedWhileLocked() {
        val sensitive = remoteViewsTarget("sensitive") { setSensitive(true) }
        assertThat(select(sensitive, remoteViewsTarget("other")))
            .containsExactly("sensitive", "other")

        lockedUsers += USER

        assertThat(select(sensitive, remoteViewsTarget("other"))).containsExactly("other")
    }

    @Test
    fun remoteViewsOfUnavailableUserAreSkipped() {
        unavailableUsers += PROFILE

        assertThat(select(remoteViewsTarget("profile", user = PROFILE), remoteViewsTarget("own")))
            .containsExactly("own")
    }

    @Test
    fun remoteViewsOfHiddenAppAreSkipped() {
        val card = remoteViewsTarget("card")
        assertThat(select(card)).containsExactly("card")

        hiddenPackages += ownPackage

        assertThat(select(card, target("other"))).containsExactly("other")
    }

    @Test
    fun sensitiveCardIsSkippedWhileLocked() {
        val sensitive = target("sensitive") { setSensitive(true) }
        assertThat(select(sensitive, target("other"))).containsExactly("sensitive", "other")

        lockedUsers += USER

        assertThat(select(sensitive, target("other"))).containsExactly("other")
    }

    @Test
    fun cardOfUnavailableUserIsSkipped() {
        unavailableUsers += PROFILE

        assertThat(
                select(
                    target("profile", user = PROFILE),
                    target("opensProfile") { setBaseAction(openAction("app", PROFILE)) },
                    target("own"),
                )
            )
            .containsExactly("own")
    }

    @Test
    fun cardOfHiddenAppIsSkipped() {
        hiddenPackages += "hidden"

        assertThat(
                select(
                    target("hidden") { setBaseAction(openAction("hidden")) },
                    target("shown") { setBaseAction(openAction("shown")) },
                )
            )
            .containsExactly("shown")
    }

    @Test
    fun cardIsShownFromCreationToExpiry() {
        val upcoming = target("upcoming") { setCreationTimeMillis(NOW + 20) }
        val expiring = target("expiring") { setExpiryTimeMillis(NOW) }
        val expired = target("expired") { setExpiryTimeMillis(NOW - 1) }
        val targets = listOf(upcoming, expiring, expired)

        assertThat(select(*targets.toTypedArray())).containsExactly("expiring")
        assertThat(SmartspaceCardFilter.getNextChange(targets, NOW)).isEqualTo(NOW + 1)
        assertThat(SmartspaceCardFilter.getNextChange(targets, NOW + 1)).isEqualTo(NOW + 20)
        assertThat(SmartspaceCardFilter.getNextChange(targets, NOW + 20)).isNull()
    }

    @Test
    fun templateTextComesBeforeHeaderText() {
        val template =
            target("template", title = "Header") {
                setTemplateData(
                    templateData(SmartspaceTarget.UI_TEMPLATE_DEFAULT, "Title", "Subtitle")
                )
            }
        val header = target("header", title = "Header")

        assertThat(SmartspaceCardFilter.getTitle(template).toString()).isEqualTo("Title")
        assertThat(SmartspaceCardFilter.getSubtitle(template).toString()).isEqualTo("Subtitle")
        assertThat(SmartspaceCardFilter.getTitle(header).toString()).isEqualTo("Header")
        assertThat(SmartspaceCardFilter.getSubtitle(header)).isNull()
    }

    private companion object {
        const val NOW = 1_000L
        val USER: UserHandle = UserHandle.of(0)
        val PROFILE: UserHandle = UserHandle.of(10)
    }
}
