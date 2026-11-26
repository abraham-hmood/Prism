package com.prism.launcher.aether

import com.prism.core.json.JSONObject
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Sharing between brains that grew differently, and transplants (Phase 0) -- the Kotlin side of
 * AetherCortex's `brain/development/sharing.py`. Modulator settings are averaged; behaviour on a
 * shared probe set is learned teacher-student at Broca; neurons are matched by their response
 * profiles before synapses are merged; a transplanted region keeps its cells and intrinsic
 * synapses while every projection into or out of it regrows by the host's own development.
 */
object AetherSharing {
    const val BEHAVIOUR_SEED = 20251116L
    const val PROBES = 16
    const val PROBE_STEPS = 16
    val IDENTITY_POPULATIONS = setOf("retina_map", "cochlea", "broca", "vwfa", "cerebellum")
    private const val PIXELS = 128 * 128

    // ── modulator settings ────────────────────────────────────────────────────────────────

    fun settings(brain: AetherConnectome): JSONObject {
        val out = JSONObject()
        for ((k, v) in brain.neuromod.settings()) out.put(k, v.toDouble())
        val w = brain.wiring
        if (w != null) {
            val th = JSONObject()
            for ((name, l) in w.layers) if (!l.recurrent) th.put(name, w.binding(brain, name).layer.thresholdVariable.toDouble())
            out.put("thresholds", th)
        }
        return out
    }

    fun mergeSettings(local: JSONObject, peer: JSONObject): JSONObject {
        val out = JSONObject()
        for (k in SETTINGS) if (local.has(k) && peer.has(k)) out.put(k, (local.getDouble(k) + peer.getDouble(k)) / 2.0)
        if (local.has("thresholds")) {
            val lt = local.getJSONObject("thresholds")
            val pt = if (peer.has("thresholds")) peer.getJSONObject("thresholds") else JSONObject()
            val th = JSONObject()
            for (k in lt.keys()) th.put(k, if (pt.has(k)) (lt.getDouble(k) + pt.getDouble(k)) / 2.0 else lt.getDouble(k))
            out.put("thresholds", th)
        }
        return out
    }

    fun applySettings(brain: AetherConnectome, s: JSONObject) {
        brain.neuromod.adoptSettings(SETTINGS.filter { s.has(it) }.associateWith { s.getDouble(it).toFloat() })
        val w = brain.wiring ?: return
        if (!s.has("thresholds")) return
        val th = s.getJSONObject("thresholds")
        for (k in th.keys()) if (k in w.layers) w.binding(brain, k).layer.thresholdVariable = th.getDouble(k).toFloat()
    }

    private val SETTINGS = listOf("ne_tonic", "da_tonic", "serotonin", "utility_fast", "utility_slow")

    // ── probes, behaviour, profiles ───────────────────────────────────────────────────────

    /** Probe [index]: vision as [T][3*128*128] channel-first, audio [T][472]; Python's `probe`. */
    fun probe(index: Int, audioDim: Int = AetherTuning.tokenizerAuditoryDim): Pair<Array<FloatArray>, Array<FloatArray>> {
        val s = DevStream(BEHAVIOUR_SEED, "probe/$index")
        val k = (3 * PIXELS) / 100
        val cx = 16 + s.below(0, 96).toInt(); val cy = 16 + s.below(1, 96).toInt()
        val spot = (0 until PIXELS).filter { val x = it % 128; val y = it / 128; (x - cx) * (x - cx) + (y - cy) * (y - cy) <= 144 }
        val vision = Array(PROBE_STEPS) { t ->
            val f = FloatArray(3 * PIXELS)
            for (i in 0 until k) { val px = s.below(1000L + t.toLong() * k + i, PIXELS.toLong()).toInt(); for (c in 0..2) f[c * PIXELS + px] = 1f }
            for (px in spot) for (c in 0..2) f[c * PIXELS + px] = 1f
            f
        }
        val p16 = (0.08 * 65536).toLong()
        val audio = Array(PROBE_STEPS) { t -> FloatArray(audioDim) { i -> if (s.u16(100_000L + t.toLong() * audioDim + i) < p16) 1f else 0f } }
        return vision to audio
    }

