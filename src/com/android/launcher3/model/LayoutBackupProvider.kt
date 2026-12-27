/*
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.model

import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.UserHandle
import com.android.launcher3.logging.FileLog
import com.android.launcher3.util.ContentProviderProxy
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * Lets the app data backup of the system save the home screen and put it back. Every reply is a
 * bundle, with [KEY_ERROR] if the call failed.
 */
class LayoutBackupProvider : ContentProviderProxy() {

    override fun getProxy(ctx: Context): ProxyProvider {
        // By app id, because the system calls the launcher of every user as the first one.
        if (UserHandle.getAppId(Binder.getCallingUid()) != Process.SYSTEM_UID) {
            throw SecurityException("Only the system can back up the home screen")
        }
        return object : ProxyProvider {
            override fun call(method: String, arg: String?, extras: Bundle?): Bundle =
                answer(ctx, method, extras)
        }
    }

    private fun answer(context: Context, method: String, extras: Bundle?): Bundle {
        val reply = Bundle()
        try {
            extras?.getParcelable(KEY_FILE, ParcelFileDescriptor::class.java).use { file ->
                when (method) {
                    METHOD_BACKUP -> reply.putParcelable(KEY_FILE, backUp(context))
                    METHOD_RESTORE -> {
                        val input = requireNotNull(file) { "No file" }
                        reply.putInt(KEY_FAILED, restore(context, input))
                    }
                    METHOD_STATUS -> {
                        reply.putBoolean(KEY_AUTHENTICATE, false)
                        reply.putBoolean(KEY_AVAILABLE, LayoutBackupManager.isUnlocked(context))
                    }
                    else -> throw IllegalArgumentException("Unknown method $method")
                }
            }
        } catch (e: Exception) {
            FileLog.e(TAG, "Failed to answer $method", e)
            reply.putString(KEY_ERROR, e.message ?: e.javaClass.simpleName)
        }
        return reply
    }

    private fun backUp(context: Context): ParcelFileDescriptor {
        val file =
            temporaryFile(context) { out ->
                onModelThread<Unit> { result ->
                    LayoutBackupManager(context).exportCurrent(out)
                    result.complete(Unit)
                }
            }
        // The reply gets a copy of the descriptor, but does not close this one.
        MAIN_EXECUTOR.handler.postDelayed({ file.close() }, REPLY_MILLIS)
        return file
    }

    /** Returns how many items were left out. The process ends soon after that. */
    private fun restore(context: Context, input: ParcelFileDescriptor): Int {
        // All of it first, so that a sender that stops does not block the model thread.
        val file =
            temporaryFile(context) { out ->
                ParcelFileDescriptor.AutoCloseInputStream(input).use { it.copyTo(out) }
            }
        return ParcelFileDescriptor.AutoCloseInputStream(file).use { copy ->
            onModelThread<Int> { result ->
                LayoutBackupManager(context).restoreFrom(copy) { leftOut ->
                    if (leftOut != null) result.complete(leftOut)
                    else result.completeExceptionally(IOException("The restore was interrupted"))
                }
            }
        }
    }

    /**
     * Runs [work] on the model thread and waits for its result, which it can give before it ends.
     * An [Error] still ends the process, because only the next start can complete a broken restore.
     */
    private fun <T> onModelThread(work: (CompletableFuture<T>) -> Unit): T {
        // The thread is blocked then until the process ends.
        if (LayoutBackupManager.isRestoring()) {
            throw BackupException(BackupError.BUSY, "A restore is running")
        }
        val result = CompletableFuture<T>()
        MODEL_EXECUTOR.execute {
            try {
                work(result)
            } catch (e: Exception) {
                result.completeExceptionally(e)
            }
        }
        try {
            return result.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    /** Returns what [write] has written, opened at the start. The file has no name anymore. */
    private fun temporaryFile(
        context: Context,
        write: (OutputStream) -> Unit,
    ): ParcelFileDescriptor {
        val (out, file) = createTemporary(context)
        try {
            LimitedStream(out).use(write)
            return file
        } catch (e: Throwable) {
            file.close()
            throw e
        }
    }

    /** Deleted before anything is written, so that a killed process leaves no content behind. */
    @Synchronized
    private fun createTemporary(context: Context): Pair<OutputStream, ParcelFileDescriptor> {
        // No other call is between creating and deleting its file, so a killed process left these.
        context.cacheDir
            .listFiles { file -> file.name.startsWith(TEMP_PREFIX) }
            ?.forEach { it.delete() }
        val file = File.createTempFile(TEMP_PREFIX, null, context.cacheDir)
        try {
            val out = FileOutputStream(file)
            try {
                return out to ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (e: Exception) {
                out.close()
                throw e
            }
        } finally {
            file.delete()
        }
    }

    /** Also for a backup, because a larger one could not be restored. */
    private class LimitedStream(out: OutputStream) : FilterOutputStream(out) {
        private var left = MAX_BYTES

        override fun write(b: Int) {
            take(1)
            out.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            take(len)
            out.write(b, off, len)
        }

        private fun take(count: Int) {
            left -= count
            if (left < 0) throw IOException("The backup is too large")
        }
    }

    private companion object {
        const val TAG = "LayoutBackupProvider"
        const val METHOD_BACKUP = "backup"
        const val METHOD_RESTORE = "restore"
        const val METHOD_STATUS = "status"
        const val KEY_FILE = "file"
        const val KEY_FAILED = "failed"
        const val KEY_ERROR = "error"
        const val KEY_AUTHENTICATE = "authenticate"
        const val KEY_AVAILABLE = "available"
        const val TEMP_PREFIX = "databackup-"
        const val MAX_BYTES = 64L * 1024 * 1024
        val REPLY_MILLIS = TimeUnit.SECONDS.toMillis(10)
    }
}
