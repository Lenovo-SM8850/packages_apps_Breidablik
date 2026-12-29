/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.graphics.Rect
import android.os.Looper
import android.os.Process
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.test.platform.app.InstrumentationRegistry
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.AbstractFloatingView.TYPE_OPTIONS_POPUP
import com.android.launcher3.AbstractFloatingView.TYPE_SNACKBAR
import com.android.launcher3.DeviceProfile
import com.android.launcher3.HomePageActions
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherModel
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.UndoDeleteController
import com.android.launcher3.Workspace
import com.android.launcher3.dagger.ActivityContextComponent
import com.android.launcher3.dagger.LauncherAppComponent
import com.android.launcher3.deviceprofile.BottomSheetProfile
import com.android.launcher3.deviceprofile.DeviceProperties
import com.android.launcher3.dragndrop.DragController
import com.android.launcher3.dragndrop.DragLayer
import com.android.launcher3.homeedit.HomeEditController
import com.android.launcher3.model.ModelDbController
import com.android.launcher3.model.StackAddResult
import com.android.launcher3.model.StackAddResult.Allowed
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.model.data.PackageItemInfo
import com.android.launcher3.util.BlurBackgroundHelper
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.LauncherBindableItemsContainer.ItemOperator
import com.android.launcher3.util.SandboxApplication
import com.android.launcher3.util.TestUtil
import com.android.launcher3.util.TouchController
import com.android.launcher3.views.OptionsPopupView
import com.android.launcher3.views.Snackbar
import java.time.Duration
import java.util.function.Function
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.mockito.Answers.RETURNS_DEFAULTS
import org.mockito.Mockito.RETURNS_DEEP_STUBS
import org.mockito.kotlin.*
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/** Shows the real sheet over a home screen that is made of mocks. */
abstract class StackSheetHost {
    @get:Rule val app = SandboxApplication().withModelDependency()

    protected val base: Context by lazy { baseContext() }

    /** The activity with the resources and services of [base]. */
    protected val launcher: Launcher =
        mock(
            defaultAnswer = { call ->
                val method = call.method
                val own =
                    try {
                        Context::class.java.getMethod(method.name, *method.parameterTypes)
                    } catch (_: NoSuchMethodException) {
                        null
                    }
                if (own == null) RETURNS_DEFAULTS.answer(call)
                else own.invoke(base, *call.arguments)
            }
        )
    protected val workspace: Workspace<*> = mock<Workspace<*>>()
    protected val model = mock<LauncherModel>()
    protected val actions = mock<HomePageActions>()
    protected val stackAdd = mock<WidgetStackAddController>()
    protected val undo = mock<UndoDeleteController>()
    protected val views = linkedMapOf<Int, LauncherAppWidgetHostView>()
    protected var addition: StackAddResult = Allowed
    protected var candidates = emptyList<StackCandidate>()
    protected lateinit var dragLayer: DragLayer
    private var backHome = mutableListOf<Runnable>()
    protected var isHome = true
    protected lateinit var restore: WidgetStackRestore

    protected open val width = 411
    protected open val height = 891
    protected open val insets = Rect()
    protected open val isLarge = false

    protected open fun baseContext(): Context = ContextThemeWrapper(app, R.style.AppTheme)

    protected val sheet: WidgetStackSheet?
        get() = WidgetStackSheet.getOpen(launcher)

