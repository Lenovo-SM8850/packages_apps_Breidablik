/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.widget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.util.AttributeSet
import android.util.Pair
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.view.children
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.dagger.LauncherComponentProvider.appComponent
import com.android.launcher3.homeedit.PageDrag
import com.android.launcher3.homeedit.moved
import com.android.launcher3.homeedit.scrollSpeed
import com.android.launcher3.logging.StatsLogManager.LauncherEvent.IGNORE
import com.android.launcher3.model.StackAddResult
import com.android.launcher3.model.StackEditResult
import com.android.launcher3.model.data.LauncherAppWidgetInfo
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import com.android.launcher3.util.SafeCloseable
import com.android.launcher3.util.ScreenOnTracker
import com.android.launcher3.views.LauncherBottomSheet
import com.android.launcher3.views.OptionsPopupView
import com.android.launcher3.views.Snackbar
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The widgets of a stack, to reorder, remove and add them. Also for a single widget, which the
 * first addition makes a stack. Shows what is on the home screen now and is read again after each
 * change.
 */
class WidgetStackSheet
@JvmOverloads
constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int = 0) :
    LauncherBottomSheet<Launcher>(context, attrs, defStyleAttr) {

    private lateinit var editor: WidgetStackEditor

    private lateinit var scroller: ScrollView
    private lateinit var title: TextView
    private lateinit var members: LinearLayout
    private lateinit var additionHeader: View
    private lateinit var noAddition: TextView
    private lateinit var picker: View
    private lateinit var candidatesHeader: View
    private lateinit var candidates: LinearLayout

    /** The widgets of [memberRows], which the requests are for. */
    private var shownRows: List<StackRowKey> = emptyList()

    /** By the ids of their items. */
    private var memberRows: Map<Int, MemberRow> = emptyMap()
    private var candidateRows: Map<Int, CandidateRow> = emptyMap()

    private val looks = HashMap<Int, WidgetLook>()
    private val wantedLooks = HashSet<Int>()

    private val drag by lazy {
        PageDrag(
            scroller,
            members,
            vertical = true,
            scrollNear = ::scrollNear,
            onDrop = { place -> held?.let { moveTo(it, place) } },
        )
    }
    private var held: MemberRow? = null
    private var scrollTime = 0L

    /** Whether something changed while a row was held. */
    private var isStale = false

    private var isMovedByKey = false

    private class Options(
        val popup: OptionsPopupView<Launcher>,
        val row: StackRowKey,
        val hasSetup: Boolean,
    )

    /** The open menu of a row. */
    private var openOptions: Options? = null

    /** Whether the sheet comes back, so that its state is still in use. */
    private var isKept = false

    private var changes: SafeCloseable? = null
    private val refreshLater = Runnable { refresh() }
    private val screenListener =
        ScreenOnTracker.ScreenOnListener { isOn -> if (!isOn) close(false) }

    override fun onFinishInflate() {
        super.onFinishInflate()
        mContent = requireViewById(R.id.widget_stack_content)
        scroller = requireViewById(R.id.widget_stack_scroller)
        title = requireViewById(R.id.widget_stack_title)
        members = requireViewById(R.id.widget_stack_members)
        additionHeader = requireViewById(R.id.widget_stack_add_header)
        noAddition = requireViewById(R.id.widget_stack_no_room)
        picker = requireViewById(R.id.widget_stack_picker)
        candidatesHeader = requireViewById(R.id.widget_stack_home_header)
        candidates = requireViewById(R.id.widget_stack_candidates)
        picker.setOnClickListener { request { editor.addFromPicker(shownRows) } }
    }

    private fun open(editor: WidgetStackEditor, animate: Boolean) {
        this.editor = editor
        val content = editor.read() ?: return
        show(content)

        setScrimAlpha(if (animate) 0f else 1f)
        attachToContainer()
        post(::applySheetBlur)
        mIsOpen = true
        if (animate) {
            setUpDefaultOpenAnimation().start()
        } else {
            setTranslationShift(TRANSLATION_SHIFT_OPENED)
            announceAccessibilityChanges()
        }
        // Without touch the focus would stay on the home screen behind the sheet.
        if (!isInTouchMode) post { if (isOpen && !hasFocus()) scroller.requestFocus() }
    }

    /** False if a change runs, or if the finger holds a row. */
    private val canRequest: Boolean
        get() = isOpen && !drag.isBusy && editor.canEdit

    /** Reads the widgets again if [start] finds others than the sheet shows. */
    private fun request(start: () -> Boolean): Boolean {
        if (!canRequest) return false
        return start().also { if (!it) refreshSoon() }
    }

    /** Reads the widgets again. They are all gone for a moment while the home screen is bound. */
    fun refresh() {
        removeCallbacks(refreshLater)
        if (!isOpen || mActivityContext.isWorkspaceLoading) return
        if (drag.isHeld) {
            if (editor.currentRows() == shownRows) {
                isStale = true
                return
            }
            cancelDrag()
        }
        isStale = false
        val content = editor.read()
        if (content != null) show(content) else if (!editor.isTakingOut) close(true)
    }

    internal fun isAt(place: StackSheetState) = editor.state.isAt(place)

    /** An addition from here or from before this sheet was opened. */
    internal fun onAdditionEnded() = editor.onAdditionEnded()

    /** An edit from here has its own callback. */
    internal fun onEditEnded() {
        if (!editor.isRequesting) refreshSoon()
    }

    private fun refreshSoon() {
        removeCallbacks(refreshLater)
        post(refreshLater)
    }

    private fun show(content: StackSheetContent) {
        keepingFocus {
            shownRows = content.rows.map { it.stackKey }
            memberRows =
                content.rows.associate { row ->
                    row.id to (memberRows[row.id] ?: MemberRow()).also { it.bind(row, content) }
                }
            val views = memberRows.values.map { it.view }
            drag.onReorder(views)
            members.setRows(views)

            val canAdd = content.addition == StackAddResult.Allowed
            additionHeader.setShown(content.addition != null)
            noAddition.setShown(content.addition != null && !canAdd)
            noAddition.text = content.addition?.message(context)
            noAddition.contentDescription = content.addition?.message(context, spoken = true)
            picker.setShown(canAdd)
            candidatesHeader.setShown(content.candidates.isNotEmpty())
            candidateRows =
                content.candidates.associate { candidate ->
                    val id = candidate.widget.id
                    id to (candidateRows[id] ?: CandidateRow()).also { it.bind(candidate) }
                }
            candidates.setRows(candidateRows.values.map { it.view })
        }
        openOptions?.let { open ->
            val row = content.rows.find { it.stackKey == open.row }
            if (!content.isStack || row?.isReconfigurable != open.hasSetup) open.popup.close(false)
        }
        loadLooks(content.rows + content.candidates.map { it.widget })
    }

    private fun View.setShown(shown: Boolean) {
        visibility = if (shown) VISIBLE else GONE
    }

    private fun LinearLayout.setRows(rows: List<View>) {
        children.filterNot(rows::contains).toList().forEach(::removeView)
        rows.forEachIndexed { i, row ->
            if (getChildAt(i) !== row) {
                removeView(row)
                addView(row, i)
            }
        }
    }

    /** A row loses the focus of the keyboard and of a screen reader when it gets a new place. */
    private fun keepingFocus(change: () -> Unit) {
        val focused = findFocus()
        val nearFocused = controlsNear(focused)
        val spoken = findAccessibilityFocus(this)
        val spokenPlace = memberRows.values.indexOfFirst { spoken.isIn(it.view) }
        change()
        if (focused != null && !focused.isFocused && !(focused.isThere && focused.requestFocus())) {
            takeFocus(nearFocused())
        }
        if (spoken != null && !spoken.isAccessibilityFocused) {
            // A new place is known after the next layout.
            post {
                if (!isOpen || isAnythingSpoken) return@post
                val row = memberRows.values.toList().let { it.getOrNull(spokenPlace) ?: it.last() }
                val target = if (spoken.isThere) spoken else row.texts
                target.performAccessibilityAction(ACTION_ACCESSIBILITY_FOCUS, null)
            }
        }
    }

    private val View.isThere
        get() = isAttachedToWindow && isShown

    private val isAnythingSpoken
        get() = findAccessibilityFocus(popupContainer) != null

    private fun takeReaderFocus(controls: List<View>) {
        controls.firstOrNull {
            it.isThere && it.performAccessibilityAction(ACTION_ACCESSIBILITY_FOCUS, null)
        }
    }

    private fun takeFocus(controls: List<View>) {
        controls.firstOrNull { it.isThere && it.requestFocus() }
    }

    /** What can take the focus of [view] once it is gone, the nearest first. */
    private fun controlsNear(view: View?): () -> List<View> {
        fun <T> Collection<T>.from(place: Int) = drop(place) + take(place).reversed()
        val member = memberRows.values.indexOfFirst { view.isIn(it.view) }
        val candidate = candidateRows.values.indexOfFirst { view.isIn(it.view) }
        return {
            val stack = memberRows.values.from(max(0, member)).flatMap { it.controls }
            val home = candidateRows.values.from(max(0, candidate)).map { it.view }
            val nearest = if (candidate < 0) stack + picker + home else home + picker + stack
            nearest + scroller
        }
    }

    private fun View?.isIn(parent: View): Boolean =
        this != null && generateSequence(this) { it.parent as? View }.any { it === parent }

    private fun findAccessibilityFocus(view: View): View? =
        if (view.isAccessibilityFocused) view
        else (view as? ViewGroup)?.children?.firstNotNullOfOrNull(::findAccessibilityFocus)

    private fun loadLooks(rows: List<LauncherAppWidgetInfo>) {
        val missing = rows.filter { it.providerName != null && wantedLooks.add(it.appWidgetId) }
        if (missing.isEmpty()) return
        MODEL_EXECUTOR.execute {
            val loaded = missing.associate { it.appWidgetId to editor.loadLook(it) }
            MAIN_EXECUTOR.execute {
                looks += loaded
                memberRows.values.forEach { it.showLook() }
                candidateRows.values.forEach { it.showLook() }
            }
        }
    }

    /** The icon and the texts of a widget. */
    private abstract inner class Row(layout: Int, parent: ViewGroup) {
        val view: View = mActivityContext.layoutInflater.inflate(layout, parent, false)
        private val icon: ImageView = view.requireViewById(R.id.widget_stack_row_icon)
        private val name: TextView = view.requireViewById(R.id.widget_stack_row_name)
        private val app: TextView = view.requireViewById(R.id.widget_stack_row_app)
        private val status: TextView = view.requireViewById(R.id.widget_stack_row_status)
        private var spokenStatus: CharSequence? = null

        lateinit var info: LauncherAppWidgetInfo
            private set

        fun bind(info: LauncherAppWidgetInfo, statusText: String?, spoken: String? = statusText) {
            this.info = info
            status.text = statusText
            status.setShown(statusText != null)
            spokenStatus = spoken
            showLook()
        }

        fun showLook() {
            val look = looks[info.appWidgetId]
            val appName = look?.app?.title
            name.text = look?.name ?: info.contentDescription
            app.text = appName
            // Many apps name their only widget like themselves.
            app.setShown(appName != null && appName.toString() != name.text.toString())
            icon.setImageDrawable(look?.app?.newIcon(context))
            describe(
                name.text,
                listOfNotNull(name.text, appName.takeIf { app.visibility == VISIBLE }, spokenStatus)
                    .joinToString(", "),
            )
        }

        fun setStatusColor(color: Int) = status.setTextColor(context.getColor(color))

        fun setDimmed(dimmed: Boolean) {
            for (part in listOf(icon, name, app)) part.alpha = if (dimmed) DISABLED_ALPHA else 1f
        }

        protected abstract fun describe(name: CharSequence, description: CharSequence)
    }

    private inner class CandidateRow : Row(R.layout.widget_stack_candidate, candidates) {
        init {
            view.setOnClickListener {
                if (view.isEnabled) request { editor.addFromPage(shownRows, info) }
            }
        }

        fun bind(candidate: StackCandidate) {
            val isPossible = candidate.isPossible
            view.isEnabled = isPossible
            setDimmed(!isPossible)
            if (isPossible) {
                bind(candidate.widget, null)
            } else {
                bind(
                    candidate.widget,
                    candidate.result.message(context),
                    candidate.result.message(context, spoken = true),
                )
            }
        }

        override fun describe(name: CharSequence, description: CharSequence) {
            view.contentDescription = description
        }
    }

    private inner class MemberRow : Row(R.layout.widget_stack_member, members) {
        val texts: View = view.requireViewById(R.id.widget_stack_row_texts)
        private val options: ImageButton = view.requireViewById(R.id.widget_stack_row_options)
        private val handle: View = view.requireViewById(R.id.widget_stack_row_handle)
        val controls = listOf(options, handle)
        private var isStack = false

        /** The widget that the row shows. [info] can have another one by now. */
        private lateinit var key: StackRowKey

        private val reordering =
            object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfo,
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    val place = members.indexOfChild(view)
                    if (place > 0) {
                        info.addAction(
                            AccessibilityAction(
                                R.id.action_move_up,
                                context.getString(R.string.icon_photo_move_up),
                            )
                        )
                    }
                    if (place < members.childCount - 1) {
                        info.addAction(
                            AccessibilityAction(
                                R.id.action_move_down,
                                context.getString(R.string.icon_photo_move_down),
                            )
                        )
                    }
                }

                override fun performAccessibilityAction(host: View, action: Int, args: Bundle?) =
                    when (action) {
                        R.id.action_move_up -> moveBy(-1)
                        R.id.action_move_down -> moveBy(1)
                        else -> super.performAccessibilityAction(host, action, args)
                    }
            }

        init {
            view.tag = this
            setStatusColor(R.color.materialColorPrimary)
            texts.accessibilityDelegate = reordering
            handle.accessibilityDelegate = reordering
            setUpHandle()
        }

        fun bind(row: LauncherAppWidgetInfo, content: StackSheetContent) {
            isStack = content.isStack
            key = row.stackKey
            handle.setShown(isStack)
            options.setShown(isStack || row.isReconfigurable)
            if (isStack) {
                options.setImageResource(R.drawable.ic_more_vert_dots)
                options.setOnClickListener { showOptions() }
            } else {
                options.setImageResource(R.drawable.ic_setting)
                options.setOnClickListener { request { editor.openSettings(key) } }
            }
            val isOnHome = row === content.shown
            bind(row, if (isOnHome) context.getString(R.string.widget_stack_shown) else null)
        }

        override fun describe(name: CharSequence, description: CharSequence) {
            texts.contentDescription = description
            handle.contentDescription = control(R.string.action_move, name)
            options.contentDescription =
                control(
                    if (isStack) R.string.widget_picker_widget_options_button_description
                    else R.string.widget_settings,
                    name,
                )
        }

        private fun control(action: Int, name: CharSequence) =
            listOf(context.getString(action), name).joinToString(", ")

        /**
         * Like the arrows of the keyboard: true if there is a place, even if it is not free yet.
         */
        fun moveBy(places: Int): Boolean {
            val place = members.indexOfChild(view) + places
            if (!isStack || place !in 0 until members.childCount) return false
            if (canRequest) isMovedByKey = moveTo(this, place)
            return true
        }

        @SuppressLint("ClickableViewAccessibility")
        private fun setUpHandle() {
            handle.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> lift(ev)
                    MotionEvent.ACTION_MOVE -> if (isHeld) drag.moveTo(position(ev))
                    MotionEvent.ACTION_UP ->
                        if (isHeld) {
                            // Such as a palm.
                            if ((ev.flags and MotionEvent.FLAG_CANCELED) != 0) {
                                drag.cancel()
                            } else {
                                drag.moveTo(position(ev))
                                drag.drop()
                            }
                            release()
                        }
                    // Only the first finger can move the row.
                    MotionEvent.ACTION_POINTER_DOWN,
                    MotionEvent.ACTION_CANCEL ->
                        if (isHeld) {
                            drag.cancel()
                            release()
                        }
                }
                true
            }
        }

        private val isHeld
            get() = held === this

        private fun lift(ev: MotionEvent) {
            // The sheet must not follow the finger, also if the row cannot.
            mNoIntercept = true
            scroller.requestDisallowInterceptTouchEvent(true)
            if (!canRequest) return
            held = this
            scrollTime = SystemClock.uptimeMillis()
            drag.lift(view, position(ev))
        }

        private fun release() {
            held = null
            if (isStale) refreshSoon()
        }

        /** The finger can be anywhere, so its place on the screen is used. */
        private fun position(ev: MotionEvent): Float {
            val location = IntArray(2)
            scroller.getLocationOnScreen(location)
            return ev.rawY - location[1]
        }

        private fun showOptions() {
            if (!canRequest) return
            val row = key
            val hasSetup = info.isReconfigurable
            val target = Rect()
            popupContainer.getDescendantRectRelativeToSelf(options, target)
            val items = buildList {
                add(
                    option(R.string.remove_system_shortcut_label, R.drawable.ic_remove_no_shadow) {
                        editor.remove(shownRows, row.id)
                    }
                )
                add(
                    option(R.string.action_move_to_workspace, R.drawable.home_edit_home_outline) {
                        editor.takeOut(shownRows, row.id)
                    }
                )
                if (hasSetup) {
                    add(
                        option(R.string.widget_settings, R.drawable.ic_setting) {
                            editor.openSettings(row)
                        }
                    )
                }
            }
            val popup =
                OptionsPopupView.showInAppDrawer<Launcher>(mActivityContext, RectF(target), items)
                    ?: return
            // Ends where the button does.
            val width = popup.measuredWidth
            val insets = popupContainer.insets
            val left =
                (if (Utilities.isRtl(resources)) target.left else target.right - width)
                    .coerceAtMost(popupContainer.width - insets.right - width)
                    .coerceAtLeast(insets.left)
            popup.x = (left - insets.left).toFloat()
            popup.children.forEachIndexed { i, item ->
                item.contentDescription = control(items[i].labelRes, looks.nameOf(info))
            }
            openOptions = Options(popup, row, hasSetup)
            val near = controlsNear(options)
            // When the menu is removed while it has the focus, any view gets it.
            var hasMoved = false
            val focusListener =
                ViewTreeObserver.OnGlobalFocusChangeListener { _, new ->
                    if (popup.isAttachedToWindow && new != null) hasMoved = !new.isIn(popup)
                }
            viewTreeObserver.addOnGlobalFocusChangeListener(focusListener)
            popup.addOnCloseCallback {
                if (openOptions?.popup === popup) openOptions = null
                viewTreeObserver.removeOnGlobalFocusChangeListener(focusListener)
                if (!this@WidgetStackSheet.isOpen) return@addOnCloseCallback
                if (!isInTouchMode && !hasMoved) takeFocus(listOf<View>(options) + near())
                if (!isAnythingSpoken) {
                    takeReaderFocus(listOf<View>(options) + (near() - scroller) + title)
                }
            }
            if (!isInTouchMode) popup.requestFocus()
        }

        private fun option(label: Int, icon: Int, start: () -> Boolean) =
            OptionsPopupView.OptionItem(context, label, icon, IGNORE) {
                request(start)
                true
            }
    }

    private fun Map<Int, WidgetLook>.nameOf(row: LauncherAppWidgetInfo): CharSequence =
        get(row.appWidgetId)?.name ?: row.contentDescription ?: ""

    private fun moveTo(row: MemberRow, place: Int): Boolean {
        val order = shownRows.moved(memberRows.values.indexOf(row), place).map { it.id }
        if (editor.reorder(shownRows, order)) return true
        drag.cancel()
        refreshSoon()
        return false
    }

    private fun cancelDrag() {
        held = null
        drag.cancel()
    }

    /** Scrolls while the finger is near an end of the list, but only to more of the stack. */
    private fun scrollNear(position: Float): Boolean {
        val now = SystemClock.uptimeMillis()
        val elapsed = now - scrollTime
        scrollTime = now
        val density = resources.displayMetrics.density
        val speed = scrollSpeed(position, scroller.height, SCROLL_EDGE_DP * density)
        val hidden =
            if (speed < 0) scroller.scrollY - members.top
            else members.bottom - scroller.scrollY - scroller.height
        if (speed == 0f || hidden <= 0) return false
        val step = (speed * SCROLL_DP_PER_MS * density * elapsed).roundToInt()
        scroller.scrollBy(0, step.coerceIn(-hidden, hidden))
        return true
    }

    private fun onEdited(result: StackEditResult) {
        val launcher = mActivityContext
        val isAnnounced = isMovedByKey
        isMovedByKey = false
        if (launcher.isDestroyed) return
        refresh()
        // Puts the row back, unless the stack has the order that it was dropped in.
        drag.cancel()
        val message = result.message(launcher)
        if (message != null) tell(message)
        else if (isAnnounced && isOpen)
            announceForAccessibility(context.getText(R.string.item_moved))
    }

    /** This sheet can be closed by now. Another one says nothing about its widgets. */
    private fun tell(message: String) {
        if (getOpen(mActivityContext)?.isAt(editor.state) != false) {
            Snackbar.show(mActivityContext, message) {}
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val places =
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> -1
                KeyEvent.KEYCODE_DPAD_DOWN -> 1
                else -> 0
            }
        if (places != 0 && (event.isCtrlPressed || event.isAltPressed)) {
            val row = memberRows.values.find { it.view.hasFocus() }
            if (row != null) {
                if (event.action == KeyEvent.ACTION_DOWN) row.moveBy(places)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Also hears of what other parts of the launcher change. They are told first.
        changes =
            mActivityContext.appComponent.homeScreenRepository.workspaceState.changes.forEach(
                MAIN_EXECUTOR
            ) {
                refreshSoon()
            }
        ScreenOnTracker.INSTANCE.get(mActivityContext).addListener(screenListener)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        drag.reset()
        changes?.close()
        changes = null
        removeCallbacks(refreshLater)
        ScreenOnTracker.INSTANCE.get(mActivityContext).removeListener(screenListener)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        // The setup did not hide the home screen, or did not start.
        if (hasWindowFocus) editor.state.isInSetup = false
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        requestLayout()
        return super.onApplyWindowInsets(insets)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val profile = mActivityContext.deviceProfile
        val insets = profile.insets
        val maxWidth = resources.getDimensionPixelSize(R.dimen.folder_apps_sheet_max_width)
        val width = MeasureSpec.getSize(widthMeasureSpec) - insets.left - insets.right
        val side = max(0, (width - maxWidth) / 2)
        val top = max(insets.top, profile.bottomSheetProfile.bottomSheetTopPadding)
        setPadding(insets.left + side, top, insets.right + side, 0)
        // The background of the sheet goes on behind the navigation bar.
        mContent.setPadding(0, 0, 0, navigationInset)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // The open animation starts before the height is known.
        setTranslationShift(mTranslationShift)
    }

    override fun onControllerInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            mNoIntercept =
                scroller.canScrollVertically(-1) && popupContainer.isEventOverView(scroller, ev)
        }
        return super.onControllerInterceptTouchEvent(ev)
    }

    override fun handleClose(animate: Boolean) {
        if (isOpen && !isKept) editor.cancel()
        // The finger can still hold a row while the sheet slides away.
        cancelDrag()
        // The options of a row.
        AbstractFloatingView.closeOpenViews(mActivityContext, false, TYPE_OPTIONS_POPUP)
        handleClose(animate, CLOSE_DURATION_MS)
    }

    override fun onCloseComplete() {
        val focused = popupContainer.findFocus()
        val spoken = findAccessibilityFocus(popupContainer)
        super.onCloseComplete()
        val launcher = mActivityContext
        if (!launcher.isStarted || AbstractFloatingView.hasOpenView(launcher, TYPE_OTHER)) return
        val view = editor.findView() ?: return
        if (!view.isInTouchMode && (focused == null || focused.isIn(this))) view.requestFocus()
        if (spoken == null || spoken.isIn(this)) {
            view.performAccessibilityAction(ACTION_ACCESSIBILITY_FOCUS, null)
        }
    }

    override fun getScrimColor(context: Context): Int =
        ColorUtils.setAlphaComponent(Color.BLACK, SCRIM_ALPHA)

    // Outlives a new bind of the home screen, such as after an undo, and then reads it again.
    override fun isOfType(type: Int): Boolean =
        (type and AbstractFloatingView.TYPE_WIDGET_STACK_SHEET) != 0

    override fun getAccessibilityTarget(): Pair<View, String> =
        Pair.create(this, context.getString(R.string.widget_stack))

    override fun getAccessibilityInitialFocusView(): View = title

    companion object {
        private const val CLOSE_DURATION_MS = 200L
        private const val SCRIM_ALPHA = 82
        private const val DISABLED_ALPHA = 0.38f
        private const val SCROLL_EDGE_DP = 40
        private const val SCROLL_DP_PER_MS = 0.6f

        /** What a sheet must not cover or take the focus from. */
        private const val TYPE_OTHER =
            AbstractFloatingView.TYPE_ACCESSIBLE and
                (AbstractFloatingView.TYPE_SNACKBAR or AbstractFloatingView.TYPE_ICON_SURFACE).inv()

        /** Opens the sheet for the stack or the widget with the row [item]. */
        fun show(launcher: Launcher, item: LauncherAppWidgetInfo) {
            // Not the one from before, too.
            launcher.widgetStackRestore.clear()
            val store = launcher.model.modelDbController.openStoreName
            show(launcher, StackSheetState(store, listOf(item.id)), animate = true)
        }

        internal fun getOpen(launcher: Launcher): WidgetStackSheet? =
            AbstractFloatingView.getOpenView(launcher, TYPE_WIDGET_STACK_SHEET)

        internal fun canRestore(launcher: Launcher) =
            !launcher.isDestroyed &&
                launcher.isInState(LauncherState.NORMAL) &&
                !AbstractFloatingView.hasOpenView(launcher, TYPE_OTHER)

        /** Closes the sheet at once and returns what it was for. */
        internal fun takeOpen(launcher: Launcher): StackSheetState? {
            val sheet = getOpen(launcher) ?: return null
            sheet.isKept = true
            sheet.close(false)
            return sheet.editor.state
        }

        internal fun show(
            launcher: Launcher,
            state: StackSheetState,
            animate: Boolean,
            loadLook: (LauncherAppWidgetInfo) -> WidgetLook = launcher::loadWidgetLook,
        ) {
            if (!Utilities.isWorkspaceEditAllowed(launcher)) return
            val sheet =
                launcher.layoutInflater.inflate(
                    R.layout.widget_stack_sheet,
                    launcher.dragLayer,
                    false,
                ) as WidgetStackSheet
            sheet.open(WidgetStackEditor(launcher, state, sheet::onEdited, loadLook), animate)
        }
    }
}

