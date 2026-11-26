package com.prism.launcher.aether

import com.prism.launcher.platform.FloatStore

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest

/**
 * What development produced (Phase 0): where every neuron sits, which synapses exist, and how
 * strong development left them -- the Kotlin side of `brain/development/wiring.py` and
 * `structural.py`. [sha256] is computed over the same canonical bytes as Python's, which is what
 * the parity fixture compares.
 */
class AetherWiring(
    val genomeSha256: String,
    val genomeVersion: String,
    val seed: Long,
    val knockouts: List<String>,
    val geometrySignature: String,
    var lineage: String,
    val ageDays: Long,
    val populations: LinkedHashMap<String, Positions>,
    val layers: LinkedHashMap<String, Layer>,
    val convs: LinkedHashMap<String, BooleanArray>,
    val trajectory: List<Long>,
    val crossing: Map<String, LongArray>,
    val territoryCells: Map<String, Int>,
    val structural: StructuralParams,
    /** Full development state (labels, birth order...) of a freshly grown brain; not saved. */
    val populationDetail: Map<String, AetherDevelopment.Population>? = null,
    var sleeps: Int = 0
) {
    class Positions(val x: LongArray, val y: LongArray, val z: LongArray, val hemisphere: LongArray,
                    val fate: IntArray, val depth: IntArray)

    class Layer(val name: String, val post: String, val blocks: List<Triple<String, Int, Int>>,
                val nIn: Int, val nOut: Int, var mask: BooleanArray, var strength: ByteArray) {
        val recurrent get() = name.endsWith(".recurrent")
        fun synapses() = mask.count { it }
    }

    class StructuralParams(val eta: Long, val growthRate: Double, val newWeightScale: Long, val lambda: Long)

    /** Lifelong structural plasticity's element counts per layer: (axonal per input, dendritic per neuron). */
    val elements = LinkedHashMap<String, Pair<FloatArray, FloatArray>>()

    /** Transplants this brain received: (population, donor lineage, salt). Saved. */
    val transplants = ArrayList<Triple<String, String, Long>>()

    /** Per layer [summed post rates, summed pre rates] and step count since the last sleep. */
    val calcium = LinkedHashMap<String, Triple<DoubleArray, DoubleArray, IntArray>>()

    // ── identity ────────────────────────────────────────────────────────────────────────────

    fun canonicalBytes(): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.write(genomeSha256.toByteArray(Charsets.US_ASCII))
        out.writeLong(seed)
        out.write(knockouts.joinToString(",").toByteArray(Charsets.UTF_8))
        out.write(geometrySignature.toByteArray(Charsets.UTF_8))
        for (p in populations.values) {
            for (field in arrayOf(p.x, p.y, p.z)) for (v in field) out.writeInt(v.toInt())
            for (v in p.hemisphere) out.writeByte(v.toInt())
            for (v in p.fate) out.writeByte(v)
            for (v in p.depth) out.writeByte(v)
        }
        for (l in layers.values) { out.write(packBits(l.mask)); out.write(l.strength) }
        for (m in convs.values) out.write(packBits(m))
        for (v in trajectory) out.writeLong(v)
        out.flush()
        return bytes.toByteArray()
    }

    fun sha256(): String = hex(MessageDigest.getInstance("SHA-256").digest(canonicalBytes()))

    fun synapseCount(): Long = layers.values.sumOf { it.synapses().toLong() }

    fun prePositions(name: String): Array<LongArray> {
        val l = layers.getValue(name)
        val out = ArrayList<LongArray>(l.nIn)
        for ((pop, offset, count) in l.blocks) {
            val p = populations.getValue(pop)
            for (k in 0 until count) out.add(longArrayOf(p.x[offset + k], p.y[offset + k], p.z[offset + k]))
        }
        return out.toTypedArray()
    }

    fun postPositions(name: String): Array<LongArray> {
        val p = populations.getValue(layers.getValue(name).post)
        return Array(p.x.size) { longArrayOf(p.x[it], p.y[it], p.z[it]) }
    }

    // ── binding to the connectome ───────────────────────────────────────────────────────────

    class Binding(val layer: LIFCortexLayer, val weights: FloatStore, val mask: FloatStore,
                  val permanence: FloatStore, val trace: FloatStore, val recurrent: Boolean)

    fun binding(c: AetherConnectome, name: String): Binding = bindingOf(c, name)

    private fun conv(c: AetherConnectome, name: String): ConvLIFCortexLayer = when (name) {
        "visual.conv1" -> c.visualCortex.layers[0]
        "visual.conv2" -> c.visualCortex.layers[1]
        "visual.conv3" -> c.visualCortex.layers[2]
        else -> error("no conv layer $name")
    } as ConvLIFCortexLayer

    /**
     * Installs the grown wiring as every layer's structural mask. With [scaleWeights] (a newborn
     * brain) each surviving synapse's initial weight is also scaled by its developmental strength
     * (/128) and each neuron's inputs by sqrt(possible / grown) -- birth-time synaptic scaling,
     * exactly as Python does it. Off when the weights belong to a checkpoint or a parity fixture.
     */
    fun applyTo(c: AetherConnectome, scaleWeights: Boolean) {
        for (l in layers.values) {
            val b = binding(c, l.name)
            require(b.mask.size == l.nIn * l.nOut) { "wiring layer ${l.name} is ${l.nIn}x${l.nOut}, the connectome's is not" }
            for (k in b.mask.indices) b.mask[k] = if (l.mask[k]) 1f else 0f
            if (scaleWeights) {
                val column = FloatArray(l.nOut) { j ->
                    var fan = 0
                    for (i in 0 until l.nIn) if (l.mask[i * l.nOut + j]) fan++
                    kotlin.math.sqrt(l.nIn.toDouble() / maxOf(fan, 1)).toFloat()
                }
                for (i in 0 until l.nIn) for (j in 0 until l.nOut) {
                    val k = i * l.nOut + j
                    val factor = ((l.strength[k].toInt() and 0xFF).toFloat() / 128f) * column[j]
                    b.weights[k] = b.weights[k] * b.mask[k] * factor
                }
            }
        }
        for ((name, m) in convs) {
            val layer = conv(c, name)
            require(layer.synapticMask.size == m.size) { "wiring conv $name does not fit" }
            for (k in m.indices) layer.synapticMask[k] = if (m[k]) 1f else 0f
        }
    }

    // ── lifelong structural plasticity (Butz & van Ooyen 2013) ─────────────────────────────

    /** Adds one step's rates to each grown layer's calcium trace (called with every Hebbian update). */
    fun recordActivity(c: AetherConnectome) {
        for (l in layers.values) {
            val b = binding(c, l.name)
            val post = b.layer.lastOutputRate
            val pre = if (l.recurrent) post else b.layer.lastInputRate
            val acc = calcium.getOrPut(l.name) { Triple(DoubleArray(l.nOut), DoubleArray(l.nIn), IntArray(1)) }
            for (j in post.indices) acc.first[j] += post[j].toDouble()
            for (i in pre.indices) acc.second[i] += pre[i].toDouble()
            acc.third[0]++
        }
    }

    /** One sleep's remodelling of every grown layer. Returns (retracted, formed). */
    fun rewire(c: AetherConnectome): Pair<Int, Int> {
        val epoch = sleeps
        var retracted = 0
        var formed = 0
        val table = AetherDevelopment.kernelTable(structural.lambda)
        val lock = decimal(AetherTuning.permanenceLock)
        val demandThreshold = decimal(AetherTuning.growThreshold)
        val perLayer = LinkedHashMap<String, Pair<Long, Long>>()
        for (l in layers.values) {
            val before = retracted to formed
            val b = binding(c, l.name)
            val nIn = l.nIn; val nOut = l.nOut
            val mask = BooleanArray(nIn * nOut) { b.mask[it] > 0.5f }
            val weights = b.weights.copyOf()
            val locked = BooleanArray(mask.size) { b.permanence[it].toDouble() > lock }
            val demand = BooleanArray(mask.size) { b.trace[it].toDouble() > demandThreshold }

            val trace = calcium[l.name]
            val postRate: DoubleArray; val preRate: DoubleArray
            if (trace != null && trace.third[0] > 0) {
                postRate = DoubleArray(nOut) { trace.first[it] / trace.third[0] }
                preRate = DoubleArray(nIn) { trace.second[it] / trace.third[0] }
            } else {
                postRate = DoubleArray(nOut) { b.layer.lastOutputRate[it].toDouble() }
                preRate = if (l.recurrent) postRate.copyOf() else DoubleArray(nIn) { b.layer.lastInputRate[it].toDouble() }
            }
            val postTarget = target(c, l.post)
            val preTargets = DoubleArray(nIn)
            val sensory = BooleanArray(nIn)
            var row = 0
            for ((pop, _, count) in l.blocks) repeat(count) { preTargets[row] = target(c, pop); sensory[row] = pop in SENSORY; row++ }

            val colCount = IntArray(nOut); val rowCount = IntArray(nIn)
            for (i in 0 until nIn) for (j in 0 until nOut) if (mask[i * nOut + j]) { colCount[j]++; rowCount[i]++ }
            val stored = elements[l.name]
            val dendritic = DoubleArray(nOut) { j ->
                val z = (stored?.second?.get(j) ?: colCount[j].toFloat()).toDouble() + growth(postRate[j], postTarget)
                maxOf(z, 0.0)
            }
            val axonal = DoubleArray(nIn) { i ->
                val z = (stored?.first?.get(i) ?: rowCount[i].toFloat()).toDouble() + growth(preRate[i], preTargets[i])
                if (sensory[i]) maxOf(z, rowCount[i].toDouble()) else maxOf(z, 0.0)
            }

            val stream = DevStream(seed, "rewire/$epoch/${l.name}")
            fun jitter(i: Int, j: Int) = stream.u16(i.toLong() * nOut + j)
            val removable = BooleanArray(mask.size) { mask[it] && !locked[it] }

            val retractCols = (0 until nOut).filter { kotlin.math.floor(dendritic[it]) < colCount[it] }
            for (j in retractCols) {
                var have = 0
                for (i in 0 until nIn) if (mask[i * nOut + j]) have++
                val deficit = have - kotlin.math.floor(dendritic[j]).toInt()
                val rows = (0 until nIn).filter { removable[it * nOut + j] }
                if (deficit <= 0 || rows.isEmpty()) continue
                val order = rows.sortedWith(compareBy<Int> { kotlin.math.abs(weights[it * nOut + j]) }.thenBy { jitter(it, j) }.thenBy { it })
                for (i in order.take(deficit)) { mask[i * nOut + j] = false; removable[i * nOut + j] = false; retracted++ }
            }
            val rowNow = IntArray(nIn) { i -> var s = 0; for (j in 0 until nOut) if (mask[i * nOut + j]) s++; s }
            val retractRows = (0 until nIn).filter { kotlin.math.floor(axonal[it]) < rowNow[it] && !sensory[it] }
            for (i in retractRows) {
                var have = 0
                for (j in 0 until nOut) if (mask[i * nOut + j]) have++
                val deficit = have - kotlin.math.floor(axonal[i]).toInt()
                val cols = (0 until nOut).filter { removable[i * nOut + it] }
                if (deficit <= 0 || cols.isEmpty()) continue
                val order = cols.sortedWith(compareBy<Int> { kotlin.math.abs(weights[i * nOut + it]) }.thenBy { jitter(i, it) }.thenBy { it })
                for (j in order.take(deficit)) { mask[i * nOut + j] = false; removable[i * nOut + j] = false; retracted++ }
            }

            val vacantPost = LongArray(nOut) { j -> var s = 0L; for (i in 0 until nIn) if (mask[i * nOut + j]) s++; kotlin.math.floor(dendritic[j]).toLong() - s }
            val vacantPre = LongArray(nIn) { i -> var s = 0L; for (j in 0 until nOut) if (mask[i * nOut + j]) s++; kotlin.math.floor(axonal[i]).toLong() - s }
            if (vacantPost.any { it > 0 } && vacantPre.any { it > 0 }) {
                val p = prePositions(l.name); val q = postPositions(l.name)
                var sum = 0.0; var n = 0
                for (k in mask.indices) if (mask[k]) { sum += kotlin.math.abs(weights[k]).toDouble(); n++ }
                val magnitude = if (n > 0) sum / n else 0.01
                val newScale = magnitude * structural.newWeightScale / 1000.0
                val signs = DevStream(seed, "rewire-sign/$epoch/${l.name}")
                for (j in 0 until nOut) {
                    if (vacantPost[j] <= 0) continue
                    val rows = (0 until nIn).filter { vacantPre[it] > 0 && !mask[it * nOut + j] && !(l.recurrent && it == j) }
                    if (rows.isEmpty()) continue
                    val keys = rows.associateWith { i ->
                        val dx = p[i][0] - q[j][0]; val dy = p[i][1] - q[j][1]; val dz = p[i][2] - q[j][2]
                        val kernel = table[minOf(DevStream.isqrt(dx * dx + dy * dy + dz * dz), AetherDevelopment.DMAX.toLong()).toInt()]
                        ((if (demand[i * nOut + j]) 1L else 0L) shl 40) + (kernel shl 16) + jitter(i, j)
                    }
                    val chosen = rows.sortedWith(compareByDescending<Int> { keys.getValue(it) }.thenBy { it }).take(vacantPost[j].toInt())
                    for (i in chosen) {
                        mask[i * nOut + j] = true
                        val sign = if (signs.u16(i.toLong() * nOut + j) < 32768L) 1.0 else -1.0
                        weights[i * nOut + j] = (sign * newScale).toFloat()
                        vacantPre[i]--
                        formed++
                    }
                }
            }
            for (k in mask.indices) {
                b.mask[k] = if (mask[k]) 1f else 0f
                b.weights[k] = if (mask[k]) weights[k] else 0f
                l.strength[k] = if (mask[k]) (if (l.strength[k].toInt() != 0) l.strength[k] else 128.toByte()) else 0
            }
            l.mask = mask
            elements[l.name] = FloatArray(nIn) { axonal[it].toFloat() } to FloatArray(nOut) { dendritic[it].toFloat() }
            perLayer[l.name] = (retracted - before.first).toLong() to (formed - before.second).toLong()
        }
        sleeps++
        calcium.clear()
        if (AetherGrowthTelemetry.active()) AetherGrowthTelemetry.emit(AetherGrowthTelemetry.Event.Rewire(epoch,
            retracted.toLong(), formed.toLong(), perLayer))
        return retracted to formed
    }

    private fun growth(rate: Double, epsilon0: Double): Double {
        val epsilon = maxOf(epsilon0, 1e-6)
        val eta = epsilon * structural.eta / 1000.0
        val xi = (eta + epsilon) / 2.0
        val zeta = (epsilon - eta) / (2.0 * kotlin.math.sqrt(kotlin.math.ln(2.0)))
        val u = (rate - xi) / zeta
        return structural.growthRate * (2.0 * kotlin.math.exp(-(u * u)) - 1.0)
    }

    private fun target(c: AetherConnectome, population: String): Double {
        val region = POPULATION_REGION[population] ?: return decimal(AetherTuning.regionalTargetFallback)
        if (region == "broca") {
            // In double, as Python divides it -- not the Float the homeostasis map holds.
            val neurons = (c.frontalLanguage.brocasArea.layers[0] as LIFCortexLayer).numNeurons
            return decimal(AetherTuning.regionalTargetBrocaNeurons) / neurons
        }
        return c.regionalTargetMap[region]?.let { decimal(it) } ?: decimal(AetherTuning.regionalTargetFallback)
    }

    // ── persistence (inside the connectome save, format 3) ────────────────────────────────

    fun writeTo(out: DataOutputStream) {
        out.writeInt(FORMAT)
        for (s in listOf(genomeSha256, genomeVersion, lineage, geometrySignature)) out.writeUTF(s)
        out.writeLong(seed); out.writeLong(ageDays); out.writeInt(sleeps)
        out.writeInt(knockouts.size); knockouts.forEach { out.writeUTF(it) }
        out.writeInt(trajectory.size); trajectory.forEach { out.writeLong(it) }
        out.writeInt(structural.eta.toInt()); out.writeDouble(structural.growthRate)
        out.writeInt(structural.newWeightScale.toInt()); out.writeInt(structural.lambda.toInt())
        out.writeInt(populations.size)
        for ((name, p) in populations) {
            out.writeUTF(name); out.writeInt(p.x.size)
            for (field in arrayOf(p.x, p.y, p.z, p.hemisphere)) for (v in field) out.writeInt(v.toInt())
            for (v in p.fate) out.writeByte(v)
            for (v in p.depth) out.writeByte(v)
        }
        out.writeInt(layers.size)
        for (l in layers.values) {
            out.writeUTF(l.name); out.writeUTF(l.post); out.writeInt(l.nIn); out.writeInt(l.nOut)
            out.writeInt(l.blocks.size)
            for ((pop, offset, count) in l.blocks) { out.writeUTF(pop); out.writeInt(offset); out.writeInt(count) }
            val bits = packBits(l.mask); out.writeInt(bits.size); out.write(bits)
            out.write(l.strength)
            val e = elements[l.name]
            out.writeBoolean(e != null)
            if (e != null) { e.first.forEach { out.writeFloat(it) }; e.second.forEach { out.writeFloat(it) } }
        }
        out.writeInt(convs.size)
        for ((name, m) in convs) { out.writeUTF(name); out.writeInt(m.size); val bits = packBits(m); out.writeInt(bits.size); out.write(bits) }
        out.writeInt(crossing.size)
        for ((k, v) in crossing) { out.writeUTF(k); out.writeLong(v[0]); out.writeLong(v[1]) }
        out.writeInt(territoryCells.size)
        for ((k, v) in territoryCells) { out.writeUTF(k); out.writeInt(v) }
        out.writeInt(transplants.size)
        for ((pop, donor, salt) in transplants) { out.writeUTF(pop); out.writeUTF(donor); out.writeLong(salt) }
    }

    companion object {
        /** The connectome layer (and which of its matrices) a wiring layer [name] is. */
        fun bindingOf(c: AetherConnectome, name: String): Binding {
        val recurrent = name.endsWith(".recurrent")
        val base = name.removeSuffix(".recurrent")
        val layer = when (base) {
            "visual.dense" -> c.visualCortex.layers[3]
            "temporal.primary_auditory" -> c.temporalLobe.primaryAuditory.layers[0]
            "temporal.wernickes_area" -> c.temporalLobe.wernickesArea.layers[0]
            "vwfa" -> c.vwfaBridge
            "parietal" -> c.integrationLayer
            "hippocampus" -> c.hippocampus
            "executive.layer1" -> c.prefrontalCortex.layers[0]
            "executive.layer2" -> c.prefrontalCortex.layers[1]
            "executive.layer3" -> c.prefrontalCortex.layers[2]
            "amygdala" -> c.amygdala
            "basal_ganglia" -> c.basalGanglia
            "broca" -> c.frontalLanguage.brocasArea.layers[0]
            "cerebellum" -> c.cerebellum
            "motor_strip.dense" -> c.visualMotorStrip.layers[0]
            else -> error("no connectome layer for wiring layer $name")
        } as LIFCortexLayer
        return if (recurrent) {
            val r = layer as RecurrentLIFCortexLayer
            Binding(layer, r.recurrentWeights.data, r.recurrentMask.data, r.recurrentPermanence.data, r.recurrentHebbianTrace.data, true)
        } else Binding(layer, layer.weights.data, layer.synapticMask.data, layer.permanence.data, layer.hebbianTrace.data, false)
        }

        /** 2 added the transplant record; 1 still loads. */
        const val FORMAT = 2
        val SENSORY = setOf("retina_map", "cochlea")
        val POPULATION_REGION = mapOf(
            "v3" to "visual", "a1" to "temporal", "wernicke" to "temporal", "parietal" to "parietal",
            "hippocampus" to "hippocampus", "pfc1" to "executive", "pfc2" to "executive", "pfc3" to "executive",
            "broca" to "broca", "motor_strip" to "motor_strip")

        /** A Float setting as the double its decimal spelling denotes -- the value Python holds. */
        fun decimal(f: Float): Double = f.toString().toDouble()

        fun lineageId(genome: AetherGenome, seed: Long, signature: String): String {
            val text = "${genome.sha256}|$seed|${genome.knockouts.joinToString(",")}|$signature"
            return hex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))).substring(0, 16)
        }

        fun packBits(bits: BooleanArray): ByteArray {
            val out = ByteArray((bits.size + 7) / 8)
            for (i in bits.indices) if (bits[i]) out[i ushr 3] = (out[i ushr 3].toInt() or (0x80 ushr (i and 7))).toByte()
            return out
        }

        fun unpackBits(bytes: ByteArray, size: Int) = BooleanArray(size) { (bytes[it ushr 3].toInt() and (0x80 ushr (it and 7))) != 0 }

        fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

        fun readFrom(input: DataInputStream): AetherWiring {
            val format = input.readInt()
            require(format in 1..FORMAT) { "unsupported wiring format $format" }
            val sha = input.readUTF(); val version = input.readUTF(); val lineage = input.readUTF(); val signature = input.readUTF()
            val seed = input.readLong(); val age = input.readLong(); val sleeps = input.readInt()
            val knockouts = List(input.readInt()) { input.readUTF() }
            val trajectory = List(input.readInt()) { input.readLong() }
            val structural = StructuralParams(input.readInt().toLong(), input.readDouble(), input.readInt().toLong(), input.readInt().toLong())
            val pops = LinkedHashMap<String, Positions>()
            repeat(input.readInt()) {
                val name = input.readUTF(); val n = input.readInt()
                val f = Array(4) { LongArray(n) { input.readInt().toLong() } }
                val fate = IntArray(n) { input.readByte().toInt() }
                val depth = IntArray(n) { input.readByte().toInt() }
                pops[name] = Positions(f[0], f[1], f[2], f[3], fate, depth)
            }
            val layers = LinkedHashMap<String, Layer>()
            val elements = LinkedHashMap<String, Pair<FloatArray, FloatArray>>()
            repeat(input.readInt()) {
                val name = input.readUTF(); val post = input.readUTF(); val nIn = input.readInt(); val nOut = input.readInt()
                val blocks = List(input.readInt()) { Triple(input.readUTF(), input.readInt(), input.readInt()) }
                val bits = ByteArray(input.readInt()).also { input.readFully(it) }
                val strength = ByteArray(nIn * nOut).also { input.readFully(it) }
                layers[name] = Layer(name, post, blocks, nIn, nOut, unpackBits(bits, nIn * nOut), strength)
                if (input.readBoolean()) elements[name] = FloatArray(nIn) { input.readFloat() } to FloatArray(nOut) { input.readFloat() }
            }
            val convs = LinkedHashMap<String, BooleanArray>()
            repeat(input.readInt()) {
                val name = input.readUTF(); val size = input.readInt()
                val bits = ByteArray(input.readInt()).also { input.readFully(it) }
                convs[name] = unpackBits(bits, size)
            }
            val crossing = LinkedHashMap<String, LongArray>()
            repeat(input.readInt()) { crossing[input.readUTF()] = longArrayOf(input.readLong(), input.readLong()) }
            val territory = LinkedHashMap<String, Int>()
            repeat(input.readInt()) { territory[input.readUTF()] = input.readInt() }
            val transplants = if (format >= 2) List(input.readInt()) { Triple(input.readUTF(), input.readUTF(), input.readLong()) } else emptyList()
            return AetherWiring(sha, version, seed, knockouts, signature, lineage, age, pops, layers, convs, trajectory,
                crossing, territory, structural, null, sleeps).also { it.elements.putAll(elements); it.transplants.addAll(transplants) }
        }
    }
}
