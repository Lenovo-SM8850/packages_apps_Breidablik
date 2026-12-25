/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.content.ComponentName
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry.getInstrumentation
import com.android.launcher3.DropTarget.DragObject
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_DEEP_SHORTCUT
import com.android.launcher3.UndoDeleteController
import com.android.launcher3.allapps.folders.DrawerFolderStore
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.model.testing.FakeModelWriter
import com.android.launcher3.model.testing.WriterAction
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.SandboxApplication
import com.android.launcher3.util.TestUtil
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_DEEP_STUBS
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@RunWith(AndroidJUnit4::class)
class LinkedFolderActionsTest {
    @get:Rule val app = SandboxApplication().withModelDependency()

    private val source = "auto:game"
    private val launcher = mock<Launcher>(defaultAnswer = RETURNS_DEEP_STUBS)
    private val writer = FakeModelWriter()
    private lateinit var undo: UndoDeleteController
    private lateinit var store: DrawerFolderStore

    private val mail = appInfo("mail")
    private val folder =
        FolderInfo().apply {
            id = 5
            sourceId = source
        }

    private fun appInfo(name: String) =
        AppInfo().apply {
            componentName = ComponentName("pkg", name)
            user = Process.myUserHandle()
            intent = AppInfo.makeLaunchIntent(componentName)
        }

    private fun homeItem(info: AppInfo, id: Int, container: Int) =
        WorkspaceItemInfo(info).also {
            it.id = id
            it.container = container
        }

    private fun added() = store.folders.flatMap { it.apps }.map { it.component }

    private fun waitForWrites(count: Int) =
        // The result of a write is posted, and starts the next one.
        repeat(count) {
            TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {}
            getInstrumentation().waitForIdleSync()
        }

    @Before
    fun setUp() {
        store = DrawerFolderStore.INSTANCE.get(app)
        doReturn(app).whenever(launcher).asContext()
        doReturn(app).whenever(launcher).applicationContext
        doReturn(writer).whenever(launcher).modelWriter
        undo = UndoDeleteController(launcher) {}
        doReturn(undo).whenever(launcher).undoDeleteController
        // A deep stub is called before the stubbing starts, not within it.
        val appsStore = launcher.appsView.appsStore
        val workspace = launcher.workspace
        doReturn(arrayOf(mail)).whenever(appsStore).apps
        doReturn(mail).whenever(appsStore).getApp(mail.componentKey)
        // The launcher shows no other folder of the source.
        doReturn(null).whenever(workspace).mapOverItems(any())
    }

    @After
    fun tearDown() {
        TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {}
        LauncherPrefs.get(app).removeSync(LauncherPrefs.DRAWER_FOLDERS)
    }

    @Test
    fun accepts_appsOfTheAppListAndItsOwnItems() {
        assertThat(LinkedFolderActions.accepts(launcher, folder, mail)).isTrue()
        assertThat(LinkedFolderActions.accepts(launcher, folder, homeItem(mail, 7, -100))).isTrue()
        assertThat(LinkedFolderActions.accepts(launcher, FolderInfo(), mail)).isFalse()

        val appsStore = launcher.appsView.appsStore
        doReturn(null).whenever(appsStore).getApp(appInfo("gone").componentKey)
        assertThat(LinkedFolderActions.accepts(launcher, folder, appInfo("gone"))).isFalse()

        val shortcut = homeItem(mail, 7, -100).apply { itemType = ITEM_TYPE_DEEP_SHORTCUT }
        assertThat(LinkedFolderActions.accepts(launcher, folder, shortcut)).isFalse()
        shortcut.container = folder.id
        assertThat(LinkedFolderActions.accepts(launcher, folder, shortcut)).isTrue()
    }

    @Test
    fun drop_addsToTheSource() {
        LinkedFolderActions.drop(launcher, folder, homeItem(mail, 7, folder.id))
        assertThat(added()).isEmpty()

        LinkedFolderActions.drop(launcher, folder, mail)
        assertThat(added()).containsExactly(mail.componentName)
    }

    @Test
    fun drop_leavesTheOtherFoldersOfTheApp() {
        val other = checkNotNull(store.create(mail.componentKey!!))
        LinkedFolderActions.drop(launcher, folder, mail)
        assertThat(store.folders.map { it.id }).containsExactly(other.id, source).inOrder()
        assertThat(store.folders.first()).isEqualTo(other)
        assertThat(added()).containsExactly(mail.componentName, mail.componentName)
    }

