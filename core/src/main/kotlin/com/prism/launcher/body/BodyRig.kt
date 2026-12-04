package com.prism.launcher.body

import com.prism.launcher.spatial.Intrinsics
import com.prism.launcher.spatial.Vec3
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Every part of a body Prism tracks.
 *
 * The order matters: a joint's [parent] is always an entry that comes before it, so a chain can be
 * walked from the hips outward without a second lookup table. That ordering is also the wire order
 * in [BodyFrame.encode], which keeps a frame one predictable string.
 *
 * The set is deliberately the one a full body suit exposes: ankles, calves, thighs, hips, the two
 * torso segments, both arm segments, hands, the neck and the head. A consumer that wants a "spine"
 * or a "foot" finds it already covered by a parent and a child.
 */
enum class BodyJoint(val label: String, val parent: BodyJoint?) {
    HIPS("Hips", null),
    LOWER_TORSO("Lower torso", HIPS),
    UPPER_TORSO("Upper torso", LOWER_TORSO),
    NECK("Neck", UPPER_TORSO),
    HEAD("Head", NECK),
    LEFT_THIGH("Left thigh", HIPS),
    LEFT_CALF("Left calf", LEFT_THIGH),
    LEFT_ANKLE("Left ankle", LEFT_CALF),
    RIGHT_THIGH("Right thigh", HIPS),
    RIGHT_CALF("Right calf", RIGHT_THIGH),
    RIGHT_ANKLE("Right ankle", RIGHT_CALF),
    LEFT_UPPER_ARM("Left upper arm", UPPER_TORSO),
    LEFT_LOWER_ARM("Left lower arm", LEFT_UPPER_ARM),
    LEFT_HAND("Left hand", LEFT_LOWER_ARM),
    RIGHT_UPPER_ARM("Right upper arm", UPPER_TORSO),
    RIGHT_LOWER_ARM("Right lower arm", RIGHT_UPPER_ARM),
    RIGHT_HAND("Right hand", RIGHT_LOWER_ARM);

    val isLeft: Boolean get() = name.startsWith("LEFT_")
    val isRight: Boolean get() = name.startsWith("RIGHT_")

    companion object {
        fun ofOrdinal(value: Int): BodyJoint? = entries.firstOrNull { it.ordinal == value }
    }
}

/** The squares the camera overlay draws, and the regions a tap can focus on. */
enum class BodyPart(val label: String) {
    BODY("Body"),
    HEAD("Head"),
    UPPER_TORSO("Upper torso"),
    LOWER_TORSO("Lower torso"),
    HIPS("Hips"),
    LEFT_UPPER_ARM("Left upper arm"),
    LEFT_LOWER_ARM("Left lower arm"),
    LEFT_HAND("Left hand"),
    RIGHT_UPPER_ARM("Right upper arm"),
    RIGHT_LOWER_ARM("Right lower arm"),
    RIGHT_HAND("Right hand"),
    LEFT_THIGH("Left thigh"),
    LEFT_CALF("Left calf"),
    LEFT_ANKLE("Left ankle"),
    RIGHT_THIGH("Right thigh"),
    RIGHT_CALF("Right calf"),
    RIGHT_ANKLE("Right ankle");

    companion object {
        fun ofOrdinal(value: Int): BodyPart? = entries.firstOrNull { it.ordinal == value }
    }
}

/** A normalised rectangle in the camera image: 0..1 across, 0..1 down. */
data class BodyBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom

    fun scaled(horizontal: Float, vertical: Float): BodyBox {
        val halfW = width * horizontal * 0.5f
        val halfH = height * vertical * 0.5f
        return BodyBox(centerX - halfW, centerY - halfH, centerX + halfW, centerY + halfH)
    }

    fun intersection(other: BodyBox): Float {
        val l = max(left, other.left)
        val t = max(top, other.top)
        val r = min(right, other.right)
        val b = min(bottom, other.bottom)
        return max(0f, r - l) * max(0f, b - t)
    }

    fun iou(other: BodyBox): Float {
        val inter = intersection(other)
        val union = width * height + other.width * other.height - inter
        return if (union <= 1e-6f) 0f else inter / union
    }

    companion object {
        val NONE = BodyBox(0f, 0f, 0f, 0f)
    }
}

/** One person the camera found, with the part squares the overlay draws. */
data class PersonTrack(
    val id: Int,
    val box: BodyBox,
    val parts: Map<BodyPart, BodyBox>,
    val score: Float,
    val seenAt: Long,
)

/** A unit quaternion, w last so it reads like the wire format used by every suit protocol. */
data class Quat(val x: Float, val y: Float, val z: Float, val w: Float) {

    operator fun times(other: Quat): Quat = Quat(
        w * other.x + x * other.w + y * other.z - z * other.y,
        w * other.y - x * other.z + y * other.w + z * other.x,
        w * other.z + x * other.y - y * other.x + z * other.w,
        w * other.w - x * other.x - y * other.y - z * other.z,
    )

