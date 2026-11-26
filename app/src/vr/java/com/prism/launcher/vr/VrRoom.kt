package com.prism.launcher.vr

import com.prism.launcher.PrismLogger
import com.prism.launcher.PrismSettings
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max

/**
 * VR_IMPLEMENTATION.md, Phase 8 — the real room.
 *
 * A headset's room understanding hands back *planes*: a table top, a wall, the floor. They are
 * runtime spatial entities with a 2D bound, so one API gives the plane's size, its place and — once
 * anchored — the thing that survives a re-centre and a restart. This object is the Kotlin side of
 * that: which plane is the desk, which is the wall, and the anchor that keeps the workspace on them.
 *
 * ## Why an anchor rather than a saved position
 *
 * Phase 6's workspace is placed in the stage's own space, so it survives a restart but moves when the
 * guardian is re-centred. A spatial anchor is the runtime's answer to exactly that: it is a pose the
 * runtime keeps stable against the real room, so the panels can be placed in *its* frame and come
 * back over the same table tomorrow. [tick] is what notices that the runtime has accepted and saved
 * the anchor and writes its UUID into the profile.
 *
 * ## What is optional
 *
 * Everything. A runtime without scene understanding reports `nativeSceneAvailable() == false`, no
 * plane is ever offered, and the workspace stays exactly Phase 6's. Nothing here can fail a session.
 */
object VrRoom {

    private const val TAG = "VrRoom"

    /** How many planes are read in one pass; the panel lists at most this many. */
    const val MAX_PLANES = 32

    enum class Kind { SURFACE, WALL }

    /** One plane, as the runtime described it: a place, a size, and which way it faces. */
    data class Plane(
        val centreX: Float,
        val centreY: Float,
        val centreZ: Float,
        val qx: Float,
        val qy: Float,
        val qz: Float,
        val qw: Float,
        val halfWidth: Float,
        val halfDepth: Float,
        val kind: Kind,
    ) {
        val widthM: Float get() = halfWidth * 2f
        val depthM: Float get() = halfDepth * 2f
        val areaM2: Float get() = widthM * depthM

        /** How far the plane's centre is from the user, horizontally. */
        val distanceM: Float get() = hypot(centreX, centreZ)

        /** The plane's local +Y in the stage: a surface's up, or a wall's facing direction. */
        val normalX: Float get() = 2f * (qx * qy - qw * qz)
        val normalY: Float get() = 1f - 2f * (qx * qx + qz * qz)
        val normalZ: Float get() = 2f * (qy * qz + qw * qx)

        val label: String
            get() = when (kind) {
                Kind.SURFACE -> "surface"
                Kind.WALL -> "wall"
            }

        /** "1.4 × 0.7 m, 1.2 m away" — what the setup panel puts on the button. */
        fun describe(): String =
            "%.1f × %.1f m, %.1f m away".format(widthM, depthM, distanceM)
    }

    /** True when this runtime can see the room at all. */
    fun available(): Boolean = runCatching { VrWorld.nativeSceneAvailable() }.getOrDefault(false)

    /** Asks for the room's planes. The answer arrives asynchronously; poll [planes] for it. */
    fun query(): Boolean = runCatching { VrWorld.nativeSceneQuery() }.getOrDefault(false)

    /** Every plane the last query found. */
    fun planes(): List<Plane> {
        val out = FloatArray(MAX_PLANES * 10)
        val count = runCatching { VrWorld.nativeScenePlanes(out) }.getOrDefault(0)
        if (count <= 0) return emptyList()
        return (0 until count).map { index ->
            val at = index * 10
            Plane(
                centreX = out[at],
                centreY = out[at + 1],
                centreZ = out[at + 2],
                qx = out[at + 3],
                qy = out[at + 4],
                qz = out[at + 5],
                qw = out[at + 6],
                halfWidth = out[at + 7],
                halfDepth = out[at + 8],
                kind = if (out[at + 9] > 0.5f) Kind.WALL else Kind.SURFACE,
            )
        }
    }

    /**
     * The plane most likely to be the user's desk.
     *
     * Flat, in front of them, between knee and chest height (so the floor is excluded by the floor
     * being below 0.3 m and a shelf above 1.2 m), and large enough to be furniture rather than a
     * coaster. The nearest wins, because a person sets up at the table they are sitting at.
     */
    fun bestDesk(): Plane? = planes()
        .filter { it.kind == Kind.SURFACE && it.centreY in 0.3f..1.2f && it.areaM2 >= 0.15f }
        .minByOrNull { it.distanceM }

