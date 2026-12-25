/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.content.ComponentName
import android.content.Context
import android.os.Process
import android.os.UserHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.LauncherModel
import com.android.launcher3.LauncherModel.ModelUpdateTask
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_DEEP_SHORTCUT
import com.android.launcher3.allapps.folders.CategorySource
import com.android.launcher3.allapps.folders.DrawerFolderStore
import com.android.launcher3.allapps.folders.UserLookup
import com.android.launcher3.model.BgDataModel.ModificationSource.ModelTask
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo.FLAG_RESTORED_ICON
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.ContentWriter
import com.android.launcher3.util.UserIconInfo
import com.android.users.UserType
import com.google.common.truth.Truth.assertThat
import java.util.UUID
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

@RunWith(AndroidJUnit4::class)
class LinkedFoldersTest : AbstractWorkspaceModelTest() {
    private val me = Process.myUserHandle()
    private val work = UserHandle.of(10)
    private val unavailable = mutableSetOf<UserHandle>()
    private val direct = Executor { it.run() }

    private val name = UUID.randomUUID().toString()
    private val prefs by lazy { mTargetContext.getSharedPreferences(name, Context.MODE_PRIVATE)!! }
    private val device by lazy {
        mTargetContext.getSharedPreferences("$name-device", Context.MODE_PRIVATE)!!
    }

    /** The category of a package is the part of its name before the dot. */
    private val categories =
        object : CategorySource {
            override fun sort(apps: List<AppInfo>) =
                apps.groupBy { it.componentName!!.packageName.substringBefore('.') }

            override fun label(key: String) = "The $key"
        }
    private val users =
        UserLookup(
            listOf(UserIconInfo(me, UserType.MAIN, 0), UserIconInfo(work, UserType.WORK, 10))
        )
    private val store by lazy {
        DrawerFolderStore(
            mTargetContext,
            prefs,
            device,
            { users },
            false,
            direct,
            direct,
            categories,
        )
    }

    private val controller = mock<ModelTaskController>()
    private val tasks = ArrayDeque<ModelUpdateTask>()
    private val dataModel
        get() = mTargetContext.appComponent.testableModelState.dataModel

    private val apps
        get() = mTargetContext.appComponent.testableModelState.appsList

    private lateinit var linked: LinkedFolders
    private lateinit var folder: FolderInfo

    @Before
    override fun setup() {
        super.setup()
        val queue = spy(model)
        doAnswer { tasks.addLast(it.getArgument(0)) }.whenever(queue).enqueueModelUpdateTask(any())
        linked = newLinkedFolders(queue)
        apps.data.clear()
    }

    @After
    fun cleanup() {
        mTargetContext.deleteSharedPreferences(name)
        mTargetContext.deleteSharedPreferences("$name-device")
    }

    private fun newLinkedFolders(model: LauncherModel) =
        LinkedFolders(
            mTargetContext,
            model,
            dataModel,
            { store },
            LauncherPrefs.get(mTargetContext),
            direct,
            { it !in unavailable },
        )

    private fun app(pkg: String, user: UserHandle = me, title: String = pkg) =
        AppInfo().apply {
            componentName = ComponentName(pkg, "Main")
            this.user = user
            this.title = title
            intent = AppInfo.makeLaunchIntent(componentName)
        }

    private fun item(pkg: String, type: Int = ITEM_TYPE_APPLICATION, user: UserHandle = me) =
        WorkspaceItemInfo().apply {
            itemType = type
            this.user = user
            title = pkg
            intent =
                AppInfo.makeLaunchIntent(ComponentName(pkg, "Main"))
                    .setPackage(pkg)
                    .putExtra("shortcut_id", pkg)
        }

    private fun insert(item: ItemInfo) {
        val db = model.modelDbController
        item.id = db.generateNewItemId()
        val writer = ContentWriter(mTargetContext)
        item.onAddToDatabase(writer)
        writer.put(Favorites._ID, item.id)
        assertThat(db.insert(writer.getValues(mTargetContext))).isAtLeast(0)
        dataModel.addItems(mTargetContext, listOf(item), ModelTask)
    }

    private fun createFolder(source: String?, vararg items: ItemInfo) {
        folder =
            FolderInfo().apply {
                sourceId = source
                title = "The game"
                container = Favorites.CONTAINER_DESKTOP
                screenId = 0
                cellX = 2
                cellY = 3
            }
        insert(folder)
        items.forEachIndexed { rank, item ->
            item.container = folder.id
            item.screenId = 0
            item.rank = rank
            insert(item)
            folder.getContents().add(item)
        }
    }

    private fun runTasks() {
        while (tasks.isNotEmpty()) tasks.removeFirst().execute(controller, dataModel, apps)
    }

