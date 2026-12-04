package com.prism.launcher.body

import com.prism.launcher.spatial.Intrinsics
import com.prism.launcher.spatial.Vec3
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.math.abs

class BodyRigTest {

    private fun controller(height: Float): JointPose =
        JointPose(Vec3(0f, height, 0f), Quat.IDENTITY)

    @Test
    fun controllerSolverPlacesEveryJointInOrder() {
        val head = controller(1.65f)
        val left = JointPose(Vec3(-0.12f, 0.42f, 0f), Quat.IDENTITY)
        val right = JointPose(Vec3(0.12f, 0.42f, 0f), Quat.IDENTITY)
        val frame = BodyRig.fromControllers(head, left, right, StrapMode.CALVES)

        assertEquals(BodyJoint.entries.size, frame.joints.size)
        val headJoint = frame.joints.getValue(BodyJoint.HEAD).position
        val hips = frame.joints.getValue(BodyJoint.HIPS).position
        val knee = frame.joints.getValue(BodyJoint.LEFT_THIGH).position
        val calf = frame.joints.getValue(BodyJoint.LEFT_CALF).position
        val ankle = frame.joints.getValue(BodyJoint.LEFT_ANKLE).position

        assertTrue(headJoint.y > hips.y, "head above hips")
        assertTrue(knee.y < hips.y, "knee below hips")
        assertTrue(ankle.y < calf.y, "ankle below calf")
        assertTrue(calf.y <= knee.y + 1e-3f, "calf below knee")
        assertTrue(abs(
            frame.joints.getValue(BodyJoint.LEFT_ANKLE).position.x -
                frame.joints.getValue(BodyJoint.RIGHT_ANKLE).position.x,
        ) > 0.05f, "left and right ankles are apart")
    }

    @Test
    fun visionSolverPutsTheHeadAboveTheAnkles() {
        val person = PersonTrack(3, BodyBox(0.3f, 0.05f, 0.7f, 0.95f), parts(), 0.7f, 0L)
        val intrinsics = Intrinsics(500f, 500f, 320f, 240f, 640, 480)
        val frame = BodyRig.fromVision(person, intrinsics)

        assertEquals(BodyJoint.entries.size, frame.joints.size)
        val head = frame.joints.getValue(BodyJoint.HEAD).position
        val hips = frame.joints.getValue(BodyJoint.HIPS).position
        val ankle = frame.joints.getValue(BodyJoint.LEFT_ANKLE).position
        assertTrue(head.y > hips.y, "head above hips")
        assertTrue(hips.y > ankle.y, "hips above ankle")
        assertTrue(head.z < 0f, "distance is in front of the camera")
    }

    @Test
    fun framesSurviveTheWireFormat() {
        val frame = BodyRig.fromControllers(
            controller(1.7f),
            JointPose(Vec3(-0.1f, 0.4f, 0.1f), Quat.fromAxisAngle(Vec3.UP, 0.3f)),
            JointPose(Vec3(0.1f, 0.4f, -0.1f), Quat.fromAxisAngle(Vec3.UP, -0.2f)),
            StrapMode.CALVES,
        )
        val decoded = BodyFrame.decode(frame.encode())
        assertNotNull(decoded)
        val original = frame.joints.getValue(BodyJoint.LEFT_ANKLE).position
        val restored = decoded!!.joints.getValue(BodyJoint.LEFT_ANKLE).position
        assertEquals(original.x.toDouble(), restored.x.toDouble(), 1e-3)
        assertEquals(original.y.toDouble(), restored.y.toDouble(), 1e-3)
        assertEquals(original.z.toDouble(), restored.z.toDouble(), 1e-3)
        assertEquals(frame.source, decoded.source)
        assertEquals(frame.personId, decoded.personId)
    }

    @Test
    fun twoBoneIkReachesAnInRangeTarget() {
        val root = Vec3(0f, 1.5f, 0f)
        val target = Vec3(0.25f, 1.1f, 0.1f)
        val middle = BodyRig.twoBone(root, target, 0.3f, 0.28f, Vec3(0f, 0f, -1f))
        assertNotNull(middle)
        val first = (middle!! - root).length()
        val second = (target - middle).length()
        assertEquals(0.3, first.toDouble(), 1e-3)
        assertEquals(0.28, second.toDouble(), 1e-3)
    }

    private fun parts(): Map<BodyPart, BodyBox> {
        val box = BodyBox(0.3f, 0.05f, 0.7f, 0.95f)
        fun part(l: Float, t: Float, r: Float, b: Float) = BodyBox(
            box.left + box.width * l,
            box.top + box.height * t,
            box.left + box.width * r,
            box.top + box.height * b,
        )
        return linkedMapOf(
            BodyPart.BODY to box,
            BodyPart.HEAD to part(0.33f, 0f, 0.67f, 0.13f),
            BodyPart.UPPER_TORSO to part(0.2f, 0.13f, 0.8f, 0.3f),
            BodyPart.LOWER_TORSO to part(0.24f, 0.3f, 0.76f, 0.43f),
            BodyPart.HIPS to part(0.22f, 0.43f, 0.78f, 0.55f),
            BodyPart.LEFT_UPPER_ARM to part(0f, 0.16f, 0.19f, 0.34f),
            BodyPart.LEFT_LOWER_ARM to part(0f, 0.34f, 0.17f, 0.52f),
            BodyPart.LEFT_HAND to part(0f, 0.52f, 0.16f, 0.6f),
            BodyPart.RIGHT_UPPER_ARM to part(0.81f, 0.16f, 1f, 0.34f),
            BodyPart.RIGHT_LOWER_ARM to part(0.83f, 0.34f, 1f, 0.52f),
            BodyPart.RIGHT_HAND to part(0.84f, 0.52f, 1f, 0.6f),
            BodyPart.LEFT_THIGH to part(0.16f, 0.54f, 0.48f, 0.74f),
            BodyPart.LEFT_CALF to part(0.18f, 0.74f, 0.46f, 0.92f),
            BodyPart.LEFT_ANKLE to part(0.18f, 0.92f, 0.46f, 0.99f),
            BodyPart.RIGHT_THIGH to part(0.52f, 0.54f, 0.84f, 0.74f),
            BodyPart.RIGHT_CALF to part(0.54f, 0.74f, 0.82f, 0.92f),
            BodyPart.RIGHT_ANKLE to part(0.54f, 0.92f, 0.82f, 0.99f),
        )
    }
}
