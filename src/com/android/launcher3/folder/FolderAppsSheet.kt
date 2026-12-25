/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.app.ActivityThread
import android.content.Context
import android.graphics.Color
import android.icu.text.ListFormatter
import android.os.Bundle
import android.os.UserHandle
import android.text.Editable
import android.text.TextWatcher
import android.util.AttributeSet
import android.util.Pair
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_DESKTOP
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_HOTSEAT
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.allapps.AllAppsStore
import com.android.launcher3.allapps.folders.DrawerFolderApps
import com.android.launcher3.allapps.folders.DrawerFolderStore
import com.android.launcher3.model.data.DrawerFolderInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.util.PluralMessageFormat
import com.android.launcher3.util.ScreenOnTracker
import com.android.launcher3.views.AbstractSlideInView
import com.android.launcher3.views.Snackbar
import kotlin.math.max

/** Lets the user choose the apps of a folder. Only the save button changes the folder. */
class FolderAppsSheet
@JvmOverloads
constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int = 0) :
    AbstractSlideInView<Launcher>(context, attrs, defStyleAttr) {

    private lateinit var state: FolderAppsState
    private lateinit var folderApps: FolderApps

    private var rows: List<FolderApps.Row> = emptyList()
    private var visibleRows: List<FolderApps.Row> = emptyList()
    private val adapter = RowAdapter()

    private lateinit var body: FrameLayout
    private lateinit var header: View
    private lateinit var title: TextView
    private lateinit var search: EditText
    private lateinit var list: RecyclerView
    private lateinit var layoutManager: LinearLayoutManager
    private lateinit var noResults: TextView
    private lateinit var footer: LinearLayout
    private lateinit var selection: View
    private lateinit var count: TextView
    private lateinit var noneNote: View
    private lateinit var buttons: View
    private lateinit var save: View

    /** Whether the header scrolls with the list, because too few rows would fit below it. */
    private var headerScrolls = false

    private val appsListener = AllAppsStore.OnUpdateListener { refresh() }
    private val screenListener =
        ScreenOnTracker.ScreenOnListener { isOn -> if (!isOn) close(false) }

    override fun onFinishInflate() {
        super.onFinishInflate()
        mContent = requireViewById(R.id.folder_apps_content)
        body = requireViewById(R.id.folder_apps_body)
        header = requireViewById(R.id.folder_apps_header)
        title = requireViewById(R.id.folder_apps_title)
        search = requireViewById(R.id.folder_apps_search)
        list = requireViewById(R.id.folder_apps_list)
        noResults = requireViewById(R.id.folder_apps_no_results)
        footer = requireViewById(R.id.folder_apps_footer)
        selection = requireViewById(R.id.folder_apps_selection)
        count = requireViewById(R.id.folder_apps_count)
        noneNote = requireViewById(R.id.folder_apps_none_note)
        buttons = requireViewById(R.id.folder_apps_buttons)
        save = requireViewById(R.id.folder_apps_save)

        layoutManager = LinearLayoutManager(context)
        list.layoutManager = layoutManager
        list.adapter = adapter
        list.itemAnimator = null
        list.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_DRAGGING) hideKeyboard()
                }

                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    onListMoved()
                }
            }
        )
        search.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence, start: Int, n: Int, after: Int) {}

                override fun onTextChanged(s: CharSequence, start: Int, before: Int, n: Int) {}

                override fun afterTextChanged(s: Editable) {
                    val query = s.toString()
                    if (query == state.query) return
                    state.query = query
                    showRows()
                    list.scrollToPosition(0)
                }
            }
        )
        search.setOnEditorActionListener { _, _, _ ->
            hideKeyboard()
            true
        }
        requireViewById<View>(R.id.folder_apps_cancel).setOnClickListener { close(true) }
        save.setOnClickListener { saveChanges() }
    }

    private fun open(state: FolderAppsState, animate: Boolean) {
        this.state = state
        folderApps =
            when (state.kind) {
                FolderAppsState.Kind.HOME ->
                    HomeFolderApps(mActivityContext, state.folderId.toInt())
                FolderAppsState.Kind.DRAWER -> DrawerFolderApps(mActivityContext, state.folderId)
                FolderAppsState.Kind.LINKED ->
                    DrawerFolderApps(mActivityContext, state.folderId, linked = true)
            }
        rows = folderApps.rows()
        // The folder is gone.
        if (rows.isEmpty()) return
        search.setText(state.query)
        showFolder()
        layoutManager.scrollToPositionWithOffset(state.scrollPosition, state.scrollOffset)

        setScrimAlpha(if (animate) 0f else 1f)
        attachToContainer()
        mIsOpen = true
        if (animate) {
            setUpDefaultOpenAnimation().start()
        } else {
            setTranslationShift(TRANSLATION_SHIFT_OPENED)
            announceAccessibilityChanges()
        }
        // Without touch the focus would stay on the home screen behind the sheet.
        if (!isInTouchMode) post { if (isOpen) search.requestFocus() }
    }

    private fun refresh() {
        if (!isOpen) return
        rows = folderApps.rows()
        if (rows.isEmpty()) close(true) else showFolder()
    }

    private fun showFolder() {
        state.refresh(rows)
        title.text =
            folderApps.title?.takeUnless { it.isBlank() }
                ?: context.getText(R.string.folder_add_apps)
        showRows()
        showSelection()
    }

    private fun showRows() {
        val old = visibleRows
        visibleRows = state.filter(rows)
        DiffUtil.calculateDiff(RowDiff(old, visibleRows), false).dispatchUpdatesTo(adapter)
        if (visibleRows.isEmpty()) {
            noResults.text =
                context.getString(R.string.all_apps_no_search_results, state.query.trim())
        }
        noResults.visibility = if (visibleRows.isEmpty()) VISIBLE else GONE
    }

    private fun showSelection() {
        val text =
            PluralMessageFormat.getIcuPluralString(
                context,
                R.string.folder_apps_selected,
                state.tickedCount(rows),
            )
        // Setting the same text again would make the live region speak again.
        if (text != count.text.toString()) count.text = text
        noneNote.visibility = if (state.removesFolder(rows, storedApps())) VISIBLE else GONE
        save.isEnabled = state.hasChanges(rows)
    }

    /** Stored apps without a row keep a user folder, but do not show an automatic one. */
    private fun storedApps(): Int =
        if (state.kind == FolderAppsState.Kind.HOME) 0
        else
            DrawerFolderStore.INSTANCE.get(mActivityContext)
                .folders
                .find { it.id == state.folderId && it.category == null }
                ?.apps
                ?.size ?: 0

    private fun saveChanges() {
        if (!isOpen) return
        val launcher = mActivityContext
        close(true)
        folderApps.apply(state.atOpen, state.ticked) { result -> showResult(launcher, result) }
    }

    private fun showResult(launcher: Launcher, result: FolderApps.Result) {
        when (result) {
            is FolderApps.Result.Updated -> {}
            is FolderApps.Result.Removed ->
                LinkedFolderActions.removeFolders(launcher, state.folderId, result.folder)
            is FolderApps.Result.Failed ->
                if (!launcher.isDestroyed) {
                    Snackbar.show(launcher, R.string.something_went_wrong, /* onDismissed= */ {})
                }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        mActivityContext.appsView.appsStore.addUpdateListener(appsListener)
        ScreenOnTracker.INSTANCE.get(mActivityContext).addListener(screenListener)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        mActivityContext.appsView.appsStore.removeUpdateListener(appsListener)
        ScreenOnTracker.INSTANCE.get(mActivityContext).removeListener(screenListener)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        requestLayout()
        return super.onApplyWindowInsets(insets)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val insets = mActivityContext.deviceProfile.insets
        val maxWidth = resources.getDimensionPixelSize(R.dimen.folder_apps_sheet_max_width)
        val width = MeasureSpec.getSize(widthMeasureSpec) - insets.left - insets.right
        val side = max(0, (width - maxWidth) / 2)
        setPadding(insets.left + side, insets.top, insets.right + side, 0)
        // The background of the sheet goes on behind the navigation bar and the keyboard. The
        // insets of the device profile leave out the taskbar, those of the window have it.
        val navigation = windowInset(WindowInsets.Type.navigationBars())
        val keyboard = windowInset(WindowInsets.Type.ime())
        mContent.setPadding(0, 0, 0, maxOf(insets.bottom, navigation, keyboard))

        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val footerChanged = stackFooter(buttons.measuredWidth > mContent.measuredWidth * 0.6f)
        if (footerChanged) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (placeHeader(keyboard > 0)) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun windowInset(type: Int): Int = rootWindowInsets?.getInsets(type)?.bottom ?: 0

    /** Puts the buttons below the number of apps, for large fonts and long translations. */
    private fun stackFooter(stacked: Boolean): Boolean {
        val orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (footer.orientation == orientation) return false
        footer.orientation = orientation
        selection.layoutParams =
            (selection.layoutParams as LinearLayout.LayoutParams).apply {
                width = if (stacked) ViewGroup.LayoutParams.MATCH_PARENT else 0
                weight = if (stacked) 0f else 1f
            }
        return true
    }

    /** Lays out the list below the header, or both as one if less than three rows would fit. */
    private fun placeHeader(keyboardShown: Boolean): Boolean {
        // Measured without a limit, because a small window may be lower than the header.
        val width = MeasureSpec.makeMeasureSpec(body.measuredWidth, MeasureSpec.EXACTLY)
        val anyHeight = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val titleShown = title.visibility == VISIBLE
        header.measure(width, anyHeight)
        if (!titleShown) title.measure(width, anyHeight)
        val searchHeight = header.measuredHeight - if (titleShown) title.measuredHeight else 0
        val fullHeight = searchHeight + title.measuredHeight
        val rowHeight = resources.getDimensionPixelSize(R.dimen.folder_apps_row_height)
        headerScrolls = body.measuredHeight - fullHeight < MIN_ROWS * rowHeight
        // The search field has to be in sight while typing.
        val showTitle = !(headerScrolls && keyboardShown)
        val height = if (showTitle) fullHeight else searchHeight

        val margin = if (headerScrolls) 0 else height
        val padding = if (headerScrolls) height else 0
        val listParams = list.layoutParams as ViewGroup.MarginLayoutParams
        if (
            titleShown == showTitle &&
                listParams.topMargin == margin &&
                list.paddingTop == padding &&
                header.layoutParams.height == height
        ) {
            return false
        }
        title.visibility = if (showTitle) VISIBLE else GONE
        list.clipToPadding = !headerScrolls
        list.setPadding(0, padding, 0, 0)
        setTopMargin(list, margin)
        setTopMargin(noResults, height)
        header.layoutParams = header.layoutParams.apply { this.height = height }
        return true
    }

    private fun setTopMargin(view: View, margin: Int) {
        view.layoutParams =
            (view.layoutParams as ViewGroup.MarginLayoutParams).apply { topMargin = margin }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // The open animation starts before the height is known.
        setTranslationShift(mTranslationShift)
        onListMoved()
    }

    private fun onListMoved() {
        val firstRow = layoutManager.findViewByPosition(0)
        header.translationY =
            when {
                !headerScrolls || visibleRows.isEmpty() -> 0f
                firstRow == null -> -header.height.toFloat()
                else -> (firstRow.top - list.paddingTop).coerceIn(-header.height, 0).toFloat()
            }

        val position = layoutManager.findFirstVisibleItemPosition()
        val row = layoutManager.findViewByPosition(position) ?: return
        state.scrollPosition = position
        state.scrollOffset = row.top - list.paddingTop
    }

    override fun onControllerInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            mNoIntercept = list.canScrollVertically(-1) && popupContainer.isEventOverView(list, ev)
        }
        return super.onControllerInterceptTouchEvent(ev)
    }

    override fun onBackInvoked() {
        if (rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true) {
            hideKeyboard()
            animateSwipeToDismissProgressToStart()
        } else {
            super.onBackInvoked()
        }
    }

    private fun hideKeyboard() {
        mActivityContext.hideKeyboard()
        search.clearFocus()
    }

    override fun handleClose(animate: Boolean) {
        if (isOpen) hideKeyboard()
        handleClose(animate, CLOSE_DURATION_MS)
    }

    override fun getScrimColor(context: Context): Int =
        ColorUtils.setAlphaComponent(Color.BLACK, SCRIM_ALPHA)

    // The type of the other sheet that edits an item. Both are never open at once.
    override fun isOfType(type: Int): Boolean =
        (type and AbstractFloatingView.TYPE_ICON_PICKER_BOTTOM_SHEET) != 0

    override fun getAccessibilityTarget(): Pair<View, String> =
        Pair.create(this, context.getString(R.string.folder_add_apps))

    override fun getAccessibilityInitialFocusView(): View = title

    private inner class RowAdapter : RecyclerView.Adapter<RowHolder>() {
        override fun getItemCount() = visibleRows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            RowHolder(
                LayoutInflater.from(parent.context).inflate(R.layout.folder_apps_row, parent, false)
            )

        override fun onBindViewHolder(holder: RowHolder, position: Int) =
            holder.bind(visibleRows[position])
    }

    private inner class RowHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val icon: ImageView = view.requireViewById(R.id.folder_apps_row_icon)
        private val name: TextView = view.requireViewById(R.id.folder_apps_row_name)
        private val otherFolders: TextView = view.requireViewById(R.id.folder_apps_row_folder)
        private val check: CheckBox = view.requireViewById(R.id.folder_apps_row_check)

        init {
            view.setOnClickListener {
                visibleRows.getOrNull(bindingAdapterPosition)?.let { row ->
                    state.toggle(row)
                    check.isChecked = state.isTicked(row)
                    showSelection()
                }
            }
            view.accessibilityDelegate =
                object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = CheckBox::class.java.name
                        info.isCheckable = true
                        info.isChecked = check.isChecked
                    }
                }
        }

        fun bind(row: FolderApps.Row) {
            val folders =
                row.otherFolders
                    .takeUnless { it.isEmpty() }
                    ?.let {
                        ListFormatter.getInstance(resources.configuration.locales[0]).format(it)
                    }
                    ?.let { context.getString(R.string.folder_apps_in_folder, it) }
            icon.setImageDrawable(row.app.newIcon(context))
            name.text = row.app.title
            otherFolders.text = folders
            otherFolders.visibility = if (folders == null) GONE else VISIBLE
            check.isChecked = state.isTicked(row)
            check.jumpDrawablesToCurrentState()

            itemView.isEnabled = !row.paused
            check.isEnabled = !row.paused
            val alpha = if (row.paused) DISABLED_ALPHA else 1f
            name.alpha = alpha
            otherFolders.alpha = alpha
            // The description of an app tells work apps and clones apart.
            itemView.contentDescription =
                listOfNotNull(
                        row.app.contentDescription?.takeUnless { it.isEmpty() } ?: row.app.title,
                        folders,
                    )
                    .joinToString(", ")
        }
    }

    private class RowDiff(
        private val old: List<FolderApps.Row>,
        private val new: List<FolderApps.Row>,
    ) : DiffUtil.Callback() {
        override fun getOldListSize() = old.size

        override fun getNewListSize() = new.size

        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
            old[oldItemPosition].app.key == new[newItemPosition].app.key

        // The icon and the name of an app change in place, so there is nothing to compare.
        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) = false
    }

    companion object {
        private const val CLOSE_DURATION_MS = 200L
        private const val SCRIM_ALPHA = 82
        private const val DISABLED_ALPHA = 0.38f
        private const val MIN_ROWS = 3

        /** Whether the apps of [folder] can be changed. */
        fun canEdit(folder: FolderInfo): Boolean =
            // A folder of the app list is no part of the home layout, so the lock leaves it. The
            // apps of a linked home folder are those of such a folder.
            folder is DrawerFolderInfo ||
                ((folder.container == CONTAINER_DESKTOP || folder.container == CONTAINER_HOTSEAT) &&
                    (folder.sourceId != null ||
                        Utilities.isWorkspaceEditAllowed(ActivityThread.currentApplication())))

        fun show(launcher: Launcher, folder: FolderInfo) {
            val sourceId = folder.sourceId
            show(
                launcher,
                if (folder is DrawerFolderInfo) {
                    FolderAppsState(FolderAppsState.Kind.DRAWER, folder.folderId)
                } else if (sourceId != null) {
                    FolderAppsState(FolderAppsState.Kind.LINKED, sourceId)
                } else {
                    FolderAppsState(
                        FolderAppsState.Kind.HOME,
                        folder.id.toString(),
                        launcher.model.modelDbController.openStoreName,
                    )
                },
                animate = true,
            )
        }

        /** The state of the sheet that is open now, if any. */
        internal fun openState(launcher: Launcher): FolderAppsState? =
            (AbstractFloatingView.getOpenView<AbstractFloatingView>(
                    launcher,
                    AbstractFloatingView.TYPE_ICON_PICKER_BOTTOM_SHEET,
                ) as? FolderAppsSheet)
                ?.state

        internal fun show(launcher: Launcher, state: FolderAppsState, animate: Boolean) {
            val sheet =
                launcher.layoutInflater.inflate(
                    R.layout.folder_apps_sheet,
                    launcher.dragLayer,
                    false,
                ) as FolderAppsSheet
            sheet.open(state, animate)
        }
    }
}