    @Test
    fun removeApp_changesTheSourceOnlyWhenTheDeletionIsWritten() {
        store.addApp(source, mail.componentKey!!)
        val item = homeItem(mail, 7, folder.id)

        undo.begin()
        assertThat(LinkedFolderActions.removeApp(launcher, folder, item)).isTrue()
        assertThat(added()).containsExactly(mail.componentName)
        undo.abort()
        assertThat(added()).containsExactly(mail.componentName)

        undo.begin()
        LinkedFolderActions.removeApp(launcher, folder, item)
        undo.commit()
        assertThat(added()).isEmpty()
    }

    @Test
    fun removeApp_takesTheLastOneOutOfAUserFolderForGood() {
        val source = checkNotNull(store.create(mail.componentKey!!)).id
        folder.sourceId = source
        val item = homeItem(mail, 7, folder.id)

        undo.begin()
        LinkedFolderActions.removeApp(launcher, folder, item)
        assertThat(store.folder(source)).isNotNull()
        undo.commit()
        assertThat(store.folder(source)).isNull()
        waitForWrites(2)
        assertThat(store.snapshot().isGone(source)).isTrue()
    }

    @Test
    fun removeFolders_offersNothingOnAScreenThatIsGone() {
        val source = checkNotNull(store.create(mail.componentKey!!)).id
        val removed = checkNotNull(store.remove(source))
        doReturn(true).whenever(launcher).isDestroyed
        LinkedFolderActions.removeFolders(launcher, source, removed)
        assertThat(store.snapshot().isGone(source)).isTrue()
    }

    @Test
    fun rename_givesAUserFolderItsAutomaticNameBack() {
        val created = checkNotNull(store.create(mail.componentKey!!))
        folder.sourceId = created.id
        LinkedFolderActions.rename(launcher, folder, "Fun")
        assertThat(store.folder(created.id)?.title).isEqualTo("Fun")
        LinkedFolderActions.rename(launcher, folder, "")
        assertThat(store.folder(created.id)?.manualTitle).isFalse()
        assertThat(folder.title.toString()).isNotEmpty()
        assertThat(folder.title).isEqualTo(store.folder(created.id)?.title)

        // The source can be gone while undo is offered.
        store.remove(created.id)
        LinkedFolderActions.rename(launcher, folder, "Late")
        assertThat(folder.title).isNotEqualTo("Late")
    }

    @Test
    fun removeApp_leavesOtherItemsToTheHomeScreen() {
        val shortcut = homeItem(mail, 7, folder.id).apply { itemType = ITEM_TYPE_DEEP_SHORTCUT }
        assertThat(LinkedFolderActions.removeApp(launcher, folder, shortcut)).isFalse()
        assertThat(LinkedFolderActions.removeApp(launcher, FolderInfo(), mail)).isFalse()
    }

    @Test
    fun rename_namesTheSourceAndTheHomeFolder() {
        LinkedFolderActions.rename(launcher, folder, "Fun")
        assertThat(store.folder(source)?.title).isEqualTo("Fun")
        assertThat(folder.title).isEqualTo("Fun")
        assertThat(folder.hasOption(FolderInfo.FLAG_MANUAL_FOLDER_NAME)).isTrue()
        assertThat(writer.actions).containsExactly(WriterAction.UpdateItem(folder))

        LinkedFolderActions.rename(launcher, folder, "")
        assertThat(store.folder(source)?.manualTitle).isFalse()
        assertThat(folder.title).isEqualTo(store.folder(source)?.title)
        assertThat(folder.hasOption(FolderInfo.FLAG_MANUAL_FOLDER_NAME)).isFalse()
    }

    @Test
    fun draggedItem_isACopyOnlyOutOfALinkedFolder() {
        val item = homeItem(mail, 7, folder.id)
        val from = mock<Folder>()
        val drag = mock<DragObject>()
        drag.dragInfo = item
        assertThat(LinkedFolderActions.draggedItem(drag)).isSameInstanceAs(item)

        drag.dragSource = from
        doReturn(FolderInfo()).whenever(from).info
        assertThat(LinkedFolderActions.draggedItem(drag)).isSameInstanceAs(item)

        doReturn(folder).whenever(from).info
        val copy = LinkedFolderActions.draggedItem(drag)
        assertThat(copy.id).isEqualTo(ItemInfo.NO_ID)
        assertThat(copy.componentKey).isEqualTo(item.componentKey)
        assertThat(item.id).isEqualTo(7)
    }
}