    fun normalized(): Quat {
        val length = sqrt(x * x + y * y + z * z + w * w)
        return if (length < 1e-9f) IDENTITY else Quat(x / length, y / length, z / length, w / length)
    }

    /** Rotates [v] by this quaternion. */
    fun rotate(v: Vec3): Vec3 {
        val qx = x
        val qy = y
        val qz = z
        val qw = w
        val tx = 2f * (qy * v.z - qz * v.y)
        val ty = 2f * (qz * v.x - qx * v.z)
        val tz = 2f * (qx * v.y - qy * v.x)
        return Vec3(
            v.x + qw * tx + (qy * tz - qz * ty),
            v.y + qw * ty + (qz * tx - qx * tz),
            v.z + qw * tz + (qx * ty - qy * tx),
        )
    }

    fun yaw(): Float = atan2(2f * (w * y + x * z), 1f - 2f * (y * y + z * z))

    fun slerp(other: Quat, t: Float): Quat {
        var dot = x * other.x + y * other.y + z * other.z + w * other.w
        var target = other
        if (dot < 0f) {
            dot = -dot
            target = Quat(-other.x, -other.y, -other.z, -other.w)
        }
        if (dot > 0.9995f) {
            return Quat(
                x + (target.x - x) * t,
                y + (target.y - y) * t,
                z + (target.z - z) * t,
                w + (target.w - w) * t,
            ).normalized()
        }
        val angle = acos(dot.coerceIn(-1f, 1f))
        val sinAngle = sin(angle)
        if (abs(sinAngle) < 1e-6f) return target
        val a = sin((1f - t) * angle) / sinAngle
        val b = sin(t * angle) / sinAngle
        return Quat(
            x * a + target.x * b,
            y * a + target.y * b,
            z * a + target.z * b,
            w * a + target.w * b,
        ).normalized()
    }

    companion object {
        val IDENTITY = Quat(0f, 0f, 0f, 1f)

        fun fromAxisAngle(axis: Vec3, radians: Float): Quat {
            val unit = axis.normalized()
            val half = radians * 0.5f
            val s = sin(half)
            return Quat(unit.x * s, unit.y * s, unit.z * s, cos(half))
        }

        /** The shortest rotation that takes [from] onto [to]. */
        fun fromTo(from: Vec3, to: Vec3): Quat {
            val a = from.normalized()
            val b = to.normalized()
            val d = (a dot b).coerceIn(-1f, 1f)
            if (d > 0.99999f) return IDENTITY
            if (d < -0.99999f) {
                val axis = if (abs(a.x) < 0.9f) a cross Vec3(1f, 0f, 0f) else a cross Vec3(0f, 1f, 0f)
                return fromAxisAngle(axis, Math.PI.toFloat())
            }
            return fromAxisAngle(a cross b, acos(d))
        }

        /** A rotation whose forward is [forward] and whose up is [up]. */
        fun lookRotation(forward: Vec3, up: Vec3): Quat {
            val f = forward.normalized()
            if (f.length() < 1e-6f) return IDENTITY
            val right = (f cross up).normalized()
            val trueUp = (right cross f).normalized()
            // The basis as columns, converted to a quaternion by the standard trace formula.
            val m00 = right.x
            val m01 = trueUp.x
            val m02 = -f.x
            val m10 = right.y
            val m11 = trueUp.y
            val m12 = -f.y
            val m20 = right.z
            val m21 = trueUp.z
            val m22 = -f.z
            val trace = m00 + m11 + m22
            return if (trace > 0f) {
                val s = sqrt(trace + 1f) * 2f
                Quat((m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s, 0.25f * s).normalized()
            } else if (m00 > m11 && m00 > m22) {
                val s = sqrt(1f + m00 - m11 - m22) * 2f
                Quat(0.25f * s, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s).normalized()
            } else if (m11 > m22) {
                val s = sqrt(1f + m11 - m00 - m22) * 2f
                Quat((m01 + m10) / s, 0.25f * s, (m12 + m21) / s, (m02 - m20) / s).normalized()
            } else {
                val s = sqrt(1f + m22 - m00 - m11) * 2f
                Quat((m02 + m20) / s, (m12 + m21) / s, 0.25f * s, (m10 - m01) / s).normalized()
            }
        }
    }
}

/** One joint: where it is, and how the bone that ends there is turned, in metres and radians. */
data class JointPose(val position: Vec3, val rotation: Quat, val confidence: Float = 1f)

enum class BodySource(val id: String) {
    VISION("vision"),
    /** A pose network's keypoints, which is the camera path whenever the model is installed. */
    POSE("pose"),
    CONTROLLERS("controllers"),
    HANDS("hands"),
    REMOTE("remote");

