/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.icons.pack

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.launcher3.customization.IconDatabase
import com.android.launcher3.graphics.ThemeManager
import com.android.launcher3.icons.IconChangeTracker
import com.android.launcher3.icons.IconProvider
import com.android.launcher3.icons.LauncherIconProvider
import com.android.launcher3.pm.UserCache
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.DaggerSingletonTracker
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.PackageUserKey
import com.android.launcher3.util.SafeCloseable
import com.android.launcher3.util.SandboxApplication
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

private const val PACK = "test.pack"

/** Tests what icon packs add to the icon state and which icons they draw by date. */
@SmallTest
@RunWith(AndroidJUnit4::class)
class IconPackStateTest {

    @get:Rule val context = SandboxApplication()

    private val user = Process.myUserHandle()
    private var fakeDay = 1

    @Before
    fun setUp() {
        // Before the choices are made, as creating it takes over the pack of the system.
        IconPackManager.get(context)
        clear()
    }

    @After
    fun tearDown() {
        IconPackManager.get(context).mProviders.remove(PACK)
        clear()
    }

    private fun clear() {
        IconDatabase.resetGlobal(context)
        context.getSharedPreferences(IconDatabase.PREF_FILE_NAME, 0)!!.edit().clear().commit()
        IconDatabase.onValuesChanged()
    }

    private fun component(packageName: String) = ComponentName(packageName, "$packageName.Main")

    /** Installs a pack which draws the app "a" by date. */
    private fun installPack(sourceDir: String) {
        val info = ApplicationInfo()
        info.packageName = PACK
        info.sourceDir = sourceDir
        val data = IconPack.Data()
        data.calendarPrefix[component("a")] = "calendar_"
        IconPackManager.get(context).mProviders[PACK] =
            IconPack(info, "Test").apply { mData = data }
    }

    private fun appInfo(packageName: String) =
        ApplicationInfo().also {
            it.packageName = packageName
            it.sourceDir = "/data/app/$packageName"
            it.uid = Process.myUid()
        }

    private fun state(packageName: String, providerContext: Context = context): String {
        val provider =
            object : LauncherIconProvider(providerContext, mock<ThemeManager>()) {
                override fun getToday() = fakeDay
            }
        return provider.getStateForApp(appInfo(packageName)).toString()
    }

    private fun withNightMode(mode: Int): Context {
        val config = Configuration(context.resources.configuration)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
        val nightResources = context.createConfigurationContext(config).resources
        return object : ContextWrapper(context) {
            override fun getResources(): Resources = nightResources
        }
    }

    @Test
    fun stateWithoutPackIsUnchanged() {
        installPack("/data/app/pack-1")
        IconDatabase.setForComponent(
            context,
            ComponentKey(component("a"), user),
            IconDatabase.VALUE_DEFAULT,
        )
        val expected =
            IconProvider(context)
                .getStateForApp(appInfo("a"))
                .withAdditionalValues("icon-pack-theme-v3")
                .toString()
        assertThat(state("a")).isEqualTo(expected)
    }

    @Test
    fun reinstallOfGlobalPackChangesState() {
        IconDatabase.setGlobal(context, PACK)
        installPack("/data/app/pack-1")
        val before = state("b")
        installPack("/data/app/pack-2")
        assertThat(state("b")).isNotEqualTo(before)
    }

    @Test
    fun reinstallOfAppPackChangesStateOfThatApp() {
        IconDatabase.setForComponent(context, ComponentKey(component("a"), user), PACK)
        installPack("/data/app/pack-1")
        val a = state("a")
        val b = state("b")
        installPack("/data/app/pack-2")
        assertThat(state("a")).isNotEqualTo(a)
        assertThat(state("b")).isEqualTo(b)
    }

    @Test
    fun nightModeChangesStateWithPack() {
        IconDatabase.setGlobal(context, PACK)
        installPack("/data/app/pack-1")
        assertThat(state("b", withNightMode(Configuration.UI_MODE_NIGHT_YES)))
            .isNotEqualTo(state("b", withNightMode(Configuration.UI_MODE_NIGHT_NO)))
    }

    @Test
    fun dayChangesStateOfDateDrawnAppsOnly() {
        IconDatabase.setGlobal(context, PACK)
        installPack("/data/app/pack-1")
        val a = state("a")
        val b = state("b")
        fakeDay = 2
        assertThat(state("a")).isNotEqualTo(a)
        assertThat(state("b")).isEqualTo(b)
    }

    @Test
    fun dateChangeReportsDateDrawnApps() {
        IconDatabase.setGlobal(context, PACK)
        installPack("/data/app/pack-1")
        val activities =
            listOf("a", "b").map { packageName ->
                mock<LauncherActivityInfo> { on { componentName } doReturn component(packageName) }
            }
        val launcherApps = context.spyService(LauncherApps::class.java)
        doReturn(activities).whenever(launcherApps).getActivityList(null, user)
        val userCache = mock<UserCache> { on { userProfiles } doReturn listOf(user) }
        val lifecycle = mock<DaggerSingletonTracker>()
        val tracker = IconChangeTracker(context, MODEL_EXECUTOR, userCache, lifecycle)
        val changes = mutableListOf<PackageUserKey>()
        tracker.changes.forEach(Executor { it.run() }) { changes.add(it) }

        tracker.handleIntent(Intent(Intent.ACTION_DATE_CHANGED))

        assertThat(changes).contains(PackageUserKey("a", user))
        assertThat(changes).doesNotContain(PackageUserKey("b", user))
        val receiver = argumentCaptor<SafeCloseable>()
        verify(lifecycle).addCloseable(receiver.capture())
        receiver.firstValue.close()
    }
}