    private fun update() {
        linked.schedule()
        runTasks()
    }

    private fun columns(selection: String, vararg columns: String): List<List<String?>> =
        model.modelDbController.query(arrayOf(*columns), selection, null, Favorites.RANK).use { c ->
            List(c.count) {
                c.moveToNext()
                columns.indices.map(c::getString)
            }
        }

    /** The packages in the folder, which have to be the same everywhere. */
    private fun contents(): List<String> {
        val rows = columns("container=${folder.id}", Favorites._ID, Favorites.RANK)
        val shown = folder.getContents()
        assertThat(rows.map { it[0] })
            .containsExactlyElementsIn(shown.map { it.id.toString() })
            .inOrder()
        assertThat(rows.map { it[1] })
            .containsExactlyElementsIn(shown.indices.map { it.toString() })
            .inOrder()
        assertThat(shown.map { it.rank }).isEqualTo(shown.indices.toList())
        assertThat(dataModel.itemsIdMap.filter { it.container == folder.id })
            .containsExactlyElementsIn(shown)
        return shown.map { it.targetComponent!!.packageName }
    }

    private fun assertUntouched(block: () -> Unit) {
        val before = columns("1", *ALL_COLUMNS)
        val shown = folder.getContents().toList()
        val changes = dataModel.itemsIdMap.modificationId
        clearInvocations(controller)
        block()
        assertThat(columns("1", *ALL_COLUMNS)).isEqualTo(before)
        assertThat(folder.getContents()).isEqualTo(shown)
        assertThat(dataModel.itemsIdMap.modificationId).isEqualTo(changes)
        verifyNoInteractions(controller)
    }

    @Test
    fun sourceIsStoredInTheRowOfTheFolder() {
        createFolder("auto:game", item("game.a"))
        val row = "_id=${folder.id}"
        assertThat(columns(row, Favorites.INTENT)).containsExactly(listOf("auto:game"))

        // A move to the dock writes the whole row.
        folder.container = Favorites.CONTAINER_HOTSEAT
        val writer = ContentWriter(mTargetContext)
        folder.onAddToDatabase(writer)
        model.modelDbController.update(writer.getValues(mTargetContext), row, null)
        assertThat(columns(row, Favorites.CONTAINER, Favorites.INTENT))
            .containsExactly(listOf(Favorites.CONTAINER_HOTSEAT.toString(), "auto:game"))

        createFolder(null)
        assertThat(columns("_id=${folder.id}", Favorites.INTENT)).containsExactly(listOf(null))
    }

    @Test
    fun appsAreAddedRemovedAndSorted() {
        createFolder("auto:game", item("game.d"), item("tool.x"), item("game.b"))
        apps.data.addAll(listOf(app("game.b"), app("tool.x"), app("game.d"), app("game.a")))

        update()

        assertThat(contents()).containsExactly("game.a", "game.b", "game.d").inOrder()
        verify(controller).bindUpdatedWorkspaceItems(any())

        apps.data.removeAll { it.componentName!!.packageName == "game.a" }
        update()
        assertThat(contents()).containsExactly("game.b", "game.d").inOrder()
    }

    @Test
    fun repeatedAppIsRemoved() {
        createFolder("auto:game", item("game.a"), item("game.a"))
        apps.data.add(app("game.a"))
        update()
        assertThat(contents()).containsExactly("game.a")
    }

    @Test
    fun nameAndColorFollowTheSource() {
        createFolder("auto:game", item("game.a"))
        folder.options = FolderInfo.FLAG_MULTI_PAGE_ANIMATION
        apps.data.add(app("game.a"))
        update()

        // Every change of the store starts a run.
        store.rename("auto:game", "Play", true)
        store.setColor("auto:game", 4)
        runTasks()

        assertThat(folder.title.toString()).isEqualTo("Play")
        assertThat(folder.colorIndex).isEqualTo(4)
        assertThat(folder.hasOption(FolderInfo.FLAG_MANUAL_FOLDER_NAME)).isTrue()
        assertThat(folder.hasOption(FolderInfo.FLAG_MULTI_PAGE_ANIMATION)).isTrue()
        assertThat(columns("_id=${folder.id}", Favorites.TITLE, Favorites.OPTIONS))
            .containsExactly(listOf("Play", folder.options.toString()))

        store.rename("auto:game", null, false)
        runTasks()
        assertThat(folder.title.toString()).isEqualTo("The game")
        assertThat(folder.hasOption(FolderInfo.FLAG_MANUAL_FOLDER_NAME)).isFalse()
    }