    companion object {
        fun byId(id: String): BodySource = entries.firstOrNull { it.id == id } ?: VISION
    }
}

/**
 * One sampled skeleton, in the tracking device's own frame: +X right, +Y up, -Z forward.
 *
 * The frame is the device, not the world, because that is what a consumer needs: another app asks
 * "where is the left ankle relative to this phone", and turning that into a room position needs a
 * room frame only the phone has.
 */
data class BodyFrame(
    val stampMs: Long,
    val source: BodySource,
    val personId: Int,
    val joints: Map<BodyJoint, JointPose>,
    val confidence: Float,
) {
    fun joint(part: BodyJoint): JointPose? = joints[part]

    fun hips(): Vec3? = joints[BodyJoint.HIPS]?.position

    /** The frame as one line: `b2|stamp|source|person|confidence|joint,position,rotation;...`. */
    fun encode(): String = buildString(256) {
        append("b2|").append(stampMs).append('|').append(source.id).append('|').append(personId)
        append('|').append(round(confidence))
        for ((joint, pose) in joints.entries.sortedBy { it.key.ordinal }) {
            append('|').append(joint.ordinal)
            append(',').append(fmt(pose.position.x))
            append(',').append(fmt(pose.position.y))
            append(',').append(fmt(pose.position.z))
            append(',').append(fmt(pose.rotation.x))
            append(',').append(fmt(pose.rotation.y))
            append(',').append(fmt(pose.rotation.z))
            append(',').append(fmt(pose.rotation.w))
            append(',').append(fmt(pose.confidence))
        }
    }

    companion object {
        private fun round(value: Float): String = String.format(java.util.Locale.US, "%.3f", value)
        private fun fmt(value: Float): String = String.format(java.util.Locale.US, "%.4f", value)

        fun decode(raw: String?): BodyFrame? {
            if (raw.isNullOrBlank()) return null
            val fields = raw.split('|')
            if (fields.size < 6 || fields[0] != "b2") return null
            val stamp = fields[1].toLongOrNull() ?: return null
            val source = BodySource.byId(fields[2])
            val person = fields[3].toIntOrNull() ?: 0
            val confidence = fields[4].toFloatOrNull() ?: 0f
            val joints = LinkedHashMap<BodyJoint, JointPose>()
            for (index in 5 until fields.size) {
                val entry = fields[index]
                val comma = entry.indexOf(',')
                if (comma <= 0) continue
                val joint = BodyJoint.ofOrdinal(entry.substring(0, comma).toIntOrNull() ?: continue) ?: continue
                val numbers = entry.substring(comma + 1).split(',')
                if (numbers.size < 8) continue
                val values = FloatArray(8)
                var bad = false
                for (slot in 0..7) {
                    val parsed = numbers[slot].toFloatOrNull()
                    if (parsed == null) {
                        bad = true
                        break
                    }
                    values[slot] = parsed
                }
                if (bad) continue
                joints[joint] = JointPose(
                    position = Vec3(values[0], values[1], values[2]),
                    rotation = Quat(values[3], values[4], values[5], values[6]).normalized(),
                    confidence = values[7],
                )
            }
            if (joints.isEmpty()) return null
            return BodyFrame(stamp, source, person, joints, confidence)
        }
    }
}

/** Body measurements, as fractions of a height. The usual anthropometric means. */
data class BodyProportions(
    val height: Float,
    val hipHeight: Float,
    val lowerTorsoHeight: Float,
    val upperTorsoHeight: Float,
    val neckHeight: Float,
    val headHeight: Float,
    val thighLength: Float,
    val calfLength: Float,
    val upperArmLength: Float,
    val lowerArmLength: Float,
    val shoulderWidth: Float,
    val hipWidth: Float,
) {
    companion object {
        fun of(heightMeters: Float = 1.75f): BodyProportions {
            val h = heightMeters.coerceIn(0.9f, 2.4f)
            return BodyProportions(
                height = h,
                hipHeight = h * 0.530f,
                lowerTorsoHeight = h * 0.605f,
                upperTorsoHeight = h * 0.720f,
                neckHeight = h * 0.855f,
                headHeight = h * 0.940f,
                thighLength = h * 0.245f,
                calfLength = h * 0.246f,
                upperArmLength = h * 0.186f,
                lowerArmLength = h * 0.146f,
                shoulderWidth = h * 0.259f,
                hipWidth = h * 0.191f,
            )
        }
    }
}

/** What a controller is strapped to. */
enum class StrapMode { CALVES, HANDS, NONE }

/**
 * What the headset's own sensors add to a controller solve, already in the stage's frame.
 *
 * THE FRAME IS THE POINT. A headset's device frame is its head, so the gravity vector it reports
 * says "up" is wherever the wearer is looking; used as the body's up it would tip the torso, the
 * hips and both legs every time they looked down at their controllers. Every channel here has been
 * turned into the stage's frame through the head pose the runtime already located, which is what
 * makes gravity a world vertical, the gyroscope a world turn rate, and the magnetometer a heading
 * that does not walk away over a minute.
 *
 * [heading] is only meaningful when no runtime head pose exists, so a solve with a head pose leaves
 * it null rather than letting a phone frame compete with the runtime's own fusion.
 */
data class BodyMotion(
    val up: Vec3 = Vec3.UP,
    val heading: Vec3? = null,
    /** Radians a second about [up], from the gyroscope. */
    val yawRate: Float = 0f,
    /** Metres a second squared, in the stage's frame, from the linear acceleration sensor. */
    val acceleration: Vec3 = Vec3.ZERO,
)

/**
 * Turns what the hardware knows into a whole skeleton.
 *
 * Two inputs, one output. A camera gives part boxes and a distance; a headset gives a head pose and,
 * when the controllers are strapped to the upper calves, the two shin directions. Everything a
 * consumer asks for (ankles, calves, thighs, hips, both torso segments, both arm segments, hands,
 * neck, head) is derived from those anchors plus the proportions above, so a part that was never
 * observed still has a sensible position instead of being dropped.
 *
 * The maths is deliberately plain: bone rotations are the rotation that takes +Y onto the bone's
 * own direction, and limb chains are solved with the closed-form two bone IK below. That is what a
 * suit's tracker stream looks like, and it is what the suit protocols expect.
 */
object BodyRig {

