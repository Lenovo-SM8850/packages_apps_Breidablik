/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.ComponentName
import android.content.Context
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import com.android.launcher3.DeviceProfile
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.deviceprofile.FolderProfile
import com.android.launcher3.model.IModelWriter
import com.android.launcher3.model.TransactionContext
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.DrawerFolderInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.ItemInfoWithIcon.FLAG_NOT_PINNABLE
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.util.LauncherMultivalentJUnit
import com.google.common.truth.Truth.assertThat
import java.util.UUID
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever

@RunWith(LauncherMultivalentJUnit::class)
class DrawerFolderCopyTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = UUID.randomUUID().toString()
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val device = context.getSharedPreferences("$name-device", Context.MODE_PRIVATE)
    private val key = LauncherPrefs.DRAWER_FOLDERS.sharedPrefKey
    private val model = ArrayDeque<Runnable>()
    // Lazy, so that a test can fill the preferences before the store reads them.
    private val store by lazy {
        DrawerFolderStore(
            context,
            prefs,
            device,
            { UserLookup(emptyList()) },
            false,
            Executor { model.addLast(it) },
            Executor { it.run() },
        )
    }

    // Folder pages of 3 by 3.
    private val folderProfile =
        mock<FolderProfile>().also {
            whenever(it.numColumns).thenReturn(3)
            whenever(it.numRows).thenReturn(3)
        }
    private val profile =
        mock<DeviceProfile>().also { whenever(it.folderProfile).thenReturn(folderProfile) }

    @After
    fun cleanup() {
        context.deleteSharedPreferences(name)
        context.deleteSharedPreferences("$name-device")
    }

    private fun app(index: Int) =
        AppInfo().apply {
            componentName = ComponentName("pkg", "App$index")
            user = Process.myUserHandle()
            intent = AppInfo.makeLaunchIntent(componentName)
            title = "App $index"
        }

    private fun listFolder(apps: Int, title: String = "Games", manual: Boolean = true) =
        DrawerFolderInfo(DrawerFolder("id", title, manual, 3, false, emptyList()), store).also {
            folder ->
            repeat(apps) { folder.add(app(it)) }
        }

    private fun copy(source: DrawerFolderInfo) =
        DrawerFolderCopy.toHomeItem(context, source, profile)

    @Test
    fun noAppGivesNothing() {
        assertThat(copy(listFolder(0))).isNull()
    }

    @Test
    fun singleAppGivesItsHomeItem() {
        val source = listFolder(1)
        val item = copy(source) as WorkspaceItemInfo
        assertThat(item.id).isEqualTo(ItemInfo.NO_ID)
        assertThat(item.targetComponent).isEqualTo(ComponentName("pkg", "App0"))
        assertThat(item).isNotSameInstanceAs(source.getContents()[0])
    }

    @Test
    fun appsThatCannotBePinnedAreLeftOut() {
        val source = listFolder(2)
        (source.getContents()[0] as AppInfo).runtimeStatusFlags = FLAG_NOT_PINNABLE
        val item = copy(source) as WorkspaceItemInfo
        assertThat(item.targetComponent).isEqualTo(ComponentName("pkg", "App1"))
    }

    @Test
    fun twoAppsGiveAFolderWithoutIds() {
        val folder = copy(listFolder(2)) as DrawerFolderCopy.HomeFolder
        assertThat(folder.id).isEqualTo(ItemInfo.NO_ID)
        assertThat(folder.getContents().map { it.id })
            .containsExactly(ItemInfo.NO_ID, ItemInfo.NO_ID)
        assertThat(folder.getContents().map { it.rank }).containsExactly(0, 1).inOrder()
        assertThat(folder.getContents().map { it.cellX to it.cellY })
            .containsExactly(0 to 0, 1 to 0)
            .inOrder()
    }

    @Test
    fun manyAppsFillSeveralPages() {
        val folder = copy(listFolder(30)) as DrawerFolderCopy.HomeFolder
        val contents = folder.getContents()
        assertThat(contents).hasSize(30)
        contents.forEachIndexed { rank, item ->
            assertThat(item).isInstanceOf(WorkspaceItemInfo::class.java)
            assertThat(item.id).isEqualTo(ItemInfo.NO_ID)
            assertThat(item.container).isEqualTo(ItemInfo.NO_ID)
            assertThat(item.screenId).isEqualTo(0)
            assertThat(item.rank).isEqualTo(rank)
            assertThat(item.cellX).isEqualTo(rank % 9 % 3)
            assertThat(item.cellY).isEqualTo(rank % 9 / 3)
        }
    }

    @Test
    fun colorAndNameAreKept() {
        val named = copy(listFolder(2)) as FolderInfo
        assertThat(named.title.toString()).isEqualTo("Games")
        assertThat(named.colorIndex).isEqualTo(3)
        assertThat(named.hasOption(FolderInfo.FLAG_MANUAL_FOLDER_NAME)).isTrue()

        val automatic = copy(listFolder(2, "Tools", false)) as FolderInfo
        assertThat(automatic.title.toString()).isEqualTo("Tools")
        assertThat(automatic.hasOption(FolderInfo.FLAG_MANUAL_FOLDER_NAME)).isFalse()
    }

    @Test
    fun folderIsLinked_evenWithASingleApp() {
        // The source of an id like this could not be told from other text in the database.
        assertThat((copy(listFolder(2)) as FolderInfo).sourceId).isNull()

        val automatic = checkNotNull(DrawerFolder.unchanged(DrawerFolder.automaticId("game", true)))
        val user = DrawerFolder(UUID.randomUUID().toString(), "Games", true, 3, false, emptyList())
        for (listed in listOf(automatic, user)) {
            val source = DrawerFolderInfo(listed, store).also { it.add(app(0)) }
            val folder = copy(source) as DrawerFolderCopy.HomeFolder
            assertThat(folder.sourceId).isEqualTo(listed.id)
            assertThat(folder.getContents().single().targetComponent)
                .isEqualTo(ComponentName("pkg", "App0"))

            source.getContents().clear()
            assertThat(copy(source)).isNull()
        }
    }

    @Test
    fun copySharesNothingAndLeavesTheStore() {
        val text =
            """{"format":1,"folders":[{"id":"id","title":"Games","manual":true,"color":3,""" +
                """"work":false,"apps":[{"c":"pkg/App0","u":0,"t":"main"}]}]}"""
        prefs.edit().putString(key, text).commit()
        val source = listFolder(2)
        val folders = store.folders
        assertThat(folders).hasSize(1)
        model.clear()
        val folder = copy(source) as FolderInfo

        assertThat(folder).isNotSameInstanceAs(source)
        assertThat(folder.getContents()).isNotSameInstanceAs(source.getContents())
        folder.getContents().zip(source.getContents()).forEach { (copied, original) ->
            assertThat(copied).isNotSameInstanceAs(original)
            assertThat(copied.intent).isNotSameInstanceAs(original.intent)
        }
        assertThat(source.getContents()).hasSize(2)
        assertThat(store.folders).isEqualTo(folders)
        assertThat(model).isEmpty()
        assertThat(prefs.getString(key, null)).isEqualTo(text)
    }

    @Test
    fun folderAndContentsAreWrittenInOneTransaction() {
        val folder = copy(listFolder(30)) as FolderInfo
        var next = 100
        DrawerFolderCopy.assignIds(folder) { next++ }
        assertThat(folder.id).isEqualTo(100)
        assertThat(folder.getContents().map { it.id }).containsExactlyElementsIn(101..130).inOrder()
        assertThat(folder.getContents().map { it.container }.distinct()).containsExactly(folder.id)

        val writer = mock<IModelWriter>()
        val transaction = mock<TransactionContext>()
        DrawerFolderCopy.write(writer, folder) {}
        val block = argumentCaptor<(TransactionContext) -> Unit>()
        verify(writer).scheduleTransaction<Unit>(anyOrNull(), block.capture())
        block.firstValue.invoke(transaction)

        verify(transaction).addItemsToDatabase(listOf<ItemInfo>(folder) + folder.getContents())
        verifyNoMoreInteractions(writer, transaction)
    }
}
