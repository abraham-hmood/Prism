package com.prism.launcher.models

import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import kotlin.math.sqrt

/**
 * Test time training for a local model.
 *
 * THE BASE MODEL IS NEVER TOUCHED. Enabling this freezes the model file as a baseline and keeps a
 * low rank pair of matrices beside it, in the same shape a LoRA adapter has: A projects a sketch of
 * the current context into a small rank, and B maps that rank back onto vocabulary entries. The
 * adapter starts at zero, so a freshly enabled model behaves exactly like its baseline. Every
 * exchange then updates B from the words the user actually brought, and the next generation is
 * biased through that low rank layer.
 *
 * WHY THE OUTPUT LAYER. llama.cpp exposes LoRA adapters for a loaded model, but it has no training
 * pass Prism could call, and writing one would mean a gradient tape through a quantised graph on a
 * phone. The output head is the one place a low rank layer can be trained from what a conversation
 * contains without a backward pass through the transformer: the context supplies the features and
 * the tokenizer supplies the targets. The base weights stay frozen, so the original knowledge
 * cannot be overwritten by the adapter.
 *
 * WHAT THIS IS NOT. It does not teach the model facts it never had. It adapts its token
 * preferences to the vocabulary and topics of the person talking to it, and because the adapter is
 * small, bounded and separate from the model file, turning it off restores the baseline exactly.
 *
 * THE BASELINE IS FINGERPRINTED by size and modification time. A model that is replaced by a
 * different quantisation resets its adapter instead of applying ranks that were learned against
 * other weights.
 */
object TestTimeTraining {

    /** Low rank width. Small on purpose: the adapter has to stay cheaper than the prompt. */
    const val RANK = 8

    /** Width of the context sketch the first matrix projects from. */
    const val FEATURES = 64

    /** Scale of the adapter's effect on the sampler, in logits. */
    private const val SCALE = 2.0f

    /** Largest bias any single token can receive, so the model is nudged, not overruled. */
    private const val MAX_BIAS = 0.8f

    /** How many context words one exchange contributes. */
    private const val TERMS_PER_TURN = 8

    /** How many learned vocabulary entries are kept. */
    private const val MAX_TOKENS = 256

    /** How many biased tokens are handed to the sampler. */
    private const val MAX_BIASES = 24

    /** Hebbian step for B. Small enough that one unusual sentence cannot dominate. */
    private const val LEARNING_RATE = 0.35f

    private const val FILE_VERSION = "ttt1"

    private val WORD = Regex("[\\p{L}][\\p{L}\\p{N}_'-]{3,}")

    /**
     * Words that carry no topic. Their tokens are the ones a model already prefers, so learning
     * them would only make it more likely to repeat the prompt's grammar.
     */
    private val STOP = setOf(
        "about", "after", "again", "also", "because", "been", "before", "being", "between",
        "could", "does", "doing", "down", "each", "from", "have", "having", "here", "into",
        "just", "like", "more", "most", "much", "only", "other", "over", "same", "should",
        "some", "such", "than", "that", "their", "them", "then", "there", "these", "they",
        "this", "those", "through", "under", "very", "want", "were", "what", "when", "where",
        "which", "while", "will", "with", "would", "your", "youre", "dont", "doesnt", "didnt",
        "cant", "couldnt", "wouldnt", "isnt", "arent", "wasnt", "werent", "lets", "make",
        "made", "need", "needs", "know", "think", "going", "really", "thing", "things",
    )

    /** The learned state for one model, loaded lazily and kept for the process. */
    private class State(
        val path: String,
        val baselineBytes: Long,
        val baselineModified: Long,
        var steps: Int,
        val a: FloatArray,
        val b: MutableMap<Int, FloatArray>,
    )

    data class Status(
        val enabled: Boolean,
        val ready: Boolean,
        val steps: Int,
        val tokens: Int,
        val note: String,
    )

    private val states = HashMap<String, State>()

    /** Whether this model has been flagged for test time training. */
    fun isEnabled(modelPath: String): Boolean = PrismSettings.isTestTimeTraining(modelPath)

    /**
     * Flags or unflags a model.
     *
     * Enabling prepares the baseline adapter immediately, so a model that is missing or `has no
     * usable file` fails here rather than silently doing nothing on the next reply. The adapter
     * file is kept when this is turned off, so turning it back on continues from what was learned.
     */
    @Synchronized
    fun setEnabled(modelPath: String, enabled: Boolean): Boolean {
        if (!enabled) {
            PrismSettings.setTestTimeTraining(modelPath, false)
            return true
        }
        val file = File(modelPath)
        if (!file.isFile || file.length() <= 0L) return false
        PrismSettings.setTestTimeTraining(modelPath, true)
        loadOrCreate(modelPath, file)
        return true
    }