    private val FORWARD = Vec3(0f, 0f, -1f)

    /** How far ahead a turn or a step is carried, in seconds: one frame of a headset's 90 Hz. */
    private const val LEAD_SECONDS = 0.016f

    /** A solved skeleton plus the frame it lives in. */
    fun fromVision(
        person: PersonTrack,
        intrinsics: Intrinsics,
        heightMeters: Float = 1.75f,
        stampMs: Long = System.currentTimeMillis(),
    ): BodyFrame {
        val proportions = BodyProportions.of(heightMeters)
        val pixelsTall = (person.box.height * intrinsics.height).coerceAtLeast(1f)
        // A pinhole camera, a person and a known height: distance is one division.
        val distance = (intrinsics.fy * proportions.height / pixelsTall).coerceIn(0.6f, 12f)

        fun centre(part: BodyPart): Vec3? {
            val box = person.parts[part] ?: return null
            val u = box.centerX * intrinsics.width
            val v = box.centerY * intrinsics.height
            return intrinsics.ray(u, v) * distance
        }

        val headCentre = centre(BodyPart.HEAD)
        val upperTorso = centre(BodyPart.UPPER_TORSO)
        val lowerTorso = centre(BodyPart.LOWER_TORSO)
        val hips = centre(BodyPart.HIPS) ?: Vec3(0f, 0f, -distance)

        val up = Vec3.UP
        val head = headCentre ?: hips + up * (proportions.headHeight - proportions.hipHeight)
        val neck = if (upperTorso != null) upperTorso + up * (proportions.neckHeight - proportions.upperTorsoHeight) else head - up * 0.09f
        val upper = if (upperTorso != null) upperTorso else neck - up * 0.13f
        val lower = if (lowerTorso != null) lowerTorso else hips + up * (proportions.lowerTorsoHeight - proportions.hipHeight)

        val joints = LinkedHashMap<BodyJoint, JointPose>()
        joints[BodyJoint.HIPS] = JointPose(hips, Quat.IDENTITY)
        joints[BodyJoint.LOWER_TORSO] = bone(lower, hips)
        joints[BodyJoint.UPPER_TORSO] = bone(upper, lower)
        joints[BodyJoint.NECK] = bone(neck, upper)
        joints[BodyJoint.HEAD] = bone(head, neck)

        val right = Vec3(1f, 0f, 0f)
        for (side in listOf(true, false)) {
            val shoulder = upper + right * ((if (side) -1f else 1f) * proportions.shoulderWidth * 0.5f)
            val upperArm = centre(if (side) BodyPart.LEFT_UPPER_ARM else BodyPart.RIGHT_UPPER_ARM)
            val lowerArm = centre(if (side) BodyPart.LEFT_LOWER_ARM else BodyPart.RIGHT_LOWER_ARM)
            val hand = centre(if (side) BodyPart.LEFT_HAND else BodyPart.RIGHT_HAND)

            val elbow = upperArm ?: (shoulder + (lowerArm?.let { it - shoulder }?.normalized() ?: -up) * proportions.upperArmLength)
            val wrist = lowerArm ?: (elbow + (hand?.let { it - elbow }?.normalized() ?: -up) * proportions.lowerArmLength)
            val handPos = hand ?: (wrist + (wrist - elbow).normalized() * 0.06f)

            val hip = hips + right * ((if (side) -1f else 1f) * proportions.hipWidth * 0.5f)
            val thigh = centre(if (side) BodyPart.LEFT_THIGH else BodyPart.RIGHT_THIGH)
            val knee = thigh ?: (hip - up * proportions.thighLength)
            val calf = centre(if (side) BodyPart.LEFT_CALF else BodyPart.RIGHT_CALF)
            val ankle = calf ?: centre(if (side) BodyPart.LEFT_ANKLE else BodyPart.RIGHT_ANKLE)
                ?: (knee - up * proportions.calfLength)

            if (side) {
                joints[BodyJoint.LEFT_UPPER_ARM] = bone(elbow, shoulder)
                joints[BodyJoint.LEFT_LOWER_ARM] = bone(wrist, elbow)
                joints[BodyJoint.LEFT_HAND] = bone(handPos, wrist)
                val calfCentre = (knee + ankle) * 0.5f
                joints[BodyJoint.LEFT_THIGH] = bone(knee, hip)
                joints[BodyJoint.LEFT_CALF] = bone(calfCentre, knee)
                joints[BodyJoint.LEFT_ANKLE] = jointAt(ankle, calfCentre)
            } else {
                joints[BodyJoint.RIGHT_UPPER_ARM] = bone(elbow, shoulder)
                joints[BodyJoint.RIGHT_LOWER_ARM] = bone(wrist, elbow)
                joints[BodyJoint.RIGHT_HAND] = bone(handPos, wrist)
                val calfCentre = (knee + ankle) * 0.5f
                joints[BodyJoint.RIGHT_THIGH] = bone(knee, hip)
                joints[BodyJoint.RIGHT_CALF] = bone(calfCentre, knee)
                joints[BodyJoint.RIGHT_ANKLE] = jointAt(ankle, calfCentre)
            }
        }

        return BodyFrame(stampMs, BodySource.VISION, person.id, joints, person.score.coerceIn(0f, 1f))
    }

