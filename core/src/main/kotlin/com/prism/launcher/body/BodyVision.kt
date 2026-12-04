package com.prism.launcher.body

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Finds bodies in a camera frame, and the squares for each part of one.
 *
 * ## Why not a neural pose net
 *
 * A pose network needs a model file, and the camera path has to work on the day the page ships on
 * every phone and every desktop, including the ones with no model downloaded. So the segmentation
 * here is geometric: a slowly adapting background is subtracted from the luma plane, the difference
 * is cleaned up, and connected regions with a person's proportions are kept. That gives the part
 * boxes the overlay draws, the tap targets for focusing a person, and the distance a size prior
 * needs. [BodyRig.fromVision] turns those boxes into joint positions and rotations.
 *
 * ## The background adapts, the person does not
 *
 * A cell only learns when it looks static, so a person standing still for a moment is not eaten by
 * the background model, while a light changing, a curtain moving or a fan spinning is. That is the
 * whole trick that makes this usable without a depth sensor.
 */
class BodyVisionState {

    var gridWidth: Int = 0
        private set
    var gridHeight: Int = 0
        private set

    private var background = IntArray(0)
    private var mask = ByteArray(0)
    private var scratch = ByteArray(0)
    private val stack = IntArray(MAX_REGION_CELLS)
    private var nextId = 1
    private var previous: List<PersonTrack> = emptyList()
    private var lastDetectAt = 0L

    /** How long the last frame took, for the page's diagnostics line. */
    var lastDetectMs: Long = 0L
        private set

    /** The last people found, focus included. */
    var lastPeople: List<PersonTrack> = emptyList()
        private set