    /** A fresh read of the flag, the adapter and its progress, for the menu's second line. */
    @Synchronized
    fun status(modelPath: String): Status {
        val enabled = isEnabled(modelPath)
        val file = File(modelPath)
        if (!file.isFile) {
            return Status(enabled, ready = false, steps = 0, tokens = 0, note = "Model file is missing")
        }
        // OPENING THE MENU MUST NOT CREATE AN ADAPTER. A disabled model that was never trained
        // has nothing to report, and writing a zeroed file just because its sheet was opened
        // would leave an orphan behind for every model the user ever long-pressed.
        if (!enabled && !adapterFile(modelPath).isFile) {
            return Status(enabled = false, ready = false, steps = 0, tokens = 0, note = "")
        }
        val state = loadOrCreate(modelPath, file)
        val note = when {
            state.steps == 0 -> "Frozen baseline, waiting for the first exchange"
            else -> "${state.steps} updates across ${state.b.size} learned tokens"
        }
        return Status(enabled, ready = true, steps = state.steps, tokens = state.b.size, note = note)
    }

    /**
     * The low rank output bias for [prompt].
     *
     * Returns token ids and their biases, both empty when the adapter is off or still at its zero
     * initialisation. [tokenize] maps one learned word to model token ids; the native side owns the
     * vocabulary, so this object never guesses at token numbers.
     */
    @Synchronized
    fun bias(
        modelPath: String,
        prompt: String,
        tokenize: (String) -> IntArray,
    ): Pair<IntArray, FloatArray> {
        if (!isEnabled(modelPath)) return IntArray(0) to FloatArray(0)
        val file = File(modelPath)
        if (!file.isFile) return IntArray(0) to FloatArray(0)
        val state = loadOrCreate(modelPath, file)
        if (state.steps == 0 || state.b.isEmpty()) return IntArray(0) to FloatArray(0)

        val x = sketch(terms(prompt))
        if (x.isEmpty()) return IntArray(0) to FloatArray(0)
        val h = project(state.a, x)

        val scored = state.b.entries.mapNotNull { (token, row) ->
            var dot = 0f
            for (j in 0 until RANK) dot += row[j] * h[j]
            val value = (dot * SCALE).coerceIn(-MAX_BIAS, MAX_BIAS)
            if (kotlin.math.abs(value) < 0.02f) null else token to value
        }.sortedByDescending { kotlin.math.abs(it.second) }.take(MAX_BIASES)

        if (scored.isEmpty()) return IntArray(0) to FloatArray(0)
        return scored.map { it.first }.toIntArray() to scored.map { it.second }.toFloatArray()
    }

    /**
     * Learns from one tested exchange.
     *
     * The user's words are the only target: they are what this model has not seen before, and
     * treating the model's own reply as a target would reinforce whatever it already said. The
     * update is an outer product between the context's rank projection and each distinctive word's
     * first token, which is the same low rank algebra a LoRA step uses, applied to the output head.
     */
    @Synchronized
    fun learn(modelPath: String, prompt: String, tokenize: (String) -> IntArray) {
        if (!isEnabled(modelPath)) return
        val file = File(modelPath)
        if (!file.isFile) return
        val state = loadOrCreate(modelPath, file)
        val words = terms(prompt)
        if (words.isEmpty()) return

        val x = sketch(words)
        val h = project(state.a, x)
        var learned = 0
        for (word in words.take(TERMS_PER_TURN)) {
            val token = tokenize(word).firstOrNull() ?: continue
            if (token < 0) continue
            val row = state.b.getOrPut(token) { FloatArray(RANK) }
            for (j in 0 until RANK) row[j] = (row[j] + LEARNING_RATE * h[j]).coerceIn(-2f, 2f)
            val norm = sqrt(row.sumOf { (it * it).toDouble() }).toFloat()
            if (norm > 1f) {
                for (j in 0 until RANK) row[j] /= norm
            }
            learned++
        }
        if (learned == 0) return

        if (state.b.size > MAX_TOKENS) {
            val keep = state.b.entries.sortedByDescending { entry ->
                entry.value.sumOf { (it * it).toDouble() }
            }.take(MAX_TOKENS).map { it.key }.toSet()
            state.b.keys.retainAll(keep)
        }
        state.steps++
        save(state)
    }

    /** Removes the learned adapter when the model itself is being removed. */
    @Synchronized
    fun forget(modelPath: String) {
        states.remove(key(modelPath))
        adapterFile(modelPath).delete()
    }

    private fun loadOrCreate(modelPath: String, file: File): State {
        val key = key(modelPath)
        val cached = states[key]
        if (cached != null &&
            cached.baselineBytes == file.length() &&
            cached.baselineModified == file.lastModified()
        ) {
            return cached
        }
        val loaded = read(modelPath)
        if (loaded != null &&
            loaded.baselineBytes == file.length() &&
            loaded.baselineModified == file.lastModified()
        ) {
            states[key] = loaded
            return loaded
        }
        // A replaced model file invalidates every rank learned against the previous weights.
        val fresh = State(
            path = file.absolutePath,
            baselineBytes = file.length(),
            baselineModified = file.lastModified(),
            steps = 0,
            a = initialA(key),
            b = HashMap(),
        )
        states[key] = fresh
        save(fresh)
        return fresh
    }

