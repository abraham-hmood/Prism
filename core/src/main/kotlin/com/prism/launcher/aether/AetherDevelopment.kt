package com.prism.launcher.aether

import com.prism.core.json.JSONObject

/**
 * Phase 0, a brain that wires itself: the Kotlin port of AetherCortex's `brain/development/`
 * (`layout.py`, `growth.py`, `simulator.py`). It grows the same brain as Python, bit for bit, from
 * (genome, seed, geometry): integer arithmetic throughout, every random number from [DevStream],
 * every division on a non-negative dividend unless it says otherwise. The parity fixture
 * (`AetherDevelopmentParityTest`) holds the two ports to identical wiring hashes.
 *
 * Neurons are agents during growth and only then: each growth cone senses its own surroundings and
 * steers, each migrating neuron decides from its own Reelin signal whether to pass. Thinking never
 * uses agents -- the grown wiring is installed as the layers' structural masks and the forward pass
 * stays array arithmetic. See the Python modules for the biology behind each step.
 */
object AetherDevelopment {
    const val Q16 = 65536L
    const val DMAX = 4096
    const val MOTOR_STRIP_UNITS = 4096
    const val V3_MAP = 8
    const val NUCLEUS_GRID = 16
    const val MIN_CORE_CELLS = 4
    val LAYER_NAMES = listOf("L6", "L5", "L4", "L23")

    // ── territories and the protomap ────────────────────────────────────────────────────────

    class Territory(
        val cellX: LongArray, val cellY: LongArray, val cellSize: Long, val kind: String,
        val centre: LongArray? = null, val radius: Long = 0L
    ) {
        val loX: Long; val hiX: Long; val loY: Long; val hiY: Long
        val label0: LongArray; val label1: LongArray

        init {
            require(cellX.isNotEmpty()) { "an area with no territory cannot host neurons" }
            loX = cellX.min(); hiX = cellX.max(); loY = cellY.min(); hiY = cellY.max()
            label0 = LongArray(cellX.size) { (cellX[it] - loX) * 1000 / maxOf(1L, hiX - loX) }
            label1 = LongArray(cellY.size) { (cellY[it] - loY) * 1000 / maxOf(1L, hiY - loY) }
        }

        fun label0Of(x: Long) = (x.coerceIn(loX, hiX) - loX) * 1000 / maxOf(1L, hiX - loX)
        fun label1Of(y: Long) = (y.coerceIn(loY, hiY) - loY) * 1000 / maxOf(1L, hiY - loY)
    }

    class Protomap(genome: AetherGenome) {
        val sheet: Long; val grid: Int; val cell: Long; val midlineOffset: Long; val cortexZ: Long
        val cortical: List<String>
        val areaOfCell: IntArray
        val cellCounts: LinkedHashMap<String, Int>
        private val centreX: LongArray
        private val centreY: LongArray

        init {
            val coords = genome.section("coordinates")
            sheet = coords.getLong("sheet"); grid = coords.getInt("grid"); cell = sheet / grid
            midlineOffset = coords.getLong("midline_offset"); cortexZ = coords.getLong("cortex_z")
            val structures = genome.section("structures")
            val order = genome.section("order")
            cortical = order.getJSONArray("structures").strings().filter { structures.getJSONObject(it).getString("kind") == "cortex" }
            val patterning = order.getJSONArray("genes").strings().filter { genome.geneRole(it) == "patterning" }
            val n = grid
            val cells = n * n
            centreX = LongArray(cells) { (it % n) * cell + cell / 2 }
            centreY = LongArray(cells) { (it / n) * cell + cell / 2 }
            val areas = cortical.size
            val anchorX = LongArray(areas) { structures.getJSONObject(cortical[it]).getJSONArray("sheet").getLong(0) }
            val anchorY = LongArray(areas) { structures.getJSONObject(cortical[it]).getJSONArray("sheet").getLong(1) }
            val weights = Array(cells) { c -> LongArray(areas) { a ->
                val dx = centreX[c] - anchorX[a]; val dy = centreY[c] - anchorY[a]
                100_000_000L / (dx * dx + dy * dy + 400)
            } }
            val wsum = LongArray(cells) { c -> weights[c].sum() }
            val anchorCell = IntArray(areas) { cellOf(anchorX[it], anchorY[it]) }

            fun field(g: AetherGenome, gene: String): LongArray {
                val levels = LongArray(areas) { g.level(gene, cortical[it]) }
                return LongArray(cells) { c -> var s = 0L; for (a in 0 until areas) s += weights[c][a] * levels[a]; s / wsum[c] }
            }
            val genes = patterning.size
            val observed = Array(genes) { field(genome, patterning[it]) }        // [gene][cell]
            val refFields = Array(genes) { field(genome.reference, patterning[it]) }
            val centred = Array(genes) { g -> val mean = observed[g].sum() / cells; LongArray(cells) { observed[g][it] - mean } }
            val refCentred = Array(genes) { g -> val mean = refFields[g].sum() / cells; LongArray(cells) { refFields[g][it] - mean } }
            val code = Array(areas) { a -> LongArray(genes) { g -> refCentred[g][anchorCell[a]] } }
            val templates = Array(areas) { a ->
                var sq = 0L
                for (g in 0 until genes) sq += code[a][g] * code[a][g]
                val norm = maxOf(1L, DevStream.isqrt(sq))
                LongArray(genes) { g -> code[a][g] * 1000 / norm }           // Kotlin truncates, as Python's sign*abs does
            }
            val cost = Array(cells) { c -> LongArray(areas) { a ->
                var s = 0L
                for (g in 0 until genes) s += centred[g][c] * templates[a][g]
                -s
            } }
            areaOfCell = IntArray(cells) { c -> argmin(cost[c]) }
            for (i in 0 until areas) {
                if (areaOfCell.count { it == i } < MIN_CORE_CELLS) {
                    val nearest = (0 until cells).sortedWith(compareBy<Int> { cost[it][i] }.thenBy { it }).take(MIN_CORE_CELLS)
                    for (c in nearest) areaOfCell[c] = i
                }
            }
            cellCounts = LinkedHashMap<String, Int>().also { m -> cortical.forEachIndexed { i, s -> m[s] = areaOfCell.count { it == i } } }
        }