    /**
     * Runs one luma frame. [luma] is one byte per pixel, row major, [width] wide.
     *
     * [focusId] locks the result to one person: any other region is dropped, which is what a tap on
     * a part box asks for. A locked person that leaves the frame returns an empty list rather than
     * silently jumping to whoever is nearest.
     */
    @Synchronized
    fun detect(
        luma: ByteArray,
        width: Int,
        height: Int,
        focusId: Int?,
        now: Long = System.currentTimeMillis(),
    ): List<PersonTrack> {
        if (width < 16 || height < 16 || luma.size < width * height) return previous
        val started = System.nanoTime()
        val gridW = GRID_WIDTH
        val gridH = max(24, (height * gridW / width.toFloat()).roundToInt())
        ensure(gridW, gridH)

        val sample = IntArray(gridW * gridH)
        val stepX = width / gridW
        val stepY = height / gridH
        for (gy in 0 until gridH) {
            val y0 = gy * stepY
            val y1 = min(height, y0 + stepY)
            for (gx in 0 until gridW) {
                val x0 = gx * stepX
                val x1 = min(width, x0 + stepX)
                var sum = 0
                var count = 0
                var y = y0
                while (y < y1) {
                    var x = x0
                    val row = y * width
                    while (x < x1) {
                        sum += luma[row + x].toInt() and 0xff
                        count++
                        x += 2
                    }
                    y += 2
                }
                sample[gy * gridW + gx] = if (count == 0) 0 else sum / count
            }
        }

        if (background.isEmpty()) {
            background = sample.copyOf()
            previous = emptyList()
            lastDetectMs = 0
            return emptyList()
        }

        for (index in sample.indices) {
            val value = sample[index]
            val base = background[index]
            val difference = abs(value - base)
            mask[index] = if (difference >= MOTION_THRESHOLD) 1 else 0
            if (difference < STATIC_THRESHOLD) {
                background[index] = base + ((value - base) * LEARN_RATE).roundToInt()
            }
        }

        // One open and one close pass, on the grid rather than on the camera image.
        mask = morph(mask, gridW, gridH, grow = false)
        mask = morph(mask, gridW, gridH, grow = true)
        mask = morph(mask, gridW, gridH, grow = true)
        mask = morph(mask, gridW, gridH, grow = false)

        val found = ArrayList<PersonTrack>(4)
        val visited = scratch
        java.util.Arrays.fill(visited, 0)
        val minArea = (gridW * gridH * MIN_AREA_FRACTION).roundToInt().coerceAtLeast(24)

        for (start in mask.indices) {
            if (mask[start].toInt() == 0 || visited[start].toInt() != 0) continue
            var head = 0
            var tail = 0
            stack[tail++] = start
            visited[start] = 1
            var minX = gridW
            var maxX = 0
            var minY = gridH
            var maxY = 0
            var area = 0
            var filled = 0
            while (head < tail) {
                val cell = stack[head++]
                val cx = cell % gridW
                val cy = cell / gridW
                area++
                filled++
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy
                if (cx > 0 && mask[cell - 1].toInt() != 0 && visited[cell - 1].toInt() == 0) {
                    visited[cell - 1] = 1
                    if (tail < stack.size) stack[tail++] = cell - 1
                }
                if (cx < gridW - 1 && mask[cell + 1].toInt() != 0 && visited[cell + 1].toInt() == 0) {
                    visited[cell + 1] = 1
                    if (tail < stack.size) stack[tail++] = cell + 1
                }
                if (cy > 0 && mask[cell - gridW].toInt() != 0 && visited[cell - gridW].toInt() == 0) {
                    visited[cell - gridW] = 1
                    if (tail < stack.size) stack[tail++] = cell - gridW
                }
                if (cy < gridH - 1 && mask[cell + gridW].toInt() != 0 && visited[cell + gridW].toInt() == 0) {
                    visited[cell + gridW] = 1
                    if (tail < stack.size) stack[tail++] = cell + gridW
                }
            }
            if (area < minArea) continue
            val boxWidth = (maxX - minX + 1).toFloat()
            val boxHeight = (maxY - minY + 1).toFloat()
            val aspect = boxHeight / boxWidth.coerceAtLeast(1f)
            if (aspect < MIN_ASPECT || boxHeight < gridH * MIN_HEIGHT_FRACTION) continue
            if (boxWidth > gridW * 0.95f) continue
            val box = BodyBox(
                left = minX / gridW.toFloat(),
                top = minY / gridH.toFloat(),
                right = (maxX + 1) / gridW.toFloat(),
                bottom = (maxY + 1) / gridH.toFloat(),
            )
            val score = (filled.toFloat() / (boxWidth * boxHeight)).coerceIn(0f, 1f)
            found += PersonTrack(nextId, box, partsOf(box), score, now)
        }

        // Keep an id while the region is recognisably the same person, and hand a new one to a
        // region that is not: an id that silently moved to a different body would make a focused
        // page follow the wrong person.
        val claimed = HashSet<Int>()
        val assigned = found.map { track ->
            val match = previous
                .filter { it.id !in claimed }
                .maxByOrNull { candidate -> candidate.box.iou(track.box) }
            val id = if (match != null && match.box.iou(track.box) >= MATCH_IOU) match.id else nextId++
            claimed += id
            track.copy(id = id)
        }
        previous = assigned
        lastPeople = assigned
        lastDetectAt = now
        lastDetectMs = (System.nanoTime() - started) / 1_000_000L
        return if (focusId == null) assigned else assigned.filter { it.id == focusId }
    }

    /** Forgets the background, so a scene change does not leave a ghost person behind. */
    @Synchronized
    fun reset() {
        background = IntArray(0)
        mask = ByteArray(0)
        scratch = ByteArray(0)
        previous = emptyList()
        lastPeople = emptyList()
    }

    private fun ensure(width: Int, height: Int) {
        if (width == gridWidth && height == gridHeight) return
        gridWidth = width
        gridHeight = height
        background = IntArray(width * height)
        mask = ByteArray(width * height)
        scratch = ByteArray(width * height)
    }