    @Before
    fun setUpLauncher() {
        val inflater = LayoutInflater.from(base).cloneInContext(launcher)
        doReturn(inflater).whenever(launcher).layoutInflater
        doReturn(inflater).whenever(launcher).getSystemService(Context.LAYOUT_INFLATER_SERVICE)
        val component = mock<ActivityContextComponent>()
        whenever(component.getBlurBackgroundHelper()).thenReturn(BlurBackgroundHelper())
        doReturn(component).whenever(launcher).activityComponent
        val properties = mock<DeviceProperties>(defaultAnswer = RETURNS_DEEP_STUBS)
        whenever(properties.widthPx).thenReturn(width)
        whenever(properties.isPhone).thenReturn(!isLarge)
        whenever(properties.isLargeScreen).thenReturn(isLarge)
        val profile = mock<DeviceProfile>(defaultAnswer = RETURNS_DEEP_STUBS)
        doReturn(insets).whenever(profile).insets
        doReturn(properties).whenever(profile).deviceProperties
        doReturn(BottomSheetProfile(insets.top, 0, 0, 1f, 0f)).whenever(profile).bottomSheetProfile
        doReturn(profile).whenever(launcher).deviceProfile
        doReturn(workspace).whenever(launcher).workspace
        doReturn(model).whenever(launcher).model
        doReturn(actions).whenever(launcher).homePageActions
        doReturn(undo).whenever(launcher).undoDeleteController
        doReturn(true).whenever(launcher).isStarted
        doReturn(true).whenever(launcher).isInState(LauncherState.NORMAL)
        doReturn(launcher).whenever(launcher).asContext()
        doReturn(mock<HomeEditController>()).whenever(launcher).homeEditController
        val stores = mock<ModelDbController>()
        whenever(stores.openStoreName).thenReturn(STORE)
        whenever(model.modelDbController).thenReturn(stores)
        whenever(actions.stackAdd).thenReturn(stackAdd)
        whenever(stackAdd.canAdd(any())).thenAnswer { addition }
        whenever(stackAdd.pageWidgets(any())).thenAnswer { candidates }
        whenever(workspace.mapOverItems(any())).thenAnswer {
            val op = it.getArgument<ItemOperator>(0)
            views.values.toList().find { view -> op.evaluate(view.tag as ItemInfo, view) }
        }
        whenever(workspace.getViewByItemId(any())).thenAnswer { views[it.getArgument<Int>(0)] }
        doAnswer {
                val action = it.getArgument<Runnable>(0)
                if (isHome) action.run() else backHome.add(action)
                null
            }
            .whenever(launcher)
            .runWhenBackHome(any())
        doAnswer { isHome }.whenever(launcher).hasBeenResumed()
        restore = newRestore()
        doReturn(restore).whenever(launcher).widgetStackRestore

        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        dragLayer = DragLayer(launcher, null)
        doReturn(dragLayer).whenever(launcher).dragLayer
        doReturn(emptyArray<TouchController>()).whenever(launcher).createTouchControllers()
        dragLayer.setup(mock<DragController>(), workspace)
        dragLayer.setInsets(insets)
        val window = Robolectric.buildActivity(Activity::class.java).setup().visible().get()
        window.setContentView(dragLayer, ViewGroup.LayoutParams(width, height))
        idle()
    }

    @After
    fun closeSheet() {
        AbstractFloatingView.closeAllOpenViews(launcher, false)
        idle()
    }

    /** Lets both threads finish and lays out what they changed. */
    protected fun idle() {
        repeat(3) {
            TestUtil.runOnExecutorSync(MODEL_EXECUTOR) {}
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            dragLayer.measure(exactly(width), exactly(height))
            dragLayer.layout(0, 0, width, height)
        }
    }