        private fun cellOf(x: Long, y: Long): Int {
            val gx = minOf(grid - 1L, x / cell).toInt()
            val gy = minOf(grid - 1L, y / cell).toInt()
            return gy * grid + gx
        }

        fun territory(structure: String): Territory {
            val index = cortical.indexOf(structure)
            val cells = areaOfCell.indices.filter { areaOfCell[it] == index }
            return Territory(LongArray(cells.size) { centreX[cells[it]] }, LongArray(cells.size) { centreY[cells[it]] }, cell, "cortex")
        }

        fun globalY(hemisphere: Long, localY: Long) = hemisphere * (midlineOffset + sheet - localY)
    }

    fun nucleusTerritory(info: JSONObject): Territory {
        val radius = info.getLong("radius")
        val size = maxOf(1L, (2 * radius) / NUCLEUS_GRID)
        val xs = ArrayList<Long>(); val ys = ArrayList<Long>()
        for (gy in 0 until NUCLEUS_GRID) for (gx in 0 until NUCLEUS_GRID) {
            val ox = gx * size + size / 2 - radius
            val oy = gy * size + size / 2 - radius
            if (ox * ox + oy * oy <= radius * radius) { xs.add(ox); ys.add(oy) }
        }
        val c = info.getJSONArray("centre")
        return Territory(xs.toLongArray(), ys.toLongArray(), size, "nucleus", longArrayOf(c.getLong(0), c.getLong(1), c.getLong(2)), radius)
    }

    // ── populations ─────────────────────────────────────────────────────────────────────────

    class Population(val name: String, val size: Int, val structure: String, val kind: String) {
        var territory: Territory? = null
        var x = LongArray(size); var y = LongArray(size); var z = LongArray(size)
        var hemisphere = LongArray(size) { 1L }
        var label0 = LongArray(size); var label1 = LongArray(size)
        var hasLabel = BooleanArray(size) { true }
        var birth = LongArray(size)
        var fate = IntArray(size) { 3 }
        var depth = IntArray(size) { 3 }
        var depthRank = IntArray(size)
        var field0 = LongArray(0); var field1 = LongArray(0); var melPosition = LongArray(0)
        val isCortex get() = kind == "cortex"
    }

    fun place(p: Population, t: Territory, map: Protomap, seed: Long) {
        p.territory = t
        val stream = DevStream(seed, "place/" + p.name)
        val n = t.cellX.size.toLong()
        for (i in 0 until p.size) {
            val c = stream.below(3L * i, n).toInt()
            val lx = t.cellX[c] - t.cellSize / 2 + stream.below(3L * i + 1, t.cellSize)
            val ly = t.cellY[c] - t.cellSize / 2 + stream.below(3L * i + 2, t.cellSize)
            val h = if (i % 2 == 0) 1L else -1L
            p.hemisphere[i] = h
            p.label0[i] = t.label0Of(lx); p.label1[i] = t.label1Of(ly)
            if (t.kind == "cortex") {
                p.x[i] = lx; p.y[i] = map.globalY(h, ly); p.z[i] = map.cortexZ
            } else {
                val centre = t.centre!!
                p.x[i] = centre[0] + lx; p.y[i] = h * (centre[1] + ly); p.z[i] = centre[2]
            }
        }
    }

    fun laminate(p: Population, genome: AetherGenome, seed: Long) {
        val n = p.size
        val s = p.structure
        val birthStream = DevStream(seed, "birth/" + p.name)
        for (i in 0 until n) p.birth[i] = birthStream.below(i.toLong(), 1_000_000L)
        val order = (0 until n).sortedWith(compareBy<Int> { p.birth[it] }.thenBy { it })
        var weights = longArrayOf(
            genome.level("TBR1", s),
            (genome.level("BCL11B", s) + genome.level("FEZF2", s)) / 2,
            genome.level("RORB", s),
            (genome.level("CUX2", s) + genome.level("SATB2", s)) / 2 + genome.level("ARHGAP11B", s) / 2)
        var total = weights.sum()
        if (total == 0L) { weights = longArrayOf(1, 1, 1, 1); total = 4 }
        val counts = IntArray(4)
        for (k in 0 until 3) counts[k] = (n * weights[k] / total).toInt()
        counts[3] = n - counts[0] - counts[1] - counts[2]
        val byRank = IntArray(n).also { arr -> var r = 0; for (k in 0 until 4) repeat(counts[k]) { arr[r++] = k } }
        for (rank in 0 until n) p.fate[order[rank]] = byRank[rank]

        val ref = genome.reference
        val signal = genome.level("RELN", s) * genome.level("DAB1", s)
        val normal = maxOf(1L, ref.level("RELN", s) * ref.level("DAB1", s))
        val passQ16 = minOf(Q16, Q16 * signal / normal)
        val migrate = DevStream(seed, "migrate/" + p.name)
        val plate = ArrayDeque<Int>()
        for (rank in 0 until n) {
            val neuron = order[rank]
            if (migrate.u16(neuron.toLong()) < passQ16) plate.addLast(neuron) else plate.addFirst(neuron)
        }
        plate.forEachIndexed { k, neuron -> p.depthRank[neuron] = k }
        for (i in 0 until n) p.depth[i] = byRank[p.depthRank[i]]
    }

    // ── growth primitives ───────────────────────────────────────────────────────────────────

    fun kernelTable(lam0: Long): LongArray {
        val lam = maxOf(1L, lam0)
        val ratio = (Q16 * (2 * lam * lam - 2 * lam + 1)) / (2 * lam * lam)
        val table = LongArray(DMAX + 1)
        var value = Q16
        for (d in 0..DMAX) { table[d] = value; value = (value * ratio) shr 16 }
        return table
    }

