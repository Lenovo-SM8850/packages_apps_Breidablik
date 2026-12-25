/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.content.ComponentName
import android.os.Process
import android.os.UserHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPWIDGET
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APP_GROUP
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_DEEP_SHORTCUT
import com.android.launcher3.celllayout.CellPosMapper
import com.android.launcher3.model.AbstractWorkspaceModelTest
import com.android.launcher3.model.BgDataModel
import com.android.launcher3.model.IModelWriter
import com.android.launcher3.model.ModelDbController
import com.android.launcher3.model.ModelWriter
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_DISABLED_QUIET_USER
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_DISABLED_SUSPENDED
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.ui.LauncherUiStateNotifier
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.UserIconInfo
import com.android.users.UserType
import com.google.common.truth.Truth.assertThat
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Executor
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions

@RunWith(AndroidJUnit4::class)
class HomeFolderAppsTest : AbstractWorkspaceModelTest() {
    private val me = Process.myUserHandle()
    private val work = UserHandle.of(10)
    private val privateUser = UserHandle.of(11)

    private lateinit var modelWriter: IModelWriter
    private val installed = mutableListOf<AppInfo>()
    private val folder = FolderInfo()
    private val forcedIds = ArrayDeque<Int>()
    private var gone = false
    private var editable = true
    private var reloads = 0
    private var shown = 0
    private var currentLoadId = 0
    private var otherDb: ModelDbController? = null

    private val home =
        object : HomeFolderApps.Home {
            override val apps: Array<AppInfo>
                get() = installed.toTypedArray()

            override val order: Comparator<AppInfo> = compareBy { it.title.toString() }
            override val writer: IModelWriter
                get() = modelWriter

            override val db: ModelDbController
                get() = otherDb ?: model.modelDbController

            override val loadId
                get() = currentLoadId

            override val main = Executor { it.run() }

            override fun userInfo(user: UserHandle) =
                when (user) {
                    work -> UserIconInfo(user, UserType.WORK, 10)
                    privateUser -> UserIconInfo(user, UserType.PRIVATE, 11)
                    else -> UserIconInfo(user, UserType.MAIN, 0)
                }

            override fun folder(id: Int) = folder.takeIf { !gone && id == it.id }

            override fun canEdit() = editable

            override fun close() {}

            override fun makeItem(app: AppInfo): WorkspaceItemInfo =
                app.makeWorkspaceItem(mTargetContext).also {
                    it.id = forcedIds.removeFirstOrNull() ?: ItemInfo.NO_ID
                }

            override fun show(folder: FolderInfo, added: List<ItemInfo>, removed: List<ItemInfo>) {
                shown++
                folder.getContents().addAll(added)
                folder.getContents().removeAll(removed)
            }

            override fun reload() {
                reloads++
            }
        }

    @Before
    override fun setup() {
        super.setup()
        modelWriter = createWriter(MoreExecutors.directExecutor())
    }

    private fun createWriter(executor: Executor) =
        ModelWriter(
            context = mTargetContext,
            model = model,
            bgDataModel = mTargetContext.appComponent.testableModelState.dataModel,
            cellPosMapper = CellPosMapper.DEFAULT,
            modificationSource = BgDataModel.ModificationSource.ModelTask,
            launcherStateNotifier = mock<LauncherUiStateNotifier>(),
            owner = mock<BgDataModel.Callbacks>(),
            modelExecutor = executor,
        )

    private fun app(name: String, user: UserHandle = me) =
        AppInfo()
            .apply {
                componentName = ComponentName("pkg", name)
                this.user = user
                title = name
                intent = AppInfo.makeLaunchIntent(componentName)
            }
            .also { installed.add(it) }

    private fun item(name: String, type: Int = ITEM_TYPE_APPLICATION, user: UserHandle = me) =
        WorkspaceItemInfo().apply {
            itemType = type
            this.user = user
            title = name
            intent =
                AppInfo.makeLaunchIntent(ComponentName("pkg", name))
                    .setPackage("pkg")
                    .putExtra("shortcut_id", name)
        }

    private fun createFolder(vararg items: ItemInfo) {
        folder.container = Favorites.CONTAINER_DESKTOP
        folder.screenId = 0
        folder.cellX = 2
        folder.cellY = 3
        modelWriter.scheduleTransaction { it.addItemToDatabase(folder) }
        items.forEach { putIntoFolder(it) }
    }

    private fun putIntoFolder(item: ItemInfo) {
        item.container = folder.id
        item.screenId = 0
        item.rank = folder.getContents().size
        modelWriter.scheduleTransaction { it.addItemToDatabase(item) }
        folder.getContents().add(item)
    }

    private fun key(name: String, user: UserHandle = me) =
        ComponentKey(ComponentName("pkg", name), user)

    private fun apps() = HomeFolderApps(folder.id, home)

    private fun ticked() =
        apps().rows().filter { it.ticked }.map { ComponentKey(it.app.componentName, it.app.user) }

