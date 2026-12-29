// SPDX-License-Identifier: Apache-2.0

package com.android.launcher3

import android.app.Activity
import android.app.ActivityThread
import android.app.AlertDialog
import android.content.ClipDescription
import android.content.ComponentName
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Point
import android.graphics.Rect
import android.os.Process
import android.view.DragEvent
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK
import android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK
import android.widget.Toast
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.LauncherConstants.ActivityCodes
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.accessibility.DragAndDropAccessibilityDelegate
import com.android.launcher3.accessibility.LauncherAccessibilityDelegate
import com.android.launcher3.accessibility.WidgetResizePopupDataSource
import com.android.launcher3.allapps.ActivityAllAppsContainerView
import com.android.launcher3.allapps.AllAppsStore
import com.android.launcher3.allapps.folders.DrawerFolder
import com.android.launcher3.allapps.folders.DrawerFolderChooser
import com.android.launcher3.allapps.folders.DrawerFolderStore
import com.android.launcher3.allapps.folders.MoveToFolderShortcut
import com.android.launcher3.celllayout.CellLayoutLayoutParams
import com.android.launcher3.dagger.ActivityContextComponent
import com.android.launcher3.dragndrop.AddItemActivity
import com.android.launcher3.dragndrop.BaseItemDragListener
import com.android.launcher3.dragndrop.DragLayer
import com.android.launcher3.dragndrop.DragOptions
import com.android.launcher3.dragndrop.LauncherDragController
import com.android.launcher3.folder.Folder
import com.android.launcher3.folder.FolderApps
import com.android.launcher3.folder.FolderAppsSheet
import com.android.launcher3.folder.FolderAppsState
import com.android.launcher3.folder.FolderColors
import com.android.launcher3.folder.FolderMenuPopup
import com.android.launcher3.folder.FolderPopup
import com.android.launcher3.folder.FolderRenameDialogViewModel
import com.android.launcher3.model.IModelWriter
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.AppPairInfo
import com.android.launcher3.model.data.DrawerFolderInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.popup.AppPairRenameDialogViewModel
import com.android.launcher3.popup.AppPairSystemShortcuts
import com.android.launcher3.popup.AppWidgetSystemShortcuts
import com.android.launcher3.popup.ArrowPopup
import com.android.launcher3.popup.CustomWidgetSystemShortcuts
import com.android.launcher3.popup.FileSystemShortcuts
import com.android.launcher3.popup.FolderSystemShortcuts
import com.android.launcher3.popup.PopupControllerForExtraHomeScreenItems
import com.android.launcher3.popup.PopupDataRepository
import com.android.launcher3.popup.PopupDataSource
import com.android.launcher3.popup.SystemShortcut
import com.android.launcher3.shortcuts.DeepShortcutView
import com.android.launcher3.shortcuts.ShortcutKey
import com.android.launcher3.touch.AllAppsItemCustomActionsListener
import com.android.launcher3.touch.CustomActionsListener.Companion.ACTION_POPUP_MENU
import com.android.launcher3.touch.CustomActionsListener.Companion.ACTION_START_DRAG
import com.android.launcher3.touch.ItemClickHandler
import com.android.launcher3.touch.ItemLongClickListener
import com.android.launcher3.touch.WorkspaceItemCustomActionsListener
import com.android.launcher3.touch.WorkspaceWidgetCustomActionsListener
import com.android.launcher3.util.ApiWrapper
import com.android.launcher3.util.KeyboardShortcutsDelegate
import com.android.launcher3.views.AbstractSlideInView
import com.android.launcher3.views.Dialog
import com.android.launcher3.views.Snackbar
import com.android.launcher3.widget.LauncherAppWidgetHostView
import com.android.launcher3.widget.LauncherWidgetHolder
import com.android.launcher3.widget.WidgetStackAddController
import com.android.launcher3.widget.resize.AppWidgetResizeFrameCompose
import com.android.launcher3.widget.resize.FreeWidgetRotateHandles
import com.android.launcher3.widgetpicker.WidgetPickerComposeWrapperImpl
import com.android.launcher3.widgetpicker.WidgetPickerConfig
import com.android.launcher3.widgetpicker.ui.WidgetInteractionInfo
import com.android.launcher3.widgetpicker.ui.WidgetPickerEventListeners
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.mockingDetails
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doCallRealMethod
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@RunWith(AndroidJUnit4::class)
class WorkspaceLockTest {
    private val app = ActivityThread.currentApplication()
    private val prefs = LauncherPrefs.get(app)
    private val original = prefs.get(LauncherPrefs.WORKSPACE_LOCK)
    private val launcher = mock<Launcher>()
    private val drag = mock<LauncherDragController>()
    private val workspace = mock<Workspace<*>>()
    private val bar = mock<DropTargetBar>()
    private val remove = mock<ButtonDropTarget>()
    private val other = mock<ButtonDropTarget>()
    private val keys = KeyboardShortcutsDelegate(launcher)
    private lateinit var delegate: LauncherAccessibilityDelegate
    private val widget =
        object : LauncherAppWidgetInfo(10, ComponentName("test", "Widget")) {
                override fun isReconfigurable() = true
            }
            .apply {
                id = 3
                container = Favorites.CONTAINER_DESKTOP
            }

    private fun lock(value: Boolean) = prefs.putSync(LauncherPrefs.WORKSPACE_LOCK.to(value))