    private fun exactly(size: Int) =
        View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)

    protected fun comeHome() {
        isHome = true
        backHome.toList().also { backHome.clear() }.forEach { it.run() }
        idle()
    }

    /** What a launcher that is destroyed does not do any more. */
    protected fun forgetBackHome() = backHome.clear()

    protected fun row(id: Int, name: String = "Widget $id", setup: Boolean = false) =
        object : LauncherAppWidgetInfo(100 + id, ComponentName("app$id", "W")) {
                override fun isReconfigurable() = setup
            }
            .apply {
                this.id = id
                user = Process.myUserHandle()
                container = CONTAINER_DESKTOP
                contentDescription = name
            }

    private var realGrid: Any? = null

    /** Measures widgets for a small grid. The real one needs a newer platform than the tests. */
    private fun setUpGrid() {
        if (realGrid != null) return
        val grid = mock<InvariantDeviceProfile>()
        grid.numColumns = 5
        grid.numRows = 5
        grid.supportedProfiles = emptyList()
        realGrid = ReflectionHelpers.getField(InvariantDeviceProfile.INSTANCE, GRID_FIELD)
        val function = Function<LauncherAppComponent, InvariantDeviceProfile> { grid }
        ReflectionHelpers.setField(InvariantDeviceProfile.INSTANCE, GRID_FIELD, function)
    }

    @After
    fun resetGrid() {
        realGrid?.let {
            ReflectionHelpers.setField(InvariantDeviceProfile.INSTANCE, GRID_FIELD, it)
        }
    }

    /** Gives [row] a size and an installed widget, which can be resized or is of one cell. */
    protected fun install(row: LauncherAppWidgetInfo, canResize: Boolean = true) =
        row.apply {
            setUpGrid()
            spanX = 2
            spanY = 2
            val info =
                AppWidgetProviderInfo().apply {
                    provider = providerName
                    targetCellWidth = 1
                    targetCellHeight = 1
                    resizeMode =
                        if (canResize) AppWidgetProviderInfo.RESIZE_BOTH
                        else AppWidgetProviderInfo.RESIZE_NONE
                    providerInfo =
                        ActivityInfo().apply {
                            applicationInfo = ApplicationInfo().apply { uid = Process.myUid() }
                        }
                }
            shadowOf(AppWidgetManager.getInstance(app)).putWidgetInfo(appWidgetId, info)
        }

    protected fun plain(row: LauncherAppWidgetInfo) =
        mock<LauncherAppWidgetHostView>().also {
            whenever(it.tag).thenReturn(row)
            views[row.id] = it
        }

    /** The anchor is the first of [stored], which can have a hidden row. */
    protected fun stack(
        rows: List<LauncherAppWidgetInfo>,
        shown: Int = 0,
        stored: List<LauncherAppWidgetInfo> = rows,
    ) =
        mock<WidgetStackView>().also {
            whenever(it.tag).thenReturn(stored.first())
            whenever(it.members).thenReturn(rows)
            whenever(it.storedMembers).thenReturn(stored)
            whenever(it.shownIndex).thenReturn(shown)
            views.values.removeAll { old ->
                old is WidgetStackView && old.storedMembers.any(stored::contains)
            }
            stored.forEachIndexed { i, row ->
                views.remove(row.id)
                row.container = if (i == 0) CONTAINER_DESKTOP else stored.first().id
            }
            whenever(model.stackRows(stored.first().id)).thenReturn(stored)
            views[stored.first().id] = it
        }

    internal open fun look(row: LauncherAppWidgetInfo) =
        WidgetLook(
            row.contentDescription!!,
            PackageItemInfo(row.providerName.packageName, row.user).apply {
                title = "App ${row.id}"
            },
        )

    protected fun open(row: LauncherAppWidgetInfo): WidgetStackSheet {
        val state = StackSheetState(STORE, listOf(row.id))
        show(state)
        return checkNotNull(sheet)
    }

    internal fun show(state: StackSheetState) {
        WidgetStackSheet.show(launcher, state, animate = false, ::look)
        idle()
    }

    protected fun newRestore() = WidgetStackRestore(launcher, ::show)

    protected val WidgetStackSheet.memberViews: List<View>
        get() = requireViewById<ViewGroup>(R.id.widget_stack_members).children.toList()

    protected fun <T : View> View.view(id: Int): T = requireViewById(id)

    internal fun optionsPopup(): OptionsPopupView<Launcher>? =
        AbstractFloatingView.getOpenView(launcher, TYPE_OPTIONS_POPUP)

    /** The text of the message at the bottom. */
    protected fun snackbar(): String? =
        AbstractFloatingView.getOpenView<Snackbar>(launcher, TYPE_SNACKBAR)
            ?.requireViewById<TextView>(R.id.label)
            ?.text
            ?.toString()

    protected fun View.texts() =
        (this as ViewGroup)
            .descendants
            .filterIsInstance<TextView>()
            .filter { it.isShown && it.text.isNotEmpty() }
            .map { it.text.toString() }
            .toList()

    protected companion object {
        const val STORE = "home.db"
        private const val GRID_FIELD = "mFunction"
    }
}