    fun crossMidline(stream: DevStream, start: LongArray, params: JSONObject, levels: Map<String, Long>, hindbrain: Boolean): BooleanArray {
        val steps = params.getInt("steps")
        val w2 = params.getLong("netrin_width").let { it * it }
        val s2 = params.getLong("slit_width").let { it * it }
        val jitter = params.getLong("jitter")
        val silence = maxOf(0L, 1000L - minOf(1000L, levels["robo3"] ?: 0L))
        val crossed = BooleanArray(start.size)
        for (a in start.indices) {
            var u = start[a]
            for (k in 0 until steps) {
                val netrin = levels.getValue("ntn1") * w2 / (w2 + u * u)
                val attract = (params.getLong("attract_gain") * levels.getValue("dcc")) / 1000 * netrin / 1000
                val toward = (params.getLong("base_speed") + attract) * levels.getValue("gap43") / 1000
                var repel = 0L
                if (hindbrain) {
                    val slit = levels.getValue("slit2") * s2 / (s2 + u * u)
                    repel = (params.getLong("slit_gain") * levels.getValue("robo1")) / 1000 * silence / 1000 * slit / 1000
                }
                val moved = u - toward + repel + stream.signed(a.toLong() * steps + k, jitter)
                if (moved <= 0) { crossed[a] = true; break }
                u = maxOf(moved, 1L)
            }
        }
        return crossed
    }

    class Grid(val t: Territory) {
        val neighbours: Array<IntArray>

        init {
            val where = HashMap<Long, Int>()
            for (i in t.cellX.indices) where[key(t.cellX[i], t.cellY[i])] = i
            neighbours = Array(t.cellX.size) { i ->
                IntArray(8) { j -> where[key(t.cellX[i] + OFFSETS[j][0] * t.cellSize, t.cellY[i] + OFFSETS[j][1] * t.cellSize)] ?: -1 }
            }
        }

        private fun key(x: Long, y: Long) = (x shl 32) xor (y and 0xFFFFFFFFL)

        companion object {
            val OFFSETS = arrayOf(intArrayOf(-1, -1), intArrayOf(0, -1), intArrayOf(1, -1), intArrayOf(-1, 0),
                intArrayOf(1, 0), intArrayOf(-1, 1), intArrayOf(0, 1), intArrayOf(1, 1))
        }
    }

    /** One growth cone descending label mismatch from its entry cell; returns the landing cell. */
    fun land(stream: DevStream, grid: Grid, t0: Long, t1: Long, entry: Int, steps: Int, noise: Long, id: Long): Int {
        val t = grid.t
        val nCells = t.cellX.size.toLong()
        fun cost(c: Int) = if (c < 0) Long.MAX_VALUE
            else kotlin.math.abs(t.label0[c] - t0) + kotlin.math.abs(t.label1[c] - t1) + stream.below(id * nCells + c, noise + 1)
        var current = entry
        var here = cost(current)
        for (step in 0 until steps) {
            val nb = grid.neighbours[current]
            var best = 0
            var bestCost = cost(nb[0])
            for (j in 1 until 8) { val c = cost(nb[j]); if (c < bestCost) { bestCost = c; best = j } }
            if (bestCost < here) { current = nb[best]; here = bestCost } else break
        }
        return current
    }

    fun substep(u: Long, p: Long, substeps: Int): Int {
        for (k in 1..substeps) if (u < p * k / substeps) return k
        return 0
    }

    fun activity(num: Long, fanIn: Long, act: JSONObject): Long {
        if (fanIn <= 0) return 0
        val drive = num / maxOf(1L, fanIn * act.getLong("strength_init"))
        val response = maxOf(drive - act.getLong("threshold"), 0L) * act.getLong("gain") / 256
        return minOf(response, 256L)
    }

    /** One Hebbian event on a post-major strength matrix [post][pre] under fixed per-neuron budgets. */
    fun hebbian(strength: Array<IntArray>, pre: LongArray, post: LongArray, eta: Long, act: JSONObject, budget: LongArray) {
        val rows = pre.indices.filter { pre[it] > 0 }
        if (rows.isEmpty()) return
        val smax = act.getLong("strength_max")
        for (j in post.indices) {
            if (post[j] <= 0) continue
            val row = strength[j]
            for (i in rows) if (row[i] > 0) row[i] = (row[i] + ((post[j] * pre[i] * eta) shr 16)).toInt()
            var total = 0L
            for (v in row) total += v
            val denom = maxOf(total, 1L)
            for (i in row.indices) if (row[i] > 0) row[i] = (row[i].toLong() * budget[j] / denom).coerceIn(1L, smax).toInt()
        }
    }

    // ── the plan: which populations, which layers ───────────────────────────────────────────

    class Block(val pop: String, val offset: Int, val count: Int, val route: String)

    class LayerPlan(val spec: JSONObject, val blocks: List<Block>, val post: String, val nIn: Int, val nOut: Int) {
        val name: String = spec.getString("layer")
        val cls: String = spec.getString("class")
        val recurrent = name.endsWith(".recurrent")
    }

    class Plan(genome: AetherGenome, val geometry: AetherGeometry) {
        val sizes: Map<String, Int>
        val layers: List<LayerPlan>
        val convs: List<Triple<String, JSONObject, Pair<Int, Int>>>