    private fun apply(atOpen: List<ComponentKey>, now: List<ComponentKey>): FolderApps.Result {
        var result: FolderApps.Result? = null
        apps().apply(atOpen.toSet(), now) { result = it }
        return checkNotNull(result)
    }

    /** Unticks all apps and runs [change] after Save, before the transaction. */
    private fun removeAllAfter(change: () -> Unit): FolderApps.Result {
        val pending = mutableListOf<Runnable>()
        modelWriter = createWriter { pending.add(it) }
        var result: FolderApps.Result? = null
        apps().apply(ticked().toSet(), emptyList()) { result = it }
        change()
        pending.single().run()
        return checkNotNull(result)
    }

    private fun rows(): List<String> {
        val columns =
            arrayOf(
                Favorites._ID,
                Favorites.CONTAINER,
                Favorites.SCREEN,
                Favorites.CELLX,
                Favorites.CELLY,
                Favorites.RANK,
            )
        return model.modelDbController.query(columns, null, null, Favorites._ID).use { cursor ->
            val rows = mutableListOf<String>()
            while (cursor.moveToNext()) {
                rows.add((0 until columns.size).joinToString(":") { cursor.getString(it) })
            }
            rows
        }
    }

    private fun inside(item: ItemInfo, rank: Int) = "${item.id}:${folder.id}:0:-1:-1:$rank"

    private fun atFolderPlace(item: ItemInfo) =
        "${item.id}:${Favorites.CONTAINER_DESKTOP}:0:2:3:${item.rank}"

    private fun folderRow() = "${folder.id}:${Favorites.CONTAINER_DESKTOP}:0:2:3:0"

    private fun contentFor(name: String) =
        folder.getContents().single { it.targetComponent?.className == name }

    @Test
    fun rows_folderAppsFirstThenByName_withoutShortcutsAndPrivateApps() {
        app("A")
        app("B")
        app("C")
        app("D", work)
        app("E", privateUser)
        createFolder(item("C"), item("B", ITEM_TYPE_DEEP_SHORTCUT), item("A"))

        val rows = apps().rows()

        assertThat(rows.map { it.app.title.toString() to it.ticked })
            .containsExactly("C" to true, "A" to true, "B" to false, "D" to false)
            .inOrder()
    }

    @Test
    fun onlyToggledAppsAreAddedAndRemoved() {
        listOf("A", "B", "C", "D", "E").forEach { app(it) }
        val a = item("A")
        val b = item("B")
        val c = item("C")
        createFolder(a, b, c)
        val atOpen = ticked()
        // Meanwhile D is added and C is removed elsewhere.
        val d = item("D")
        putIntoFolder(d)
        modelWriter.scheduleTransaction { it.deleteItemFromDatabase(c, "test") }
        folder.getContents().remove(c)

        val result = apply(atOpen, listOf(key("B"), key("C"), key("E")))

        assertThat(result).isEqualTo(FolderApps.Result.Updated)
        val e = contentFor("E")
        assertThat(folder.getContents()).containsExactly(b, d, e).inOrder()
        assertThat(rows())
            .containsExactly(folderRow(), inside(b, 0), inside(d, 1), inside(e, 2))
            .inOrder()
        assertThat(shown).isEqualTo(1)
    }

    @Test
    fun addedAppsFollowInTheOrderTicked() {
        listOf("A", "B", "C", "D").forEach { app(it) }
        val a = item("A")
        val b = item("B")
        createFolder(a, b)

        apply(ticked(), listOf(key("A"), key("B"), key("D"), key("C")))

        val d = contentFor("D")
        val c = contentFor("C")
        assertThat(rows())
            .containsExactly(folderRow(), inside(a, 0), inside(b, 1), inside(d, 2), inside(c, 3))
    }

    @Test
    fun allCopiesGo_otherItemsAndAppsNotShownStay() {
        app("A")
        app("B")
        val a = item("A")
        val shortcut = item("A", ITEM_TYPE_DEEP_SHORTCUT)
        val pair = item("Pair", ITEM_TYPE_APP_GROUP)
        val widget = item("Widget", ITEM_TYPE_APPWIDGET)
        val hidden = item("Hidden")
        val copy = item("A")
        val b = item("B")
        createFolder(a, shortcut, pair, widget, hidden, copy, b)
        assertThat(ticked()).containsExactly(key("A"), key("B")).inOrder()

        apply(ticked(), listOf(key("B")))

        assertThat(rows())
            .containsExactly(
                folderRow(),
                inside(shortcut, 0),
                inside(pair, 1),
                inside(widget, 2),
                inside(hidden, 3),
                inside(b, 4),
            )
    }

    @Test
    fun shortcutTakesTheFoldersPlace() {
        app("A")
        val a = item("A")
        val shortcut = item("S", ITEM_TYPE_DEEP_SHORTCUT)
        createFolder(a, shortcut)

        assertThat(apply(ticked(), emptyList())).isEqualTo(FolderApps.Result.Updated)

        assertThat(rows()).containsExactly(atFolderPlace(shortcut))
    }