    /**
     * The neural solver: seventeen keypoints in normalized image coordinates into the same skeleton
     * the camera and controller solvers produce.
     *
     * The keypoints are the network's own idea of where the joints are, so unlike [fromVision] this
     * does not infer a knee from the middle of a thigh box: the knee is a measured point. Missing
     * joints fall back to the proportional chain below them, so a body cut off at the hips still
     * gets legs in the right place rather than a frame with holes in it.
     *
     * The distance comes from the nose-to-ankle span, which is the same division [fromVision] makes
     * from a person's pixel height: two joints a known fraction of a height apart, a focal length
     * and their pixel separation. A view that shows only the upper body gets a standing distance
     * estimate rather than a body at the camera's origin.
     */
    fun fromPose(
        points: FloatArray,
        intrinsics: Intrinsics,
        heightMeters: Float = 1.75f,
        personId: Int = 0,
        stampMs: Long = System.currentTimeMillis(),
    ): BodyFrame {
        val proportions = BodyProportions.of(heightMeters)
        fun seen(i: Int): Boolean =
            i * 3 + 2 < points.size && points[i * 3 + 2] >= BodyPoseNet.VISIBLE_SCORE
        fun x(i: Int): Float = points[i * 3]
        fun y(i: Int): Float = points[i * 3 + 1]

        val tops = listOf(BodyPoseNet.NOSE, BodyPoseNet.LEFT_EYE, BodyPoseNet.RIGHT_EYE)
            .filter { seen(it) }.map { y(it) }
        val bottoms = listOf(BodyPoseNet.LEFT_ANKLE, BodyPoseNet.RIGHT_ANKLE)
            .filter { seen(it) }.map { y(it) }
        val top = tops.minOrNull()
        val bottom = bottoms.maxOrNull()
        val spanPixels = if (top != null && bottom != null) (bottom - top) * intrinsics.height else 0f
        val spanMetres = proportions.headHeight - heightMeters * 0.04f
        val distance = if (spanPixels > 1f) {
            (intrinsics.fy * spanMetres / spanPixels).coerceIn(0.6f, 12f)
        } else {
            2.5f
        }

        fun at(i: Int): Vec3? =
            if (!seen(i)) null else intrinsics.ray(x(i) * intrinsics.width, y(i) * intrinsics.height) * distance

        fun average(all: List<Vec3?>): Vec3? {
            val found = all.filterNotNull()
            if (found.isEmpty()) return null
            var sum = Vec3.ZERO
            for (point in found) sum += point
            return sum * (1f / found.size)
        }
        fun midpoint(a: Vec3?, b: Vec3?): Vec3? = when {
            a != null && b != null -> (a + b) * 0.5f
            a != null -> a
            b != null -> b
            else -> null
        }

        val up = Vec3.UP
        val leftShoulder = at(BodyPoseNet.LEFT_SHOULDER)
        val rightShoulder = at(BodyPoseNet.RIGHT_SHOULDER)
        val leftHip = at(BodyPoseNet.LEFT_HIP)
        val rightHip = at(BodyPoseNet.RIGHT_HIP)
        // The body's own right, from the shoulders or, failing those, the hips.
        val rightAxis = listOfNotNull(
            leftShoulder?.let { left -> rightShoulder?.minus(left) },
            leftHip?.let { left -> rightHip?.minus(left) },
        ).firstOrNull { it.length() > 1e-3f }?.normalized() ?: Vec3(1f, 0f, 0f)
        val forward = (up cross rightAxis).normalized().takeIf { it.length() > 0.01f } ?: FORWARD

        val eyeMid = average(listOf(at(BodyPoseNet.LEFT_EYE), at(BodyPoseNet.RIGHT_EYE)))
        val earMid = average(listOf(at(BodyPoseNet.LEFT_EAR), at(BodyPoseNet.RIGHT_EAR)))
        val headCentre = average(listOf(at(BodyPoseNet.NOSE), eyeMid, earMid))
            ?: midpoint(leftShoulder, rightShoulder)?.plus(up * (proportions.headHeight - proportions.upperTorsoHeight))
            ?: Vec3(0f, proportions.headHeight, 0f)
        val hips = midpoint(leftHip, rightHip)
            ?: midpoint(leftShoulder, rightShoulder)?.minus(up * (proportions.upperTorsoHeight - proportions.hipHeight))
            ?: Vec3(0f, proportions.hipHeight, 0f)
        val shoulders = midpoint(leftShoulder, rightShoulder)
            ?: (hips + up * (proportions.upperTorsoHeight - proportions.hipHeight))
        val lowerTorso = hips + (shoulders - hips) * 0.45f
        val upperTorso = hips + (shoulders - hips) * 0.88f
        val neck = shoulders + (headCentre - shoulders) * 0.35f

        val joints = LinkedHashMap<BodyJoint, JointPose>()
        joints[BodyJoint.HIPS] = JointPose(hips, yawRotation(forward))
        joints[BodyJoint.LOWER_TORSO] = bone(lowerTorso, hips)
        joints[BodyJoint.UPPER_TORSO] = bone(upperTorso, lowerTorso)
        joints[BodyJoint.NECK] = bone(neck, upperTorso)
        joints[BodyJoint.HEAD] = bone(headCentre, neck)

        for (left in listOf(true, false)) {
            val shoulder = at(if (left) BodyPoseNet.LEFT_SHOULDER else BodyPoseNet.RIGHT_SHOULDER)
                ?: (shoulders + rightAxis * ((if (left) -1f else 1f) * proportions.shoulderWidth * 0.5f))
            val elbowPoint = at(if (left) BodyPoseNet.LEFT_ELBOW else BodyPoseNet.RIGHT_ELBOW)
            val wristPoint = at(if (left) BodyPoseNet.LEFT_WRIST else BodyPoseNet.RIGHT_WRIST)
            // Arms hang when the network could not see them, with the slight forward lean a standing
            // body has, rather than being dropped or left pointing at the last place they were.
            val hang = (-up + forward * 0.12f).normalized()
            val elbow = elbowPoint ?: (shoulder + hang * proportions.upperArmLength)
            val wrist = wristPoint ?: (elbow + (hang + forward * 0.05f).normalized() * proportions.lowerArmLength)
            val forearm = (wrist - elbow).normalized().takeIf { it.length() > 0.5f } ?: hang
            val hand = wrist + forearm * 0.07f
            if (left) {
                joints[BodyJoint.LEFT_UPPER_ARM] = bone(elbow, shoulder)
                joints[BodyJoint.LEFT_LOWER_ARM] = bone(wrist, elbow)
                joints[BodyJoint.LEFT_HAND] = bone(hand, wrist)
            } else {
                joints[BodyJoint.RIGHT_UPPER_ARM] = bone(elbow, shoulder)
                joints[BodyJoint.RIGHT_LOWER_ARM] = bone(wrist, elbow)
                joints[BodyJoint.RIGHT_HAND] = bone(hand, wrist)
            }

            val hip = at(if (left) BodyPoseNet.LEFT_HIP else BodyPoseNet.RIGHT_HIP)
                ?: (hips + rightAxis * ((if (left) -1f else 1f) * proportions.hipWidth * 0.5f))
            val knee = at(if (left) BodyPoseNet.LEFT_KNEE else BodyPoseNet.RIGHT_KNEE)
                ?: (hip - up * proportions.thighLength)
            val ankle = at(if (left) BodyPoseNet.LEFT_ANKLE else BodyPoseNet.RIGHT_ANKLE)
                ?: (knee - up * proportions.calfLength)
            val calfCentre = (knee + ankle) * 0.5f
            if (left) {
                joints[BodyJoint.LEFT_THIGH] = bone(knee, hip)
                joints[BodyJoint.LEFT_CALF] = bone(calfCentre, knee)
                joints[BodyJoint.LEFT_ANKLE] = jointAt(ankle, calfCentre)
            } else {
                joints[BodyJoint.RIGHT_THIGH] = bone(knee, hip)
                joints[BodyJoint.RIGHT_CALF] = bone(calfCentre, knee)
                joints[BodyJoint.RIGHT_ANKLE] = jointAt(ankle, calfCentre)
            }
        }

        var sum = 0f
        var count = 0
        for (i in 0 until 17) {
            if (i * 3 + 2 < points.size) {
                sum += points[i * 3 + 2].coerceIn(0f, 1f)
                count++
            }
        }
        val confidence = if (count == 0) 0.5f else (sum / count).coerceIn(0f, 1f)
        return BodyFrame(stampMs, BodySource.POSE, personId, joints, confidence)
    }