/**
 * Opens [WidgetStackSheet] again after its screen was recreated, and after the widget picker or a
 * setup that was started from it. Only at home, and not over another sheet. Also tells the user why
 * an addition failed, whether or not the sheet or the launcher that it began in is still there.
 */
class WidgetStackRestore
@JvmOverloads
constructor(
    private val launcher: Launcher,
    private val show: (StackSheetState) -> Unit = {
        WidgetStackSheet.show(launcher, it, animate = false)
    },
) {
    private class Message(val place: StackSheetState, val text: String)

    private var pending: StackSheetState? = null

    /** What the user has yet to be told. */
    private var message: Message? = null

    /** False from [restore] until the next bind. */
    private var isBound = true

    /** Closes the open sheet and saves it, or the one that still waits to be opened. */
    fun save(outState: Bundle) {
        val open = WidgetStackSheet.takeOpen(launcher)
        message?.let {
            val saved = it.place.save().apply { putString(TEXT, it.text) }
            outState.putBundle(MESSAGE, saved)
        }
        val saved = open ?: pending ?: return
        outState.putBundle(KEY, saved.save())
        // Any addition, also one from before the screen was recreated.
        val isAdding = launcher.homePageActions.stackAdd.isOpen
        if (open != null && (open.isAdding || open.isInSetup || isAdding)) {
            pending = open
            // After a [restore] that comes right behind this.
            MAIN_EXECUTOR.handler.post(::openPending)
        }
    }

    /** Takes what [save] wrote, to open it after the next bind. */
    fun restore(savedState: Bundle?) {
        pending = savedState?.getBundle(KEY)?.let(StackSheetState::restore)
        message =
            savedState?.getBundle(MESSAGE)?.let {
                Message(StackSheetState.restore(it), it.getString(TEXT).orEmpty())
            }
        isBound = false
    }

    fun onWorkspaceBound() {
        isBound = true
        openPending()
        WidgetStackSheet.getOpen(launcher)?.refresh()
    }

    /** The one addition that ran, for the stack or the widget at [place], has ended. */
    fun onAdditionEnded(place: StackSheetState, result: StackAddResult) {
        WidgetStackSheet.getOpen(launcher)?.onAdditionEnded()
        pending?.isAdding = false
        result.message(launcher)?.let { message = Message(place, it) }
        // The home screen is still locked, and the result of an activity comes before the resume.
        MAIN_EXECUTOR.handler.post {
            val open = WidgetStackSheet.getOpen(launcher)
            val hasSheet = open?.isAt(place) == true || pending?.isAt(place) == true
            if (!hasSheet) tellNow()
            open?.refresh()
            openPending()
        }
    }

    /** Any edit of a stack has ended. */
    fun onEditEnded() {
        WidgetStackSheet.getOpen(launcher)?.onEditEnded()
    }

    /** The user went on to something else. */
    fun clear() {
        pending = null
        tellNow()
    }

    /** Without the sheet it is about, a message neither waits for a bind nor closes another one. */
    private fun tellNow() {
        val told = message ?: return
        message = null
        if (launcher.hasBeenResumed() && told.isCurrent) {
            Toast.makeText(launcher, told.text, Toast.LENGTH_SHORT).show()
        }
    }

    /** False once the home screen has changed to another grid. */
    private val Message.isCurrent
        get() = place.store == launcher.model.modelDbController.openStoreName

    /**
     * Opens the waiting sheet once the user is back, unless its addition still runs, and tells what
     * is left to tell.
     */
    private fun openPending() {
        launcher.runWhenBackHome {
            if (launcher.isDestroyed || !isBound || launcher.isWorkspaceLoading) {
                return@runWhenBackHome
            }
            val state = pending
            if (state != null && !state.isAdding) {
                pending = null
                state.isInSetup = false
                if (WidgetStackSheet.canRestore(launcher)) show(state)
            }
            val told = message ?: return@runWhenBackHome
            if (WidgetStackSheet.getOpen(launcher)?.isAt(told.place) != true) {
                return@runWhenBackHome tellNow()
            }
            message = null
            if (told.isCurrent) Snackbar.show(launcher, told.text) {}
        }
    }

    private companion object {
        const val KEY = "launcher.widget_stack"
        const val MESSAGE = "launcher.widget_stack_message"
        const val TEXT = "text"
    }
}
