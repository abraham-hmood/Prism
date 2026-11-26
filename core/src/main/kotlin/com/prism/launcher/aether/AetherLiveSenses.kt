package com.prism.launcher.aether

import kotlin.math.ceil

/**
 * Aether's senses on the world as it is now: what a camera sees and a microphone hears, streamed in
 * by the host, rather than a dataset's pictures and captions.
 *
 * One [perceive] is one short pass of experience. The frames arrive at her retina (Phase 8's
 * retina, LGN, V1-IT and the dorsal stream) and the sound at her ears (the cochleae, the brainstem
 * and A1, through [SensoryTokenizer.processAudio]); after the pass her colliculus picks where to
 * look and her motor system acts (Phase 9), so her eyes and head follow what drew them and her face
 * answers what she felt -- and the avatar moves with them through [AetherPoseBus].
 *
 * WATCHING DOES NOT TEACH. Plasticity is off for these passes and restored afterwards: live input
 * is whatever happens to be in front of the phone, and letting it rewrite a connectome someone
 * trained would be a change nobody asked for. Learning stays what training does.
 *
 * Not thread-safe, and neither is the brain: the host runs one pass at a time, and only while no
 * training or chat turn is using the same brain.
 */
class AetherLiveSenses(private val brain: AetherConnectome) {

    private val tokenizer = SensoryTokenizer(brain.visualInputDim, brain.auditoryInputDim)

    /** Where the colliculus sent her eyes (row, col in the 128-pixel frame; null: she held fixation), and the pose reached. */
    class Percept(val lookedAt: Pair<Float, Float>?, val pose: Map<String, Any>?, val steps: Int)

    /**
     * One pass over [frames] (each [FRAME_BYTES] bytes: a 128 x 128 picture's red plane, then green,
     * then blue, oldest first, spread evenly over the pass) and [pcm] (mono, [sampleRate] Hz). Either
     * may be empty: she is then blind or deaf for the pass. The pass lasts as long as the sound it
     * was given, within [MIN_STEPS]..[MAX_STEPS] steps of [AetherTuning.speechHopMs].
     */
    fun perceive(frames: List<ByteArray>, pcm: ShortArray, sampleRate: Int): Percept {
        val hopMs = AetherTuning.speechHopMs.toDouble()
        val heardMs = pcm.size * 1000.0 / sampleRate.coerceAtLeast(1)
        val steps = ceil(heardMs / hopMs).toInt().coerceIn(MIN_STEPS, MAX_STEPS)

        val audio = if (pcm.isEmpty()) SpikeSequence(steps, brain.auditoryInputDim, 1, 1) else {
            val wave = FloatArray(pcm.size) { pcm[it] / 32768f }
            tokenizer.processAudio(wave, steps, sampleRate)
        }
        val usable = frames.filter { it.size == FRAME_BYTES }
        val vision = if (usable.isEmpty()) null else {
            // Each step sees the frame that was current at that point of the pass.
            val perStep = List(steps) { s -> usable[(s.toLong() * usable.size / steps).toInt()] }
            val decoded = HashMap<ByteArray, FloatArray>()
            tokenizer.processVideo(perStep.map { b -> decoded.getOrPut(b) { FloatArray(b.size) { i -> (b[i].toInt() and 0xFF).toFloat() } } }, steps)
        }

        val wasLearning = brain.learningActive
        brain.setLearning(false)
        try {
            brain.forward(vision, audio)
            val look = brain.saccade()
            val pose = brain.act()
            return Percept(look, pose, steps)
        } finally {
            brain.setLearning(wasLearning)
        }
    }

    companion object {
        /** A frame as she takes it in: 128 x 128 pixels, three colour planes. */
        const val FRAME_SIDE = 128
        const val FRAME_BYTES = FRAME_SIDE * FRAME_SIDE * 3

        /** A pass is at least this many steps (a tenth of a second at the default hop)... */
        const val MIN_STEPS = 10
        /** ...and at most this many, so a long silence is not one long pass. */
        const val MAX_STEPS = 60
    }
}
