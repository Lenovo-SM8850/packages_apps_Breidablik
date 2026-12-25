/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.allapps.folders

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.WORKSPACE_LOCK
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.R
import com.android.launcher3.model.data.DrawerFolderInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.popup.FolderSystemShortcuts
import com.android.launcher3.util.LauncherMultivalentJUnit
import com.google.common.truth.Truth.assertThat
import java.util.UUID
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock

/** The menu entries of the four kinds of folder. */
@RunWith(LauncherMultivalentJUnit::class)
class DrawerFolderShortcutsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = LauncherPrefs.get(context)
    private val wasLocked = prefs.get(WORKSPACE_LOCK)

    private val userFolder = DrawerFolderInfo("id", mock<DrawerFolderStore>())
    private val categoryFolder =
        DrawerFolderInfo(DrawerFolder.automaticId("game", false), mock<DrawerFolderStore>())

    @After
    fun cleanup() {
        setLocked(wasLocked)
    }

    private fun setLocked(locked: Boolean) = prefs.putSync(WORKSPACE_LOCK.to(locked))

    private fun homeFolder(container: Int) = FolderInfo().also { it.container = container }

    private fun labels(info: FolderInfo) =
        FolderSystemShortcuts.getPopupDataByItemInfo(info)?.map { it.labelResId }

    @Test
    fun userFolder() {
        setLocked(false)
        assertThat(labels(userFolder))
            .containsExactly(
                R.string.action_add_to_workspace,
                R.string.remove_system_shortcut_label,
            )
            .inOrder()
    }

    @Test
    fun userFolderWithLockedLayout() {
        setLocked(true)
        assertThat(labels(userFolder))
            .containsExactly(R.string.remove_system_shortcut_label)
            .inOrder()
    }

    @Test
    fun categoryFolder() {
        setLocked(false)
        assertThat(labels(categoryFolder))
            .containsExactly(R.string.action_add_to_workspace)
            .inOrder()
        setLocked(true)
        assertThat(labels(categoryFolder)).isEmpty()
    }

    @Test
    fun homeFolder() {
        setLocked(false)
        for (container in intArrayOf(CONTAINER_DESKTOP, CONTAINER_HOTSEAT)) {
            assertThat(labels(homeFolder(container)))
                .containsExactly(R.string.remove_system_shortcut_label)
                .inOrder()
        }
    }

    @Test
    fun linkedHomeFolder() {
        for (locked in booleanArrayOf(false, true)) {
            setLocked(locked)
            for (container in intArrayOf(CONTAINER_DESKTOP, CONTAINER_HOTSEAT)) {
                val folder = homeFolder(container)
                folder.sourceId = DrawerFolder.automaticId("game", false)
                assertThat(labels(folder)).containsExactly(R.string.remove_system_shortcut_label)
                folder.sourceId = UUID.randomUUID().toString()
                assertThat(labels(folder)).containsExactly(R.string.remove_system_shortcut_label)
            }
        }
    }

    @Test
    fun homeFolderWithLockedLayout() {
        setLocked(true)
        for (container in intArrayOf(CONTAINER_DESKTOP, CONTAINER_HOTSEAT)) {
            assertThat(labels(homeFolder(container)))
                .containsExactly(R.string.remove_system_shortcut_label)
        }
    }
}