    @Test
    fun addedAppTakesThePlaceWhenAllOthersGo() {
        listOf("A", "B", "C").forEach { app(it) }
        createFolder(item("A"), item("B"))

        apply(ticked(), listOf(key("C")))

        val c = contentFor("C")
        assertThat(rows()).containsExactly(atFolderPlace(c))
    }

    @Test
    fun folderWithoutItemsIsRemoved() {
        app("A")
        app("B")
        createFolder(item("A"), item("B"))

        assertThat(apply(ticked(), emptyList())).isEqualTo(FolderApps.Result.Updated)

        assertThat(rows()).isEmpty()
    }

    @Test
    fun pausedAndSuspendedWorkAppsAreNotRemoved() {
        app("A")
        app("Q", work).runtimeStatusFlags = FLAG_DISABLED_QUIET_USER
        app("S", work).runtimeStatusFlags = FLAG_DISABLED_SUSPENDED
        val a = item("A")
        val quiet = item("Q", user = work)
        val suspended = item("S", user = work)
        createFolder(a, quiet, suspended)
        assertThat(apps().rows().map { it.paused }).containsExactly(false, true, true).inOrder()

        apply(ticked(), emptyList())

        // Two items are left, so the folder stays.
        assertThat(rows()).containsExactly(folderRow(), inside(quiet, 0), inside(suspended, 1))
    }

    @Test
    fun uninstalledAppIsNotAdded() {
        app("A")
        app("B")
        createFolder(item("A"), item("B"))
        val before = rows()

        val result = apply(ticked(), listOf(key("A"), key("B"), key("Gone")))

        assertThat(result).isEqualTo(FolderApps.Result.Updated)
        assertThat(rows()).containsExactlyElementsIn(before).inOrder()
    }

    @Test
    fun lockedLayoutOrFolderGoneChangesNothing() {
        app("A")
        app("B")
        createFolder(item("A"), item("B"))
        val atOpen = ticked()
        val before = rows()

        editable = false
        assertThat(apply(atOpen, emptyList())).isEqualTo(FolderApps.Result.Failed)
        editable = true
        gone = true
        assertThat(apply(atOpen, emptyList())).isEqualTo(FolderApps.Result.Failed)

        assertThat(rows()).containsExactlyElementsIn(before).inOrder()
        assertThat(shown).isEqualTo(0)
    }

    @Test
    fun goneFolderHasNoRows() {
        app("A")
        app("B")
        createFolder(item("A"), item("B"))
        gone = true

        assertThat(HomeFolderApps(folder.id, home).rows()).isEmpty()
    }

    @Test
    fun loadAfterSaveWritesNothing() {
        app("A")
        app("B")
        createFolder(item("A"), item("B"))
        val before = rows()

        assertThat(removeAllAfter { currentLoadId++ }).isEqualTo(FolderApps.Result.Failed)

        assertThat(rows()).containsExactlyElementsIn(before).inOrder()
        assertThat(reloads).isEqualTo(1)
    }

    @Test
    fun otherStoreAfterSaveWritesNothing() {
        app("A")
        app("B")
        createFolder(item("A"), item("B"))
        val before = rows()

        val result = removeAllAfter {
            otherDb = mock<ModelDbController> { on { openStoreName } doReturn "other.db" }
        }

        assertThat(result).isEqualTo(FolderApps.Result.Failed)
        assertThat(rows()).containsExactlyElementsIn(before).inOrder()
        assertThat(reloads).isEqualTo(1)
    }

    @Test
    fun noChangeWritesNothing() {
        app("A")
        app("B")
        createFolder(item("A"), item("B"))
        val atOpen = ticked()
        val writer = mock<IModelWriter>()
        modelWriter = writer

        assertThat(apply(atOpen, atOpen)).isEqualTo(FolderApps.Result.Updated)

        verifyNoInteractions(writer)
    }

    @Test
    fun failingInsertChangesNothing() {
        listOf("A", "B", "C", "D").forEach { app(it) }
        val a = item("A")
        val b = item("B")
        createFolder(a, b)
        val before = rows()
        // The second new item gets the id of a row that exists.
        forcedIds.add(model.modelDbController.generateNewItemId())
        forcedIds.add(a.id)

        val result = apply(ticked(), listOf(key("C"), key("D")))

        assertThat(result).isEqualTo(FolderApps.Result.Failed)
        assertThat(rows()).containsExactlyElementsIn(before).inOrder()
        assertThat(folder.getContents()).containsExactly(a, b).inOrder()
        assertThat(shown).isEqualTo(0)
        assertThat(reloads).isEqualTo(1)
    }

    @Test
    fun rowThatTheFolderDoesNotShowStopsTheChange() {
        app("A")
        app("B")
        createFolder(item("A"), item("B"))
        val unknown = item("U")
        putIntoFolder(unknown)
        folder.getContents().remove(unknown)
        val before = rows()

        assertThat(apply(ticked(), emptyList())).isEqualTo(FolderApps.Result.Failed)

        assertThat(rows()).containsExactlyElementsIn(before).inOrder()
    }
}
