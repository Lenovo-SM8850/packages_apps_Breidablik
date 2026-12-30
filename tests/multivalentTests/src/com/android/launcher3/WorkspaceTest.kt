/*
 * Copyright (C) 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.launcher3

import android.content.Intent
import android.graphics.Point
import android.net.Uri
import android.os.Process
import android.platform.test.annotations.DisableFlags
import android.platform.test.annotations.EnableFlags
import android.platform.test.flag.junit.SetFlagsRule
import android.provider.DocumentsContract.Document.MIME_TYPE_DIR
import android.util.Size
import android.view.DragAndDropPermissions
import android.view.MotionEvent
import android.view.View
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.android.launcher3.DropTarget.DragObject
import com.android.launcher3.Flags.FLAG_ENABLE_CURSOR_DRIVEN_WORKFLOWS
import com.android.launcher3.Flags.FLAG_ENABLE_FILE_SYSTEM_FOLDERS_AS_DROP_TARGETS
import com.android.launcher3.Flags.enableFileSystemFoldersAsDropTargets
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_FILE_SYSTEM_FILE
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_FILE_SYSTEM_FOLDER
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_SYSTEM_DRAG
import com.android.launcher3.LauncherState.DESKTOP_DRAG_MODE
import com.android.launcher3.LauncherState.SPRING_LOADED
import com.android.launcher3.celllayout.CellInfo
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import com.android.launcher3.dragndrop.DragOptions
import com.android.launcher3.dragndrop.SystemDragItemInfo
import com.android.launcher3.homescreenfiles.HomeScreenFile
import com.android.launcher3.homescreenfiles.HomeScreenFilesProvider
import com.android.launcher3.homescreenfiles.HomeScreenFilesUpdate
import com.android.launcher3.homescreenfiles.HomeScreenFilesUtils
import com.android.launcher3.integration.util.LauncherActivityScenarioRule
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemCoordinates
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.testutil.rule.TestRules.overrideApplicationInActivity
import com.android.launcher3.util.ReflectionHelpers
import com.android.launcher3.util.RoboApiWrapper.convertToSpy
import com.android.launcher3.util.SandboxApplication
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.lineageos.internal.util.DeviceKeysConstants.Action
import org.mockito.junit.MockitoJUnit
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.reset
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever

@LargeTest
@RunWith(AndroidJUnit4::class)
class WorkspaceTest {

    @get:Rule val flags = SetFlagsRule()
    @get:Rule val mockito = MockitoJUnit.rule()
    @get:Rule val app = SandboxApplication().withModelDependency()
    @get:Rule val appOverride = overrideApplicationInActivity(app, mockito)
    @get:Rule val launcherActivity = LauncherActivityScenarioRule<Launcher>()

    private val nextUniqueId = AtomicInteger(1)

    private fun withLoopWorkspace(block: Workspace<*>.() -> Unit) {
        launcherActivity.executeOnLauncher { launcher ->
            LauncherPrefs.get(launcher).put(LauncherPrefs.LOOP_PAGES, true)
            val workspace = launcher.workspace
            while (workspace.childCount < 3) {
                workspace.insertNewWorkspaceScreen(1000 + workspace.childCount)
            }
        }
        launcherActivity.waitUntil("Workspace pages have not been laid out") {
            it.workspace.isPageScrollsInitialized && !it.workspace.isLayoutRequested
        }
        launcherActivity.executeOnLauncher {
            assumeTrue(it.workspace.panelCount == 1)
            it.workspace.block()
        }
    }

    private fun Workspace<*>.touchDown() {
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, width / 2f, height / 2f, 0)
        try {
            onTouchEvent(down)
        } finally {
            down.recycle()
        }
    }

    @Test
    fun homeOnDefaultPageRunsAction() {
        fun pressHome(action: Action, check: (Launcher) -> Unit = {}) =
            launcherActivity.executeOnLauncher {
                LauncherPrefs.get(it).put(LauncherPrefs.HOME_BUTTON_ACTION, action.value.toString())
                it.workspace.setCurrentPage(it.workspace.defaultPage)
                it.workspace.moveToDefaultScreen()
                check(it)
            }
        pressHome(Action.NOTHING) {
            assertTrue(it.isInState(LauncherState.NORMAL))
            assertFalse(it.stateManager.isInTransition)
        }
        pressHome(Action.ALL_APPS)
        launcherActivity.waitUntil("App drawer is not open") {
            it.isInState(LauncherState.ALL_APPS)
        }
    }

    @Test
    fun touchDownDuringOrdinarySnapKeepsPendingPage() {
        withLoopWorkspace {
            setCurrentPage(0)
            touchDown()
            snapToPage(1)
            touchDown()
            assertTrue(isHandlingTouch)
            computeScroll()
            assertEquals(1, currentPage)
            assertTrue(canSwipePastEdge(true))
        }
    }

    @Test
    fun touchDownDuringWrapKeepsVisiblePagesUnderFinger() {
        withLoopWorkspace {
            val last = childCount - 1
            val stride = getScrollForPage(1) - getScrollForPage(0)
            setCurrentPage(last)
            touchDown()
            scrollBy(stride / 2, 0)
            val first = getChildAt(0)
            val position = first.x - scrollX
            val scroll = scrollX
            val translation = first.translationX
            assertTrue(snapToPageWithVelocity(childCount, 0))
            touchDown()
            computeScroll()
            assertEquals(position, first.x - scrollX, 0.01f)
            if (hasOverlay()) {
                assertEquals(last, currentPage)
                assertEquals(scroll, scrollX)
                assertEquals(translation, first.translationX, 0f)
            } else {
                assertEquals(0, currentPage)
                assertEquals(0f, first.translationX, 0f)
            }
            assertTrue(canSwipePastEdge(true))
        }
    }

    @Test
    fun translatingFirstPageKeepsWallpaperAtLastPageUntilWrapSettles() {
        withLoopWorkspace {
            val last = childCount - 1
            val edge = getScrollForPage(last)
            val step = if (edge > getScrollForPage(0)) 1 else -1
            setCurrentPage(last)
            touchDown()
            mWallpaperOffset.setLockToDefaultPage(false)
            computeScroll()
            val offset = mWallpaperOffset.wallpaperOffsetForScroll(edge)
            assertTrue(offset != mWallpaperOffset.wallpaperOffsetForScroll(getScrollForPage(0)))
            scrollBy(step, 0)
            assertTrue(getChildAt(0).translationX != 0f)
            assertEquals(offset, mWallpaperOffset.wallpaperOffsetForScroll(scrollX), 0f)
            scrollBy(-step, 0)
            assertEquals(offset, mWallpaperOffset.wallpaperOffsetForScroll(scrollX), 0f)
        }
    }

    @Test
    @EnableFlags(FLAG_ENABLE_CURSOR_DRIVEN_WORKFLOWS)
    fun testTouchDrag_RemainsInSpringLoaded() {
        val dragObject = createDragObject(ITEM_TYPE_APPLICATION, createUniqueMediaStoreUri())
        val options = DragOptions().apply { isMouseDrag = false }
        launcherActivity.executeOnLauncher { launcher ->
            launcher.dragController.mOptions = options
            launcher.workspace.onDragStart(dragObject, options)
        }
        // Ensure launcher enters SPRING_LOADED after starting touch drag.
        launcherActivity.waitUntil("Launcher didn't switch to SPRING_LOADED") {
            it.stateManager.state == SPRING_LOADED
        }

        launcherActivity.executeOnLauncher { launcher ->
            dragObject.x = 10 // near left edge
            launcher.workspace.onDragOver(dragObject)
        }
        // Ensure launcher remains in SPRING_LOADED after touch drag over screen edge.
        launcherActivity.waitUntil("Launcher didn't switch to SPRING_LOADED") {
            it.stateManager.state == SPRING_LOADED
        }
    }

    @Test
    @EnableFlags(FLAG_ENABLE_CURSOR_DRIVEN_WORKFLOWS)
    fun testMouseDrag_TransitionsToDesktopDragMode() {
        val dragObject = createDragObject(ITEM_TYPE_APPLICATION, createUniqueMediaStoreUri())
        val options = DragOptions().apply { isMouseDrag = true }

        launcherActivity.executeOnLauncher { launcher ->
            launcher.dragController.mOptions = options
            launcher.workspace.onDragStart(dragObject, options)
        }
        // Ensure launcher enters DESKTOP_DRAG_MODE after starting mouse drag.
        launcherActivity.waitUntil("Launcher didn't switch to DESKTOP_DRAG_MODE") {
            it.stateManager.state == DESKTOP_DRAG_MODE
        }

        launcherActivity.executeOnLauncher { launcher ->
            dragObject.x = 10 // near left edge
            launcher.workspace.onDragOver(dragObject)
        }
        // Ensure launcher changes to SPRING_LOADED after dragging to screen edge.
        launcherActivity.waitUntil("Launcher didn't switch to SPRING_LOADED") {
            it.stateManager.state == SPRING_LOADED
        }

        launcherActivity.executeOnLauncher { launcher ->
            dragObject.x = launcher.workspace.width / 2 // center of workspace
            launcher.workspace.onDragOver(dragObject)
        }

        // Ensure launcher changes back to DESKTOP_DRAG_MODE when dragging away from the screen
        // edge.
        launcherActivity.waitUntil("Launcher didn't switch to SPRING_LOADED") {
            it.stateManager.state == DESKTOP_DRAG_MODE
        }
    }

    @Test
    @DisableFlags(FLAG_ENABLE_FILE_SYSTEM_FOLDERS_AS_DROP_TARGETS)
    fun testAddToExistingFileSystemFolderWithFeatureDisabled() {
        testAddToExistingFileSystemFolder()
    }

    @Test
    @EnableFlags(FLAG_ENABLE_FILE_SYSTEM_FOLDERS_AS_DROP_TARGETS)
    fun testAddToExistingFileSystemFolderWithFeatureEnabled() {
        testAddToExistingFileSystemFolder()
    }

    private fun testAddToExistingFileSystemFolder() {
        launcherActivity.executeOnLauncher { launcher ->
            val displayName = "Folder"
            val dropOverView = createDropOverView(createFolder(displayName))
            val dropOverInfo = dropOverView.tag as ItemInfo
            val expected = enableFileSystemFoldersAsDropTargets()
            val provider = HomeScreenFilesProvider.INSTANCE[launcher].apply { convertToSpy() }
            val times = if (expected) times(1) else times(0)

            // Case: Dropping internal file system file on file system folder.
            var uri = createUniqueMediaStoreUri()
            assertEquals(
                expected,
                launcher.workspace.addToExistingFolder(
                    dropOverView,
                    View(launcher),
                    createDragObject(ITEM_TYPE_FILE_SYSTEM_FILE, uri),
                    false,
                ),
            )
            verify(provider, times)
                .moveToHomeScreen(
                    listOf(uri),
                    HomeScreenFilesUpdate.Extras.builder()
                        .findSpaceStartingFrom(
                            WorkspaceItemCoordinates(
                                dropOverInfo.screenId,
                                dropOverInfo.cellX,
                                dropOverInfo.cellY,
                                dropOverInfo.container,
                            )
                        )
                        .build(),
                    displayName,
                )

            // Case: Dropping internal file system folder on file system folder.
            uri = createUniqueMediaStoreUri()
            assertEquals(
                expected,
                launcher.workspace.addToExistingFolder(
                    dropOverView,
                    View(launcher),
                    createDragObject(ITEM_TYPE_FILE_SYSTEM_FOLDER, uri),
                    false,
                ),
            )
            verify(provider, times)
                .moveToHomeScreen(
                    listOf(uri),
                    HomeScreenFilesUpdate.Extras.builder()
                        .findSpaceStartingFrom(
                            WorkspaceItemCoordinates(
                                dropOverInfo.screenId,
                                dropOverInfo.cellX,
                                dropOverInfo.cellY,
                                dropOverInfo.container,
                            )
                        )
                        .build(),
                    displayName,
                )

            // Case: Dropping external file system file/folder on file system folder.
            uri = createUniqueMediaStoreUri()
            assertEquals(
                expected,
                launcher.workspace.addToExistingFolder(
                    dropOverView,
                    View(launcher),
                    createDragObject(ITEM_TYPE_SYSTEM_DRAG, uri),
                    true,
                ),
            )
            verify(provider, times)
                .moveToHomeScreen(
                    listOf(uri),
                    HomeScreenFilesUpdate.Extras.builder()
                        .findSpaceStartingFrom(
                            WorkspaceItemCoordinates(
                                dropOverInfo.screenId,
                                dropOverInfo.cellX,
                                dropOverInfo.cellY,
                                dropOverInfo.container,
                            )
                        )
                        .build(),
                    displayName,
                )

            // Case: Dropping application on file system folder.
            uri = createUniqueMediaStoreUri()
            assertFalse(
                launcher.workspace.addToExistingFolder(
                    dropOverView,
                    View(launcher),
                    createDragObject(ITEM_TYPE_APPLICATION, uri),
                    false,
                )
            )
            verifyNoMoreInteractions(provider)

            reset(provider)
        }
    }

    @Test
    @DisableFlags(FLAG_ENABLE_FILE_SYSTEM_FOLDERS_AS_DROP_TARGETS)
    fun testWillAddToExistingFileSystemFolderWithFeatureDisabled() {
        testWillAddToExistingFileSystemFolder()
    }

    @Test
    @EnableFlags(FLAG_ENABLE_FILE_SYSTEM_FOLDERS_AS_DROP_TARGETS)
    fun testWillAddToExistingFileSystemFolderWithFeatureEnabled() {
        testWillAddToExistingFileSystemFolder()
    }

    private fun testWillAddToExistingFileSystemFolder() {
        launcherActivity.executeOnLauncher { launcher ->
            val dropOverView = createDropOverView(createFolder("Folder"))
            val expected = enableFileSystemFoldersAsDropTargets()

            // Case: Dropping internal file system file on file system folder.
            assertEquals(
                expected,
                launcher.workspace.willAddToExistingUserFolder(
                    createWorkspaceItemInfo(ITEM_TYPE_FILE_SYSTEM_FILE),
                    dropOverView,
                ),
            )

            // Case: Dropping internal file system folder on file system folder.
            assertEquals(
                expected,
                launcher.workspace.willAddToExistingUserFolder(
                    createWorkspaceItemInfo(ITEM_TYPE_FILE_SYSTEM_FOLDER),
                    dropOverView,
                ),
            )

            // Case: Dropping external file system file/folder on file system folder.
            assertEquals(
                expected,
                launcher.workspace.willAddToExistingUserFolder(
                    createWorkspaceItemInfo(ITEM_TYPE_SYSTEM_DRAG),
                    dropOverView,
                ),
            )

            // Case: Dropping application on file system folder.
            assertFalse(
                launcher.workspace.willAddToExistingUserFolder(
                    createWorkspaceItemInfo(ITEM_TYPE_APPLICATION),
                    dropOverView,
                )
            )
        }
    }

    @Test
    fun testAddToExistingFolder_withDragInfoClearedDuringDrop() {
        launcherActivity.executeOnLauncher { launcher ->
            val workspace = launcher.workspace
            val targetCellLayout =
                (0 until workspace.childCount)
                    .map { workspace.getChildAt(it) }
                    .filterIsInstance<CellLayout>()
                    .first()

            val viewToDrag = View(launcher)
            val lp = CellLayoutLayoutParams(0, 0, 1, 1)
            targetCellLayout.shortcutsAndWidgets.addView(viewToDrag, lp)

            // Mock a folder to accept drops and simulate the race condition.
            val dropOverView =
                mock<com.android.launcher3.folder.FolderIcon>().apply {
                    whenever(acceptDrop(any())).thenReturn(true)
                    whenever(onDrop(any(), any())).thenAnswer {
                        // This simulates a condition where an ending deferred drag session
                        // animation gets finalized in response to a new drag session drop event.
                        workspace.onDragEnd()
                        null
                    }
                }

            // Set up initial drag state via reflection to bypass startDrag dependencies.
            val cellInfo = CellInfo(viewToDrag, 0, CONTAINER_DESKTOP, 0, 0, 1, 1)
            ReflectionHelpers.setField(workspace, "mDragInfo", cellInfo)

            val dragObject = createDragObject(ITEM_TYPE_APPLICATION, createUniqueMediaStoreUri())

            // Call addToExistingFolder directly. This will trigger dropOverView.onDrop(),
            // which in turn fires the mid-drop cleanup event.
            val result = workspace.addToExistingFolder(dropOverView, viewToDrag, dragObject, false)

            assertTrue(result)
            assertEquals(-1, targetCellLayout.shortcutsAndWidgets.indexOfChild(viewToDrag))
        }
    }

    private fun createDragObject(itemType: Int, uri: Uri) =
        mock<DragObject>().apply {
            dragInfo = createWorkspaceItemInfo(itemType, uri)
            originalDragInfo = dragInfo.makeShallowCopy()
            whenever(getVisualCenter(any())).thenAnswer {
                val args = it.arguments
                val res = (args[0] as? FloatArray) ?: FloatArray(2)
                res[0] = x.toFloat()
                res[1] = y.toFloat()
                res
            }
        }

    private fun createDropOverView(folder: HomeScreenFile) =
        mock<View>().apply {
            val cell = Point(1, 2)
            val span = Size(3, 4)

            doReturn(CellLayoutLayoutParams(cell.x, cell.y, span.width, span.height))
                .whenever(this@apply)
                .layoutParams

            doReturn(
                    WorkspaceItemInfo().apply {
                        cellX = cell.x
                        cellY = cell.y
                        intent = HomeScreenFilesUtils.buildLaunchIntent(folder.uri, folder)
                        itemType = HomeScreenFilesUtils.buildItemType(folder)
                        spanX = span.width
                        spanY = span.height
                        title = folder.displayName
                    }
                )
                .whenever(this@apply)
                .tag
        }

    private fun createFolder(displayName: String) =
        HomeScreenFile(
            displayName = displayName,
            isDirectory = true,
            mimeType = MIME_TYPE_DIR,
            uri = createUniqueMediaStoreUri(),
            user = Process.myUserHandle(),
        )

    private fun createWorkspaceItemInfo(itemType: Int, uri: Uri? = null): WorkspaceItemInfo {
        return when (itemType) {
            ITEM_TYPE_SYSTEM_DRAG ->
                SystemDragItemInfo().apply {
                    if (uri != null) {
                        payload =
                            SystemDragItemInfo.UriListPayload(
                                permissions = mock<DragAndDropPermissions>(),
                                uriList = listOf(uri),
                            )
                    }
                }
            else ->
                WorkspaceItemInfo().apply {
                    if (uri != null) intent = Intent().apply { data = uri }
                    this.itemType = itemType
                }
        }
    }

    private fun createUniqueMediaStoreUri(): Uri =
        "content://media/external_primary/file/${nextUniqueId.getAndIncrement()}".toUri()
}