        init {
            val t = AetherTuning
            val audio = t.tokenizerAuditoryDim
            val g = geometry
            sizes = mapOf(
                "retina_map" to V3_MAP * V3_MAP * g.v3Filters, "cochlea" to audio,
                "v3" to g.v3Dim, "a1" to g.temporalDim, "wernicke" to g.temporalDim, "vwfa" to audio,
                "parietal" to g.parietalDim, "hippocampus" to g.hippocampalDim,
                "pfc1" to g.cognitiveDim, "pfc2" to g.cognitiveDim, "pfc3" to g.cognitiveDim,
                "amygdala" to g.amygdalaDim, "striatum" to g.cognitiveDim, "broca" to audio,
                "cerebellum" to t.cerebellumBandHigh - t.cerebellumBandLow, "motor_strip" to MOTOR_STRIP_UNITS)
            val offsets = mapOf("cerebellum_band_low" to t.cerebellumBandLow)
            val projections = genome.array("projections")
            layers = (0 until projections.length()).map { k ->
                val spec = projections.getJSONObject(k)
                val post = spec.getString("post")
                val sources = spec.getJSONArray("sources")
                val blocks = (0 until sources.length()).map { b ->
                    val src = sources.getJSONObject(b)
                    val pop = src.getString("pop")
                    val offset = if (src.has("offset")) offsets.getValue(src.getString("offset")) else 0
                    val count = if (post == "cerebellum") sizes.getValue("cerebellum") else sizes.getValue(pop)
                    Block(pop, offset, count, src.getString("route"))
                }
                LayerPlan(spec, blocks, post, blocks.sumOf { it.count }, sizes.getValue(post))
            }
            val channels = mapOf("visual.conv1" to (3 to g.v1Filters), "visual.conv2" to (g.v1Filters to g.v2Filters),
                "visual.conv3" to (g.v2Filters to g.v3Filters))
            val footprints = genome.section("conv_footprints")
            convs = genome.section("order").getJSONArray("conv_footprints").strings()
                .filter { it in channels }.map { Triple(it, footprints.getJSONObject(it), channels.getValue(it)) }
        }
    }

    // ── growing a brain ─────────────────────────────────────────────────────────────────────

    private fun foxp2Reach(genome: AetherGenome, structure: String): Long {
        val level = genome.level("FOXP2", structure)
        val ref = genome.reference.level("FOXP2", structure)
        return (1000 + level) * 1000 / (1000 + ref)
    }

    private fun makePopulations(genome: AetherGenome, plan: Plan, map: Protomap, seed: Long): LinkedHashMap<String, Population> {
        val structures = genome.section("structures")
        val info = genome.section("populations")
        val pops = LinkedHashMap<String, Population>()
        for (name in genome.section("order").getJSONArray("populations").strings()) {
            val pi = info.getJSONObject(name)
            val p = Population(name, plan.sizes.getValue(name), pi.getString("structure"), pi.getString("kind"))
            pops[name] = p
            when (p.kind) {
                "input" -> placeInput(p, pi, structures.getJSONObject(p.structure), plan)
                "cortex" -> { place(p, map.territory(p.structure), map, seed); laminate(p, genome, seed) }
                else -> place(p, nucleusTerritory(structures.getJSONObject(p.structure)), map, seed)
            }
        }
        return pops
    }

    private fun placeInput(p: Population, info: JSONObject, structure: JSONObject, plan: Plan) {
        val t = AetherTuning
        val c = structure.getJSONArray("centre")
        val n = p.size
        if (info.getString("labels") == "retinotopic") {
            val channels = plan.geometry.v3Filters.toLong()
            val half = V3_MAP / 2L
            p.field0 = LongArray(n); p.field1 = LongArray(n)
            for (i in 0 until n) {
                val h = i / (V3_MAP * channels); val w = (i / channels) % V3_MAP
                p.hemisphere[i] = if (w < half) 1L else -1L
                p.label0[i] = h * 1000 / (V3_MAP - 1)
                p.label1[i] = (if (w < half) half - 1 - w else w - half) * 1000 / (half - 1)
                p.field0[i] = h * 1000 / (V3_MAP - 1); p.field1[i] = w * 1000 / (V3_MAP - 1)
            }
        } else {
            val low = t.articBandLow.toLong()
            val units = maxOf(1, t.articMotorUnits).toLong()
            val high = low + t.speechNMels * units
            p.melPosition = LongArray(n)
            for (i in 0 until n) {
                val tono = i >= low && i < high
                val mel = if (tono) (i - low) / units else 0L
                val unit = if (tono) (i - low) % units else 0L
                p.hemisphere[i] = if (i % 2 == 0) 1L else -1L
                p.label0[i] = mel * 1000 / maxOf(1L, t.speechNMels - 1L)
                p.label1[i] = unit * 1000 / maxOf(1L, units - 1)
                p.hasLabel[i] = tono
                p.melPosition[i] = p.label0[i]
            }
        }
        for (i in 0 until n) { p.x[i] = c.getLong(0); p.y[i] = p.hemisphere[i] * c.getLong(1); p.z[i] = c.getLong(2) }
    }

    private fun crossingLevels(genome: AetherGenome, source: String, hindbrain: Boolean): Map<String, Long> =
        if (hindbrain) listOf("dcc" to "DCC", "gap43" to "GAP43", "ntn1" to "NTN1", "slit2" to "SLIT2", "robo1" to "ROBO1", "robo3" to "ROBO3")
            .associate { (k, gene) -> k to genome.ratio(gene, "URL") }
        else mapOf("dcc" to genome.ratio("DCC", source), "gap43" to genome.ratio("GAP43", source), "ntn1" to genome.ratio("NTN1", "MD"))

