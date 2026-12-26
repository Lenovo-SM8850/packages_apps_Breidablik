/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.views

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.Interpolator
import androidx.core.animation.doOnEnd
import com.android.app.animation.Interpolators
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Insettable
import com.android.launcher3.LauncherAnimUtils.SCALE_PROPERTY
import com.android.launcher3.LauncherAnimUtils.VIEW_ALPHA
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.anim.PendingAnimation
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import com.android.launcher3.util.SystemUiController.UI_STATE_WIDGET_BOTTOM_SHEET
import com.android.launcher3.views.Snackbar
import com.android.quickstep.util.ContentSelections
import com.android.quickstep.util.ImageActionUtils
import com.android.quickstep.util.SelectableContent
import com.android.systemui.shared.recents.model.Task
import com.android.systemui.shared.system.ActivityManagerWrapper
import kotlin.math.max

/** Lets the user copy or share the text and images on the snapshot of a task. */
class TaskSelectionView(context: Context, attrs: AttributeSet?) :
    AbstractFloatingView(context, attrs), Insettable {
    private val container: RecentsViewContainer = RecentsViewContainer.containerFromContext(context)
    private val snapshotView: SelectableSnapshotView by lazy { findViewById(R.id.snapshot) }
    private val buttons: View by lazy { findViewById(R.id.selection_buttons) }
    private var animator: ValueAnimator? = null
    private var isReturningToTask = false

    init {
        // Keep touches away from recents.
        isClickable = true
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        snapshotView.onSelectionChanged = {
            buttons.visibility = if (snapshotView.selection.isEmpty()) INVISIBLE else VISIBLE
        }
        findViewById<View>(R.id.selection_copy).setOnClickListener { copySelection() }
        findViewById<View>(R.id.selection_share).setOnClickListener { shareSelection() }
    }

    override fun setInsets(insets: Rect) {
        // The buttons take the place of the action buttons of recents.
        setPadding(
            insets.left,
            insets.top,
            insets.right,
            max(insets.bottom, container.deviceProfile.overviewActionsClaimedSpaceBelow),
        )
    }

    private fun show(task: Task, bitmap: Bitmap, startBounds: RectF?) {
        container.dragLayer.addView(this)
        mIsOpen = true
        container.systemUiController?.updateUiState(
            UI_STATE_WIDGET_BOTTOM_SHEET,
            /* isLight= */ !Utilities.isDarkTheme(context),
        )
        background.alpha = 0
        snapshotView.setSnapshot(bitmap, startBounds)
        animateTo(1f)
        ContentSelections.request(context, task) { contents ->
            when {
                !mIsOpen -> {}
                contents.isEmpty() -> {
                    closeToTask()
                    showNothingFound(container)
                }
                else -> snapshotView.setContents(contents)
            }
        }
    }

    private fun animateTo(progress: Float, onEnd: () -> Unit = {}) {
        animator?.cancel()
        animator =
            ValueAnimator.ofFloat(snapshotView.openProgress, progress).apply {
                duration = ANIMATION_DURATION_MS
                interpolator = Interpolators.EMPHASIZED
                addUpdateListener {
                    val value = it.animatedValue as Float
                    snapshotView.openProgress = value
                    background.alpha = (value * 255).toInt()
                }
                doOnEnd { onEnd() }
                start()
            }
    }

    private fun closeToTask() {
        isReturningToTask = true
        close(true)
    }

    override fun onBackInvoked() = closeToTask()

    override fun addHintCloseAnim(
        distanceToMove: Float,
        interpolator: Interpolator,
        target: PendingAnimation,
    ) {
        target.addFloat(snapshotView, SCALE_PROPERTY, 1f, HINT_CLOSE_SCALE, interpolator)
        target.addFloat(buttons, VIEW_ALPHA, 1f, 0f, interpolator)
    }

    override fun handleClose(animate: Boolean) {
        if (!mIsOpen) return
        mIsOpen = false
        container.systemUiController?.updateUiState(UI_STATE_WIDGET_BOTTOM_SHEET, 0)
        buttons.visibility = INVISIBLE
        when {
            !animate -> {
                animator?.cancel()
                removeFromContainer()
            }
            isReturningToTask -> animateTo(0f, onEnd = ::removeFromContainer)
            // The task moves away with recents, so do not go back to it.
            else -> {
                animator?.pause()
                animate()
                    .alpha(0f)
                    .setDuration(FADE_DURATION_MS)
                    .setInterpolator(Interpolators.LINEAR)
                    .withEndAction(::removeFromContainer)
            }
        }
    }

    private fun removeFromContainer() {
        container.dragLayer.removeView(this)
    }

    // Unlike the menu of a task, this stays until a swipe to home ends.
    override fun isOfType(type: Int) = (type and TYPE_OPTIONS_POPUP) != 0

    override fun onControllerInterceptTouchEvent(ev: MotionEvent) = false

    private fun copySelection() {
        val selection = snapshotView.selection
        val image = selection.singleOrNull { it.isImage }
        if (image == null) {
            setClip(ClipData.newPlainText(null, ContentSelections.joinText(selection)))
            return
        }
        val bitmap = snapshotView.bitmap ?: return
        val appContext = context.applicationContext
        UI_HELPER_EXECUTOR.execute {
            val uri = ImageActionUtils.getImageUri(bitmap, image.crop(bitmap), appContext, TAG)
            val clip = ClipData.newUri(appContext.contentResolver, null, uri)
            MAIN_EXECUTOR.execute { setClip(clip) }
        }
    }

    private fun setClip(clip: ClipData) {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
    }

    private fun shareSelection() {
        val selection = snapshotView.selection
        val image = selection.singleOrNull { it.isImage }
        if (image == null) {
            val intent =
                Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, ContentSelections.joinText(selection))
            context.startActivity(
                Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        val bitmap = snapshotView.bitmap ?: return
        ImageActionUtils.startShareActivity(
            context.applicationContext,
            { bitmap },
            image.crop(bitmap),
            null,
            TAG,
        )
    }

    private fun SelectableContent.crop(bitmap: Bitmap) =
        Rect().also {
            bounds.roundOut(it)
            it.intersect(0, 0, bitmap.width, bitmap.height)
        }

    companion object {
        private const val TAG = "TaskSelectionView"
        private const val ANIMATION_DURATION_MS = 400L
        private const val FADE_DURATION_MS = 150L
        private const val HINT_CLOSE_SCALE = 0.9f

        /** Opens this view for a task that recents shows as a snapshot. */
        @JvmStatic
        fun show(taskContainer: TaskContainer, task: Task) {
            UI_HELPER_EXECUTOR.execute {
                // The positions of the contents are for the snapshot in full resolution.
                val snapshot =
                    ActivityManagerWrapper.getInstance()
                        .getTaskThumbnail(task.key.id, /* isLowResolution= */ false)
                val bitmap = snapshot.thumbnail.takeIf { snapshot.isRealSnapshot }
                MAIN_EXECUTOR.execute { show(taskContainer, task, bitmap) }
            }
        }

        private fun show(taskContainer: TaskContainer, task: Task, bitmap: Bitmap?) {
            // Recents was left, or the card shows another task by now.
            if (
                !taskContainer.snapshotView.isShown ||
                    taskContainer !in taskContainer.taskView.taskContainers
            ) {
                return
            }
            val container: RecentsViewContainer =
                RecentsViewContainer.containerFromContext(taskContainer.taskView.context)
            if (bitmap == null) {
                showNothingFound(container)
                return
            }
            val overlay = taskContainer.overlay
            val startBounds =
                if (overlay.isThumbnailRotationDifferentFromTask) null
                else
                    RectF(overlay.taskSnapshotBounds).apply {
                        bottom = top + width() * bitmap.height / bitmap.width
                    }
            AbstractFloatingView.closeAllOpenViews(container)
            val view =
                container.layoutInflater.inflate(
                    R.layout.task_selection,
                    container.dragLayer,
                    false,
                ) as TaskSelectionView
            view.show(task, bitmap, startBounds)
        }

        private fun showNothingFound(container: RecentsViewContainer) {
            Snackbar.show(
                container,
                container.dragLayer.resources.getText(R.string.recents_select_empty),
                null,
            )
        }
    }
}