    /** The biggest wall in front of the user, for a pinboard or a third panel. */
    fun bestWall(): Plane? = planes()
        .filter { it.kind == Kind.WALL && it.centreY > 0.3f }
        .maxByOrNull { it.areaM2 }

    /**
     * Anchors the workspace to [plane] and turns the panel arc into a desk's arrangement.
     *
     * The yaw is chosen so the panels sit between the plane and the user: for a surface, the
     * direction from the plane's centre back to where they stand; for a wall, the side of the wall
     * that faces them. That is the whole of "this is my desk" — the placement maths is Phase 6's,
     * with the room's frame as its origin instead of the stage's.
     */
    fun anchorTo(plane: Plane): Boolean {
        val distance = max(plane.distanceM, 0.01f)
        val towardUserX = -plane.centreX / distance
        val towardUserZ = -plane.centreZ / distance
        val yaw = when (plane.kind) {
            Kind.SURFACE -> atan2(plane.centreX, plane.centreZ)
            Kind.WALL -> {
                // A wall's normal may point into the room or out of it, so take the side that faces
                // the user rather than trusting the winding.
                val side = plane.normalX * towardUserX + plane.normalZ * towardUserZ
                val sign = if (side < 0f) -1f else 1f
                atan2(-plane.normalX * sign, -plane.normalZ * sign)
            }
        }
        // The saved UUID belonged to the anchor that is being replaced, so it must not survive a
        // failure to create the new one: the tick writes the new UUID once the runtime has saved it.
        PrismSettings.setVrRoomAnchor("")
        val anchored = runCatching {
            VrWorld.nativeRoomAnchorCreate(plane.centreX, plane.centreY, plane.centreZ, yaw)
        }.getOrDefault(false)
        if (anchored) {
            PrismSettings.setVrRoomSetupDone(true)
            PrismLogger.logInfo(
                TAG,
                "anchored to a ${plane.label} at %.2f, %.2f, %.2f (yaw %.2f)".format(
                    plane.centreX, plane.centreY, plane.centreZ, yaw,
                ),
            )
        } else {
            PrismLogger.logWarning(TAG, "the runtime would not anchor this ${plane.label}")
        }
        return anchored
    }

    /** Forgets the room: the arrangement goes back to the stage's own space. */
    fun forget() {
        runCatching { VrWorld.nativeRoomAnchorForget() }
        PrismSettings.setVrRoomAnchor("")
        PrismLogger.logInfo(TAG, "the room was forgotten")
    }

    private var restoreDone = false
    private var restoreAttempts = 0

    /**
     * Asks for the saved anchor once the session is up.
     *
     * A profile with an anchor is restored as soon as the runtime will answer, which is a frame or
     * two after the activity starts -- and never at all on a first run. This is called once a second
     * from the stage's own tick so the stage does not have to guess when "the session is ready".
     */
    fun restoreIfNeeded() {
        if (restoreDone || restoreAttempts >= 15) return
        if (PrismSettings.getVrRoomAnchor().isBlank()) {
            restoreDone = true
            return
        }
        restoreAttempts++
        if (restore()) restoreDone = true
    }

    /** Asks the runtime for the saved anchor, if the profile has one. */
    fun restore(): Boolean {
        val uuid = PrismSettings.getVrRoomAnchor()
        if (uuid.isBlank() || !available()) return false
        val asked = runCatching { VrWorld.nativeRoomAnchorRestore(uuid) }.getOrDefault(false)
        if (asked) PrismLogger.logInfo(TAG, "looking for the saved anchor")
        else PrismLogger.logWarning(TAG, "the saved anchor could not be asked for")
        return asked
    }

    /** The anchor's place in the stage, or null when nothing is anchored right now. */
    fun pose(): FloatArray? {
        val out = FloatArray(4)
        val valid = runCatching { VrWorld.nativeRoomAnchorPose(out) }.getOrDefault(false)
        return if (valid) out else null
    }

    /**
     * Once a second from the stage: writes down an anchor the runtime has persisted.
     *
     * This is the join between "the runtime accepted the anchor" and "the profile remembers it". It is
     * a poll rather than a callback because the anchor is created on the render thread's session and
     * the UUID only exists once the runtime has answered — and a poll cannot miss an event that
     * arrived before the panel that asked for it.
     */
    fun tick() {
        if (!available()) return
        val uuid = runCatching { VrWorld.nativeRoomAnchorUuid() }.getOrNull() ?: return
        if (uuid.isBlank() || uuid == PrismSettings.getVrRoomAnchor()) return
        PrismSettings.setVrRoomAnchor(uuid)
        PrismSettings.setVrRoomSetupDone(true)
        PrismLogger.logInfo(TAG, "the room's anchor is saved ($uuid)")
    }
}