    /** Landing positions [s][b] -> (x, y, z) for one source block. */
    private fun growBlock(genome: AetherGenome, layer: LayerPlan, bi: Int, block: Block, pops: Map<String, Population>,
                          map: Protomap, seed: Long, dev: JSONObject, crossing: MutableMap<String, LongArray>): Array<Array<LongArray>> {
        val spec = layer.spec
        val pre = pops.getValue(block.pop); val post = pops.getValue(layer.post)
        val nS = block.count; val branches = spec.getInt("branches")
        val tag = "${layer.name}/$bi"
        val hemi = Array(nS) { s -> LongArray(branches) { pre.hemisphere[block.offset + s] } }
        val route = block.route
        if (route == "bilateral") {
            for (s in 0 until nS) for (b in 0 until branches) hemi[s][b] = if (b % 2 == 0) 1L else -1L
        } else if ((route == "ipsilateral" || route == "local" || route == "pontine") && spec.getLong("commissural") > 0) {
            var share = spec.getLong("commissural")
            if (pre.isCortex && route != "pontine") share = share * genome.ratio("SATB2", pre.structure) / 1000
            val threshold = minOf(Q16, share * Q16 / 1000)
            val intent = DevStream(seed, "intent/$tag")
            val attempt = (0 until nS).filter { intent.u16(it.toLong()) < threshold }
            val hindbrain = route == "pontine"
            val urlY = genome.section("structures").getJSONObject("URL").getJSONArray("centre").getLong(1)
            val start = LongArray(attempt.size) { if (hindbrain) urlY else kotlin.math.abs(pre.y[block.offset + attempt[it]]) }
            val crossed = crossMidline(DevStream(seed, "cross/$tag"), start, dev.getJSONObject("crossing"),
                crossingLevels(genome, pre.structure, hindbrain), hindbrain)
            for ((k, s) in attempt.withIndex()) if (crossed[k]) for (b in 0 until branches) hemi[s][b] = -hemi[s][b]
            val stats = crossing.getOrPut(layer.name) { LongArray(2) }
            stats[0] += attempt.size.toLong(); stats[1] += crossed.count { it }.toLong()
        }

        val prec0 = minOf(1000L, genome.ratio("EPHA4", pre.structure) * genome.ratio("EFNA5", post.structure) / 1000)
        val prec1 = minOf(1000L, genome.ratio("EPHA7", pre.structure) * genome.ratio("EFNA2", post.structure) / 1000)
        val topo = spec.getLong("topography")
        val l1cam = genome.ratio("L1CAM", pre.structure)
        val spread = dev.getLong("branch_spread") * 1000 / maxOf(1L, (l1cam + 1000) / 2)
        val rnd = DevStream(seed, "label/$tag"); val jit = DevStream(seed, "spread/$tag")
        val lander = DevStream(seed, "land/$tag"); val spot = DevStream(seed, "spot/$tag")
        val terr = post.territory!!
        val grid = Grid(terr)
        val gx = LongArray(terr.cellX.size) { if (terr.kind == "cortex") terr.cellX[it] else terr.centre!![0] + terr.cellX[it] }
        val gy = LongArray(terr.cellY.size) { if (terr.kind == "cortex") map.midlineOffset + map.sheet - terr.cellY[it] else terr.centre!![1] + terr.cellY[it] }
        val steps = dev.getInt("descent_steps")
        val size = terr.cellSize
        return Array(nS) { s ->
            val src = block.offset + s
            val labelled = pre.hasLabel[src]
            val str0 = if (labelled) topo * prec0 / 1000 else 0L
            val str1 = if (labelled) topo * prec1 / 1000 else 0L
            val sx = pre.x[src]; val sy = kotlin.math.abs(pre.y[src])
            var entry = 0; var bestD = Long.MAX_VALUE
            for (c in gx.indices) { val d = (sx - gx[c]) * (sx - gx[c]) + (sy - gy[c]) * (sy - gy[c]); if (d < bestD) { bestD = d; entry = c } }
            val noise = dev.getLong("descent_noise_base") + (1000 - minOf(str0, str1)) * dev.getLong("descent_noise_scale") / 1000
            Array(branches) { b ->
                val ab = s.toLong() * branches + b
                val r0 = rnd.below(2 * ab, 1001); val r1 = rnd.below(2 * ab + 1, 1001)
                val t0 = ((str0 * pre.label0[src] + (1000 - str0) * r0) / 1000 + jit.signed(2 * ab, spread)).coerceIn(0L, 1000L)
                val t1 = ((str1 * pre.label1[src] + (1000 - str1) * r1) / 1000 + jit.signed(2 * ab + 1, spread)).coerceIn(0L, 1000L)
                val cell = land(lander, grid, t0, t1, entry, steps, noise, ab)
                val lx = terr.cellX[cell] - size / 2 + spot.below(2 * ab, size)
                val ly = terr.cellY[cell] - size / 2 + spot.below(2 * ab + 1, size)
                val h = hemi[s][b]
                if (terr.kind == "cortex") longArrayOf(lx, map.globalY(h, ly), map.cortexZ)
                else { val c = terr.centre!!; longArrayOf(c[0] + lx, h * (c[1] + ly), c[2]) }
            }
        }
    }

