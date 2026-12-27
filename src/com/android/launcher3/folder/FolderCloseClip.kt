/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.folder

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import com.android.launcher3.Launcher
import com.android.launcher3.Utilities
import kotlin.math.hypot
import kotlin.math.max

/**
 * The outline of a large folder that the window of one of its apps closes into. The window is
 * still a rectangle when it gets there, and its corners would show outside of a round folder. The
 * outline starts large enough to hold all of the window and shrinks to the one of the folder while
 * the window gets smaller than that.
 */
class FolderCloseClip
private constructor(private val launcher: Launcher, private val folder: FolderIcon) {

    private val shape = Path()
    private val bounds = RectF()
    private val window = RectF()
    private val matrix = Matrix()
    private var scale = 1f
    private var isActive = false

    /** Takes the outline and the place that the folder has now. */
    fun updateFolder() {
        val inDragLayer = RectF()
        // Where the folder is at rest, as the home screen still zooms in.
        Utilities.getBoundsForViewInDragLayer(
            launcher.dragLayer,
            folder,
            Rect(0, 0, folder.width, folder.height),
            true, /* ignoreTransform */
            null,
            inDragLayer,
        )
        folder.getPreviewBackgroundPath(shape)
        val scale = inDragLayer.width() / folder.width
        matrix.setScale(scale, scale)
        matrix.postTranslate(inDragLayer.left, inDragLayer.top)
        shape.transform(matrix)
        shape.computeBounds(bounds, true)
    }

    /** Takes the [rect] of the window. */
    fun update(rect: RectF) {
        window.set(rect)
        val size = max(rect.width() / bounds.width(), rect.height() / bounds.height())
        val left = ((size - FULL_CLIP_SIZE) / (NO_CLIP_SIZE - FULL_CLIP_SIZE)).coerceIn(0f, 1f)
        isActive = left < 1f
        // How much larger the outline has to be to hold the corners, as if it was an ellipse.
        val x = max(rect.right - bounds.centerX(), bounds.centerX() - rect.left)
        val y = max(rect.bottom - bounds.centerY(), bounds.centerY() - rect.top)
        val needed = hypot(x / (bounds.width() / 2f), y / (bounds.height() / 2f))
        scale = 1f + max(0f, needed - 1f) * left
    }

    /** Sets [out] to the outline inside the window, which is drawn [windowScale] times as large. */
    fun getPath(windowScale: Float, out: Path): Boolean {
        if (!isActive || windowScale <= 0f) return false
        matrix.setScale(scale, scale, bounds.centerX(), bounds.centerY())
        matrix.postTranslate(-window.left, -window.top)
        matrix.postScale(1f / windowScale, 1f / windowScale)
        shape.transform(matrix, out)
        return true
    }

    companion object {
        /** The sizes of the window, in folders, that the outline shrinks between. */
        private const val NO_CLIP_SIZE = 2.2f
        private const val FULL_CLIP_SIZE = 1.15f

        /** Returns the clip for [target], or null if that is not an app in a large folder. */
        @JvmStatic
        fun create(launcher: Launcher, target: View): FolderCloseClip? {
            val folder = target.parent as? FolderIcon ?: return null
            if (!folder.usesWorkspacePreviewLayout() || folder.width == 0) return null
            val clip = FolderCloseClip(launcher, folder)
            clip.updateFolder()
            return if (clip.bounds.isEmpty) null else clip
        }
    }
}
