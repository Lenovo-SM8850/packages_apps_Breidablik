/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.ComponentName
import android.content.Context
import android.os.UserHandle
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.APP_DRAWER_STYLE
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_ALL_APPS
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_ALL_APPS_PREDICTION
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.allapps.ActivityAllAppsContainerView
import com.android.launcher3.allapps.AllAppsStore
import com.android.launcher3.allapps.AppDrawerStyle
import com.android.launcher3.folder.Folder
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.DrawerFolderInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.LauncherMultivalentJUnit
import com.android.launcher3.util.TestActivityContext
import com.android.launcher3.util.UserIconInfo
import com.android.users.UserType as Profile
import com.google.common.truth.Truth.assertThat
import java.util.UUID
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Where the folder entries of the app menu are offered, and the folders they list. */
@RunWith(LauncherMultivalentJUnit::class)
class AddToFolderShortcutTest {
    private var supportsFolders = true
    private val listedApps = mock<AllAppsStore>()
    private val listView =
        mock<ActivityAllAppsContainerView<TestActivityContext>> {
            on { appsStore } doReturn listedApps
        }

    @get:Rule
    val context: TestActivityContext =
        object : TestActivityContext() {
            override fun supportsDrawerFolders() = supportsFolders

            override fun getAppsView() = listView
        }

    private val appContext = ApplicationProvider.getApplicationContext<Context>()
    private val launcherPrefs = LauncherPrefs.get(appContext)
    private val oldStyle = launcherPrefs.get(APP_DRAWER_STYLE)
    private val name = UUID.randomUUID().toString()

    private val main = UserIconInfo(UserHandle.of(0), Profile.MAIN, 0)
    private val work = UserIconInfo(UserHandle.of(10), Profile.WORK, 10)
    private val privateUser = UserIconInfo(UserHandle.of(11), Profile.PRIVATE, 11)
    private val clone = UserIconInfo(UserHandle.of(12), Profile.CLONED, 12)

    private val store =
        DrawerFolderStore(
            appContext,
            appContext.getSharedPreferences(name, Context.MODE_PRIVATE),
            appContext.getSharedPreferences("$name-device", Context.MODE_PRIVATE),
            { UserLookup(listOf(main, work, privateUser, clone)) },
            false,
            Executor { it.run() },
            Executor { it.run() },
        )

    @Before
    fun setup() {
        launcherPrefs.putSync(APP_DRAWER_STYLE.to(AppDrawerStyle.NORMAL))
    }

    @After
    fun cleanup() {
        launcherPrefs.putSync(APP_DRAWER_STYLE.to(oldStyle))
        appContext.deleteSharedPreferences(name)
        appContext.deleteSharedPreferences("$name-device")
    }

    private fun app(
        activity: String,
        profile: UserIconInfo = main,
        itemContainer: Int = CONTAINER_ALL_APPS,
    ) =
        AppInfo().apply {
            componentName = ComponentName("pkg.$activity", activity)
            user = profile.user
            container = itemContainer
        }

    private fun key(app: AppInfo) = ComponentKey(app.targetComponent!!, app.user)

    private fun canAdd(app: AppInfo) =
        AddToFolderShortcut.create(context, app, mock<View>(), store) != null

    private fun canRemove(app: AppInfo, icon: View = mock<View>()) =
        RemoveFromFolderShortcut.create(context, app, icon, store) != null

    private fun canMove(app: AppInfo, icon: View) =
        MoveToFolderShortcut.create(context, app, icon, store) != null

    private fun iconIn(folder: DrawerFolder): View {
        val view = mock<Folder> { on { info } doReturn DrawerFolderInfo(folder, store) }
        return mock<View> { on { parent } doReturn view }
    }

    @Test
    fun offeredInAppListAndPredictedRow() {
        for (container in intArrayOf(CONTAINER_ALL_APPS, CONTAINER_ALL_APPS_PREDICTION)) {
            for (profile in listOf(main, work, clone)) {
                val app = app("A", profile, container)
                assertThat(canAdd(app)).isTrue()
                assertThat(canRemove(app)).isFalse()
            }
        }
    }

    @Test
    fun removalOfferedForAppsInFolder() {
        store.create(key(app("A")))
        for (container in intArrayOf(CONTAINER_ALL_APPS, CONTAINER_ALL_APPS_PREDICTION)) {
            assertThat(canAdd(app("A", itemContainer = container))).isTrue()
            assertThat(canRemove(app("A", itemContainer = container))).isTrue()
        }
        assertThat(canRemove(app("B"))).isFalse()
        assertThat(canRemove(app("A", clone))).isFalse()
    }