    @Before
    fun setUp() {
        lock(false)
        whenever(launcher.applicationContext).thenReturn(app)
        whenever(launcher.asContext()).thenReturn(launcher)
        whenever(launcher.isInState(LauncherState.NORMAL)).thenReturn(true)
        whenever(launcher.dragController).thenReturn(drag)
        whenever(launcher.workspace).thenReturn(workspace)
        whenever(launcher.dropTargetBar).thenReturn(bar)
        whenever(launcher.getString(any())).thenAnswer { it.arguments.first().toString() }
        whenever(launcher.getText(R.string.page_layout_locked)).thenReturn("locked")
        val layer = mock<DragLayer>()
        whenever(launcher.dragLayer).thenReturn(layer)
        val model = mock<LauncherModel>()
        whenever(launcher.model).thenReturn(model)
        whenever(bar.dropTargets).thenReturn(arrayOf(remove, other))
        whenever(remove.getSupportedAccessibilityAction(any(), any()))
            .thenReturn(R.id.action_remove)
        whenever(other.getSupportedAccessibilityAction(any(), any()))
            .thenReturn(R.id.action_reconfigure)
        delegate = LauncherAccessibilityDelegate(launcher)
        whenever(launcher.accessibilityDelegate).thenReturn(delegate)
    }

    @After fun restore() = lock(original)

    private fun <T : View> T.withItem(item: ItemInfo): T {
        whenever(context).thenReturn(launcher)
        whenever(tag).thenReturn(item)
        whenever(launcher.currentFocus).thenReturn(this)
        return this
    }

    private fun actions(view: View) =
        LauncherAccessibilityDelegate.getSupportedActions(launcher, view)

    private fun ids(view: View) = actions(view).map { it.accessibilityAction.id }

    private fun shortcuts(): List<Int> {
        val groups = mutableListOf<KeyboardShortcutGroup>()
        keys.onProvideKeyboardShortcuts(groups, null, 0)
        return groups.single().items.map { it.keycode }
    }

