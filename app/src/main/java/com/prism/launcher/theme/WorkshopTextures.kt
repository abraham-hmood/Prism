package com.prism.launcher.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin

/**
 * Phase 10: Workshop's materials, generated rather than shipped.
 *
 * A card-stock panel, a felt bench and a brushed aluminium key are all a tile of noise with a
 * different spectrum. Shipping three 1024-square PNGs for that would add megabytes to the APK for
 * something a phone generates in a few milliseconds, which is the same reasoning Zombies' and Echo's
 * assets follow. Each tile is therefore synthesised once, cached on disk under `files/workshop/` and
 * decoded from there on every later run, so "first run" is the only run that pays for it.
 *
 * The tiles are deliberately low contrast. They are multiplied under a theme's own flat colour at a
 * few percent, so their job is to give a surface a grain at arm's length, not to be a picture. A
 * grain strong enough to see from across a room is a grain that makes text hard to read.
 */
object WorkshopTextures {

    /** One tile is 256 square: fine enough for a panel at 320 dpi, cheap enough to make inline. */
    private const val SIZE = 256

    private val cache = HashMap<String, Bitmap?>()

    /** The finishes with a grain. Glass, stone and wood fall back to their flat colour. */
    private val GRAINED = setOf(
        VR_FINISH_CARD_STOCK,
        VR_FINISH_PAPER,
        VR_FINISH_FELT,
        VR_FINISH_BRUSHED_METAL,
        VR_FINISH_MATTE_PLASTIC,
    )

    /**
     * The tile for [finish], or null when the finish has no grain.
     *
     * Main thread: called while a panel is being built, and a decoded tile is held for the life of
     * the process. Generation is only ever done once per finish per install.
     */
    fun grain(context: Context, finish: String): Bitmap? {
        val name = VrFinishes.normalizeFinish(finish)
        if (name !in GRAINED) return null
        synchronized(cache) {
            if (cache.containsKey(name)) return cache[name]
            val bitmap = runCatching {
                val folder = File(context.filesDir, "workshop").apply { mkdirs() }
                val file = File(folder, "$name.png")
                if (file.isFile) {
                    BitmapFactory.decodeFile(file.absolutePath)
                } else {
                    val made = generate(name)
                    runCatching {
                        file.outputStream().use { made.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                    made
                }
            }.getOrNull()
            cache[name] = bitmap
            return bitmap
        }
    }

    /** True once every grained finish has a tile on disk; the editor shows this as "materials ready". */
    fun isPrepared(context: Context): Boolean {
        val folder = File(context.filesDir, "workshop")
        return GRAINED.all { File(folder, "$it.png").isFile }
    }

    /**
     * Generates one tile.
     *
     * Every generator is greyscale in the blue channel with alpha 255: the caller tints it with the
     * theme's colour, so a felt tile is the same bytes whether the felt is green or rust.
     */
    private fun generate(finish: String): Bitmap {
        val pixels = IntArray(SIZE * SIZE)
        val seed = finish.hashCode().toLong() * 2654435761L
        for (y in 0 until SIZE) {
            for (x in 0 until SIZE) {
                val u = x.toFloat() / SIZE
                val v = y.toFloat() / SIZE
                val value = when (finish) {
                    // Card stock: a short-fibre paper. Two directions of fine noise, very soft.
                    VR_FINISH_CARD_STOCK -> 0.5f + fbm(u * 90f, v * 26f, seed, 3) * 0.16f +
                        fbm(u * 16f, v * 16f, seed + 7, 2) * 0.08f
                    // Paper: the same idea, quieter and finer, so a field is not a card.
                    VR_FINISH_PAPER -> 0.5f + fbm(u * 140f, v * 40f, seed, 2) * 0.10f
                    // Felt: a nap. High-frequency speckle clumped into soft patches, which is what
                    // makes felt read as fibres rather than as television static.
                    VR_FINISH_FELT -> 0.5f + fbm(u * 64f, v * 64f, seed, 2) * 0.22f +
                        fbm(u * 200f, v * 200f, seed + 3, 1) * 0.18f
                    // Brushed aluminium: long horizontal streaks and almost no vertical variation.
                    VR_FINISH_BRUSHED_METAL -> 0.5f +
                        fbm(u * 8f, v * 300f, seed, 3) * 0.30f +
                        sin(v * SIZE * 0.9f + fbm(u * 4f, v * 40f, seed + 11, 2) * 5f).toFloat() * 0.03f
                    // Matte plastic: a fine cast surface, between paper and felt.
                    VR_FINISH_MATTE_PLASTIC -> 0.5f + fbm(u * 110f, v * 110f, seed, 2) * 0.14f
                    else -> 0.5f
                }
                val level = (value.coerceIn(0f, 1f) * 255f).toInt()
                pixels[y * SIZE + x] = (0xFF shl 24) or (level shl 16) or (level shl 8) or level
            }
        }
        return Bitmap.createBitmap(pixels, SIZE, SIZE, Bitmap.Config.ARGB_8888)
    }

    // ── Noise ───────────────────────────────────────────────────────────────────────────────────

    private fun fbm(x: Float, y: Float, seed: Long, octaves: Int): Float {
        var sum = 0f
        var amplitude = 1f
        var normaliser = 0f
        var frequency = 1f
        repeat(octaves) {
            sum += valueNoise(x * frequency, y * frequency, seed) * amplitude
            normaliser += amplitude
            amplitude *= 0.5f
            frequency *= 2f
        }
        return if (normaliser > 0f) sum / normaliser else 0f
    }

    private fun valueNoise(x: Float, y: Float, seed: Long): Float {
        // Tiling lattice: the wrap is what makes a 256 tile repeat without a visible seam.
        val period = 256
        val xi = floor(x).toInt()
        val yi = floor(y).toInt()
        val xf = x - xi
        val yf = y - yi
        val sx = xf * xf * (3 - 2 * xf)
        val sy = yf * yf * (3 - 2 * yf)
        fun h(ix: Int, iy: Int): Float = hash(Math.floorMod(ix, period), Math.floorMod(iy, period), seed)
        val a = h(xi, yi)
        val b = h(xi + 1, yi)
        val c = h(xi, yi + 1)
        val d = h(xi + 1, yi + 1)
        val top = a + (b - a) * sx
        val bottom = c + (d - c) * sx
        return (top + (bottom - top) * sy) * 2f - 1f
    }

    private fun hash(x: Int, y: Int, seed: Long): Float {
        var h = x * 374761393L + y * 668265263L + seed * 69069L
        h = (h xor (h shr 13)) * 1274126177L
        val value = (h xor (h shr 16)) and 0xFFFF
        return value.toFloat() / 0xFFFF.toFloat()
    }

    /** Unused by the tiles today, kept because the bench's own test wants a distance field. */
    fun worley(x: Float, y: Float, seed: Long): Float {
        val cx = floor(x).toInt()
        val cy = floor(y).toInt()
        var nearest = Float.MAX_VALUE
        for (dy in -1..1) {
            for (dx in -1..1) {
                val gx = cx + dx
                val gy = cy + dy
                val jx = gx + 0.2f + hash(gx, gy, seed) * 0.6f
                val jy = gy + 0.2f + hash(gx, gy, seed + 9) * 0.6f
                val d = abs(jx - x) + abs(jy - y)
                if (d < nearest) nearest = d
            }
        }
        return nearest.coerceIn(0f, 1f)
    }
}