    /** The probe's bytes in Python's layout (vision HWC then audio, big-endian float32), for the parity fixture. */
    fun probeBytes(index: Int): ByteArray {
        val (vision, audio) = probe(index)
        val buf = java.nio.ByteBuffer.allocate((vision.size * 3 * PIXELS + audio.size * audio[0].size) * 4)
        for (f in vision) for (px in 0 until PIXELS) for (c in 0..2) buf.putFloat(f[c * PIXELS + px])
        for (a in audio) for (v in a) buf.putFloat(v)
        return buf.array()
    }

    private fun run(brain: AetherConnectome, index: Int): AetherConnectome.ForwardResult {
        val (vision, audio) = probe(index, brain.auditoryInputDim)
        val v = SpikeSequence(PROBE_STEPS, 3, 128, 128).also { seq -> for (t in 0 until PROBE_STEPS) vision[t].copyInto(seq[t].data) }
        val a = SpikeSequence(PROBE_STEPS, brain.auditoryInputDim, 1, 1).also { seq -> for (t in 0 until PROBE_STEPS) audio[t].copyInto(seq[t].data) }
        brain.resetState(); brain.resetEpisodic()
        return brain.forward(v, a)
    }

    private fun <T> quiet(brain: AetherConnectome, block: () -> T): T {
        val saved = brain.allLayers().map { l -> when (l) { is LIFCortexLayer -> l.noiseStd; is ConvLIFCortexLayer -> l.noiseStd; is DeconvLIFCortexLayer -> l.noiseStd; else -> 0f } }
        fun set(values: List<Float>?) = brain.allLayers().forEachIndexed { i, l ->
            val v = values?.get(i) ?: 0f
            when (l) { is LIFCortexLayer -> l.noiseStd = v; is ConvLIFCortexLayer -> l.noiseStd = v; is DeconvLIFCortexLayer -> l.noiseStd = v }
        }
        set(null)
        try { return block() } finally { set(saved) }
    }

    /** The teacher's packet: Broca's output per probe [P][T][472], and each grown population's per-probe mean rates [P][N]. */
    fun behaviour(brain: AetherConnectome, probes: Int = PROBES): List<AetherAkef.NamedTensor> = quiet(brain) {
        val w = brain.wiring
        val layers = w?.layers?.filter { !it.value.recurrent }?.map { it.value.post to it.key }?.toMap() ?: emptyMap()
        val broca = ArrayList<FloatArray>()
        val profiles = layers.keys.associateWith { ArrayList<FloatArray>() }
        for (i in 0 until probes) {
            val r = run(brain, i)
            for (t in 0 until r.responseBroca.steps) broca += r.responseBroca[t].data.copyOf()
            for ((pop, name) in layers) profiles.getValue(pop) += w!!.binding(brain, name).layer.lastOutputRate.copyOf()
        }
        brain.resetState(); brain.resetEpisodic()
        val out = ArrayList<AetherAkef.NamedTensor>()
        out += AetherAkef.NamedTensor("behaviour.broca", intArrayOf(probes, PROBE_STEPS, brain.auditoryInputDim), broca.flatMap { it.asList() }.toFloatArray())
        for ((pop, rows) in profiles) out += AetherAkef.NamedTensor("profile.$pop", intArrayOf(probes, rows[0].size), rows.flatMap { it.asList() }.toFloatArray())
        out
    }

    /** Teacher-student learning at Broca (local delta rule on existing synapses). Returns mismatch (before, after). */
    fun distill(brain: AetherConnectome, teacher: AetherAkef.NamedTensor, learningRate: Float = 0.05f, epochs: Int = 2): Pair<Double, Double> = quiet(brain) {
        val probes = teacher.shape[0]; val steps = teacher.shape[1]; val width = teacher.shape[2]
        val layer = brain.frontalLanguage.brocasArea.layers[0] as LIFCortexLayer
        var first = 0.0; var last = 0.0
        for (epoch in 0..epochs) {
            var total = 0.0
            for (i in 0 until probes) {
                val r = run(brain, i)
                val pre = brain.lastBrocaInput
                val err = Array(steps) { t -> FloatArray(width) { j -> teacher.data[(i * steps + t) * width + j] - r.responseBroca[t].data[j] } }
                total += err.sumOf { row -> row.sumOf { kotlin.math.abs(it).toDouble() } } / (steps * width)
                if (epoch < epochs) {
                    val nIn = layer.inputSize
                    for (a in 0 until nIn) for (j in 0 until width) {
                        val k = a * width + j
                        if (layer.synapticMask.data[k] == 0f) continue
                        var acc = 0.0
                        for (t in 0 until steps) acc += pre[t][a] * err[t][j]
                        layer.weights.data[k] += (learningRate * acc / steps).toFloat()
                    }
                }
            }
            val mean = total / probes
            if (epoch == 0) first = mean
            last = mean
        }
        brain.resetState(); brain.resetEpisodic()
        first to last
    }