    /** One boolean morphology pass, either growing the mask or shrinking it. */
    private fun morph(source: ByteArray, width: Int, height: Int, grow: Boolean): ByteArray {
        val out = ByteArray(source.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val index = y * width + x
                var neighbours = 0
                if (x > 0 && source[index - 1].toInt() != 0) neighbours++
                if (x < width - 1 && source[index + 1].toInt() != 0) neighbours++
                if (y > 0 && source[index - width].toInt() != 0) neighbours++
                if (y < height - 1 && source[index + width].toInt() != 0) neighbours++
                out[index] = if (grow) {
                    if (source[index].toInt() != 0 || neighbours >= 2) 1 else 0
                } else {
                    if (source[index].toInt() != 0 && neighbours >= 2) 1 else 0
                }
            }
        }
        return out
    }

    /** The part squares for one person box, split by the usual body proportions. */
    private fun partsOf(box: BodyBox): Map<BodyPart, BodyBox> {
        fun part(left: Float, top: Float, right: Float, bottom: Float) = BodyBox(
            left = box.left + box.width * left,
            top = box.top + box.height * top,
            right = box.left + box.width * right,
            bottom = box.top + box.height * bottom,
        )
        return linkedMapOf(
            BodyPart.BODY to box,
            BodyPart.HEAD to part(0.33f, 0.00f, 0.67f, 0.13f),
            BodyPart.UPPER_TORSO to part(0.20f, 0.13f, 0.80f, 0.30f),
            BodyPart.LOWER_TORSO to part(0.24f, 0.30f, 0.76f, 0.43f),
            BodyPart.HIPS to part(0.22f, 0.43f, 0.78f, 0.55f),
            BodyPart.LEFT_UPPER_ARM to part(0.00f, 0.16f, 0.19f, 0.34f),
            BodyPart.LEFT_LOWER_ARM to part(0.00f, 0.34f, 0.17f, 0.52f),
            BodyPart.LEFT_HAND to part(0.00f, 0.52f, 0.16f, 0.60f),
            BodyPart.RIGHT_UPPER_ARM to part(0.81f, 0.16f, 1.00f, 0.34f),
            BodyPart.RIGHT_LOWER_ARM to part(0.83f, 0.34f, 1.00f, 0.52f),
            BodyPart.RIGHT_HAND to part(0.84f, 0.52f, 1.00f, 0.60f),
            BodyPart.LEFT_THIGH to part(0.16f, 0.54f, 0.48f, 0.74f),
            BodyPart.LEFT_CALF to part(0.18f, 0.74f, 0.46f, 0.92f),
            BodyPart.LEFT_ANKLE to part(0.18f, 0.92f, 0.46f, 0.99f),
            BodyPart.RIGHT_THIGH to part(0.52f, 0.54f, 0.84f, 0.74f),
            BodyPart.RIGHT_CALF to part(0.54f, 0.74f, 0.82f, 0.92f),
            BodyPart.RIGHT_ANKLE to part(0.54f, 0.92f, 0.82f, 0.99f),
        )
    }

    private companion object {
        /** The segmentation grid. Small enough to run on a phone with the camera at 30 fps. */
        const val GRID_WIDTH = 96

        /** A cell has to change by this much to count as a person rather than sensor noise. */
        const val MOTION_THRESHOLD = 18

        /** Under this, the cell is considered static and allowed to learn. */
        const val STATIC_THRESHOLD = 7
        const val LEARN_RATE = 0.02f
        const val MIN_AREA_FRACTION = 0.012f
        const val MIN_ASPECT = 1.35f
        const val MIN_HEIGHT_FRACTION = 0.16f
        const val MATCH_IOU = 0.25f
        const val MAX_REGION_CELLS = 96 * 128
    }
}

/** A quick person box for a preview that has no segmentation yet, from the image centre. */
fun centrePersonBox(): PersonTrack {
    val box = BodyBox(0.34f, 0.10f, 0.66f, 0.92f)
    return PersonTrack(0, box, linkedMapOf(BodyPart.BODY to box), 0f, System.currentTimeMillis())
}

/** Distance in metres of a body of [heightMeters] filling [pixels] vertically. */
fun distanceFromPixels(focalPixels: Float, heightMeters: Float, pixels: Float): Float =
    (focalPixels * heightMeters / max(pixels, 1f)).coerceIn(0.6f, 12f)

/** The camera focal length in pixels from a horizontal field of view. */
fun focalFromFov(width: Int, fovDegrees: Float): Float =
    ((width / 2f) / Math.tan(Math.toRadians(fovDegrees / 2.0))).toFloat()

/** A rough check that a box could be a standing person rather than a chair. */
fun looksLikePerson(box: BodyBox): Boolean {
    if (box.width <= 0f || box.height <= 0f) return false
    val aspect = box.height / box.width
    return aspect in 1.3f..5.5f && sqrt(box.width * box.height) > 0.05f
}
