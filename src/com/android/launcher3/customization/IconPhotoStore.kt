/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.customization

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.ComponentInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageItemInfo
import android.content.pm.PackageManager
import android.content.pm.PackageManager.NameNotFoundException
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.annotation.WorkerThread
import com.android.launcher3.model.LayoutBackupFile
import com.android.launcher3.model.LayoutBackupManager
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.Executors.THREAD_POOL_EXECUTOR
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

/**
 * Keeps the photos that the user chose as app icons. [IconDatabase] tells which app has which one.
 *
 * A file is a square without the shape of the icons, which is only applied to the loaded icon. Its
 * name is the hash of its content, so another photo always has another name, and apps with the same
 * photo share the file.
 */
object IconPhotoStore {
    private const val TAG = "IconPhotoStore"
    private const val DIRECTORY = "icon_photos"
    private const val EXTENSION = ".webp"

    /** Side of the stored photos. A sharp icon needs no more on any density. */
    const val PHOTO_SIZE = 432
    /** More than the pixels of a photo take without any compression. */
    const val MAX_FILE_BYTES = 1024L * 1024
    /** The visible part of an adaptive icon, in dp. */
    private const val ICON_SIZE_DP = 72
    private const val COMPRESSION_EFFORT = 75
    private val NAME = Regex("[0-9a-f]{64}" + Regex.escape(EXTENSION))

    /** A younger file can belong to a change or a restore that has not stored its name yet. */
    private val MIN_ORPHAN_AGE = TimeUnit.DAYS.toMillis(1)

    /** Whether this can be the name of a photo. Such a name is not a path. */
    @JvmStatic fun isValidName(name: String): Boolean = NAME.matches(name)

    /** Whether [file] has the content that its name says and can be decoded without harm. */
    @WorkerThread
    fun isValidFile(file: File): Boolean =
        isValidName(file.name) &&
            file.length() <= MAX_FILE_BYTES &&
            nameOf(file.readBytes()) == file.name &&
            readBounds(file) != null &&
            isComplete(file)

    private fun isComplete(file: File): Boolean =
        try {
            // BitmapFactory also returns an image of which a part is missing.
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            true
        } catch (e: IOException) {
            Log.w(TAG, "Damaged photo ${file.name}", e)
            false
        }