    /**
     * The controller and headset solver.
     *
     * [leftCalf] and [rightCalf] are controllers strapped to the upper calves: their position is on
     * the shin and their own up axis runs along it. From those two anchors each knee and ankle is
     * placed, the thighs are IK'ed back to the hips, and the hips come from the head and the
     * proportional hip height. With [StrapMode.HANDS] the same controllers instead place the hands,
     * and the arms are IK'ed from the shoulders.
     */
    fun fromControllers(
        head: JointPose?,
        left: JointPose?,
        right: JointPose?,
        mode: StrapMode,
        heightMeters: Float = 1.75f,
        hipsHint: Vec3? = null,
        stampMs: Long = System.currentTimeMillis(),
        motion: BodyMotion? = null,
    ): BodyFrame {
        val proportions = BodyProportions.of(heightMeters)
        // THE UP AXIS IS THE WORLD'S, NOT THE HEAD'S. Deriving it from the head pose meant looking
        // down at the controllers tipped the torso, the hips and both legs with the headset. When
        // the sensors are there they settle the vertical through gravity, so the body keeps standing
        // while the head turns and pitches.
        val headUp = motion?.up ?: head?.rotation?.rotate(Vec3.UP) ?: Vec3.UP
        val up = if (headUp.y < -0.3f) -headUp else headUp
        val facing = head?.rotation?.rotate(FORWARD) ?: motion?.heading ?: FORWARD
        // The gyroscope's rate carries the facing one frame ahead. Sixteen milliseconds of a two
        // radian a second turn is the difference between arms that follow the body and arms that
        // trail it.
        val forward = if (motion != null && abs(motion.yawRate) > 0.01f) {
            Quat.fromAxisAngle(up, motion.yawRate * LEAD_SECONDS).rotate(facing)
        } else {
            facing
        }
        val rightAxis = (forward cross up).normalized().takeIf { it.length() > 0.01f } ?: Vec3(1f, 0f, 0f)
        val headPos = head?.position
            ?: hipsHint?.plus(up * (proportions.headHeight - proportions.hipHeight))
            ?: Vec3(0f, proportions.headHeight, 0f)

        // The body's own displacement over the same lead, from the linear acceleration sensor: the
        // hips are where they are about to be, not where the last frame left them, which is what
        // keeps a crouch from dragging the torso behind the legs.
        val pathLead = motion?.let {
            up * (0.5f * (it.acceleration dot up) * LEAD_SECONDS * LEAD_SECONDS)
        } ?: Vec3.ZERO
        val hips = (hipsHint ?: (headPos - up * (proportions.headHeight - proportions.hipHeight))) + pathLead
        val lowerTorso = hips + up * (proportions.lowerTorsoHeight - proportions.hipHeight)
        val upperTorso = hips + up * (proportions.upperTorsoHeight - proportions.hipHeight)
        val neck = hips + up * (proportions.neckHeight - proportions.hipHeight)
        val headCentre = hips + up * (proportions.headHeight - proportions.hipHeight)

        val joints = LinkedHashMap<BodyJoint, JointPose>()
        joints[BodyJoint.HIPS] = JointPose(hips, yawRotation(forward))
        joints[BodyJoint.LOWER_TORSO] = bone(lowerTorso, hips)
        joints[BodyJoint.UPPER_TORSO] = bone(upperTorso, lowerTorso)
        joints[BodyJoint.NECK] = bone(neck, upperTorso)
        joints[BodyJoint.HEAD] = JointPose(headCentre, head?.rotation ?: yawRotation(forward), head?.confidence ?: 0.8f)

        val controllers: List<Pair<JointPose?, Boolean>> = listOf(left to true, right to false)
        for (pair in controllers) {
            val controller: JointPose? = pair.first
            val isLeft = pair.second
            val shoulder = upperTorso + rightAxis * ((if (isLeft) -1f else 1f) * proportions.shoulderWidth * 0.5f)
            val upperJoint = if (isLeft) BodyJoint.LEFT_UPPER_ARM else BodyJoint.RIGHT_UPPER_ARM
            val lowerJoint = if (isLeft) BodyJoint.LEFT_LOWER_ARM else BodyJoint.RIGHT_LOWER_ARM
            val handJoint = if (isLeft) BodyJoint.LEFT_HAND else BodyJoint.RIGHT_HAND

            if (mode == StrapMode.HANDS && controller != null) {
                val hand = controller.position
                val elbow = twoBone(shoulder, hand, proportions.upperArmLength, proportions.lowerArmLength, -forward)
                    ?: (shoulder + (hand - shoulder) * 0.5f)
                joints[upperJoint] = bone(elbow, shoulder)
                joints[lowerJoint] = bone(hand, elbow)
                joints[handJoint] = JointPose(hand, controller.rotation, controller.confidence)
            } else {
                // Arms hang, with the slight forward lean a standing body has.
                val hang = (-up + forward * 0.12f).normalized()
                val elbow = shoulder + hang * proportions.upperArmLength
                val wrist = elbow + (hang + forward * 0.05f).normalized() * proportions.lowerArmLength
                val hand = wrist + (hang + forward * 0.08f).normalized() * 0.07f
                joints[upperJoint] = bone(elbow, shoulder)
                joints[lowerJoint] = bone(wrist, elbow)
                joints[handJoint] = bone(hand, wrist)
            }
        }

        for (pair in controllers) {
            val controller: JointPose? = pair.first
            val isLeft = pair.second
            val hip = hips + rightAxis * ((if (isLeft) -1f else 1f) * proportions.hipWidth * 0.5f)
            val thighJoint = if (isLeft) BodyJoint.LEFT_THIGH else BodyJoint.RIGHT_THIGH
            val calfJoint = if (isLeft) BodyJoint.LEFT_CALF else BodyJoint.RIGHT_CALF
            val ankleJoint = if (isLeft) BodyJoint.LEFT_ANKLE else BodyJoint.RIGHT_ANKLE

            if (mode == StrapMode.CALVES && controller != null) {
                var shinUp = controller.rotation.rotate(Vec3.UP)
                if (shinUp.y < 0f) shinUp = -shinUp
                // The controller sits on the upper calf, closer to the knee than the ankle.
                val knee = controller.position + shinUp * (proportions.calfLength * 0.45f)
                val ankle = controller.position - shinUp * (proportions.calfLength * 0.55f)
                val calfCentre = (knee + ankle) * 0.5f
                joints[thighJoint] = bone(knee, hip)
                joints[calfJoint] = bone(calfCentre, knee)
                joints[ankleJoint] = jointAt(ankle, calfCentre)
            } else {
                val knee = hip - up * proportions.thighLength + forward * 0.01f
                val ankle = knee - up * proportions.calfLength
                val calfCentre = (knee + ankle) * 0.5f
                joints[thighJoint] = bone(knee, hip)
                joints[calfJoint] = bone(calfCentre, knee)
                joints[ankleJoint] = jointAt(ankle, calfCentre)
            }
        }

        val confidence = head?.confidence ?: 0.5f
        return BodyFrame(stampMs, if (mode == StrapMode.HANDS) BodySource.HANDS else BodySource.CONTROLLERS, 0, joints, confidence)
    }

