package com.prism.launcher.debug

import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.util.Log
import java.io.File

/**
 * DEBUG BUILDS ONLY. Lets a developer test the lock screen's depth effect against several
 * wallpapers and then put the user's own back exactly as it was:
 *
 *   adb shell am broadcast -n com.prism.launcher/.debug.LockWallpaperProbe -a backup
 *   adb shell am broadcast -n com.prism.launcher/.debug.LockWallpaperProbe -a set --es file probe/shark.jpg
 *   adb shell am broadcast -n com.prism.launcher/.debug.LockWallpaperProbe -a restore
 *
 * Files are relative to the app's files directory. The backup is the original file's bytes, so the
 * restore is lossless.
 */
class LockWallpaperProbe : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val manager = WallpaperManager.getInstance(context)
        val backup = File(context.filesDir, "probe/lock_backup.img")
        val result = runCatching {
            when (intent.action) {
                "backup" -> {
                    if (backup.isFile) return@runCatching "backup already exists (${backup.length()} bytes); not overwritten"
                    backup.parentFile?.mkdirs()
                    val descriptor = manager.getWallpaperFile(WallpaperManager.FLAG_LOCK)
                        ?: manager.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)
                        ?: error("no wallpaper file to back up")
                    descriptor.use { pfd ->
                        java.io.FileInputStream(pfd.fileDescriptor).use { input -> backup.outputStream().use { input.copyTo(it) } }
                    }
                    "backed up ${backup.length()} bytes"
                }
                "set" -> {
                    val file = File(context.filesDir, intent.getStringExtra("file") ?: error("no file extra"))
                    val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: error("cannot decode $file")
                    manager.setBitmap(bitmap, null, true, WallpaperManager.FLAG_LOCK)
                    // The same step the wallpaper page takes when the user picks a lock wallpaper.
                    com.prism.launcher.lock.LockDepthEffect.prepareLockWallpaper(context)
                    "set ${file.name} (${bitmap.width}x${bitmap.height})"
                }
                "preview" -> {
                    // The wallpaper editor's preview, rendered off-screen to files/probe/preview.png
                    // at the size the editor gives it, for comparing against a lock screenshot.
                    val width = intent.getIntExtra("w", 860)
                    val height = intent.getIntExtra("h", 1900)
                    val themed = android.view.ContextThemeWrapper(context, context.applicationInfo.theme)
                    val canvas = com.prism.launcher.wallpaper.LockWidgetCanvas(themed)
                    val pfd = manager.getWallpaperFile(WallpaperManager.FLAG_LOCK)
                    // Decoded the way the editor decodes it: half size, then capped at 1600 px.
                    val decoded = pfd?.use {
                        BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, BitmapFactory.Options().apply { inSampleSize = 2 })
                    }
                    canvas.setWallpaper(decoded?.let { com.prism.launcher.wallpaper.WallpaperMarket.scale(it, 1_600) })
                    canvas.measure(
                        android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
                        android.view.View.MeasureSpec.makeMeasureSpec(height, android.view.View.MeasureSpec.EXACTLY),
                    )
                    canvas.layout(0, 0, width, height)
                    val pending = goAsync()
                    // Long enough for a depth cutout to be built if the cache does not have one.
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        runCatching {
                            val out = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
                            canvas.draw(android.graphics.Canvas(out))
                            val file = File(context.filesDir, "probe/preview.png")
                            file.parentFile?.mkdirs()
                            file.outputStream().use { out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                            Log.i("PrismLockProbe", "preview rendered ${width}x$height")
                        }.onFailure { Log.i("PrismLockProbe", "preview failed: ${it.message}") }
                        pending.finish()
                    }, intent.getLongExtra("wait", 7_000L))
                    "rendering preview…"
                }
                "drag" -> {
                    // A real touch drag on the editor's canvas (down, moves, up), exactly as a finger
                    // would make it: the canvas saves the layout the lock screen then shows.
                    val prefs = context.getSharedPreferences("prism_lock_widgets", Context.MODE_PRIVATE)
                    val saved = File(context.filesDir, "probe/layout_before_drag.json")
                    if (!saved.isFile) {
                        saved.parentFile?.mkdirs()
                        saved.writeText(prefs.getString("layout_v1", "") ?: "")
                    }
                    val width = intent.getIntExtra("w", 860)
                    val height = intent.getIntExtra("h", 1900)
                    val canvas = com.prism.launcher.wallpaper.LockWidgetCanvas(
                        android.view.ContextThemeWrapper(context, context.applicationInfo.theme),
                    )
                    canvas.measure(
                        android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
                        android.view.View.MeasureSpec.makeMeasureSpec(height, android.view.View.MeasureSpec.EXACTLY),
                    )
                    canvas.layout(0, 0, width, height)
                    val x = intent.getFloatExtra("x", 0f)
                    val y = intent.getFloatExtra("y", 0f)
                    val dx = intent.getFloatExtra("dx", 0f)
                    val dy = intent.getFloatExtra("dy", 0f)
                    val t = android.os.SystemClock.uptimeMillis()
                    fun send(action: Int, px: Float, py: Float, at: Long) {
                        val event = android.view.MotionEvent.obtain(t, at, action, px, py, 0)
                        canvas.onTouchEvent(event)
                        event.recycle()
                    }
                    send(android.view.MotionEvent.ACTION_DOWN, x, y, t)
                    for (step in 1..10) send(android.view.MotionEvent.ACTION_MOVE, x + dx * step / 10f, y + dy * step / 10f, t + step * 16L)
                    send(android.view.MotionEvent.ACTION_UP, x + dx, y + dy, t + 200L)
                    "dragged from ($x,$y) by ($dx,$dy): ${prefs.getString("layout_v1", "")}"
                }
                "layout-restore" -> {
                    val saved = File(context.filesDir, "probe/layout_before_drag.json")
                    check(saved.isFile) { "nothing to restore" }
                    context.getSharedPreferences("prism_lock_widgets", Context.MODE_PRIVATE)
                        .edit().putString("layout_v1", saved.readText()).commit()
                    saved.delete()
                    "layout restored"
                }
                "restore" -> {
                    check(backup.isFile) { "no backup" }
                    backup.inputStream().use { manager.setStream(it, null, true, WallpaperManager.FLAG_LOCK) }
                    "restored ${backup.length()} bytes"
                }
                else -> "unknown action ${intent.action}"
            }
        }
        Log.i("PrismLockProbe", result.getOrElse { "failed: ${it.message}" })
    }
}
