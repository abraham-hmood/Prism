package com.prism.launcher.speech.engines

import com.prism.launcher.speech.EmotionSteering
import com.prism.launcher.speech.SpeechMeshWire
import com.prism.launcher.speech.SpeechText

/** Text in, text out, audio joined: what every engine does around its model. */
object SpeechChunks {

    /** Numbers, years and symbols read as words, and the whitespace tidied. */
    fun prepare(text: String): String =
        runCatching { SpeechText.normalize(text) }.getOrDefault(text).replace(Regex("\\s+"), " ").trim()

    /** Sentences, joined back together while they fit in [max] characters; a long one split at commas, then words. */
    fun split(text: String, max: Int): List<String> {
        val sentences = text.split(Regex("(?<=[.!?;])\\s+")).filter { it.isNotBlank() }.flatMap { s ->
            if (s.length <= max) listOf(s) else {
                val out = ArrayList<String>()
                var piece = StringBuilder()
                s.split(Regex("(?<=,)\\s+|\\s+")).forEach { word ->
                    if (piece.length + word.length + 1 > max && piece.isNotEmpty()) { out += piece.toString().trim(); piece = StringBuilder() }
                    piece.append(word).append(' ')
                }
                if (piece.isNotBlank()) out += piece.toString().trim()
                out
            }
        }
        val out = ArrayList<String>()
        var current = StringBuilder()
        for (s in sentences) {
            if (current.isNotEmpty() && current.length + s.length + 1 > max) { out += current.toString(); current = StringBuilder() }
            if (current.isNotEmpty()) current.append(' ')
            current.append(s)
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    fun concat(parts: List<FloatArray>): FloatArray {
        val out = FloatArray(parts.sumOf { it.size })
        var at = 0
        parts.forEach { it.copyInto(out, at); at += it.size }
        return out
    }

    /** Pieces of audio with a short pause between them, as one clip; null when nothing was rendered. */
    fun join(parts: List<FloatArray>, sampleRate: Int, gapSeconds: Float = 0.12f): SpeechMeshWire.Clip? {
        val kept = parts.filter { it.isNotEmpty() }
        if (kept.isEmpty()) return null
        val gap = FloatArray((sampleRate * gapSeconds).toInt())
        return SpeechMeshWire.Clip(concat(kept.flatMapIndexed { i, p -> if (i == 0) listOf(p) else listOf(gap, p) }), sampleRate)
    }

    /** Linear resampling; good enough for a reference recording. */
    fun resample(samples: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to || samples.isEmpty()) return samples
        val n = (samples.size.toLong() * to / from).toInt()
        return FloatArray(n) { i ->
            val x = i.toDouble() * from / to
            val a = x.toInt().coerceAtMost(samples.size - 1)
            val b = (a + 1).coerceAtMost(samples.size - 1)
            val t = (x - a).toFloat()
            samples[a] * (1 - t) + samples[b] * t
        }
    }
}

/** How each emotion is asked for, in the forms the models that act emotions understand. */
object EmotionCues {

    /** Qwen3-TTS's instruction: plain words, as its own interface takes them. */
    fun instruction(emotion: EmotionSteering.Emotion?): String? {
        if (emotion == null || emotion.id == "neutral") return null
        val how = emotion.sound.trimEnd('.').replaceFirstChar { it.lowercase() }
        return if (emotion.yell) "Shout, furious and loud: $how." else "Speak with ${emotion.label.lowercase()}: $how."
    }

    /** Chatterbox's exaggeration: calm emotions under the 0.5 default, aroused ones above it. */
    fun exaggeration(emotion: EmotionSteering.Emotion?): Float =
        if (emotion == null) 0.5f else (0.5 + 0.45 * emotion.arousal + if (emotion.yell) 0.2 else 0.0).toFloat().coerceIn(0.25f, 1.2f)

    /** The sound an emotion opens with, as Orpheus writes it (`<laugh>`, `<sigh>`), or null. */
    fun orpheusTag(emotion: EmotionSteering.Emotion?): String? = when (emotion?.id) {
        "amusement", "joy", "excitement", "triumph" -> "<laugh>"
        "satisfaction", "pride", "admiration" -> "<chuckle>"
        "sadness", "loneliness", "boredom", "nostalgia", "relief", "shame", "guilt", "tenderness" -> "<sigh>"
        "fear", "horror", "surprise", "awe" -> "<gasp>"
        "anger", "rage", "frustration", "disgust", "contempt" -> "<groan>"
        "anxiety", "awkwardness" -> "<sniffle>"
        else -> null
    }

    /** The same for Dia, which writes its non-verbal sounds in parentheses. */
    fun diaSound(emotion: EmotionSteering.Emotion?): String? = when (emotion?.id) {
        "amusement", "joy", "excitement", "triumph" -> "(laughs)"
        "satisfaction", "pride", "admiration" -> "(chuckle)"
        "sadness", "loneliness", "boredom", "nostalgia", "relief", "shame", "guilt", "tenderness" -> "(sighs)"
        "fear", "horror", "surprise", "awe" -> "(gasps)"
        "rage" -> "(screams)"
        "anger", "frustration", "disgust", "contempt" -> "(groans)"
        "anxiety", "awkwardness" -> "(clears throat)"
        else -> null
    }
}
