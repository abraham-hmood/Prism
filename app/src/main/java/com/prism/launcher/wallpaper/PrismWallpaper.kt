package com.prism.launcher.wallpaper

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Build
import com.prism.launcher.PrismLogger
import java.io.File

/**
 * The home and lock wallpapers, stored and read by Prism itself.
 *
 * A headset reports no wallpaper service at all, so `WallpaperManager` there can neither store an
 * image nor hand one back. That is why the launcher's transparent window and every "current
 * wallpaper" card were blank on a Quest even after the user had set one. Prism therefore keeps the
 * two images in its own storage and draws them where the system would have. On a device that does
 * have the service the image is offered to it as well, so the rest of Android agrees with what
 * Prism shows.
 *
 * [revision] is bumped on every change, so a page or a room that is already on screen can repaint
 * without being rebuilt.
 */
object PrismWallpaper {

    const val HOME = "home"
    const val LOCK = "lock"

    @Volatile
    var revision: Int = 0
        private set

    private fun folder(context: Context): File =
        File(context.filesDir, "wallpapers").apply { mkdirs() }

    fun file(context: Context, slot: String): File = File(folder(context), slot + ".jpg")

    fun has(context: Context, slot: String): Boolean = file(context, slot).isFile

    /** Stores [bitmap] as the wallpaper for [slot]. Returns false when it could not be written. */
    fun save(context: Context, slot: String, bitmap: Bitmap): Boolean = runCatching {
        val target = file(context, slot)
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.outputStream().use { output ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, output)) {
                error("the encoder refused the bitmap")
            }
        }
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
        revision++
        true
    }.onFailure {
        PrismLogger.logError("PrismWallpaper", "could not store the " + slot + " wallpaper", it)
    }.getOrDefault(false)

    /** Prism's own image for [slot], decoded to at most [maxWidth] pixels across. */
    fun stored(context: Context, slot: String, maxWidth: Int = 2048): Bitmap? = runCatching {
        val source = file(context, slot)
        if (!source.isFile) {
            null
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(source.path, bounds)
            var sample = 1
            while (bounds.outWidth > 0 && bounds.outWidth / (sample * 2) >= maxWidth) sample *= 2
            BitmapFactory.decodeFile(
                source.path,
                BitmapFactory.Options().apply { inSampleSize = sample },
            )
        }
    }.getOrNull()

    /**
     * The image to show for [slot]: Prism's own first, then whatever the system has.
     *
     * The order matters on a phone, where a wallpaper set before Prism stored one still has to
     * appear. On a headset the second step simply finds nothing.
     */
    fun current(context: Context, slot: String, maxWidth: Int = 2048): Bitmap? {
        stored(context, slot, maxWidth)?.let { return it }
        return fromSystem(context, slot, maxWidth)
    }

    private fun fromSystem(context: Context, slot: String, maxWidth: Int): Bitmap? = runCatching {
        val manager = WallpaperManager.getInstance(context)
        val flag = if (slot == LOCK && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            WallpaperManager.FLAG_LOCK
        } else {
            WallpaperManager.FLAG_SYSTEM
        }
        val descriptor = manager.getWallpaperFile(flag)
        if (descriptor != null) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            descriptor.use { BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, bounds) }
            var sample = 1
            while (bounds.outWidth > 0 && bounds.outWidth / (sample * 2) >= maxWidth) sample *= 2
            descriptor.use {
                BitmapFactory.decodeFileDescriptor(
                    it.fileDescriptor,
                    null,
                    BitmapFactory.Options().apply { inSampleSize = sample },
                )
            }
        } else {
            manager.drawable?.let { drawable ->
                val width = drawable.intrinsicWidth.coerceAtLeast(1)
                val height = drawable.intrinsicHeight.coerceAtLeast(1)
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                    val canvas = Canvas(bitmap)
                    drawable.setBounds(0, 0, width, height)
                    drawable.draw(canvas)
                }
            }
        }
    }.onFailure {
        PrismLogger.logInfo(
            "PrismWallpaper",
            "no system " + slot + " wallpaper: " + it.javaClass.simpleName,
        )
    }.getOrNull()

    /**
     * Hands the image to the device's wallpaper service, when it has one.
     *
     * A headset does not, and the call there is a no-op rather than a failure: Prism's own image
     * is already stored and is what its pages draw.
     */
    fun offerToSystem(context: Context, slot: String, bitmap: Bitmap) {
        runCatching {
            val manager = WallpaperManager.getInstance(context)
            if (slot == LOCK && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                manager.setBitmap(bitmap, null, true, WallpaperManager.FLAG_LOCK)
            } else {
                manager.setBitmap(bitmap, null, true, WallpaperManager.FLAG_SYSTEM)
            }
        }.onFailure {
            PrismLogger.logInfo(
                "PrismWallpaper",
                "the system would not take the " + slot + " wallpaper",
            )
        }
    }
}
