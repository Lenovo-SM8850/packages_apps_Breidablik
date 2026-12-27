/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.customization

import android.app.Activity
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.UserHandle
import android.provider.MediaStore
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.annotation.WorkerThread
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.graphics.ThemeManager
import com.android.launcher3.icons.BaseIconFactory.IconOptions
import com.android.launcher3.icons.LauncherIcons
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.THREAD_POOL_EXECUTOR
import com.google.android.material.slider.Slider
import java.text.NumberFormat
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Lets the user pick a photo and choose the part of it that becomes the icon of an app. */
class IconPhotoActivity : Activity() {

    private lateinit var key: ComponentKey
    private lateinit var photoView: IconPhotoView
    private lateinit var zoomSlider: Slider
    private lateinit var previewIcon: ImageView

    private var uri: Uri? = null
    /** The crop before the activity was created again, for the photo at [uri]. */
    private var savedCrop: FloatArray? = null
    private var session: Session? = null
    private var isPreviewRunning = false
    private var isPreviewOutdated = false

    /** What stays in memory when the activity is created again. */
    private class Session(val photo: Bitmap, val wallpaperColors: WallpaperColors?) {
        var owner: IconPhotoActivity? = null
        var isSaving = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val component = intent.getParcelableExtra(EXTRA_COMPONENT, ComponentName::class.java)
        val user = intent.getParcelableExtra(EXTRA_USER, UserHandle::class.java)
        if (component == null || user == null) {
            finish()
            return
        }
        key = ComponentKey(component, user)
        setUpViews()

        uri = savedInstanceState?.getParcelable(STATE_URI, Uri::class.java)
        savedCrop = savedInstanceState?.getFloatArray(STATE_CROP)
        val lastSession = lastNonConfigurationInstance as? Session
        val lastUri = uri
        when {
            lastSession != null -> show(lastSession)
            lastUri != null -> load(lastUri)
            // Otherwise the picker is still open.
            savedInstanceState == null -> pickPhoto()
        }
    }