    private fun ctrl(code: Int) =
        keys.onKeyShortcut(
            code,
            KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, KeyEvent.META_CTRL_ON),
        )

    @Test
    fun keyboardListAndDispatchFollowLock() {
        val view = mock<View>().withItem(widget)
        assertThat(shortcuts())
            .containsExactly(
                KeyEvent.KEYCODE_A,
                KeyEvent.KEYCODE_W,
                KeyEvent.KEYCODE_X,
                KeyEvent.KEYCODE_E,
                KeyEvent.KEYCODE_M,
                KeyEvent.KEYCODE_W,
            )
            .inOrder()
        val saved = actions(view)
        assertThat(ctrl(KeyEvent.KEYCODE_X)).isTrue()
        lock(true)
        assertThat(shortcuts()).containsExactly(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_E).inOrder()
        assertThat(ctrl(KeyEvent.KEYCODE_W)).isNull()
        assertThat(ctrl(KeyEvent.KEYCODE_X)).isNull()
        assertThat(ctrl(KeyEvent.KEYCODE_E)).isTrue()
        for (action in saved.filter { it.keyCode != KeyEvent.KEYCODE_E }) {
            assertThat(action.invokeFromKeyboard(view)).isFalse()
            assertThat(
                    delegate.performAccessibilityAction(view, action.accessibilityAction.id, null)
                )
                .isFalse()
        }
        verify(remove).onAccessibilityDrop(view, widget, R.id.action_remove)
        verify(other).onAccessibilityDrop(view, widget, R.id.action_reconfigure)
    }

    @Test
    fun staleRemoveIsRejectedBeforeCallingDropTarget() {
        val view = mock<View>().withItem(widget)
        val action = actions(view).first { it.keyCode == KeyEvent.KEYCODE_X }
        lock(true)
        assertThat(action.invokeFromKeyboard(view)).isFalse()
        verify(remove, never()).onAccessibilityDrop(any(), any(), any())
        for (allowed in listOf(R.id.action_uninstall, R.id.action_dismiss_prediction)) {
            whenever(other.getSupportedAccessibilityAction(any(), any())).thenReturn(allowed)
            assertThat(ids(view)).containsExactly(allowed)
            assertThat(delegate.performAccessibilityAction(view, allowed, null)).isTrue()
        }
    }

    @Test
    fun folderHotseatAndAllAppsCannotMoveOrAdd() {
        val item =
            WorkspaceItemInfo().apply {
                id = 12
                container = 8
                screenId = 0
            }
        val folder = mock<View>().withItem(item)
        val appInfo = AppInfo().apply { container = Favorites.CONTAINER_ALL_APPS }
        val icon = mock<View>().withItem(appInfo)
        assertThat(ids(folder)).containsAtLeast(R.id.action_move, R.id.action_move_to_workspace)
        assertThat(ids(icon)).contains(R.id.action_add_to_workspace)
        lock(true)
        assertThat(ids(folder))
            .containsNoneOf(
                R.id.action_move,
                R.id.action_move_to_workspace,
                R.id.action_add_to_workspace,
            )
        assertThat(ids(icon)).doesNotContain(R.id.action_add_to_workspace)
        assertThat(delegate.moveToWorkspace(item)).isFalse()
        val results = mutableListOf<Boolean>()
        assertThat(delegate.addToWorkspace(appInfo, false, results::add)).isFalse()
        assertThat(results).containsExactly(false)
        item.container = Favorites.CONTAINER_HOTSEAT
        assertThat(ids(folder))
            .containsNoneOf(R.id.action_move, R.id.action_remove, R.id.action_add_to_workspace)
    }

    @Test
    fun resizingAnIconFromAnOpenMenuIsRefused() {
        val item =
            WorkspaceItemInfo().apply {
                id = 12
                container = Favorites.CONTAINER_DESKTOP
                screenId = 0
            }
        val icon = mock<BubbleTextView>().withItem(item)
        whenever(workspace.canResizeHomeIcon(icon, item.spanX + 1)).thenReturn(true)
        assertThat(ids(icon)).contains(R.id.action_resize)
        val lp = CellLayoutLayoutParams(0, 0, 1, 1)
        whenever(icon.layoutParams).thenReturn(lp)
        val action = WidgetResizePopupDataSource.increaseSizeAction()
        lock(true)
        assertThat(ids(icon)).doesNotContain(R.id.action_resize)
        assertPopupRefused { action.popupAction(launcher, item, icon) }
        verify(icon, never()).layoutParams
    }

    @Test
    fun widgetPopupKeepsOnlySettings() {
        fun labels() =
            AppWidgetSystemShortcuts.getPopupDataByItemInfo(widget).orEmpty().map { it.labelResId }
        val custom =
            LauncherAppWidgetInfo().apply { itemType = Favorites.ITEM_TYPE_CUSTOM_APPWIDGET }
        assertThat(labels())
            .containsExactly(
                R.string.remove_system_shortcut_label,
                R.string.replace_widget,
                R.string.widget_settings,
            )
            .inOrder()
        assertThat(CustomWidgetSystemShortcuts.getPopupDataByItemInfo(custom))
            .containsExactly(PopupDataSource.removePopupData)
        lock(true)
        assertThat(labels()).containsExactly(R.string.widget_settings)
        assertThat(
                AppWidgetSystemShortcuts.getPopupDataByItemInfo(LauncherAppWidgetInfo()).orEmpty()
            )
            .isEmpty()
        assertThat(CustomWidgetSystemShortcuts.getPopupDataByItemInfo(custom).orEmpty()).isEmpty()
    }

    @Test
    fun fileMenuKeepsOpenCopyAndRenameButLosesTrash() {
        val handler = mock<DropTargetHandler>()
        whenever(launcher.dropTargetHandler).thenReturn(handler)
        val files = FileSystemShortcuts(mock())
        for (type in
            listOf(Favorites.ITEM_TYPE_FILE_SYSTEM_FILE, Favorites.ITEM_TYPE_FILE_SYSTEM_FOLDER)) {
            val file = ItemInfo().apply { itemType = type }
            lock(false)
            val menu = files.getPopupDataByItemInfo(file)!!
            assertThat(menu.last().popupAction)
                .isSameInstanceAs(PopupDataSource.removePopupData.popupAction)
            lock(true)
            assertThat(files.getPopupDataByItemInfo(file))
                .containsExactlyElementsIn(menu.dropLast(1))
                .inOrder()
            assertPopupRefused { menu.last().popupAction(launcher, file, mock()) }
            verify(handler, never()).prepareToUndoDelete(any())
        }
    }

    @Test
    fun lockedWidgetLongClicksUseNoticeInsteadOfEmptyPopup() {
        val popup =
            PopupControllerForExtraHomeScreenItems<Launcher>(
                PopupDataRepository(setOf(AppWidgetSystemShortcuts, CustomWidgetSystemShortcuts)),
                drag,
            )
        val host = mock<LauncherAppWidgetHostView>().withItem(LauncherAppWidgetInfo())
        lock(true)
        val empty = mock<com.android.launcher3.popup.PopupController<Launcher>>()
        whenever(launcher.popupControllerForHomeScreenItems).thenReturn(empty)
        assertThat(ItemLongClickListener.showPopupItemContextMenu(launcher, host, widget)).isTrue()
        whenever(launcher.popupControllerForHomeScreenItems).thenReturn(popup)
        mockStatic(Snackbar::class.java).use { snackbar ->
            assertThat(ItemLongClickListener.INSTANCE_WORKSPACE.onLongClick(host)).isTrue()
            assertThat(delegate.performAccessibilityAction(host, ACTION_LONG_CLICK, null)).isTrue()
            WorkspaceWidgetCustomActionsListener.performActions(host, ACTION_POPUP_MENU)
            snackbar.verify(
                {
                    Snackbar.show(
                        eq(launcher),
                        eq("locked" as CharSequence),
                        eq(R.string.home_edit_settings),
                        isNull(),
                        any(),
                    )
                },
                times(3),
            )
            verify(drag, never()).addDragListener(any())
        }
    }

    @Test
    fun staleSystemAndPopupRemoveCannotStartUndo() {
        val view = mock<View>().withItem(widget)
        val handler = mock<DropTargetHandler>()
        whenever(launcher.dropTargetHandler).thenReturn(handler)
        val saved = SystemShortcut.REMOVE.getShortcut(launcher, widget, view)!!
        lock(true)
        assertThat(SystemShortcut.REMOVE.getShortcut(launcher, widget, view)).isNull()
        assertPopupRefused { saved.onClick(view) }
        assertPopupRefused { PopupDataSource.removePopupData.popupAction(launcher, widget, view) }
        verify(handler, never()).prepareToUndoDelete(any())
    }

    @Test
    fun staleWidgetMenusCloseAndExplain() {
        val view = mock<View>().withItem(widget)
        val widgets = SystemShortcut.Widgets(launcher, widget, view)
        lock(true)
        assertPopupRefused { widgets.onClick(view) }
        assertPopupRefused { AppWidgetSystemShortcuts.showReplacements(launcher, widget) }
        verify(launcher, never()).startActivity(any())
    }

    @Test
    fun accessibleCellDisappearsAndRejectsItsSavedClick() {
        val grid = mock<CellLayout>()
        whenever(grid.context).thenReturn(launcher)
        whenever(grid.countX).thenReturn(1)
        whenever(grid.countY).thenReturn(1)
        val cells =
            object : DragAndDropAccessibilityDelegate(grid) {
                override fun intersectsValidDropTarget(id: Int) = id

                override fun getLocationDescriptionForIconDrop(id: Int) = "cell"
            }
        fun visible() = mutableListOf<Int>().also(cells::getVisibleVirtualViews)
        assertThat(visible()).containsExactly(0)
        lock(true)
        assertThat(visible()).isEmpty()
        assertThat(cells.onPerformActionForVirtualView(0, ACTION_CLICK, null)).isFalse()
        verify(drag).cancelDrag()
    }

    @Test
    fun externalDragChecksLockAtEntry() {
        val listener =
            object : BaseItemDragListener<Launcher>(Rect(), 10, 10) {
                init {
                    mContext = launcher
                }

                var starts = 0

                fun begin(e: DragEvent) = onDragStart(e)

                override fun startDrag(
                    preview: Rect,
                    width: Int,
                    viewWidth: Int,
                    pos: Point,
                    options: DragOptions,
                ) {
                    starts++
                }
            }
        val event = mock<DragEvent>()
        whenever(event.clipDescription).thenReturn(ClipDescription("", arrayOf(listener.mimeType)))
        assertThat(listener.begin(event)).isTrue()
        lock(true)
        assertThat(listener.begin(event)).isFalse()
        assertThat(listener.starts).isEqualTo(1)
    }

    @Test
    fun mouseDragIsBlockedForWidgetsIconsAndAllApps() {
        val host = mock<LauncherAppWidgetHostView>().withItem(widget)
        val icon =
            mock<BubbleTextView>()
                .withItem(WorkspaceItemInfo().apply { container = Favorites.CONTAINER_HOTSEAT })
        val appIcon = mock<BubbleTextView>().withItem(AppInfo())
        val mapper = com.android.launcher3.celllayout.CellPosMapper.DEFAULT
        whenever(launcher.cellPosMapper).thenReturn(mapper)
        whenever(launcher.isInState(LauncherState.ALL_APPS)).thenReturn(true)
        fun start() {
            WorkspaceWidgetCustomActionsListener.performActions(host, ACTION_START_DRAG)
            WorkspaceItemCustomActionsListener.performActions(icon, ACTION_START_DRAG)
            AllAppsItemCustomActionsListener.performActions(appIcon, ACTION_START_DRAG)
        }
        lock(true)
        start()
        verify(host, never()).beforeDragStart()
        verify(workspace, never()).startDrag(any(), any())
        verify(drag, never()).addDragSessionListener(any())
        lock(false)
        start()
        verify(host).beforeDragStart()
        verify(workspace, times(2)).startDrag(any(), any())
        verify(drag).addDragSessionListener(any())
    }

    @Test
    fun lockLeavesLinkedFolderContentsEditableButProtectsHomeLayout() {
        for (location in listOf(Favorites.CONTAINER_DESKTOP, Favorites.CONTAINER_HOTSEAT)) {
            lock(false)
            val ordinary = FolderInfo().apply { container = location }
            val linked =
                FolderInfo().apply {
                    container = location
                    sourceId = "90a77748-6dcb-45a7-b38b-f97fc5d0a169"
                }
            assertThat(linked.sourceId).isNotNull()
            for (folder in listOf(ordinary, linked)) {
                assertThat(FolderColors.canEdit(folder)).isTrue()
                assertThat(FolderAppsSheet.canEdit(folder)).isTrue()
                assertThat(FolderSystemShortcuts.getPopupDataByItemInfo(folder))
                    .containsExactly(PopupDataSource.removePopupData)
            }

            lock(true)
            for (folder in listOf(ordinary, linked)) {
                assertThat(FolderColors.canEdit(folder)).isEqualTo(folder === linked)
                assertThat(FolderAppsSheet.canEdit(folder)).isEqualTo(folder === linked)
                assertThat(FolderSystemShortcuts.getPopupDataByItemInfo(folder)).isNull()
            }
        }
    }

    @Test
    fun lockingAnOpenFolderSheetOnlyBlocksHomeSaves() {
        val type = FolderAppsSheet::class.java
        val save = type.getDeclaredMethod("saveChanges").apply { isAccessible = true }
        for (kind in FolderAppsState.Kind.entries) {
            lock(false)
            val sheet = mock<FolderAppsSheet>()
            val apps = mock<FolderApps>()
            whenever(sheet.isOpen).thenReturn(true)
            AbstractSlideInView::class.java.getDeclaredField("mActivityContext").run {
                isAccessible = true
                set(sheet, launcher)
            }
            type.getDeclaredField("state").run {
                isAccessible = true
                set(sheet, FolderAppsState(kind, "1"))
            }
            type.getDeclaredField("folderApps").run {
                isAccessible = true
                set(sheet, apps)
            }
            lock(true)
            assertNotice(if (kind == FolderAppsState.Kind.HOME) 1 else 0) { save.invoke(sheet) }
            verify(sheet).close(true)
            verify(apps, if (kind == FolderAppsState.Kind.HOME) never() else times(1))
                .apply(any(), any(), any())
        }
    }

    private fun assertLockMessage(activity: Activity, action: () -> Unit) {
        val toast = mock<Toast>()
        mockStatic(Toast::class.java).use { factory ->
            factory
                .`when`<Toast> {
                    Toast.makeText(app, R.string.lock_layout_is_on, Toast.LENGTH_SHORT)
                }
                .thenReturn(toast)
            action()
            inOrder(toast, activity).run {
                verify(toast).show()
                verify(activity).finish()
            }
        }
    }

    @Test
    fun pinRequestLockedBeforeAutomaticPlacementShowsReason() {
        val activity = mock<AddItemActivity>()
        whenever(activity.applicationContext).thenReturn(app)
        doCallRealMethod().whenever(activity).onPlaceAutomaticallyClick(null)
        lock(true)
        assertLockMessage(activity) { activity.onPlaceAutomaticallyClick(null) }
    }

    private open class PinActivity : AddItemActivity() {
        public override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) =
            super.onActivityResult(requestCode, resultCode, data)
    }

    @Test
    fun pinBindRefusalReleasesWidgetAndOnlyNotifiesForSuccessfulBind() {
        val type = AddItemActivity::class.java
        val bind =
            type.getDeclaredField("REQUEST_BIND_APPWIDGET").run {
                isAccessible = true
                getInt(null)
            }
        val pending = type.getDeclaredField("pendingBindWidgetId").apply { isAccessible = true }
        for (result in listOf(Activity.RESULT_CANCELED, Activity.RESULT_OK)) {
            lock(false)
            val activity = mock<PinActivity>()
            val holder = mock<LauncherWidgetHolder>()
            whenever(activity.applicationContext).thenReturn(app)
            doCallRealMethod().whenever(activity).onActivityResult(bind, result, null)
            type.getDeclaredField("appWidgetHolder").run {
                isAccessible = true
                set(activity, holder)
            }
            pending.setInt(activity, 42)
            lock(true)
            if (result == Activity.RESULT_OK) {
                assertLockMessage(activity) { activity.onActivityResult(bind, result, null) }
            } else {
                mockStatic(Toast::class.java).use { factory ->
                    activity.onActivityResult(bind, result, null)
                    factory.verifyNoInteractions()
                    verify(activity, never()).finish()
                }
            }
            verify(holder).deleteAppWidgetId(42)
            assertThat(pending.getInt(activity)).isEqualTo(-1)
        }
    }

    @Test
    fun pickerOpenedBeforeLockExplainsRefusalOnlyForHome() {
        val picker = WidgetPickerComposeWrapperImpl.Companion
        val build = picker.javaClass.declaredMethods.single { it.name == "buildEventListeners" }
        build.isAccessible = true
        val api = mock<ApiWrapper>()
        fun listeners(activity: Activity, config: WidgetPickerConfig) =
            build.invoke(picker, activity, config, api, null, null) as WidgetPickerEventListeners
        val home = mock<Activity>()
        val external = mock<Activity>()
        whenever(home.applicationContext).thenReturn(app)
        whenever(external.applicationContext).thenReturn(app)
        val homeEvents = listeners(home, WidgetPickerConfig())
        val externalEvents = listeners(external, WidgetPickerConfig(uiSurface = "external"))
        val drag = mock<WidgetInteractionInfo.WidgetDragInfo>()
        lock(true)
        assertLockMessage(home) { homeEvents.onWidgetInteraction(drag) }
        mockStatic(Toast::class.java).use { factory ->
            externalEvents.onWidgetInteraction(drag)
            factory.verifyNoInteractions()
            verify(external).setResult(eq(Activity.RESULT_OK), any())
            verify(external).finish()
        }
    }

    private fun assertNotice(count: Int = 1, action: () -> Unit) {
        mockStatic(Snackbar::class.java).use { snackbar ->
            action()
            snackbar.verify(
                {
                    Snackbar.show(
                        eq(launcher),
                        eq("locked" as CharSequence),
                        eq(R.string.home_edit_settings),
                        isNull(),
                        any(),
                    )
                },
                times(count),
            )
        }
    }

    private fun assertPopupRefused(action: () -> Unit) {
        val popup = mock<AbstractFloatingView>()
        whenever(popup.isOfType(any())).thenReturn(true)
        val layer = launcher.dragLayer
        whenever(layer.childCount).thenReturn(1)
        whenever(layer.getChildAt(0)).thenReturn(popup)
        assertNotice(action = action)
        verify(popup).close(true)
        whenever(layer.childCount).thenReturn(0)
    }

    private fun Any.field(owner: Class<*>, name: String, value: Any) {
        owner.getDeclaredField(name).apply { isAccessible = true }.set(this, value)
    }

    private fun finishDrag(accessible: Boolean) {
        val component = mock<ActivityContextComponent>()
        whenever(launcher.activityComponent).thenReturn(component)
        val controller =
            object : LauncherDragController(launcher) {
                override fun endWithFlingAnimation() = false

                override fun endDrag() {}

                override fun exitDrag() {}

                override fun isDragging() = true
            }
        val options = DragOptions().apply { isAccessibleDrag = accessible }
        controller.mOptions = options
        fun drop(locked: Boolean) {
            val item = mock<DropTarget.DragObject>()
            item.dragSource = mock()
            controller.mDragObject = item
            whenever(workspace.acceptDrop(item)).thenReturn(true)
            lock(locked)
            if (accessible) controller.completeAccessibleDrag(intArrayOf(1, 2))
            else controller.onDriverDragEnd(1f, 2f)
            assertThat(item.cancelled).isEqualTo(locked)
            verify(workspace, if (locked) never() else times(1)).onDrop(item, options)
            verify(item.dragSource).onDropCompleted(null, item, !locked)
        }
        drop(true)
        if (accessible) verify(workspace, never()).prepareAccessibilityDrop()
        drop(false)
        if (accessible) verify(workspace).prepareAccessibilityDrop()
    }

    @Test fun driverEndCancelsOnlyAfterLock() = finishDrag(false)

    @Test fun accessibleEndCancelsBeforePreparingTargetOnlyAfterLock() = finishDrag(true)

    private fun activityResult(
        code: Int,
        locked: Boolean,
        adding: Boolean,
        loading: Boolean = false,
        lockOnResume: Boolean = locked,
        result: Int = Activity.RESULT_OK,
    ) {
        val actions = mock<HomePageActions>()
        val stack = mock<WidgetStackAddController>()
        whenever(actions.stackAdd).thenReturn(stack)
        launcher.field(Launcher::class.java, "mHomePageActions", actions)
        whenever(stack.onActivityResult(any(), any(), isNull())).thenReturn(true)
        whenever(launcher.isWorkspaceLoading).thenReturn(loading)
        doCallRealMethod().whenever(launcher).processActivityResult()
        val handle =
            Launcher::class
                .java
                .getDeclaredMethod(
                    "handleActivityResult",
                    Integer.TYPE,
                    Integer.TYPE,
                    Intent::class.java,
                )
                .apply { isAccessible = true }
        lock(locked)
        val refused =
            adding && result == Activity.RESULT_OK && if (loading) lockOnResume else locked
        assertNotice(if (refused) 1 else 0) {
            handle.invoke(launcher, code, result, null)
            if (loading) {
                verify(stack, never()).onActivityResult(any(), any(), isNull())
                lock(lockOnResume)
                whenever(launcher.isWorkspaceLoading).thenReturn(false)
                launcher.processActivityResult()
            }
        }
        verify(stack)
            .onActivityResult(code, if (refused) Activity.RESULT_CANCELED else result, null)
    }

    @Test
    fun onlySuccessfulAddResultsAreCancelledAndExplained() {
        for (code in
            listOf(
                ActivityCodes.REQUEST_CREATE_SHORTCUT,
                ActivityCodes.REQUEST_BIND_APPWIDGET,
                ActivityCodes.REQUEST_PICK_APPWIDGET,
                ActivityCodes.REQUEST_CREATE_APPWIDGET,
            )) {
            activityResult(code, false, true)
            activityResult(code, true, true)
            activityResult(code, true, true, result = Activity.RESULT_CANCELED)
        }
        for (code in
            listOf(
                ActivityCodes.REQUEST_RECONFIGURE_APPWIDGET,
                ActivityCodes.REQUEST_BIND_PENDING_APPWIDGET,
            )) {
            activityResult(code, false, false)
            activityResult(code, true, false)
            activityResult(code, true, false, loading = true)
        }
    }

    @Test
    fun queuedAddChecksTheLockAndExplainsAfterLoading() {
        for (atReceipt in listOf(false, true)) {
            for (atReplay in listOf(false, true)) {
                activityResult(
                    ActivityCodes.REQUEST_CREATE_APPWIDGET,
                    atReceipt,
                    true,
                    loading = true,
                    lockOnResume = atReplay,
                )
            }
        }
    }

    private fun down(x: Float = 10f) = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, x, 0)

    @Test
    fun lockedRotateHandlesForwardOutsideHandleAndWidgetTapsToCloseFrame() {
        val handles = mock<FreeWidgetRotateHandles>()
        val frame = mock<AppWidgetResizeFrameCompose>()
        val host = mock<LauncherAppWidgetHostView>()
        whenever(host.width).thenReturn(100)
        whenever(host.height).thenReturn(100)
        whenever(handles.context).thenReturn(launcher)
        val type = FreeWidgetRotateHandles::class.java
        handles.field(type, "mFrame", frame)
        handles.field(type, "mWidget", host)
        handles.field(type, "mLauncher", launcher)
        handles.field(type, "mMapped", FloatArray(2))
        handles.field(type, "mWidgetPoint", FloatArray(2))
        handles.field(type, "mGeometryValid", true)
        doCallRealMethod().whenever(handles).onControllerInterceptTouchEvent(any())
        val handle = down(0f)
        val body = down()
        val outside = down(120f)
        assertThat(handles.onControllerInterceptTouchEvent(handle)).isTrue()
        assertThat(handles.onControllerInterceptTouchEvent(body)).isTrue()
        verify(frame, never()).handleOutsideControllerTouch(any())
        lock(true)
        whenever(frame.handleOutsideControllerTouch(outside)).thenReturn(true)
        for (event in listOf(outside, handle, body)) {
            assertThat(handles.onControllerInterceptTouchEvent(event)).isEqualTo(event === outside)
            verify(frame).handleOutsideControllerTouch(event)
            event.action = MotionEvent.ACTION_UP
            assertThat(handles.onControllerInterceptTouchEvent(event)).isFalse()
            verify(frame).handleOutsideControllerTouch(event)
            event.recycle()
        }
    }

    @Test
    fun openFreeTransformClosesInsteadOfStartingAnotherGesture() {
        val frame = mock<FreeModeTransformFrame>()
        frame.field(FreeModeTransformFrame::class.java, "mLauncher", launcher)
        frame.field(FreeModeTransformFrame::class.java, "mIcon", mock<View>())
        frame.field(FreeModeTransformFrame::class.java, "mTouch", FloatArray(2))
        doCallRealMethod().whenever(frame).onControllerTouchEvent(any())
        val ev = down()
        assertThat(frame.onControllerTouchEvent(ev)).isTrue()
        verify(frame, never()).close(false)
        lock(true)
        assertThat(frame.onControllerTouchEvent(ev)).isTrue()
        verify(frame).close(false)
        ev.recycle()
    }

    @Test
    fun openWidgetResizeFrameOnlyStartsLeftEdgeResizeWhileUnlocked() {
        val frame = mock<AppWidgetResizeFrame>()
        whenever(frame.context).thenReturn(launcher)
        doCallRealMethod().whenever(frame).onControllerTouchEvent(any())
        val type = AppWidgetResizeFrame::class.java
        val target = mock<ResizeTarget>()
        whenever(target.canResizeFromLeft).thenReturn(true)
        frame.field(type, "resizeTarget", target)
        frame.field(type, "touchTargetWidth", 20)
        for (name in listOf("deltaXRange", "deltaYRange", "baselineXRange", "baselineYRange")) {
            frame.field(type, name, AppWidgetResizeFrame.IntRange())
        }
        val handles = type.getDeclaredField("dragHandles").type.declaredConstructors.single()
        handles.isAccessible = true
        frame.field(type, "dragHandles", handles.newInstance(*Array(4) { mock<View>() }))
        whenever(frame.width).thenReturn(100)
        whenever(frame.height).thenReturn(100)
        doAnswer { it.getArgument<Rect>(0).set(0, 0, 100, 100) }.whenever(frame).getHitRect(any())
        val ev = down()
        lock(true)
        assertThat(frame.onControllerTouchEvent(ev)).isFalse()
        verify(frame, never()).getHitRect(any())
        lock(false)
        assertThat(frame.onControllerTouchEvent(ev)).isTrue()
        ev.recycle()
    }

    @Test
    fun staleWidgetResizeClosesAndExplains() {
        val host = mock<LauncherAppWidgetHostView>()
        whenever(launcher.model.isWidgetStackAnchor(widget)).thenReturn(true)
        val action = WidgetResizePopupDataSource.increaseWidthAction()
        lock(true)
        assertPopupRefused { action.popupAction(launcher, widget, host) }
        verify(host, never()).layoutParams
    }

    @Test
    fun stalePairRenameMenuClosesWithoutOpeningDialog() {
        val pair = AppPairInfo()
        val rename = AppPairSystemShortcuts.getPopupDataByItemInfo(pair)!!.last()
        assertThat(rename.labelResId).isEqualTo(R.string.rename_app_label)
        lock(true)
        mockConstruction(Dialog::class.java).use {
            assertPopupRefused { rename.popupAction(launcher, pair, mock()) }
            assertThat(it.constructed()).isEmpty()
        }
    }

    @Test
    fun pairRenameAndResetExplainAndDismissAfterLock() {
        val pair = AppPairInfo().apply { setCustomTitle(launcher, "Old") }
        val writer = mock<IModelWriter>()
        whenever(launcher.modelWriter).thenReturn(writer)
        val dialog = AppPairRenameDialogViewModel(launcher, pair, null)
        dialog.name.value = TextFieldValue("New")
        lock(true)
        assertNotice { assertThat(dialog.submitName()).isTrue() }
        assertNotice {
            dialog.javaClass
                .getDeclaredMethod("resetName")
                .apply { isAccessible = true }
                .invoke(dialog)
        }
        verify(writer, never()).updateItemInDatabase(any())
        assertThat(pair.title).isEqualTo("Old")
        lock(false)
        assertThat(dialog.submitName()).isTrue()
        assertThat(pair.title).isEqualTo("New")
        verify(writer).updateItemInDatabase(pair)
    }

    @Test
    fun folderRenameAndResetExplainOnlyForLockedHomeFolder() {
        val info = FolderInfo().apply { container = Favorites.CONTAINER_DESKTOP }
        val folder = mock<Folder>()
        whenever(folder.info).thenReturn(info)
        val dialog = FolderRenameDialogViewModel(launcher, folder)
        dialog.name.value = TextFieldValue("New")
        lock(true)
        assertNotice { assertThat(dialog.submitName()).isTrue() }
        assertNotice {
            dialog.javaClass
                .getDeclaredMethod("resetName")
                .apply { isAccessible = true }
                .invoke(dialog)
        }
        fun writes() = mockingDetails(folder).invocations.count { it.method.name == "setTitle" }
        assertThat(writes()).isEqualTo(0)
        info.sourceId = "90a77748-6dcb-45a7-b38b-f97fc5d0a169"
        assertNotice(0) { assertThat(dialog.submitName()).isTrue() }
        assertThat(writes()).isEqualTo(1)
        info.sourceId = null
        lock(false)
        assertThat(dialog.submitName()).isTrue()
        assertThat(writes()).isEqualTo(2)
    }

    @Test
    fun openFolderMenuRefusesEditsButStillOpensSettings() {
        val folder = mock<Folder>()
        whenever(folder.info)
            .thenReturn(FolderInfo().apply { container = Favorites.CONTAINER_DESKTOP })
        val menu = mock<FolderMenuPopup>()
        val rows = mock<ViewGroup>()
        menu.field(ArrowPopup::class.java, "mActivityContext", launcher)
        menu.field(FolderPopup::class.java, "folder", folder)
        menu.field(FolderMenuPopup::class.java, "entries", rows)
        FolderPopup::class
            .java
            .getDeclaredMethod("getFolder")
            .apply { isAccessible = true }
            .invoke(doCallRealMethod().whenever(menu))
        whenever(menu.isOpen).thenReturn(true)
        var calls = 0
        fun entry(label: Int): View.OnClickListener {
            val row = mock<DeepShortcutView>()
            val icon = mock<View>()
            val text = mock<BubbleTextView>()
            whenever(row.iconView).thenReturn(icon)
            whenever(row.bubbleText).thenReturn(text)
            whenever(menu.inflateAndAdd<DeepShortcutView>(R.layout.system_shortcut, rows))
                .thenReturn(row)
            val action: () -> Unit = { calls++ }
            FolderMenuPopup::class
                .java
                .getDeclaredMethod("addEntry", Integer.TYPE, Integer.TYPE, Function0::class.java)
                .apply { isAccessible = true }
                .invoke(menu, R.drawable.ic_apps, label, action)
            val listener = argumentCaptor<View.OnClickListener>()
            verify(row).setOnClickListener(listener.capture())
            return listener.firstValue
        }
        val edit = entry(R.string.folder_add_apps)
        val settings = entry(R.string.folder_settings)
        lock(true)
        assertNotice { edit.onClick(rows) }
        assertThat(calls).isEqualTo(0)
        verify(menu).close(true)
        assertNotice(0) { settings.onClick(rows) }
        assertThat(calls).isEqualTo(1)
        lock(false)
        edit.onClick(rows)
        assertThat(calls).isEqualTo(2)
    }

    private fun removalDialog(abandoned: Boolean) {
        val label = if (abandoned) R.string.abandoned_clean_this else R.string.dialog_remove
        val shortcut = mock<WorkspaceItemInfo>()
        shortcut.itemType = Favorites.ITEM_TYPE_DEEP_SHORTCUT
        shortcut.user = Process.myUserHandle()
        whenever(shortcut.isDisabledVersionLower).thenReturn(true)
        whenever(shortcut.getMarketIntent(launcher)).thenReturn(Intent())
        whenever(shortcut.getIntent()).thenReturn(ShortcutKey.makeIntent("id", "pkg"))
        val view = mock<View>().withItem(shortcut)
        fun show(): AlertDialog.Builder {
            val dialog = mock<AlertDialog>()
            val settings =
                org.mockito.Mockito.withSettings().defaultAnswer(org.mockito.Mockito.RETURNS_SELF)
            mockConstruction(AlertDialog.Builder::class.java, settings) { builder, _ ->
                    whenever(builder.create()).thenReturn(dialog)
                }
                .use { dialogs ->
                    val type = ItemClickHandler::class.java
                    if (abandoned) {
                        type
                            .getDeclaredMethod(
                                "onClickPendingAppItem",
                                View::class.java,
                                Launcher::class.java,
                                String::class.java,
                                java.lang.Boolean.TYPE,
                            )
                            .apply { isAccessible = true }
                            .invoke(null, view, launcher, "pkg", false)
                    } else {
                        type
                            .getDeclaredMethod(
                                "maybeCreateAlertDialogForShortcut",
                                WorkspaceItemInfo::class.java,
                                Context::class.java,
                            )
                            .apply { isAccessible = true }
                            .invoke(null, shortcut, launcher)
                    }
                    verify(dialog).show()
                    return dialogs.constructed().single()
                }
        }
        val listener = argumentCaptor<DialogInterface.OnClickListener>()
        verify(show()).setNeutralButton(eq(label), listener.capture())
        lock(true)
        verify(show(), never()).setNeutralButton(any<Int>(), any())
        assertNotice { listener.firstValue.onClick(null, DialogInterface.BUTTON_NEUTRAL) }
        verify(workspace, never()).persistRemoveItemsByMatcher(any(), any())
        lock(false)
        listener.firstValue.onClick(null, DialogInterface.BUTTON_NEUTRAL)
        verify(workspace).persistRemoveItemsByMatcher(any(), any())
    }

    @Test fun abandonedInstallRemovalTracksLock() = removalDialog(true)

    @Test fun disabledShortcutRemovalTracksLock() = removalDialog(false)

    private fun moveShortcut(list: Boolean): Pair<MoveToFolderShortcut, DrawerFolderStore> {
        val store = mock<DrawerFolderStore>()
        val id = "90a77748-6dcb-45a7-b38b-f97fc5d0a169"
        val src = DrawerFolder(id, "Source", true, 0, false, emptyList())
        val info = if (list) DrawerFolderInfo(id, store) else FolderInfo().apply { sourceId = id }
        val folder = mock<Folder>()
        whenever(folder.info).thenReturn(info)
        val item =
            AppInfo().apply {
                container = Favorites.CONTAINER_ALL_APPS
                user = Process.myUserHandle()
                componentName = ComponentName("pkg", "Main")
            }
        val view = mock<View>().withItem(item)
        whenever(view.parent).thenReturn(folder)
        whenever(launcher.supportsDrawerFolders()).thenReturn(true)
        whenever(store.canHold(item)).thenReturn(true)
        whenever(store.foldersOf(any())).thenReturn(listOf(src))
        val apps = mock<ActivityAllAppsContainerView<Launcher>>()
        val all = mock<AllAppsStore>()
        whenever(launcher.appsView).thenReturn(apps)
        whenever(apps.appsStore).thenReturn(all)
        whenever(all.apps).thenReturn(arrayOf(item))
        val shortcut = checkNotNull(MoveToFolderShortcut.create(launcher, item, view, store))
        whenever(view.parent).thenReturn(null)
        return shortcut to store
    }

    @Test
    fun detachedListIconCanStillMoveWhileLocked() {
        val (shortcut, store) = moveShortcut(true)
        lock(true)
        assertNotice(0) { chooseNewFolder(shortcut) }
        verify(store).moveApp(any(), isNull(), any(), any())
    }

    private fun chooseNewFolder(shortcut: MoveToFolderShortcut, beforeChoice: () -> Unit = {}) {
        lateinit var choose: (DrawerFolder?) -> Unit
        mockConstruction(DrawerFolderChooser::class.java) { _, context ->
                @Suppress("UNCHECKED_CAST")
                choose =
                    context.arguments().filterIsInstance<Function1<*, *>>().single()
                        as (DrawerFolder?) -> Unit
            }
            .use {
                shortcut.onClick(mock())
                assertThat(it.constructed()).hasSize(1)
                verify(it.constructed().single()).show()
                beforeChoice()
                choose(null)
            }
    }

    @Test
    fun linkedFolderMoveRechecksAtMenuAndChooser() {
        val (shortcut, store) = moveShortcut(false)
        lock(true)
        mockConstruction(DrawerFolderChooser::class.java).use {
            assertPopupRefused { shortcut.onClick(mock()) }
            assertThat(it.constructed()).isEmpty()
        }
        lock(false)
        assertNotice { chooseNewFolder(shortcut) { lock(true) } }
        verify(store, never()).moveApp(any(), any(), any(), any())
        lock(false)
        chooseNewFolder(shortcut)
        verify(store).moveApp(any(), isNull(), any(), any())
    }
}