    /**
     * Re-roots a frame solved in camera space into the phone's own frame.
     *
     * The vision solver works with the camera at the origin looking down -Z, which is already the
     * device frame when the camera looks along the device's own back. A front camera looks the other
     * way, so its frame is turned half a circle about up.
     */
    fun fromFrontCamera(frame: BodyFrame): BodyFrame {
        val turn = Quat.fromAxisAngle(Vec3.UP, Math.PI.toFloat())
        return frame.copy(
            joints = frame.joints.mapValues { (_, pose) ->
                JointPose(turn.rotate(pose.position), (turn * pose.rotation).normalized(), pose.confidence)
            },
        )
    }

    /** A frame with the joint map in enum order, for consumers that prefer a list. */
    fun ordered(frame: BodyFrame): List<Pair<BodyJoint, JointPose>> =
        BodyJoint.entries.mapNotNull { joint -> frame.joints[joint]?.let { joint to it } }

    /**
     * Closed-form two bone IK. Returns the middle joint, or null when the target is out of reach or
     * the geometry degenerate, in which case the caller falls back to a straight chain.
     */
    fun twoBone(root: Vec3, target: Vec3, first: Float, second: Float, pole: Vec3): Vec3? {
        val delta = target - root
        val distance = delta.length()
        if (distance < 1e-4f || distance >= first + second || distance <= abs(first - second)) return null
        val direction = delta * (1f / distance)
        val along = (first * first - second * second + distance * distance) / (2f * distance)
        val heightSq = first * first - along * along
        if (heightSq <= 0f) return null
        val perpendicular = (pole - direction * (pole dot direction))
        val bend = if (perpendicular.length() < 1e-4f) Vec3.UP else perpendicular.normalized()
        return root + direction * along + bend * sqrt(heightSq)
    }