/**
 * Opens [FolderAppsSheet] again after its screen was recreated or bound anew, once the workspace
 * and the app list are there. A folder that is gone or of another database is dropped.
 */
class FolderAppsRestore(
    private val openState: () -> FolderAppsState?,
    private val loaded: () -> Boolean,
    private val storeName: () -> String,
    private val serials: () -> Map<UserHandle, Long>,
    private val show: (FolderAppsState) -> Unit,
) {
    constructor(
        launcher: Launcher
    ) : this(
        { FolderAppsSheet.openState(launcher) },
        { !launcher.isWorkspaceLoading && launcher.appsView.appsStore.apps.isNotEmpty() },
        { launcher.model.modelDbController.openStoreName },
        {
            val cache = UserCache.INSTANCE.get(launcher)
            cache.userProfiles.associateWith { cache.getSerialNumberForUser(it) }
        },
        { FolderAppsSheet.show(launcher, it, animate = false) },
    )

    private var pending: Bundle? = null

    /** Whether the workspace was bound since [restore]; a bind closes the sheet. */
    private var workspaceBound = false

    /** Saves the open sheet, or the one that still waits to be opened. */
    fun save(outState: Bundle) {
        val saved = openState()?.save(serials()) ?: pending
        if (saved != null) outState.putBundle(KEY, saved)
    }

    /** Takes what [save] wrote, to open it after the next bind. */
    fun restore(savedState: Bundle?) {
        pending = savedState?.getBundle(KEY)
        workspaceBound = false
    }

    fun onWorkspaceBound() {
        workspaceBound = true
        openPending()
    }

    fun onAppsUpdated() = openPending()

    fun clear() {
        pending = null
    }

    private fun openPending() {
        val saved = pending ?: return
        if (!workspaceBound || !loaded()) return
        pending = null
        val state = FolderAppsState.restore(saved, serials())
        if (state.store != null && state.store != storeName()) return
        show(state)
    }

    private companion object {
        const val KEY = "launcher.folder_apps"
    }
}