    /** Peters'-rule synaptogenesis for one block: the formation wave per candidate, [s][t] (0 = none). */
    private fun formBlock(genome: AetherGenome, layer: LayerPlan, bi: Int, block: Block, landing: Array<Array<LongArray>>,
                          pops: Map<String, Population>, seed: Long, dev: JSONObject): Array<ByteArray> {
        val spec = layer.spec
        val pre = pops.getValue(block.pop); val post = pops.getValue(layer.post)
        val rules = genome.section("laminar_rules")
        val origin = rules.getJSONObject("origin").getJSONObject(layer.cls)
        val target = rules.getJSONObject("target").getJSONObject(layer.cls)
        val nS = block.count; val nT = post.size; val branches = spec.getInt("branches")
        val o = LongArray(nS) { if (pre.isCortex) origin.getLong(LAYER_NAMES[pre.fate[block.offset + it]]) else 1000L }
        val d = LongArray(nT) { if (post.isCortex) target.getLong(LAYER_NAMES[post.depth[it]]) else 1000L }
        val dRef = LongArray(nT) { if (post.isCortex) target.getLong(LAYER_NAMES[post.fate[it]]) else 1000L }
        val a = if (layer.cls == "corticostriatal")
            (1000 + genome.ratio("CDH8", pre.structure) * genome.ratio("CDH8", post.structure) / 1000) / 2 else 1000L
        val lam = spec.getLong("lambda")
        val reach = foxp2Reach(genome, post.structure)
        val table = kernelTable(lam * reach / 1000)
        val tableRef = kernelTable(lam)
        val selfAvoid = block.pop == layer.post
        val avoidNow = selfAvoid && genome.level("PCDHGC3", post.structure) > 0

        fun dist(p: LongArray, t: Int): Int {
            val dx = p[0] - post.x[t]; val dy = p[1] - post.y[t]; val dz = p[2] - post.z[t]
            return minOf(DevStream.isqrt(dx * dx + dy * dy + dz * dz), DMAX.toLong()).toInt()
        }

        var totalRef = 0L
        for (b in 0 until branches) for (s in 0 until nS) {
            val src = block.offset + s
            for (t in 0 until nT) {
                if (selfAvoid && src == t) continue
                totalRef += tableRef[dist(landing[s][b], t)] * o[s] / 1000 * dRef[t] / 1000
            }
        }
        val peak = spec.getLong("density") * dev.getLong("overproduction") / 1000
        val numerator = nS.toLong() * nT * peak * Q16 / 1000
        val pMax = numerator * Q16 / maxOf(1L, totalRef)
        val substeps = dev.getInt("synaptogenesis_substeps")
        val stream = DevStream(seed, "form/${layer.name}/$bi")
        val formed = Array(nS) { ByteArray(nT) }
        val pairs = nS.toLong() * nT
        for (b in 0 until branches) for (s in 0 until nS) {
            val src = block.offset + s
            for (t in 0 until nT) {
                var q = table[dist(landing[s][b], t)] * o[s] / 1000 * d[t] / 1000 * a / 1000
                if (avoidNow && src == t) q = 0
                val p = minOf(Q16, (q * pMax) shr 16)
                val wave = substep(stream.u16(b * pairs + s.toLong() * nT + t), p, substeps)
                val f = formed[s][t].toInt()
                if (wave > 0 && (f == 0 || wave < f)) formed[s][t] = wave.toByte()
            }
        }

        // Neurotrophic rescue: an under-innervated neuron doubles its reach once, late.
        val floor = nS.toLong() * peak / 1000 / 4
        val starving = (0 until nT).filter { t -> var c = 0L; for (s in 0 until nS) if (formed[s][t] > 0) c++; c < floor }
        if (starving.isNotEmpty()) {
            val wide = kernelTable(2 * lam * reach / 1000)
            val rescue = DevStream(seed, "rescue/${layer.name}/$bi")
            for (b in 0 until branches) for (s in 0 until nS) {
                val src = block.offset + s
                for (t in starving) {
                    var q = wide[dist(landing[s][b], t)] * o[s] / 1000 * d[t] / 1000 * a / 1000
                    if (avoidNow && src == t) q = 0
                    val p = minOf(Q16, (q * pMax) shr 16)
                    if (formed[s][t].toInt() == 0 && rescue.u16(b * pairs + s.toLong() * nT + t) < p) formed[s][t] = substeps.toByte()
                }
            }
        }
        return formed
    }

    private fun convMasks(plan: Plan, seed: Long): LinkedHashMap<String, BooleanArray> {
        val masks = LinkedHashMap<String, BooleanArray>()
        for ((name, spec, channels) in plan.convs) {
            val k = spec.getInt("kernel"); val (cin, cout) = channels
            val stream = DevStream(seed, "footprint/$name")
            val lo = spec.getLong("radius_min"); val hi = spec.getLong("radius_max")
            val radius = LongArray(cout) { lo + stream.below(it.toLong(), hi - lo + 1) }
            val mask = BooleanArray(k * k * cin * cout)
            for (ky in 0 until k) for (kx in 0 until k) {
                val d2 = ((2L * ky - (k - 1)).let { it * it } + (2L * kx - (k - 1)).let { it * it }) * 2500
                for (c in 0 until cin) for (f in 0 until cout) mask[((ky * k + kx) * cin + c) * cout + f] = d2 <= radius[f] * radius[f]
            }
            masks[name] = mask
        }
        return masks
    }

    /** Grows a brain. Deterministic in (genome incl. knockouts, seed, geometry). */
    /**
     * Where every population's neurons sit, without growing anything (`simulator.placement`): a
     * hand-wired brain's axonal delays still need distances. Returns the plan and the populations.
     */
    fun placement(genome: AetherGenome, seed: Long, geometry: AetherGeometry): Pair<Plan, LinkedHashMap<String, Population>> {
        val plan = Plan(genome, geometry)
        return plan to makePopulations(genome, plan, Protomap(genome), seed)
    }

