package com.prism.launcher.body

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.prism.launcher.PrismLogger
import com.prism.launcher.spatial.Vec3
import kotlin.math.sqrt

/**
 * Every sensor this device has, and the headset's own tracking when there is a headset.
 *
 * ## Why all of them
 *
 * A controller strapped to a calf gives one orientation and one position per leg. That is enough to
 * place the shin, and with the knees and hips derived from it, the thigh. It is not enough to know
 * which way is down after the user turns around, or how fast the torso is twisting between frames.
 * So the accelerometer, gravity, gyroscope, magnetometer, linear acceleration, game rotation vector
 * and rotation vector are all registered and fused: the rotation vector and the game rotation vector
 * give a stable attitude, gravity settles the up axis, and the gyroscope supplies the short term rate
 * that keeps a fast leg swing from lagging a frame behind.
 *
 * ## The headset first
 *
 * On the VR build [vrAvailable] is true and [headPose] and [controllerPose] read the OpenXR poses the
 * renderer already located. Those are runtime-fused and far better than anything this class could
 * compute, so they win; the phone sensors remain the fallback and the source of the extra channels.
 */
object BodyHardware {

    private const val TAG = "PrismBodyHardware"

    private val vrClass: Class<*>? by lazy {
        runCatching { Class.forName("com.prism.launcher.vr.VrWorld") }.getOrNull()
    }

    /** True on a build and device where the OpenXR poses can be read. */
    val vrAvailable: Boolean by lazy {
        val type = vrClass ?: return@lazy false
        runCatching { type.getMethod("nativeHeadPose", FloatArray::class.java) }.isSuccess
    }

    /** The headset pose, in the space the panels are placed in. */
    fun headPose(): JointPose? = callPose("nativeHeadPose", null)

    /**
     * The sensors' contribution to a controller solve, in the stage's own frame.
     *
     * EVERY CHANNEL IS TURNED HERE, ONCE. The headset's device frame is its head, so its gravity
     * vector says "up" is wherever the wearer is looking; a solve that used it raw would tip the
     * torso, the hips and the legs whenever they looked down at the controllers. Rotating each
     * channel through the head pose the runtime already located turns gravity into a world vertical,
     * the gyroscope into a world turn rate and the accelerometer into a world acceleration. The
     * rotation vector (which is the one that fuses the magnetometer, see [Sensors]) supplies the
     * heading, and only when the runtime has no pose to supply one itself.
     *
     * Null when this device has no sensors to offer: an object with neutral values would claim a
     * solve had been sensor-fused when nothing was read.
     */
    fun motionOf(sensors: Sensors?, head: JointPose?): BodyMotion? {
        if (sensors == null || sensors.available.isEmpty()) return null
        val rotation = head?.rotation
        val deviceUp = sensors.up
        if (deviceUp.length() < 0.5f) return null
        val up = (rotation?.rotate(deviceUp) ?: deviceUp).normalized()
        val rate = rotation?.rotate(sensors.angularRate) ?: sensors.angularRate
        val acceleration = rotation?.rotate(sensors.linearAcceleration) ?: sensors.linearAcceleration
        return BodyMotion(
            up = if (up.length() > 0.5f) up else Vec3.UP,
            heading = if (head == null) sensors.heading() else null,
            yawRate = rate.y,
            acceleration = acceleration,
        )
    }

    /** A controller's pose. 0 is right and 1 is left, the runtime's own order. */
    fun controllerPose(hand: Int): JointPose? = callPose("nativeControllerPose", hand)

    private fun callPose(method: String, hand: Int?): JointPose? {
        val type = vrClass ?: return null
        val values = FloatArray(7)
        val ok = runCatching {
            if (hand == null) {
                val target = type.getMethod(method, FloatArray::class.java)
                target.invoke(null, values) as Boolean
            } else {
                val target = type.getMethod(method, Integer.TYPE, FloatArray::class.java)
                target.invoke(null, hand, values) as Boolean
            }
        }.getOrElse { false }
        if (!ok) return null
        return JointPose(
            Vec3(values[0], values[1], values[2]),
            Quat(values[3], values[4], values[5], values[6]).normalized(),
            confidence = 1f,
        )
    }

    /**
     * The phone's own attitude and motion channels.
     *
     * Kept as one object per page so a page that is closed leaves no listener behind.
     */
    class Sensors(context: Context) : SensorEventListener {

