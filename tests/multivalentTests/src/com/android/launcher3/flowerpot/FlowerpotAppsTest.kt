/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.flowerpot

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.UserHandle
import androidx.test.core.app.ApplicationProvider
import com.android.launcher3.allapps.folders.DrawerCategories
import com.android.launcher3.flowerpot.parser.FlowerpotReader
import com.android.launcher3.flowerpot.rules.CategoryRules
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_SYSTEM_YES
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.LauncherMultivalentJUnit
import com.android.launcher3.util.PackageUserKey
import com.android.launcher3.util.TestUtil
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@RunWith(LauncherMultivalentJUnit::class)
class FlowerpotAppsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val main = UserHandle.of(0)
    private val work = UserHandle.of(10)

    /** What is installed, with the category that the app declares. */
    private val installed = mutableMapOf<PackageUserKey, Int>()
    /** The apps that handle the intent of the rules, with their priority. */
    private val handlers = mutableMapOf<PackageUserKey, Int>()

    private val launcherApps = mock<LauncherApps>()
    private val packageManager = mock<PackageManager>()
    private val changes = AtomicInteger()
    private val apps =
        FlowerpotApps(
            CategoryRules(
                listOf(
                    pot("NEWS", "listed.news", "&category|news"),
                    pot("MUSIC", "&category|audio"),
                    pot("COMMUNICATION", ":mail"),
                )
            ),
            launcherApps,
            packageManager,
            MODEL_EXECUTOR.handler,
        )

    private fun pot(name: String, vararg lines: String) =
        Flowerpot(context, name) {
            val text = (listOf("$1") + lines).joinToString("\n")
            rules.addAll(FlowerpotReader(text.byteInputStream()).readRules())
        }

    private fun activity(app: PackageUserKey, declared: Int): LauncherActivityInfo {
        val info = ApplicationInfo().apply { category = declared }
        return mock {
            on { componentName } doReturn ComponentName(app.mPackageName, "Main")
            on { applicationInfo } doReturn info
        }
    }

    @Before
    fun setUp() {
        doAnswer { call ->
                val name = call.getArgument<String?>(0)
                val user = call.getArgument<UserHandle>(1)
                installed
                    .filterKeys { it.mUser == user && (name == null || it.mPackageName == name) }
                    .map { (app, declared) -> activity(app, declared) }
            }
            .whenever(launcherApps)
            .getActivityList(anyOrNull(), any())
        doAnswer { call ->
                val name = call.getArgument<Intent>(0).`package`
                val user = call.getArgument<UserHandle>(2)
                handlers
                    .filterKeys { it.mUser == user && (name == null || it.mPackageName == name) }
                    .map { (app, order) ->
                        ResolveInfo().apply {
                            priority = order
                            activityInfo = ActivityInfo().apply { packageName = app.mPackageName }
                        }
                    }
            }
            .whenever(packageManager)
            .queryIntentActivitiesAsUser(any<Intent>(), any<Int>(), any<UserHandle>())
        apps.addListener { changes.incrementAndGet() }
    }

    private fun app(name: String, user: UserHandle = main) = PackageUserKey(name, user)

    private fun drain() = TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {}

    private fun verifyLookups(count: Int) {
        verify(launcherApps, times(count)).getActivityList(anyOrNull(), any())
    }

    private fun callback(): LauncherApps.Callback {
        val callback = argumentCaptor<LauncherApps.Callback>()
        verify(launcherApps).registerCallback(callback.capture(), any())
        return callback.firstValue
    }

    @Test
    fun offTheModelThread_resultsComeOnceAfterTheLookup() {
        installed[app("a")] = ApplicationInfo.CATEGORY_NEWS
        installed[app("b")] = ApplicationInfo.CATEGORY_AUDIO
        val blocked = CountDownLatch(1)
        MODEL_EXECUTOR.execute { blocked.await() }
        apps.load(listOf(app("a"), app("listed.news")))
        apps.load(listOf(app("a"), app("b")))
        assertThat(apps.categoryOf(app("listed.news"))).isEqualTo("NEWS")
        assertThat(apps.categoryOf(app("a"))).isNull()
        verifyLookups(0)

        blocked.countDown()
        drain()
        assertThat(apps.categoryOf(app("a"))).isEqualTo("NEWS")
        assertThat(apps.categoryOf(app("b"))).isEqualTo("MUSIC")
        assertThat(changes.get()).isEqualTo(1)
        verifyLookups(1)

        apps.load(listOf(app("a"), app("b"), app("listed.news")))
        drain()
        verifyLookups(1)
        assertThat(changes.get()).isEqualTo(1)
    }

    @Test
    fun onTheModelThread_resultsAreThereAtOnce() {
        installed[app("a")] = ApplicationInfo.CATEGORY_NEWS
        var category: String? = null
        TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {
            apps.load(listOf(app("a")))
            category = apps.categoryOf(app("a"))
        }
        assertThat(category).isEqualTo("NEWS")
    }

    @Test
    fun usersAreLookedUpSeparately() {
        installed[app("a")] = ApplicationInfo.CATEGORY_UNDEFINED
        installed[app("a", work)] = ApplicationInfo.CATEGORY_NEWS
        installed[app("mail", work)] = ApplicationInfo.CATEGORY_UNDEFINED
        handlers[app("mail", work)] = 0
        TestUtil.runOnExecutorSync(MODEL_EXECUTOR) { apps.loadAll(listOf(main, work)) }
        assertThat(apps.categoryOf(app("a"))).isNull()
        assertThat(apps.categoryOf(app("a", work))).isEqualTo("NEWS")
        assertThat(apps.categoryOf(app("mail", work))).isEqualTo("COMMUNICATION")
        assertThat(apps.categoryOf(app("mail"))).isNull()
        assertThat(changes.get()).isEqualTo(1)
    }

    @Test
    fun fallbackActivityDoesNotCount() {
        installed[app("a")] = ApplicationInfo.CATEGORY_UNDEFINED
        handlers[app("a")] = -1000
        apps.load(listOf(app("a")))
        drain()
        assertThat(apps.categoryOf(app("a"))).isNull()
    }

    @Test
    fun missingAppIsLookedUpOnce() {
        apps.load(listOf(app("a")))
        drain()
        apps.load(listOf(app("a")))
        drain()
        verifyLookups(1)
        assertThat(changes.get()).isEqualTo(0)
    }

    @Test
    fun packageEventsRefreshTheResult() {
        installed[app("a", work)] = ApplicationInfo.CATEGORY_UNDEFINED
        apps.load(listOf(app("a", work)))
        drain()
        val callback = callback()

        // An update changes the result, and the old one stays until then.
        installed[app("a", work)] = ApplicationInfo.CATEGORY_NEWS
        callback.onPackageChanged("a", work)
        drain()
        assertThat(apps.categoryOf(app("a", work))).isEqualTo("NEWS")
        assertThat(changes.get()).isEqualTo(1)

        // Disabled and enabled again.
        val declared = installed.remove(app("a", work))!!
        callback.onPackageChanged("a", work)
        drain()
        assertThat(apps.categoryOf(app("a", work))).isEqualTo("NEWS")
        installed[app("a", work)] = declared
        callback.onPackageChanged("a", work)
        drain()
        assertThat(changes.get()).isEqualTo(1)

        // A new app, an app whose name decides, and an uninstall.
        installed[app("b")] = ApplicationInfo.CATEGORY_AUDIO
        callback.onPackageAdded("b", main)
        drain()
        assertThat(apps.categoryOf(app("b"))).isEqualTo("MUSIC")
        assertThat(changes.get()).isEqualTo(2)
        clearInvocations(launcherApps)
        callback.onPackageAdded("listed.news", main)
        drain()
        verify(launcherApps, never()).getActivityList(anyOrNull(), any())
        callback.onPackageRemoved("b", main)
        assertThat(apps.categoryOf(app("b"))).isNull()
    }

    @Test
    fun burstOfEventsIsOneLookup() {
        apps.load(listOf(app("a")))
        drain()
        val callback = callback()
        clearInvocations(launcherApps)
        TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {
            for (name in listOf("a", "b", "c")) {
                installed[app(name)] = ApplicationInfo.CATEGORY_NEWS
                callback.onPackageAdded(name, main)
            }
        }
        drain()
        verifyLookups(1)
        assertThat(changes.get()).isEqualTo(1)
        assertThat(apps.categoryOf(app("c"))).isEqualTo("NEWS")
    }

    @Test
    fun inaccessibleProfileHasNoResults() {
        doAnswer { throw SecurityException() }
            .whenever(launcherApps)
            .getActivityList(anyOrNull(), any())
        apps.load(listOf(app("a", work), app("listed.news", work)))
        drain()
        assertThat(apps.categoryOf(app("a", work))).isNull()
        assertThat(apps.categoryOf(app("listed.news", work))).isEqualTo("NEWS")
    }

    @Test
    fun drawerCategoriesSortByKey() {
        fun info(name: String, flags: Int = 0) =
            AppInfo().apply {
                componentName = ComponentName(name, "Main")
                user = main
                runtimeStatusFlags = flags
            }
        val news = info("listed.news")
        val google = info("com.google.app", FLAG_SYSTEM_YES)
        val system = info("system", FLAG_SYSTEM_YES)
        val other = info("other")
        val declared = info("com.google.declared")
        installed[app("com.google.declared")] = ApplicationInfo.CATEGORY_AUDIO
        val categories = DrawerCategories(context) { apps }
        val list = listOf(news, google, system, other, declared)
        val blocked = CountDownLatch(1)
        MODEL_EXECUTOR.execute { blocked.await() }

        assertThat(categories.sort(list))
            .containsExactly(
                "NEWS",
                listOf(news),
                "google_apps",
                listOf(google, declared),
                "system_apps",
                listOf(system),
            )
        blocked.countDown()
        drain()
        assertThat(categories.sort(list))
            .containsExactly(
                "NEWS",
                listOf(news),
                "MUSIC",
                listOf(declared),
                "google_apps",
                listOf(google),
                "system_apps",
                listOf(system),
            )
    }
}