    @Test
    fun appTakenOutOfTheSourceIsRemoved() {
        createFolder("auto:game", item("game.a"), item("game.b"))
        val taken = app("game.a")
        apps.data.addAll(listOf(taken, app("game.b")))
        update()

        val key = ComponentKey(taken.componentName!!, me)
        store.setApps("auto:game", setOf(key), emptyList())
        runTasks()

        assertThat(contents()).containsExactly("game.b")
    }

    @Test
    fun appsInOtherListFoldersStay() {
        createFolder("auto:game", item("game.a"), item("game.b"))
        val shared = app("game.a")
        val added = app("tool.x")
        apps.data.addAll(listOf(shared, app("game.b"), added))
        update()

        store.addApp("auto:game", ComponentKey(added.componentName!!, me))
        store.create(ComponentKey(shared.componentName!!, me))
        store.create(ComponentKey(added.componentName!!, me))
        runTasks()

        assertThat(contents()).containsExactly("game.a", "game.b", "tool.x").inOrder()
    }

    @Test
    fun nothingIsWrittenWhenEqual() {
        createFolder("auto:game", item("game.a"), item("game.b"))
        apps.data.addAll(listOf(app("game.b"), app("game.a")))
        assertUntouched { update() }
    }

    @Test
    fun normalFolderIsLeftAlone() {
        createFolder(null, item("game.b"), item("tool.x"))
        apps.data.add(app("game.a"))
        assertUntouched { update() }
        assertThat(tasks).isEmpty()
    }

    @Test
    fun appsOfUnavailableProfileAreKept() {
        createFolder("auto:game:work", item("game.b", user = work), item("game.x", user = work))
        apps.data.addAll(listOf(app("game.a", work), app("game.b", work)))
        unavailable.add(work)
        assertUntouched { update() }

        unavailable.clear()
        update()
        assertThat(contents()).containsExactly("game.a", "game.b").inOrder()
    }

    @Test
    fun appsOfProfileThatIsNotLoadedAreKept() {
        createFolder("auto:game:work", item("game.b", user = work))
        apps.data.add(app("game.a"))
        assertUntouched { update() }
    }

    @Test
    fun folderIsNotEmptied() {
        createFolder("auto:game", item("game.a"), item("game.b"))
        apps.data.add(app("tool.x"))
        assertUntouched { update() }
    }

    @Test
    fun otherItemsStayBehindTheApps() {
        createFolder(
            "auto:game",
            item("tool.s", ITEM_TYPE_DEEP_SHORTCUT),
            item("game.r").apply { status = FLAG_RESTORED_ICON },
            item("game.b"),
        )
        apps.data.addAll(listOf(app("game.a"), app("game.b")))

        update()

        assertThat(contents()).containsExactly("game.a", "game.b", "game.r", "tool.s").inOrder()
    }

    @Test
    fun staleSnapshotIsIgnored() {
        createFolder("auto:game", item("game.a"))
        apps.data.add(app("game.a"))
        linked.schedule()
        val stale = tasks.removeFirst()
        store.setColor("auto:game", 4)
        val current = tasks.removeFirst()

        assertUntouched { stale.execute(controller, dataModel, apps) }
        current.execute(controller, dataModel, apps)
        assertThat(folder.colorIndex).isEqualTo(4)
        assertUntouched { stale.execute(controller, dataModel, apps) }
    }

    @Test
    fun failedWriteChangesNothing() {
        createFolder("auto:game", item("game.b"), item("tool.x"))
        apps.data.addAll(listOf(app("game.a"), app("game.b")))
        // As if another store were open.
        model.modelDbController.delete("_id=${folder.id}", null)
        assertUntouched { update() }
        assertThat(folder.getContents().map { it.rank }).containsExactly(0, 1).inOrder()
    }

    @Test
    fun itemsMovedByTheUserMeanwhileAreRespected() {
        createFolder("auto:game", item("game.a"), item("game.b"))
        apps.data.addAll(listOf(app("game.a"), app("game.b"), app("game.c")))
        val dropped = item("tool.s", ITEM_TYPE_DEEP_SHORTCUT)
        folder.getContents().removeAt(0)
        folder.getContents().add(dropped)

        update()

        assertThat(folder.getContents().map { it.targetComponent!!.packageName })
            .containsExactly("game.b", "game.c", "tool.s")
            .inOrder()
        assertThat(folder.getContents().last()).isSameInstanceAs(dropped)
    }

    private companion object {
        val ALL_COLUMNS =
            arrayOf(
                Favorites._ID,
                Favorites.TITLE,
                Favorites.INTENT,
                Favorites.CONTAINER,
                Favorites.RANK,
                Favorites.OPTIONS,
            )
    }
}
