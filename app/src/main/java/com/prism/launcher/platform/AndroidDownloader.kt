package com.prism.launcher.platform

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import com.prism.core.Downloader
import com.prism.core.PrismPlatform
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Android's [Downloader], on the system `DownloadManager`.
 *
 * WHY ANDROID KEEPS ITS OWN RATHER THAN USING THE PORTABLE ONE. `DownloadManager` is a system
 * service, and the guarantees it provides cannot be reimplemented inside an app process: the
 * transfer continues after Prism is killed, survives a reboot, pauses and resumes across
 * connectivity changes, and is subject to the user's metered-network preferences. Model files run
 * to several gigabytes, so on a phone -- where the OS kills backgrounded apps aggressively --
 * those are the difference between a download that finishes and one that does not.
 *
 * The desktop implementation deliberately does not pretend to any of that; it resumes instead.
 * See [com.prism.core.JvmDownloader].
 *
 * PROGRESS IS POLLED, not pushed. DownloadManager exposes progress only through a cursor query;
 * there is no callback. So a light poll runs while anything is in flight and stops when nothing
 * is -- an always-on poller on a phone is a battery cost for no benefit.
 */
class AndroidDownloader(context: Context) : Downloader {

    private val appContext = context.applicationContext
    private val manager =
        appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    override var onProgress: ((Downloader.Progress) -> Unit)? = null

    /**
     * What a run of DownloadManager is writing, and where it has to end up.
     *
     * THE SYSTEM DOWNLOADER WRITES TO THE DESTINATION DIRECTLY, so a transfer that dies leaves a
     * truncated file under the model's real name -- a file that looks installed and loads as
     * garbage. Handing it a `.part` name and moving it only after verifying the byte count is what
     * makes "complete" true rather than hoped for.
     */
    private data class Tracked(val name: String, val destination: File, val part: File)

    private val names = ConcurrentHashMap<Long, Tracked>()
    private val latest = ConcurrentHashMap<Long, Downloader.Progress>()

    @Volatile
    private var polling = false

    override fun enqueue(name: String, url: String, destination: File): Long {
        destination.parentFile?.mkdirs()
        val part = File(destination.parentFile, destination.name + ".part")
        // A leftover part from an abandoned attempt is not resumable by DownloadManager, and a
        // stale one would make the new run start on top of it.
        runCatching { part.delete() }

        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(name)
            .setDescription("Prism model download")
            .setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            )
            // Into the app's own external files dir, which needs no runtime permission on any
            // supported API level. The `.part` suffix is what keeps a failed transfer from being
            // mistaken for a finished model.
            .setDestinationUri(Uri.fromFile(part))
            .setAllowedOverRoaming(false)

        val id = manager.enqueue(request)
        names[id] = Tracked(name, destination, part)
        latest[id] = Downloader.Progress(id, name, 0, -1, Downloader.State.QUEUED)
        startPolling()
        return id
    }

    override fun cancel(id: Long) {
        manager.remove(id)
        names[id]?.let { tracked ->
            runCatching { tracked.part.delete() }
            publish(Downloader.Progress(id, tracked.name, 0, -1, Downloader.State.CANCELLED))
            names.remove(id)
        }
    }

    override fun active(): List<Downloader.Progress> = latest.values.sortedByDescending { it.id }

    private fun startPolling() {
        if (polling) return
        polling = true
        Thread({
            try {
                while (names.isNotEmpty()) {
                    poll()
                    // One second: fast enough that a progress bar looks live, slow enough that
                    // the cursor query is not itself a measurable cost.
                    Thread.sleep(1000)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                polling = false
            }
        }, "prism-download-poll").apply { isDaemon = true }.start()
    }

    private fun poll() {
        val query = DownloadManager.Query().setFilterById(*names.keys.toLongArray())
        try {
            manager.query(query)?.use { cursor ->
                val idCol = cursor.getColumnIndex(DownloadManager.COLUMN_ID)
                val statusCol = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                val soFarCol = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val totalCol = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                val reasonCol = cursor.getColumnIndex(DownloadManager.COLUMN_REASON)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val tracked = names[id] ?: continue
                    val soFar = cursor.getLong(soFarCol)
                    val total = cursor.getLong(totalCol)
                    var state = when (cursor.getInt(statusCol)) {
                        DownloadManager.STATUS_SUCCESSFUL -> Downloader.State.COMPLETE
                        DownloadManager.STATUS_FAILED -> Downloader.State.FAILED
                        DownloadManager.STATUS_PENDING -> Downloader.State.QUEUED
                        else -> Downloader.State.RUNNING
                    }
                    var error = if (state == Downloader.State.FAILED) {
                        "DownloadManager reason ${cursor.getInt(reasonCol)}"
                    } else null

                    if (state == Downloader.State.COMPLETE) {
                        val moved = runCatching {
                            check(tracked.part.isFile) { "the finished download is missing" }
                            val size = tracked.part.length()
                            check(total <= 0 || size == total) { "got $size of $total bytes" }
                            tracked.destination.delete()
                            if (!tracked.part.renameTo(tracked.destination)) {
                                tracked.part.copyTo(tracked.destination, overwrite = true)
                                tracked.part.delete()
                            }
                            check(tracked.destination.isFile && tracked.destination.length() == size) {
                                "the finished file could not be moved into place"
                            }
                        }
                        if (moved.isFailure) {
                            state = Downloader.State.FAILED
                            error = moved.exceptionOrNull()?.message ?: "the download did not arrive complete"
                            runCatching { tracked.part.delete() }
                        }
                    }
                    if (state == Downloader.State.FAILED) {
                        runCatching { tracked.part.delete() }
                    }

                    publish(Downloader.Progress(id, tracked.name, soFar, total, state, error))

                    // Stop tracking anything terminal, which is also what lets the poll thread
                    // exit rather than spinning forever on completed downloads.
                    if (state == Downloader.State.COMPLETE || state == Downloader.State.FAILED) {
                        names.remove(id)
                    }
                }
            }
        } catch (e: Exception) {
            PrismPlatform.log.error("Prism/download", "Progress query failed", e)
        }
    }

    private fun publish(progress: Downloader.Progress) {
        latest[progress.id] = progress
        onProgress?.invoke(progress)
    }
}