        private val manager = context.getSystemService(SensorManager::class.java)

        @Volatile
        var attitude: Quat = Quat.IDENTITY
            private set

        @Volatile
        var up: Vec3 = Vec3.UP
            private set

        @Volatile
        var angularRate: Vec3 = Vec3.ZERO
            private set

        @Volatile
        var linearAcceleration: Vec3 = Vec3.ZERO
            private set

        @Volatile
        var magnetic: Vec3 = Vec3.ZERO
            private set

        /** Which sensors the device actually reported, for the page's diagnostics line. */
        val available = ArrayList<String>()

        /**
         * True once the fused rotation vector is registered, which is the one the magnetometer
         * feeds. The game variant leaves the magnetometer out and drifts in yaw.
         */
        private var absoluteAttitude = false

        private var started = false

        /**
         * Which way this device faces, from the rotation vector and the magnetometer.
         *
         * Used when the runtime has no head pose: on a headset the runtime's own fusion is better,
         * and a heading that disagreed with it would fight the solve rather than help it.
         */
        fun heading(): Vec3 {
            val forward = attitude.rotate(Vec3(0f, 0f, -1f))
            val flat = Vec3(forward.x, 0f, forward.z)
            return if (flat.length() < 1e-3f) Vec3(0f, 0f, -1f) else flat.normalized()
        }

        fun start() {
            if (started || manager == null) return
            started = true
            val wanted = listOf(
                Sensor.TYPE_ROTATION_VECTOR,
                Sensor.TYPE_GAME_ROTATION_VECTOR,
                Sensor.TYPE_GYROSCOPE,
                Sensor.TYPE_ACCELEROMETER,
                Sensor.TYPE_GRAVITY,
                Sensor.TYPE_LINEAR_ACCELERATION,
                Sensor.TYPE_MAGNETIC_FIELD,
            )
            for (type in wanted) {
                val sensor = runCatching { manager.getDefaultSensor(type) }.getOrNull() ?: continue
                val registered = runCatching {
                    manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
                }.getOrDefault(false)
                if (registered) available += sensor.name
                if (registered && type == Sensor.TYPE_ROTATION_VECTOR) absoluteAttitude = true
            }
            PrismLogger.logInfo(TAG, "Body sensors: " + available.joinToString(", "))
        }

        fun stop() {
            if (!started) return
            started = false
            runCatching { manager?.unregisterListener(this) }
        }

        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                    // THE FUSED ONE WINS. The game rotation vector leaves the magnetometer out, so it
                    // drifts in yaw; letting whichever event arrived last write this made the body's
                    // facing depend on event timing. It is kept for a device with no fused vector,
                    // which is what [absoluteAttitude] says.
                    if (event.sensor.type == Sensor.TYPE_GAME_ROTATION_VECTOR && absoluteAttitude) return
                    // The rotation vector's fourth element is the missing one of a unit quaternion;
                    // the game variant reports one too on every device Prism runs on.
                    if (event.values.size >= 4 && event.values[3] > 0f) {
                        attitude = Quat(event.values[0], event.values[1], event.values[2], event.values[3]).normalized()
                    } else {
                        val x = event.values[0]
                        val y = event.values[1]
                        val z = event.values[2]
                        val w = sqrt((1f - x * x - y * y - z * z).coerceAtLeast(0f))
                        attitude = Quat(x, y, z, w).normalized()
                    }
                }
                Sensor.TYPE_GRAVITY -> {
                    if (event.values.size >= 3) {
                        val g = Vec3(event.values[0], event.values[1], event.values[2])
                        if (g.length() > 1f) up = g.normalized()
                    }
                }
                Sensor.TYPE_GYROSCOPE -> {
                    if (event.values.size >= 3) {
                        angularRate = Vec3(event.values[0], event.values[1], event.values[2])
                    }
                }
                Sensor.TYPE_LINEAR_ACCELERATION -> {
                    if (event.values.size >= 3) {
                        linearAcceleration = Vec3(event.values[0], event.values[1], event.values[2])
                    }
                }
                Sensor.TYPE_MAGNETIC_FIELD -> {
                    if (event.values.size >= 3) {
                        magnetic = Vec3(event.values[0], event.values[1], event.values[2])
                    }
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
}