    fun grow(genome: AetherGenome, seed: Long, geometry: AetherGeometry): AetherWiring {
        val dev = genome.section("development")
        val plan = Plan(genome, geometry)
        val map = Protomap(genome)
        val pops = makePopulations(genome, plan, map, seed)
        val crossing = LinkedHashMap<String, LongArray>()
        val watching = AetherGrowthTelemetry.active()     // a viewer only reads: see AetherGrowthTelemetry
        if (watching) observePlacement(seed, pops)

        val formed = LinkedHashMap<String, Array<ByteArray>>()
        for (layer in plan.layers) {
            val parts = layer.blocks.mapIndexed { bi, block ->
                val landing = growBlock(genome, layer, bi, block, pops, map, seed, dev, crossing)
                if (watching) observeAxons(layer, bi, block, pops, landing)
                formBlock(genome, layer, bi, block, landing, pops, seed, dev)
            }
            formed[layer.name] = parts.flatMap { it.toList() }.toTypedArray()
            if (watching) AetherGrowthTelemetry.emit(AetherGrowthTelemetry.Event.Formed(layer.name,
                formed.getValue(layer.name).sumOf { row -> row.count { it > 0 }.toLong() }))
        }
        val substeps = dev.getInt("synaptogenesis_substeps")
        val trajectory = ArrayList<Long>()
        for (k in 1..substeps) trajectory.add(formed.values.sumOf { m -> m.sumOf { row -> row.count { it in 1..k }.toLong() } })
        if (watching) trajectory.forEachIndexed { k, total -> AetherGrowthTelemetry.emit(AetherGrowthTelemetry.Event.Synaptogenesis(k + 1, total)) }

        val act = dev.getJSONObject("activity")
        val s0 = act.getLong("strength_init")
        // Post-major during refinement: budgets and pruning are per receiving neuron.
        val strength = LinkedHashMap<String, Array<IntArray>>()
        val budget = LinkedHashMap<String, LongArray>()
        for (layer in plan.layers) {
            val f = formed.remove(layer.name)!!
            strength[layer.name] = Array(layer.nOut) { j -> IntArray(layer.nIn) { i -> if (f[i][j] > 0) s0.toInt() else 0 } }
            budget[layer.name] = LongArray(layer.nOut) { j -> strength.getValue(layer.name)[j].count { it > 0 } * s0 }
        }

        val eta = plan.layers.associate { layer ->
            val s = pops.getValue(layer.post).structure
            layer.name to act.getLong("eta") * genome.ratio("BDNF", s) / 1000 * foxp2Reach(genome, s) / 1000
        }
        val waves = dev.getJSONObject("waves")
        val retina = pops.getValue("retina_map"); val cochlea = pops.getValue("cochlea")
        val waveStream = DevStream(seed, "waves")
        val level = waves.getLong("level")
        for (e in 0 until waves.getInt("count")) {
            val a = pops.mapValues { LongArray(it.value.size) }
            val c0 = waveStream.below(8L * e, 1001); val c1 = waveStream.below(8L * e + 1, 1001)
            val rMin = waves.getLong("retina_radius_min"); val rMax = waves.getLong("retina_radius_max")
            val r = rMin + waveStream.below(8L * e + 2, rMax - rMin + 1)
            for (i in 0 until retina.size) {
                val d0 = retina.field0[i] - c0; val d1 = retina.field1[i] - c1
                if (d0 * d0 + d1 * d1 <= r * r) a.getValue("retina_map")[i] = level
            }
            val cc = waveStream.below(8L * e + 3, 1001)
            val wMin = waves.getLong("cochlea_width_min"); val wMax = waves.getLong("cochlea_width_max")
            val cw = wMin + waveStream.below(8L * e + 4, wMax - wMin + 1)
            for (i in 0 until cochlea.size) if (cochlea.hasLabel[i] && kotlin.math.abs(cochlea.melPosition[i] - cc) <= cw) a.getValue("cochlea")[i] = level
            for (layer in plan.layers) {
                val pre = LongArray(layer.nIn)
                var row = 0
                for (block in layer.blocks) { val src = a.getValue(block.pop); for (k in 0 until block.count) pre[row++] = src[block.offset + k] }
                val active = pre.indices.filter { pre[it] > 0 }
                val s = strength.getValue(layer.name)
                val fan = budget.getValue(layer.name)
                val response = LongArray(layer.nOut) { j ->
                    var num = 0L
                    for (i in active) num += s[j][i].toLong() * pre[i]
                    activity(num, fan[j] / s0, act)
                }
                val target = a.getValue(layer.post)
                for (j in 0 until layer.nOut) target[j] = if (layer.recurrent) minOf(256L, target[j] + response[j]) else maxOf(target[j], response[j])
                hebbian(s, pre, response, eta.getValue(layer.name), act, budget.getValue(layer.name))
            }
            if (watching) AetherGrowthTelemetry.emit(AetherGrowthTelemetry.Event.Wave(e, longArrayOf(c0, c1, r), longArrayOf(cc, cw), totalSynapses(strength)))
        }
        trajectory.add(totalSynapses(strength))

        val pruning = dev.getJSONObject("pruning")
        for (k in 0 until pruning.getInt("passes")) {
            for (layer in plan.layers) {
                val s = pops.getValue(layer.post).structure
                val complement = (genome.ratio("C1QA", s) + genome.ratio("C3", s)) / 2
                val tag = pruning.getLong("tag_threshold") * complement / 1000
                val engulf = minOf(Q16, pruning.getLong("engulf") * genome.ratio("CX3CR1", s) / 1000 * Q16 / 1000)
                val draw = DevStream(seed, "prune/${layer.name}/$k")
                val m = strength.getValue(layer.name)
                for (j in 0 until layer.nOut) for (i in 0 until layer.nIn) {
                    val v = m[j][i].toLong()
                    if (v > 0 && v < tag && draw.u16(i.toLong() * layer.nOut + j) < engulf) m[j][i] = 0
                }
            }
            trajectory.add(totalSynapses(strength))
            if (watching) AetherGrowthTelemetry.emit(AetherGrowthTelemetry.Event.Pruning(k, trajectory.last()))
        }

        for (layer in plan.layers) {
            val m = strength.getValue(layer.name)
            val post = pops.getValue(layer.post)
            var density = layer.spec.getLong("density")
            if (post.isCortex) density = density * (1000 + Math.floorDiv(genome.ratio("SRGAP2C", post.structure) - 1000, 4L)) / 1000
            val dendrite = DevStream(seed, "dendrite/${layer.post}")
            for (j in 0 until layer.nOut) {
                val keep = (layer.nIn.toLong() * density / 1000) * (600 + dendrite.below(j.toLong(), 801)) / 1000
                val row = m[j]
                val order = row.indices.sortedWith(compareByDescending<Int> { row[it] }.thenBy { it })
                for ((rank, i) in order.withIndex()) if (rank >= keep) row[i] = 0
            }
        }
        trajectory.add(totalSynapses(strength))
        if (watching) AetherGrowthTelemetry.emit(AetherGrowthTelemetry.Event.Capped(trajectory.last(),
            strength.mapValues { (_, m) -> m.sumOf { row -> row.count { it > 0 }.toLong() } }))

        val layers = LinkedHashMap<String, AetherWiring.Layer>()
        for (layer in plan.layers) {
            val m = strength.getValue(layer.name)
            val mask = BooleanArray(layer.nIn * layer.nOut)
            val bytes = ByteArray(layer.nIn * layer.nOut)
            for (i in 0 until layer.nIn) for (j in 0 until layer.nOut) {
                val v = m[j][i]
                mask[i * layer.nOut + j] = v > 0
                bytes[i * layer.nOut + j] = v.toByte()
            }
            layers[layer.name] = AetherWiring.Layer(layer.name, layer.post, layer.blocks.map { Triple(it.pop, it.offset, it.count) },
                layer.nIn, layer.nOut, mask, bytes)
        }
        val structural = genome.section("structural")
        if (watching) AetherGrowthTelemetry.emit(AetherGrowthTelemetry.Event.Done(
            layers.values.sumOf { it.synapses().toLong() }, pops.size, layers.size))
        return AetherWiring(
            genomeSha256 = genome.sha256, genomeVersion = genome.version, seed = seed, knockouts = genome.knockouts,
            geometrySignature = geometry.signature(),
            lineage = AetherWiring.lineageId(genome, seed, geometry.signature()),
            ageDays = dev.getLong("handoff_age_days"),
            populations = pops.mapValues { AetherWiring.Positions(it.value.x, it.value.y, it.value.z, it.value.hemisphere,
                IntArray(it.value.size) { i -> it.value.fate[i] }, IntArray(it.value.size) { i -> it.value.depth[i] }) }
                .let { LinkedHashMap(it) },
            layers = layers, convs = convMasks(plan, seed), trajectory = trajectory,
            crossing = crossing, territoryCells = map.cellCounts,
            structural = AetherWiring.StructuralParams(structural.getLong("eta"), structural.getDouble("growth_rate"),
                structural.getLong("new_weight_scale"), structural.getLong("lambda")),
            populationDetail = pops)
    }