    // ── alignment by function ─────────────────────────────────────────────────────────────

    /** Local neuron j corresponds to peer neuron perm[j]: greedy by profile correlation, strongest first, ties by index. */
    fun matchByFunction(local: Array<DoubleArray>, peer: Array<DoubleArray>): IntArray {
        val p = local.size; val n = local[0].size
        fun z(m: Array<DoubleArray>) = Array(n) { j ->
            val col = DoubleArray(p) { m[it][j] }
            val mean = col.average(); val sd = sqrt(col.sumOf { (it - mean) * (it - mean) } / p)
            DoubleArray(p) { if (sd > 0) (col[it] - mean) / sd else 0.0 }
        }
        val zl = z(local); val zp = z(peer)
        val corr = DoubleArray(n * n)
        for (j in 0 until n) for (k in 0 until n) { var s = 0.0; for (t in 0 until p) s += zl[j][t] * zp[k][t]; corr[j * n + k] = Math.rint(s / p * 1e9) / 1e9 }
        // Quantised as in Python: identical neurons tie exactly, whatever order a port sums in.
        val order = (0 until n * n).sortedWith(compareByDescending<Int> { corr[it] }.thenBy { it })
        val perm = IntArray(n) { -1 }; val taken = BooleanArray(n)
        for (flat in order) { val j = flat / n; val k = flat % n; if (perm[j] < 0 && !taken[k]) { perm[j] = k; taken[k] = true } }
        return perm
    }

    private fun rows(t: AetherAkef.NamedTensor) = Array(t.shape[0]) { r -> DoubleArray(t.shape[1]) { t.data[r * t.shape[1] + it].toDouble() } }

    /** The peer's tensors permuted into this brain's neuron order wherever both profiled the populations. */
    fun alignPeer(peer: List<AetherAkef.NamedTensor>, localProfiles: List<AetherAkef.NamedTensor>, peerProfiles: List<AetherAkef.NamedTensor>,
                  genome: AetherGenome, geometry: AetherGeometry): Pair<List<AetherAkef.NamedTensor>, List<String>> {
        val perms = HashMap<String, IntArray>()
        val peerByName = peerProfiles.associateBy { it.name }
        for (l in localProfiles) {
            val pop = l.name.removePrefix("profile.")
            val p = peerByName[l.name] ?: continue
            if (pop in IDENTITY_POPULATIONS || !p.shape.contentEquals(l.shape)) continue
            perms[pop] = matchByFunction(rows(l), rows(p))
        }
        val byName = LinkedHashMap(peer.associateBy { it.name })
        val names = ArrayList<String>()
        for (layer in AetherDevelopment.Plan(genome, geometry).layers) {
            if (layer.blocks.none { it.pop in perms } && layer.post !in perms) continue
            val rowPerm = IntArray(layer.nIn)
            var start = 0
            for (b in layer.blocks) {
                val pp = perms[b.pop]?.takeIf { b.offset == 0 && b.count == it.size }
                for (i in 0 until b.count) rowPerm[start + i] = start + (pp?.get(i) ?: i)
                start += b.count
            }
            val colPerm = perms[layer.post]
            val base = layer.name.removeSuffix(".recurrent")
            val key = if (layer.recurrent) "$base.recurrent_weights" else "$base.weights"
            byName[key]?.let { t ->
                val cols = t.shape[1]
                val data = FloatArray(t.data.size) { idx -> val i = idx / cols; val j = idx % cols; t.data[rowPerm[i] * cols + (colPerm?.get(j) ?: j)] }
                byName[key] = AetherAkef.NamedTensor(key, t.shape, data); names += key
            }
            if (!layer.recurrent && colPerm != null) byName["$base.biases"]?.let { t ->
                byName["$base.biases"] = AetherAkef.NamedTensor(t.name, t.shape, FloatArray(t.data.size) { t.data[colPerm[it]] }); names += t.name
            }
        }
        return byName.values.toList() to names
    }

    // ── transplants ───────────────────────────────────────────────────────────────────────

