package com.prism.launcher.vr

import com.prism.launcher.PrismLogger
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * VR_IMPLEMENTATION.md, Phase 6 — "saved arrangements of panels per room, stored with the profile".
 *
 * A workspace is the answer to "where were my windows": every panel's page, its place in the room,
 * how big it is, and how far the carousel had been turned. It is stored as JSON in `PrismSettings`,
 * which is where a profile already keeps the things that move between devices, so `ProfileArchive`
 * and Time Machine carry it without either of them learning about VR.
 *
 * Nothing here computes a placement: it saves and loads the numbers the renderer and the panels
 * already hold, so the file can never disagree with what is on screen.
 */
object VrWorkspace {

    private const val TAG = "VrWorkspace"

    /** One panel's place, as the workspace file keeps it. */
    data class Saved(
        val x: Float,
        val y: Float,
        val z: Float,
        val yaw: Float,
        val width: Float,
        val minimised: Boolean,
    )

    /** A whole arrangement: the carousel's turn, and every panel by its key. */
    data class Layout(val carousel: Float, val panels: Map<String, Saved>)

    fun encode(carousel: Float, panels: List<VrPagePanel>): String {
        val root = JSONObject()
        root.put("v", 1)
        root.put("carousel", carousel.toDouble())
        val array = JSONArray()
        for (panel in panels) {
            array.put(
                JSONObject().apply {
                    put("key", panel.key)
                    put("slot", panel.slot.serialize())
                    put("x", panel.layoutX.toDouble())
                    put("y", panel.layoutY.toDouble())
                    put("z", panel.layoutZ.toDouble())
                    put("yaw", panel.layoutYaw.toDouble())
                    put("width", panel.widthM.toDouble())
                    put("placed", panel.placed)
                    put("minimised", panel.minimised)
                },
            )
        }
        root.put("panels", array)
        return root.toString()
    }

    fun decode(raw: String): Layout? {
        if (raw.isBlank()) return null
        return runCatching {
            val root = JSONObject(raw)
            val array = root.optJSONArray("panels") ?: JSONArray()
            val panels = HashMap<String, Saved>(array.length())
            for (i in 0 until array.length()) {
                val entry = array.optJSONObject(i) ?: continue
                val key = entry.optString("key")
                if (key.isBlank()) continue
                if (!entry.optBoolean("placed", false)) continue
                panels[key] = Saved(
                    x = entry.optDouble("x", 0.0).toFloat(),
                    y = entry.optDouble("y", 1.45).toFloat(),
                    z = entry.optDouble("z", -1.45).toFloat(),
                    yaw = entry.optDouble("yaw", 0.0).toFloat(),
                    width = entry.optDouble("width", 0.0).toFloat(),
                    minimised = entry.optBoolean("minimised", false),
                )
            }
            Layout(root.optDouble("carousel", 0.0).toFloat(), panels)
        }.onFailure { PrismLogger.logError(TAG, "the saved arrangement did not parse", it) }.getOrNull()
    }
}

/**
 * Phase 6's gestures: grab a window's bar to move it, its corner to resize it, and swipe empty space
 * to turn the carousel.
 *
 * ## Why the zones are on the pointer's own hit
 *
 * The grab bar is not a view: a page is a real Prism page and must not grow a title bar it never had.
 * So the zones are read off the hit the pointer already computed — the top 5.5% of a panel is its bar,
 * the bottom-right 8% is its corner — and a press there is swallowed instead of being dispatched into
 * the page. A page therefore behaves exactly as before everywhere except where the window controls are,
 * and those controls exist without a single change to the pages themselves.
 *
 * ## Both input paths
 *
 * A controller drags with its ray: the panel keeps the distance it was grabbed at and follows the ray
 * across a sphere at that distance, which is the same feel as grabbing a window at arm's length. A hand
 * drags with its fingertip, which is the point itself. Both end in [VrPagePanel.place], so the same
 * placement code serves both.
 */
class VrManipulator(private val panels: VrPanels) {

