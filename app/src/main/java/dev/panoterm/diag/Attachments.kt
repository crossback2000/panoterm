package dev.panoterm.diag

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import androidx.core.graphics.createBitmap
import java.io.File
import kotlin.concurrent.thread

/**
 * Files for a bug report. GitHub cannot take attachments through a link, so the app saves them
 * where the issue page's file picker finds them first (Downloads, Pictures) and names them in
 * the issue's attachment field.
 */
object Attachments {
    const val FOLDER = "PanoTerm"

    fun screenshotFile(ctx: Context) = File(ctx.cacheDir, "diag/screenshot.png")

    /**
     * Captures the app window as it is now (the terminal the user is reporting about; popup
     * menus are separate windows and stay out), then calls [done] on the main thread.
     */
    fun captureScreen(activity: Activity, done: (Boolean) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        val decor = activity.window.decorView
        if (decor.width <= 0 || decor.height <= 0) { done(false); return }
        val bmp = createBitmap(decor.width, decor.height)
        runCatching {
            PixelCopy.request(activity.window, bmp, { result ->
                if (result != PixelCopy.SUCCESS) { bmp.recycle(); done(false); return@request }
                thread(name = "diag-shot") {
                    val ok = runCatching {
                        val f = screenshotFile(activity)
                        f.parentFile?.mkdirs()
                        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }.isSuccess
                    bmp.recycle()
                    main.post { done(ok) }
                }
            }, main)
        }.onFailure { done(false) }
    }

    /** Saves to Downloads/PanoTerm (no permission needed for the app's own files). */
    fun saveToDownloads(ctx: Context, name: String, mime: String, data: ByteArray): Boolean =
        insert(ctx, MediaStore.Downloads.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_DOWNLOADS, name, mime, data)

    /** Saves to Pictures/PanoTerm, where the photo picker shows it among the newest. */
    fun saveToPictures(ctx: Context, name: String, data: ByteArray): Boolean =
        insert(ctx, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_PICTURES, name, "image/png", data)

    private fun insert(ctx: Context, collection: android.net.Uri, dir: String, name: String, mime: String, data: ByteArray): Boolean =
        runCatching {
            val cr = ctx.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/$FOLDER")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = cr.insert(collection, values) ?: return false
            try {
                cr.openOutputStream(uri)!!.use { it.write(data) }
                cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                cr.delete(uri, null, null)
                throw e
            }
            true
        }.getOrDefault(false)
}