    private fun key(modelPath: String): String =
        File(modelPath).absoluteFile.normalize().path.lowercase(Locale.ROOT)

    private fun adapterFile(modelPath: String): File {
        val digest = MessageDigest.getInstance("SHA-1").digest(key(modelPath).toByteArray())
        val name = digest.joinToString("") { "%02x".format(it) } + ".ttt"
        val dir = File(PrismPlatform.host.dataDir(), "test-time-training").apply { mkdirs() }
        return File(dir, name)
    }

    /** A fixed random projection, stored with the adapter so every run sees the same features. */
    private fun initialA(seedText: String): FloatArray {
        val random = java.util.Random(seedText.hashCode().toLong())
        // Half-scale random projection: a unit context sketch lands near unit rank activation,
        // which is what lets a few learned words move a bias without the adapter shouting.
        return FloatArray(RANK * FEATURES) { (random.nextFloat() * 2f - 1f) * 0.5f }
    }

    private fun terms(text: String): List<String> {
        val counts = HashMap<String, Int>()
        for (match in WORD.findAll(text)) {
            val word = match.value.lowercase(Locale.ROOT)
            if (word.length < 4 || word in STOP) continue
            counts[word] = (counts[word] ?: 0) + 1
        }
        return counts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenByDescending { it.key.length })
            .take(TERMS_PER_TURN)
            .map { it.key }
    }

    /** A hashed bag of words, L2 normalised so a long prompt does not shout louder than a short one. */
    private fun sketch(words: List<String>): FloatArray {
        if (words.isEmpty()) return FloatArray(0)
        val x = FloatArray(FEATURES)
        for (word in words) {
            val bucket = (word.hashCode() and 0x7fffffff) % FEATURES
            x[bucket] += 1f
        }
        var norm = sqrt(x.sumOf { (it * it).toDouble() }).toFloat()
        if (norm <= 0f) return FloatArray(0)
        for (i in x.indices) x[i] /= norm
        return x
    }

    private fun project(a: FloatArray, x: FloatArray): FloatArray {
        val h = FloatArray(RANK)
        for (r in 0 until RANK) {
            var sum = 0f
            val offset = r * FEATURES
            for (f in 0 until FEATURES) sum += a[offset + f] * x[f]
            h[r] = sum
        }
        return h
    }

    // ── Storage ───────────────────────────────────────────────────────────────────────────────

    private fun save(state: State) {
        val file = adapterFile(state.path)
        val text = buildString {
            appendLine(FILE_VERSION)
            appendLine("path=" + encode(state.path.toByteArray()))
            appendLine("bytes=${state.baselineBytes}")
            appendLine("modified=${state.baselineModified}")
            appendLine("rank=$RANK")
            appendLine("features=$FEATURES")
            appendLine("steps=${state.steps}")
            appendLine("a=" + encodeFloats(state.a))
            append("b=")
            append(state.b.entries.joinToString(";") { (token, row) -> "$token:${encodeFloats(row)}" })
            appendLine()
        }
        runCatching { file.writeText(text) }
    }

    private fun read(modelPath: String): State? {
        val file = adapterFile(modelPath)
        if (!file.isFile) return null
        return runCatching {
            val lines = file.readLines()
            if (lines.firstOrNull() != FILE_VERSION) return null
            val values = lines.drop(1).mapNotNull { line ->
                val at = line.indexOf('=')
                if (at <= 0) null else line.substring(0, at) to line.substring(at + 1)
            }.toMap()
            val path = String(decode(values["path"] ?: return null))
            val a = decodeFloats(values["a"] ?: return null)
            if (a.size != RANK * FEATURES) return null
            val b = HashMap<Int, FloatArray>()
            values["b"].orEmpty().split(';').forEach { entry ->
                if (entry.isBlank()) return@forEach
                val at = entry.indexOf(':')
                if (at <= 0) return@forEach
                val token = entry.substring(0, at).toIntOrNull() ?: return@forEach
                val row = decodeFloats(entry.substring(at + 1))
                if (row.size == RANK) b[token] = row
            }
            State(
                path = path,
                baselineBytes = values["bytes"]?.toLongOrNull() ?: return null,
                baselineModified = values["modified"]?.toLongOrNull() ?: return null,
                steps = values["steps"]?.toIntOrNull() ?: 0,
                a = a,
                b = b,
            )
        }.getOrNull()
    }

    private fun encode(bytes: ByteArray): String =
        Base64.getEncoder().encodeToString(bytes)

    private fun decode(text: String): ByteArray =
        Base64.getDecoder().decode(text)

    private fun encodeFloats(values: FloatArray): String {
        val buffer = ByteBuffer.allocate(values.size * 4)
        for (value in values) buffer.putFloat(value)
        return Base64.getEncoder().encodeToString(buffer.array())
    }

    private fun decodeFloats(text: String): FloatArray {
        val bytes = Base64.getDecoder().decode(text)
        val buffer = ByteBuffer.wrap(bytes)
        return FloatArray(bytes.size / 4) { buffer.float }
    }
}