    private fun setUpViews() {
        setContentView(R.layout.icon_photo_editor)
        val root = requireViewById<View>(R.id.icon_photo_root)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, root).run {
            isAppearanceLightStatusBars = !Utilities.isDarkTheme(this@IconPhotoActivity)
            isAppearanceLightNavigationBars = isAppearanceLightStatusBars
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, windowInsets ->
            val insets =
                windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or
                        WindowInsetsCompat.Type.displayCutout()
                )
            view.updatePadding(insets.left, insets.top, insets.right, insets.bottom)
            WindowInsetsCompat.CONSUMED
        }

        photoView = requireViewById(R.id.icon_photo_view)
        photoView.onCropChanged = ::onCropChanged
        zoomSlider = requireViewById(R.id.icon_photo_zoom)
        zoomSlider.setLabelFormatter { value ->
            NumberFormat.getPercentInstance().format(zoomAt(value))
        }
        zoomSlider.addOnChangeListener(
            Slider.OnChangeListener { _, value, fromUser ->
                if (fromUser) photoView.changeCrop { it.zoomBy(zoomAt(value) / it.zoom) }
            }
        )

        val profile = InvariantDeviceProfile.INSTANCE[this].getDeviceProfile(this)
        previewIcon = requireViewById(R.id.icon_photo_preview_icon)
        previewIcon.updateLayoutParams {
            width = profile.workspaceProfile.iconSizePx
            height = profile.workspaceProfile.iconSizePx
        }
        requireViewById<TextView>(R.id.icon_photo_preview_label).run {
            text = intent.getCharSequenceExtra(EXTRA_LABEL)
            val size = profile.workspaceProfile.iconTextSizePx
            // It is 0 where the home screen has no labels.
            if (size > 0) setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
        }
        // The photo needs the space of a low window more. Beside it there is enough.
        val configuration = resources.configuration
        requireViewById<View>(R.id.icon_photo_preview).isVisible =
            (root as LinearLayout).orientation == LinearLayout.HORIZONTAL ||
                configuration.screenHeightDp >=
                    MIN_HEIGHT_FOR_PREVIEW_DP +
                        HEIGHT_OF_TEXT_DP * max(0f, configuration.fontScale - 1)

        requireViewById<View>(R.id.icon_photo_rotate).setOnClickListener {
            photoView.changeCrop { it.turnRight() }
        }
        requireViewById<View>(R.id.icon_photo_reset).setOnClickListener {
            session?.let { session -> photoView.changeCrop { IconCrop.of(session.photo) } }
        }
        requireViewById<View>(R.id.icon_photo_cancel).setOnClickListener { finish() }
        requireViewById<View>(R.id.icon_photo_apply).setOnClickListener { apply() }
        updateEnabled()
    }

    private fun pickPhoto() {
        val intent = Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")
        try {
            startActivityForResult(intent, REQUEST_PHOTO)
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "No photo picker", e)
            fail(R.string.icon_photo_open_failed)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_PHOTO || isFinishing) return
        val picked = data?.data
        if (resultCode != RESULT_OK || picked == null) {
            finish()
            return
        }
        uri = picked
        load(picked)
    }

    private fun load(uri: Uri) {
        requireViewById<View>(R.id.icon_photo_progress).isVisible = true
        val app = applicationContext
        THREAD_POOL_EXECUTOR.execute {
            val loaded =
                try {
                    Session(
                        decode(app.contentResolver, uri),
                        WallpaperManager.getInstance(app)
                            .getWallpaperColors(WallpaperManager.FLAG_SYSTEM),
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Cannot open the photo", e)
                    null
                } catch (e: OutOfMemoryError) {
                    Log.e(TAG, "The photo is too large", e)
                    null
                }
            MAIN_EXECUTOR.execute {
                if (isDestroyed || isFinishing) return@execute
                if (loaded == null) fail(R.string.icon_photo_open_failed) else show(loaded)
            }
        }
    }

    private fun show(session: Session) {
        this.session = session
        session.owner = this
        requireViewById<View>(R.id.icon_photo_progress).isVisible = false
        showPreviewSurface(session.wallpaperColors)
        updateEnabled()
        val crop =
            savedCrop?.let { IconCrop.of(session.photo, it) } ?: IconCrop.of(session.photo)
        savedCrop = null
        photoView.setPhoto(session.photo, crop)
    }

    /** Gives the preview the colors of the wallpaper, on which the icon will be. */
    private fun showPreviewSurface(colors: WallpaperColors?) {
        val primary = colors?.primaryColor?.toArgb()
        val surface = primary ?: getColor(R.color.materialColorSurfaceContainerHighest)
        val end = colors?.secondaryColor?.toArgb() ?: surface
        requireViewById<View>(R.id.icon_photo_preview).background =
            GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(surface, end)).apply {
                cornerRadius = resources.getDimension(R.dimen.icon_photo_preview_radius)
            }
        requireViewById<TextView>(R.id.icon_photo_preview_label)
            .setTextColor(
                when {
                    colors == null -> getColor(R.color.materialColorOnSurface)
                    colors.colorHints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0 ->
                        Color.BLACK
                    else -> Color.WHITE
                }
            )
    }

    private fun onCropChanged(crop: IconCrop) {
        zoomSlider.value = (ln(crop.zoom) / ln(crop.maxZoom)).coerceIn(0f, 1f)
        updatePreview()
    }

    /** The zoom at a position of the slider. Equal distances are equal factors. */
    private fun zoomAt(position: Float): Float = photoView.crop?.maxZoom?.pow(position) ?: 1f

    /** Draws the icon as the home screen does, always one at a time. */
    private fun updatePreview() {
        if (isPreviewRunning) {
            isPreviewOutdated = true
            return
        }
        val photo = session?.photo ?: return
        val crop = photoView.crop ?: return
        isPreviewRunning = true
        val app = applicationContext
        THREAD_POOL_EXECUTOR.execute {
            val icon =
                try {
                    createPreview(app, photo, crop, key.user)
                } catch (e: Exception) {
                    Log.e(TAG, "Cannot draw the preview", e)
                    null
                }
            MAIN_EXECUTOR.execute {
                isPreviewRunning = false
                if (icon != null) previewIcon.setImageDrawable(icon)
                if (isPreviewOutdated && !isDestroyed) {
                    isPreviewOutdated = false
                    updatePreview()
                }
            }
        }
    }

    private fun apply() {
        val session = session ?: return
        val crop = photoView.crop ?: return
        if (session.isSaving) return
        session.isSaving = true
        updateEnabled()
        val app = applicationContext
        val key = key
        THREAD_POOL_EXECUTOR.execute {
            val isSaved =
                try {
                    IconPhotoStore.set(
                        app,
                        key,
                        crop.render(session.photo, IconPhotoStore.PHOTO_SIZE),
                    )
                    true
                } catch (e: Exception) {
                    Log.e(TAG, "Cannot store the photo", e)
                    false
                }
            MAIN_EXECUTOR.execute {
                session.isSaving = false
                if (!isSaved) {
                    Toast.makeText(app, R.string.icon_photo_save_failed, Toast.LENGTH_SHORT).show()
                }
                // Not this activity if it was created again meanwhile.
                session.owner?.run { if (isSaved) finish() else updateEnabled() }
            }
        }
    }

    private fun updateEnabled() {
        val isEnabled = session?.isSaving == false
        zoomSlider.isEnabled = isEnabled
        photoView.isEnabled = isEnabled
        for (id in listOf(R.id.icon_photo_rotate, R.id.icon_photo_reset, R.id.icon_photo_apply)) {
            requireViewById<View>(id).isEnabled = isEnabled
        }
        // The colors of the other button have a disabled state.
        for (id in listOf(R.id.icon_photo_rotate, R.id.icon_photo_reset)) {
            requireViewById<View>(id).alpha = if (isEnabled) 1f else DISABLED_ALPHA
        }
    }

    private fun fail(@StringRes message: Int) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putParcelable(STATE_URI, uri)
        outState.putFloatArray(
            STATE_CROP,
            if (session != null) photoView.crop?.toArray() else savedCrop,
        )
    }

    override fun onRetainNonConfigurationInstance(): Any? = session

    override fun onDestroy() {
        super.onDestroy()
        session?.let { if (it.owner === this) it.owner = null }
    }

    companion object {
        private const val TAG = "IconPhotoActivity"
        private const val EXTRA_COMPONENT = "component"
        private const val EXTRA_USER = "user"
        private const val EXTRA_LABEL = "label"
        private const val STATE_URI = "uri"
        private const val STATE_CROP = "crop"
        private const val REQUEST_PHOTO = 1
        private const val MIN_HEIGHT_FOR_PREVIEW_DP = 560
        /** All that grows with the font size. */
        private const val HEIGHT_OF_TEXT_DP = 100
        private const val DISABLED_ALPHA = 0.38f
        private const val MAX_PHOTO_SIDE = 2048
        /** For the long side of a photo whose short side would otherwise become too small. */
        private const val MAX_LONG_SIDE = 4096
        private const val MIN_SHORT_SIDE = 1024

        @JvmStatic
        fun createIntent(context: Context, key: ComponentKey, label: CharSequence?): Intent =
            Intent(context, IconPhotoActivity::class.java)
                .putExtra(EXTRA_COMPONENT, key.componentName)
                .putExtra(EXTRA_USER, key.user)
                .putExtra(EXTRA_LABEL, label)
                // An editor that was left open belongs to another app.
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

        /** The first image of an animation, and turned as the photo says. */
        @WorkerThread
        private fun decode(resolver: ContentResolver, uri: Uri): Bitmap =
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _
                    ->
                    val width = info.size.width
                    val height = info.size.height
                    val long = max(width, height).toFloat()
                    val short = min(width, height).toFloat()
                    val scale =
                        max(MAX_PHOTO_SIDE / long, MIN_SHORT_SIDE / short)
                            .coerceAtMost(MAX_LONG_SIDE / long)
                    if (scale < 1) {
                        decoder.setTargetSize(
                            (width * scale).roundToInt().coerceAtLeast(1),
                            (height * scale).roundToInt().coerceAtLeast(1),
                        )
                    }
                    // Hardware bitmaps cannot be drawn into the stored photo.
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                }
                .apply { setHasMipMap(true) }

        @WorkerThread
        private fun createPreview(
            context: Context,
            photo: Bitmap,
            crop: IconCrop,
            user: UserHandle,
        ): Drawable {
            val size = InvariantDeviceProfile.INSTANCE[context].iconBitmapSize
            val icon =
                IconPhotoStore.createIcon(context.resources, crop.render(photo, size), size)
            val info =
                LauncherIcons.obtain(context).use {
                    it.createBadgedIconBitmap(
                        icon,
                        IconOptions().setUser(user).setExtractedColor(0),
                    )
                }
            val shape =
                if (info.isFullBleed()) {
                    ThemeManager.INSTANCE[context].getIconShapeData(info.icon.width)
                } else null
            return info.newIcon(context, 0, shape)
        }
    }
}
