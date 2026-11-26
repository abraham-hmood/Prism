package com.prism.launcher.aether

/**
 * Where the avatar's body is, as Aether's motor system last left it (Phase 9): the brain publishes a pose each time it
 * acts ([AetherConnectome.act]); the avatar's renderer reads the latest and moves the scanned body to it, blending the
 * jumps between acts into motion. Like [AetherTelemetry], a process-wide bus: the brain and the view need not know
 * each other.
 */
object AetherPoseBus {
    /**
     * [angles]: each skeleton joint ([AetherMotor.DOFS]) in degrees; [gaze] where she looks, head-centred, and [eyes]
     * the eyes in the orbit (yaw, pitch; degrees, +yaw to her right, +pitch up); [face] the action units
     * ([AetherMotor.AUS]) of the left side, then the right (0..1).
     */
    class Pose(val angles: FloatArray, val gaze: FloatArray, val eyes: FloatArray, val face: FloatArray)

    @Volatile var latest: Pose? = null; private set
    @Volatile var sequence: Long = 0L; private set

    /**
     * Told of every pose published here. Android runs the brain in its own process (`:aether`) and the
     * avatar in the app's, and an `object` is one per process: the service sets this to relay each
     * pose across, and the app publishes what arrives into its own copy of the bus.
     */
    @Volatile var onPublish: ((Pose) -> Unit)? = null

    fun publish(pose: Pose) {
        latest = pose
        sequence++
        onPublish?.invoke(pose)
    }

    fun clear() {
        latest = null
        sequence++
    }

    /**
     * Phase 12: what her body shows -- breaths a minute and their depth, slump (0 upright .. 1 slumped), flush
     * (0..1) and arousal (0..1; it widens her pupils) -- as her brain's body last felt it ([AetherConnectome.avatarState]). The renderer breathes, sits and
     * colours her by it; without one it keeps its own idle.
     */
    class Body(val breathRate: Float, val breathDepth: Float, val slump: Float, val flush: Float, val arousal: Float = 0f)

    @Volatile var body: Body? = null; private set

    /** Told of every body state published here (relayed to the app's process, as poses are). */
    @Volatile var onBody: ((Body) -> Unit)? = null

    fun publishBody(state: Body) {
        body = state
        onBody?.invoke(state)
    }

    /**
     * Phase 18: the descending locomotor command her brain last sent down the spinal cord ([AetherLocomotion]) --
     * [drive] the MLR's drive (0 still .. 1 a brisk walk) and [turn] the reticulospinal asymmetry (-1 .. 1, + turns her
     * heading anticlockwise seen from above) -- and whether she has somewhere to go. The spinal cord
     * ([AetherSpinalCord], run by the avatar at frame rate) makes the steps.
     */
    class Locomotion(val drive: Float, val turn: Float, val going: Boolean)

    @Volatile var locomotion: Locomotion? = null; private set

    /** Told of every locomotor command (relayed to the app's process, as poses are). */
    @Volatile var onLocomotion: ((Locomotion) -> Unit)? = null

    fun publishLocomotion(command: Locomotion) {
        locomotion = command
        onLocomotion?.invoke(command)
    }
}
