package com.prism.launcher.aether

import java.io.DataInputStream

/**
 * The phoneme -> articulation prior: [PHONEME_BAND_WIDTH][SPEECH_N_MELS * ARTIC_MOTOR_UNITS],
 * row-major, as AetherCortex's `tokenizer/articulation.py::phoneme_articulation_prior` computes it
 * from the vocal tract's steady-state envelopes.
 *
 * Shipped as a resource rather than recomputed: the chain behind it (phoneme inventory, tract
 * model, mel filterbank) has no Kotlin counterpart. Written by AetherCortex's
 * `tools/export_phoneme_prior.py`; regenerate it when the inventory, tract or speech constants change.
 */
object AetherPhonemePrior {
    private const val RESOURCE = "/aether/phoneme_articulation_prior.bin"

    /** The prior's values, or null when the resource is missing or not the configured shape. */
    fun load(): FloatArray? = try {
        AetherPhonemePrior::class.java.getResourceAsStream(RESOURCE)?.use { raw ->
            DataInputStream(raw.buffered()).use { input ->
                val rows = input.readInt()
                val cols = input.readInt()
                if (rows != AetherTuning.phonemeBandWidth || cols != AetherTuning.speechNMels * AetherTuning.articMotorUnits) null
                else FloatArray(rows * cols) { input.readFloat() }
            }
        }
    } catch (_: java.io.IOException) {
        null
    }
}