    @Test
    fun removalActsOnTheOpenFolder_outsideItNeedsASingleFolder() {
        val app = app("A")
        val first = checkNotNull(store.create(key(app)))
        val second = checkNotNull(store.create(key(app)))
        val third = checkNotNull(store.create(key(app("B"))))
        assertThat(canRemove(app)).isFalse()
        assertThat(canRemove(app, iconIn(third))).isFalse()
        assertThat(canRemove(app, iconIn(first))).isTrue()

        store.addApp(second.id, key(app("B")))
        val shortcut = RemoveFromFolderShortcut.create(context, app, iconIn(second), store)
        checkNotNull(shortcut).onClick(mock<View>())
        assertThat(store.foldersOf(key(app))).containsExactly(first)
        assertThat(store.foldersOf(key(app("B"))).map { it.id })
            .containsExactly(second.id, third.id)
        assertThat(canRemove(app)).isTrue()
    }

    @Test
    fun moveIsOfferedOnlyInTheOpenFolderOfTheApp() {
        val app = app("A")
        val first = checkNotNull(store.create(key(app)))
        val second = checkNotNull(store.create(key(app("B"))))
        assertThat(canMove(app, iconIn(first))).isTrue()
        assertThat(canMove(app, iconIn(second))).isFalse()
        assertThat(canMove(app, mock<View>())).isFalse()
        val home = mock<Folder> { on { info } doReturn FolderInfo() }
        assertThat(canMove(app, mock<View> { on { parent } doReturn home })).isFalse()
        assertThat(canMove(app("A", itemContainer = CONTAINER_DESKTOP), iconIn(first))).isFalse()
        launcherPrefs.putSync(APP_DRAWER_STYLE.to(AppDrawerStyle.VERTICAL_PAGED))
        assertThat(canMove(app, iconIn(first))).isFalse()
    }

    @Test
    fun moveListsTheOtherFolders_alsoThoseWithTheApp() {
        val app = app("A")
        val first = checkNotNull(store.create(key(app)))
        val second = checkNotNull(store.create(key(app)))
        val third = checkNotNull(store.create(key(app("B"))))
        store.create(key(app("W", work)))
        val list = arrayOf(app, app("B"), app("W", work))
        doReturn(list).whenever(listedApps).apps
        val shortcut = MoveToFolderShortcut.create(context, app, iconIn(first), store)
        assertThat(checkNotNull(shortcut).folders().map { it.id })
            .containsExactly(second.id, third.id)
    }

    @Test
    fun notOfferedOnHomeScreenAndInHomeFolder() {
        store.create(key(app("A")))
        for (container in intArrayOf(CONTAINER_DESKTOP, CONTAINER_HOTSEAT, /* folder */ 5)) {
            assertThat(canAdd(app("A", itemContainer = container))).isFalse()
            assertThat(canRemove(app("A", itemContainer = container))).isFalse()
        }
    }

    @Test
    fun notOfferedForPrivateApp() {
        assertThat(canAdd(app("A", privateUser))).isFalse()
        assertThat(canRemove(app("A", privateUser))).isFalse()
    }

    @Test
    fun notOfferedInPagedStyle() {
        store.create(key(app("A")))
        launcherPrefs.putSync(APP_DRAWER_STYLE.to(AppDrawerStyle.VERTICAL_PAGED))
        assertThat(canAdd(app("A"))).isFalse()
        assertThat(canRemove(app("A"))).isFalse()
    }

    @Test
    fun notOfferedOnSecondDisplay() {
        store.create(key(app("A")))
        supportsFolders = false
        assertThat(canAdd(app("A"))).isFalse()
        assertThat(canRemove(app("A"))).isFalse()
    }

    @Test
    fun chooserListsShownFoldersOfSameKind() {
        val personalApp = app("A")
        val clonedApp = app("B", clone)
        val workApp = app("C", work)
        val missingApp = app("D")
        val personal = checkNotNull(store.create(key(personalApp)))
        val cloned = checkNotNull(store.create(key(clonedApp)))
        val apps = listOf(personalApp, clonedApp, workApp)

        // A work app has no folder to choose, even if there are personal ones.
        assertThat(store.foldersFor(key(workApp), apps)).isEmpty()

        val workFolder = checkNotNull(store.create(key(workApp)))
        store.create(key(missingApp))
        for (app in listOf(personalApp, clonedApp)) {
            assertThat(store.foldersFor(key(app), apps).map { it.id })
                .containsExactly(personal.id, cloned.id)
        }
        assertThat(store.foldersFor(key(workApp), apps).map { it.id })
            .containsExactly(workFolder.id)
    }
}
