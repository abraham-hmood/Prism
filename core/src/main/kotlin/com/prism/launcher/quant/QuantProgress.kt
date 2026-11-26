package com.prism.launcher.quant

import java.io.File

/**
 * How far a quantisation has got through a model's layers (its tensors).
 *
 * [layerIndex] is 1-based and [layerCount] is the number of tensors the run will visit, so the UI
 * can say "Layer 12/148 · 61%" rather than only showing a byte estimate. [layerPercent] is progress
 * inside the current layer; [percent] is progress through the whole run.
 */
data class QuantProgress(
    val layerIndex: Int,
    val layerCount: Int,
    val label: String = "",
    val layerPercent: Int = 0,
    /** The overall position from a native byte counter, or -1 when only layers know it. */
    val overallPercent: Int = -1,
) {
    /** Progress through every layer, for the overall bar. */
    val percent: Int
        get() = when {
            overallPercent >= 0 -> overallPercent.coerceIn(0, 100)
            layerCount <= 0 -> 0
            else -> ((layerIndex * 100) / layerCount).coerceIn(0, 100)
        }

    /** The one line every progress view shows. */
    val text: String
        get() = if (layerCount <= 0) "" else "Layer ${layerIndex.coerceAtLeast(1)}/$layerCount · $layerPercent%"
}

/**
 * Reads the progress file the native GGUF quantiser writes beside its output.
 *
 * Format: `done,total,index,count,layerDone,layerTotal,name`. Older builds wrote only
 * `done,total`, which still parses and simply leaves the layer fields empty. [watch] polls it on a
 * daemon thread so the two callers -- the foreground service and the download loop -- can show the
 * same per-layer figure without either owning the native call.
 */
object QuantSidecar {

    fun parse(file: File): QuantProgress? = runCatching {
        if (!file.isFile) return null
        val line = file.readLines().lastOrNull { it.isNotBlank() } ?: return null
        val parts = line.split(',', limit = 7)
        val done = parts.getOrNull(0)?.trim()?.toLongOrNull() ?: return null
        val total = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: return null
        val overall = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 99) else 0
        if (parts.size < 6) return null
        val index = parts[2].trim().toIntOrNull() ?: return null
        val count = parts[3].trim().toIntOrNull() ?: return null
        if (count <= 0 || index !in 1..count) return null
        val layerDone = parts[4].trim().toLongOrNull() ?: 0L
        val layerTotal = parts[5].trim().toLongOrNull() ?: 0L
        val within = if (layerTotal > 0) ((layerDone * 100) / layerTotal).toInt().coerceIn(0, 100) else 0
        QuantProgress(index, count, parts.getOrNull(6).orEmpty(), within, overall)
    }.getOrNull()

    /**
     * Polls [file] until the returned thread is interrupted, calling [onUpdate] for each new layer
     * position. The caller deletes the sidecar and interrupts the thread after the run.
     */
    fun watch(file: File, onUpdate: (QuantProgress) -> Unit): Thread = Thread({
        var last = ""
        while (!Thread.currentThread().isInterrupted) {
            val progress = parse(file)
            val key = progress?.let { "${it.layerIndex}/${it.layerCount}/${it.layerPercent}" }.orEmpty()
            if (progress != null && key != last) {
                last = key
                runCatching { onUpdate(progress) }
            }
            try {
                Thread.sleep(400L)
            } catch (interrupted: InterruptedException) {
                return@Thread
            }
        }
    }, "prism-quant-progress").apply { isDaemon = true; start() }
}