    /** Smooths a new frame toward [previous] so a camera's frame to frame jitter does not show. */
    fun smooth(previous: BodyFrame?, next: BodyFrame, amount: Float = 0.35f): BodyFrame {
        if (previous == null) return next
        val t = amount.coerceIn(0f, 1f)
        val joints = next.joints.mapValues { (joint, pose) ->
            val old = previous.joints[joint] ?: return@mapValues pose
            JointPose(
                position = old.position + (pose.position - old.position) * t,
                rotation = old.rotation.slerp(pose.rotation, t).normalized(),
                confidence = pose.confidence,
            )
        }
        return next.copy(joints = joints, confidence = (previous.confidence * (1f - t) + next.confidence * t))
    }

    private fun bone(position: Vec3, from: Vec3): JointPose {
        val direction = position - from
        val rotation = if (direction.length() < 1e-4f) Quat.IDENTITY else Quat.fromTo(Vec3.UP, direction)
        return JointPose(position, rotation)
    }

    private fun jointAt(position: Vec3, from: Vec3): JointPose {
        val direction = position - from
        val rotation = if (direction.length() < 1e-4f) Quat.IDENTITY else Quat.fromTo(Vec3.UP, direction)
        return JointPose(position, rotation)
    }

    private fun yawRotation(forward: Vec3): Quat {
        val flat = Vec3(forward.x, 0f, forward.z)
        if (flat.length() < 1e-4f) return Quat.IDENTITY
        return Quat.fromAxisAngle(Vec3.UP, atan2(flat.x, -flat.z))
    }
}