    /**
     * Regrows only the layers in [names] into an existing brain (a transplant's projections): the
     * brain's own neurons, placed where [seed] put them, send new growth cones with every growth and
     * formation draw from [salt]'s streams, and the result is pruned to the adult budget --
     * `simulator.regrow_layers` in Python, bit for bit.
     */
    fun regrowLayers(genome: AetherGenome, seed: Long, geometry: AetherGeometry, names: Set<String>, salt: Long): Map<String, AetherWiring.Layer> {
        val dev = genome.section("development")
        val plan = Plan(genome, geometry)
        val map = Protomap(genome)
        val pops = makePopulations(genome, plan, map, seed)
        val growthSeed = (seed * 1_000_003L + salt * 7919L + 17L) and 0x7FFFFFFFFFFFFFFFL
        val crossing = LinkedHashMap<String, LongArray>()
        val s0 = dev.getJSONObject("activity").getLong("strength_init").toInt()
        val out = LinkedHashMap<String, AetherWiring.Layer>()
        for (layer in plan.layers) {
            if (layer.name !in names) continue
            val formed = layer.blocks.mapIndexed { bi, block ->
                formBlock(genome, layer, bi, block, growBlock(genome, layer, bi, block, pops, map, growthSeed, dev, crossing), pops, growthSeed, dev)
            }.flatMap { it.toList() }.toTypedArray()
            val post = pops.getValue(layer.post)
            var density = layer.spec.getLong("density")
            if (post.isCortex) density = density * (1000 + Math.floorDiv(genome.ratio("SRGAP2C", post.structure) - 1000, 4L)) / 1000
            val dendrite = DevStream(growthSeed, "dendrite/${layer.post}")
            val mask = BooleanArray(layer.nIn * layer.nOut)
            val bytes = ByteArray(layer.nIn * layer.nOut)
            for (j in 0 until layer.nOut) {
                val keep = (layer.nIn.toLong() * density / 1000) * (600 + dendrite.below(j.toLong(), 801)) / 1000
                // All formed synapses start equal, so the strongest-first cap keeps the lowest rows.
                var kept = 0L
                for (i in 0 until layer.nIn) if (formed[i][j] > 0 && kept < keep) {
                    mask[i * layer.nOut + j] = true; bytes[i * layer.nOut + j] = s0.toByte(); kept++
                }
            }
            out[layer.name] = AetherWiring.Layer(layer.name, layer.post, layer.blocks.map { Triple(it.pop, it.offset, it.count) },
                layer.nIn, layer.nOut, mask, bytes)
        }
        return out
    }

    private fun observePlacement(seed: Long, pops: Map<String, Population>) {
        AetherGrowthTelemetry.emit(AetherGrowthTelemetry.Event.Begin(seed, pops.map { (n, p) -> Triple(n, p.structure, p.size) }))
        for ((name, p) in pops) {
            val idx = AetherGrowthTelemetry.sample(p.size, AetherGrowthTelemetry.POINTS_PER_POPULATION)
            AetherGrowthTelemetry.emit(AetherGrowthTelemetry.Event.Placed(name, p.structure, p.size,
                idx.map { i -> longArrayOf(p.x[i], p.y[i], p.z[i], p.depth[i].toLong()) }))
        }
    }

    private fun observeAxons(layer: LayerPlan, bi: Int, block: Block, pops: Map<String, Population>, landing: Array<Array<LongArray>>) {
        val pre = pops.getValue(block.pop)
        val idx = AetherGrowthTelemetry.sample(block.count, AetherGrowthTelemetry.PATHS_PER_BLOCK)
        AetherGrowthTelemetry.emit(AetherGrowthTelemetry.Event.Axons(layer.name, bi, block.pop, layer.post, idx.map { s ->
            val i = block.offset + s
            val end = landing[s][0]
            longArrayOf(pre.x[i], pre.y[i], pre.z[i], end[0], end[1], end[2])
        }))
    }

    private fun totalSynapses(strength: Map<String, Array<IntArray>>) = strength.values.sumOf { m -> m.sumOf { row -> row.count { it > 0 }.toLong() } }

    private fun argmin(values: LongArray): Int {
        var best = 0
        for (i in 1 until values.size) if (values[i] < values[best]) best = i
        return best
    }
}

internal fun com.prism.core.json.JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