    companion object {
        const val NONE = 0
        const val MOVE = 1
        const val RESIZE = 2
        const val CAROUSEL = 3

        /** The top strip of a panel that moves it. */
        const val BAR_FRACTION = 0.045f

        /** The bottom-right square of a panel that resizes it. */
        const val CORNER_FRACTION = 0.08f
    }

    private var mode = NONE
    private var panel: VrPagePanel? = null
    private var distance = 2f
    private val offset = FloatArray(3)
    private var startWidth = 0f
    private var carouselBase = 0f
    private var lastYaw = 0f

    val active: Boolean get() = mode != NONE

    /** The window control a hit at (u, v) lands on, if any. */
    fun zoneFor(u: Float, v: Float): Int = when {
        v < BAR_FRACTION -> MOVE
        u > 1f - CORNER_FRACTION && v > 1f - CORNER_FRACTION -> RESIZE
        else -> NONE
    }

    /**
     * Starts a move or a resize. [origin]/[direction] are the ray the press came in on; [hitDistance]
     * is how far along it the panel was.
     */
    fun begin(
        panel: VrPagePanel,
        zone: Int,
        u: Float,
        v: Float,
        originX: Float, originY: Float, originZ: Float,
        dirX: Float, dirY: Float, dirZ: Float,
        hitDistance: Float,
    ) {
        if (zone == NONE) return
        this.panel = panel
        this.mode = zone
        this.distance = hitDistance.coerceIn(0.4f, 6f)
        if (zone == MOVE) {
            val pointX = originX + dirX * distance
            val pointY = originY + dirY * distance
            val pointZ = originZ + dirZ * distance
            offset[0] = panel.layoutX - pointX
            offset[1] = panel.layoutY - pointY
            offset[2] = panel.layoutZ - pointZ
        } else {
            startWidth = panel.widthM
            // Where along the panel's width the corner was grabbed, so the drag starts without a jump.
            offset[0] = (u - 0.5f) * panel.widthM
        }
    }

    /** A press that hit no panel: the carousel takes the drag instead. */
    fun beginCarousel(dirX: Float, dirZ: Float) {
        mode = CAROUSEL
        carouselBase = panels.carousel
        lastYaw = atan2(dirX, -dirZ)
    }

    /** Adds the ray's motion to the carousel: the phone's swipe, around the user. */
    fun carouselBy(dirX: Float, dirZ: Float) {
        if (mode != CAROUSEL) return
        val yaw = atan2(dirX, -dirZ)
        var delta = yaw - lastYaw
        // The short way round, so a drag past the seam does not spin the world.
        if (delta > Math.PI) delta -= (2 * Math.PI).toFloat()
        if (delta < -Math.PI) delta += (2 * Math.PI).toFloat()
        lastYaw = yaw
        panels.rotateCarousel(panels.carousel - delta)
    }

    /** One frame of the gesture. Returns false when there is nothing being manipulated. */
    fun drag(
        originX: Float, originY: Float, originZ: Float,
        dirX: Float, dirY: Float, dirZ: Float,
    ): Boolean {
        val target = panel ?: return false
        when (mode) {
            MOVE -> {
                val pointX = originX + dirX * distance + offset[0]
                val pointY = originY + dirY * distance + offset[1]
                val pointZ = originZ + dirZ * distance + offset[2]
                target.place(pointX, pointY, pointZ, target.layoutYaw)
            }
            RESIZE -> {
                val pointX = originX + dirX * distance
                val pointZ = originZ + dirZ * distance
                // Distance from the panel's centre along its own width axis: the corner follows the
                // pointer, and the height comes from the page's aspect.
                val axisX = cos(target.layoutYaw)
                val axisZ = -sin(target.layoutYaw)
                val lateral = (pointX - target.layoutX) * axisX + (pointZ - target.layoutZ) * axisZ
                val wanted = (2f * abs(lateral)).coerceAtLeast(startWidth * 0.25f)
                target.resizeTo(wanted)
            }
            else -> return false
        }
        return true
    }

    /** Ends the gesture and commits the arrangement to the workspace. */
    fun end() {
        val touched = panel
        mode = NONE
        panel = null
        if (touched != null) panels.remember()
    }

    fun cancel() {
        mode = NONE
        panel = null
    }
}