    fun gaussian(seed: Long, name: String, n: Int): DoubleArray {
        val s = DevStream(seed, name)
        return DoubleArray(n) { k ->
            val u1 = ((s.bits(2L * k) ushr 11).toDouble() + 0.5) / (1L shl 53).toDouble()
            val u2 = ((s.bits(2L * k + 1) ushr 11).toDouble() + 0.5) / (1L shl 53).toDouble()
            sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
        }
    }

    /**
     * Moves [population] from [donor] into [host]: the graft keeps its biases, thresholds and intrinsic
     * synapses; every projection into it and its rows of every projection out of it regrow by the host's
     * development (draws from [salt]), new synapses N(0, [initStd]) with birth-time scaling. Returns the
     * regrown layer names.
     */
    fun transplant(host: AetherConnectome, donor: AetherConnectome, population: String, salt: Long = 1, initStd: Double = 0.1,
                   genome: AetherGenome = AetherGenome.load()): List<String> {
        val w = host.wiring ?: error("a transplant needs a grown host: its projections are regrown by its genome")
        require(host.geometry == donor.geometry) { "donor and host must share a geometry" }
        require(genome.sha256 == w.genomeSha256) { "the genome is not the one the host grew from" }
        val g = if (w.knockouts.isEmpty()) genome else genome.withKnockouts(w.knockouts)
        val incoming = w.layers.filter { it.value.post == population && !it.value.recurrent }.keys.toList()
        val intrinsic = w.layers.filter { it.value.post == population && it.value.recurrent }.keys.toList()
        val outgoing = w.layers.filter { it.value.post != population && it.value.blocks.any { b -> b.first == population } }.keys.toList()
        require(incoming.isNotEmpty() || outgoing.isNotEmpty()) { "$population is not a grown population" }
        val donorWiring = donor.wiring
        for (name in intrinsic) {
            val hb = w.binding(host, name); val db = (donorWiring ?: w).binding(donor, name)
            hb.weights.setFrom(db.weights); hb.mask.setFrom(db.mask)
            val l = w.layers.getValue(name)
            l.mask = BooleanArray(hb.mask.size) { hb.mask[it] > 0.5f }
            l.strength = ByteArray(hb.mask.size) { if (l.mask[it]) 128.toByte() else 0 }
        }
        for (name in incoming) {
            val hl = w.binding(host, name).layer; val dl = (donorWiring ?: w).binding(donor, name).layer
            dl.biases.copyInto(hl.biases); hl.thresholdVariable = dl.thresholdVariable
        }
        val regrown = AetherDevelopment.regrowLayers(g, w.seed, host.geometry, (incoming + outgoing).toSet(), salt)
        for ((name, fresh) in regrown) {
            val l = w.layers.getValue(name)
            val b = w.binding(host, name)
            val replace = BooleanArray(l.nIn)
            if (name in incoming) replace.fill(true) else {
                var start = 0
                for ((pop, _, count) in l.blocks) { if (pop == population) for (i in start until start + count) replace[i] = true; start += count }
            }
            val mask = l.mask.copyOf(); val strength = l.strength.copyOf()
            for (i in 0 until l.nIn) if (replace[i]) for (j in 0 until l.nOut) { val k = i * l.nOut + j; mask[k] = fresh.mask[k]; strength[k] = fresh.strength[k] }
            val fan = IntArray(l.nOut).also { f -> for (k in mask.indices) if (mask[k]) f[k % l.nOut]++ }
            val noise = gaussian(w.seed * 31 + salt, "transplant/$name", mask.size)
            for (i in 0 until l.nIn) if (replace[i]) for (j in 0 until l.nOut) {
                val k = i * l.nOut + j
                val scale = sqrt(l.nIn.toDouble() / maxOf(fan[j], 1)) * ((strength[k].toInt() and 0xFF) / 128.0)
                b.weights[k] = if (mask[k]) (noise[k] * initStd * scale).toFloat() else 0f
                b.mask[k] = if (mask[k]) 1f else 0f
            }
            l.mask = mask; l.strength = strength
            w.elements.remove(name)
        }
        val donorLineage = donorWiring?.lineage ?: AetherAkef.HAND_WIRED_LINEAGE
        w.transplants += Triple(population, donorLineage, salt)
        w.lineage = MessageDigest.getInstance("SHA-256").digest("${w.lineage}|transplant|$population|$donorLineage|$salt".toByteArray())
            .joinToString("") { "%02x".format(it) }.substring(0, 16)
        return regrown.keys.sorted()
    }
}