    /** Makes [photo], a square, the icon of the app. */
    @WorkerThread
    @Throws(IOException::class)
    fun set(context: Context, key: ComponentKey, photo: Bitmap) {
        val out = ByteArrayOutputStream()
        if (!photo.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, COMPRESSION_EFFORT, out)) {
            throw IOException("Cannot compress the photo")
        }
        val bytes = out.toByteArray()
        val name = nameOf(bytes)
        synchronized(this) {
            // Without the app, which can be gone since the editor was opened, the photo would stay.
            if (!isInstalled(context, key.componentName.packageName, key.user)) {
                throw IOException("The app is not installed")
            }
            LayoutBackupFile.save(target(context, name)) { it.write(bytes) }
            // This deletes the previous photo.
            IconDatabase.setPhotoForComponent(context, key, name)
        }
        IconDatabase.notifyIconChosen(context, key)
    }

    /** Adds the photo of a backup, which [isValidFile]. */
    @WorkerThread
    @Synchronized
    @Throws(IOException::class)
    fun add(context: Context, photo: File) =
        LayoutBackupFile.save(target(context, photo.name)) { out ->
            photo.inputStream().use { it.copyTo(out) }
        }

    /** Copies a photo into the directory [target] for a backup. */
    @WorkerThread
    @Synchronized
    @Throws(IOException::class)
    fun copyTo(context: Context, name: String, target: File) {
        val bytes = file(context, name).readBytes()
        if (nameOf(bytes) != name) throw IOException("Damaged photo $name")
        File(target, name).writeBytes(bytes)
    }

    /** Deletes the photo in the background if no app has it anymore. */
    @JvmStatic
    fun deleteIfUnused(context: Context, name: String) {
        val app = context.applicationContext
        THREAD_POOL_EXECUTOR.execute {
            synchronized(this) {
                if (LayoutBackupManager.isRestoring()) return@execute
                if (name in IconDatabase.getPhotos(app).values) return@execute
                // Otherwise a crash could bring back an icon without its photo.
                if (IconDatabase.flush(app)) file(app, name).delete()
            }
        }
    }

    /** Forgets the photos of [packages] that are not installed for [user] anymore. */
    @JvmStatic
    fun onAppsRemoved(context: Context, packages: Set<String>, user: UserHandle) {
        for (packageName in packages) {
            val keys = IconDatabase.getPhotos(context, packageName, user).keys
            if (keys.isNotEmpty() && isUninstalled(context, packageName, user)) {
                IconDatabase.removePhotos(context, keys)
            }
        }
    }

    /** False if that is not known, because the system hides the apps of a disabled profile. */
    private fun isUninstalled(context: Context, packageName: String, user: UserHandle): Boolean {
        val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return false
        return user in launcherApps.profiles &&
            !isInstalled(context, packageName, user) &&
            // It can have been disabled meanwhile.
            user in launcherApps.profiles
    }

    /** Also true for an app that is disabled or archived. */
    private fun isInstalled(context: Context, packageName: String, user: UserHandle): Boolean {
        val flags = PackageManager.MATCH_UNINSTALLED_PACKAGES
        val info =
            try {
                context
                    .getSystemService(LauncherApps::class.java)
                    ?.getApplicationInfo(packageName, flags, user)
            } catch (e: NameNotFoundException) {
                null
            } ?: return false
        return info.flags and ApplicationInfo.FLAG_INSTALLED != 0 || info.isArchived
    }

    /**
     * Deletes in the background what a crash, a restore, or apps and users that were removed while
     * the launcher was not running left behind.
     */
    @JvmStatic
    fun cleanUp(context: Context) {
        val app = context.applicationContext
        THREAD_POOL_EXECUTOR.execute { cleanUpNow(app) }
    }

    @VisibleForTesting
    @WorkerThread
    fun cleanUpNow(context: Context) {
        val userManager = context.getSystemService(UserManager::class.java) ?: return
        val gone =
            IconDatabase.getPhotos(context).keys.filter { text ->
                // ComponentKey.fromString reads the number as an app id, and returns the main user.
                val id = text.substringAfterLast('#').toIntOrNull() ?: return@filter false
                val user = UserHandle.of(id)
                // Also a disabled profile has a serial number.
                userManager.getSerialNumberForUser(user) == -1L ||
                    isUninstalled(context, text.substringBefore('/'), user)
            }
        IconDatabase.removePhotos(context, gone)
        synchronized(this) {
            if (LayoutBackupManager.isRestoring()) return
            val photos = IconDatabase.getPhotos(context)
            // The app already has its own icon again, and no backup would be possible.
            val missing = photos.filterValues { !file(context, it).exists() }.keys
            if (missing.isNotEmpty()) {
                Log.e(TAG, "Missing photos of $missing")
                IconDatabase.removePhotos(context, missing)
            }
            val now = System.currentTimeMillis()
            directory(context)
                .listFiles()
                .orEmpty()
                .filter {
                    it.name !in photos.values && now - it.lastModified() >= MIN_ORPHAN_AGE
                }
                .forEach { it.delete() }
        }
    }

    /** Returns the photo that the user chose for [info], or null if there is none to show. */
    @JvmStatic
    fun loadIcon(
        context: Context,
        info: PackageItemInfo,
        user: UserHandle,
        iconDpi: Int,
    ): Drawable? {
        val name = findPhoto(context, info, user) ?: return null
        val size =
            if (iconDpi <= 0) PHOTO_SIZE
            else (ICON_SIZE_DP * iconDpi / 160).coerceIn(1, PHOTO_SIZE)
        val photo = read(file(context, name), size) ?: return null
        return createIcon(context.resources, photo, size)
    }

    private fun findPhoto(context: Context, info: PackageItemInfo, user: UserHandle): String? {
        if (info is ComponentInfo) {
            if (info.name == null) return null
            return IconDatabase.getPhoto(context, ComponentKey(info.componentName, user))
        }
        if (info !is ApplicationInfo) return null
        // The icon of a whole app is that of its main activity.
        val photos = IconDatabase.getPhotos(context, info.packageName, user)
        if (photos.isEmpty()) return null
        return context
            .getSystemService(LauncherApps::class.java)
            ?.getActivityList(info.packageName, user)
            ?.firstOrNull()
            ?.let { photos[ComponentKey(it.componentName, user).toString()] }
    }

    /**
     * Makes an icon of [photo], a square, that fills the shape of the icons. [size] is the side of
     * the part that the shape can show.
     */
    fun createIcon(resources: Resources, photo: Bitmap, size: Int): AdaptiveIconDrawable {
        // The layers of an adaptive icon reach beyond its shape, for animations that move them.
        val margin = ceil(size * AdaptiveIconDrawable.getExtraInsetFraction()).toInt()
        val layer =
            Bitmap.createBitmap(size + 2 * margin, size + 2 * margin, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        paint.shader =
            BitmapShader(photo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(
                    Matrix().apply {
                        setScale(size.toFloat() / photo.width, size.toFloat() / photo.height)
                        postTranslate(margin.toFloat(), margin.toFloat())
                    }
                )
            }
        Canvas(layer).drawPaint(paint)
        return IconPhotoDrawable(BitmapDrawable(resources, layer))
    }

    private fun read(file: File, size: Int): Bitmap? {
        val side = readBounds(file)
        val photo =
            side?.let {
                BitmapFactory.decodeFile(
                    file.path,
                    BitmapFactory.Options().apply { inSampleSize = (it / size).coerceAtLeast(1) },
                )
            }
        if (photo == null) Log.w(TAG, "Unreadable photo ${file.name}")
        return photo
    }

    /** Returns the side of the photo, or null if it is not one that this class can have made. */
    private fun readBounds(file: File): Int? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        return options.outWidth.takeIf { it in 1..PHOTO_SIZE && it == options.outHeight }
    }

    private fun nameOf(content: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(content)
            .joinToString("", postfix = EXTENSION) { "%02x".format(it) }

    private fun directory(context: Context) = File(context.filesDir, DIRECTORY)

    private fun file(context: Context, name: String): File {
        require(isValidName(name)) { "Not a photo name" }
        return File(directory(context), name)
    }

    private fun target(context: Context, name: String): File =
        file(context, name).also {
            if (!directory(context).isDirectory && !directory(context).mkdirs()) {
                throw IOException("Cannot create the directory of the photos")
            }
        }
}

/** A photo as an icon. It keeps its own colors when icons are themed. */
class IconPhotoDrawable(photo: Drawable) :
    AdaptiveIconDrawable(photo, ColorDrawable(Color.TRANSPARENT))
