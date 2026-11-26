package com.prism.launcher.aether

import com.prism.launcher.platform.FloatStore

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.reflect.KMutableProperty0

/**
 * The whole brain: the port of AetherCortex's `brain/connectome.py::BrainConnectome`, statement for
 * statement -- the neural pupil, top-down apical feedback, the reading bridge, the phonological
 * loop, salience, neuromodulated attention, theta-gated memory, expert routing, action selection,
 * the preSMA frame projection, the competitive-queuing lexical trace with deletion, the cerebellar
 * motor slice, phoneme -> articulation composition, chunked forwarding with the hippocampal
 * encoding window, articulatory calibration and per-layer homeostasis.
 *
 * Signals flow as [SpikeSequence]s; every regional width comes from [geometry] (see
 * [AetherGeometry]). Held to the Python by `AetherConnectomeParityTest`, which replays a scenario
 * the Python exported with its weights.
 */
class AetherConnectome(
    val visualInputDim: Int = 49152,
    val auditoryInputDim: Int = AetherTuning.tokenizerAuditoryDim,
    val baseThreshold: Float = AetherTuning.connectomeThreshold,
    val geometry: AetherGeometry = AetherGeometry.DEFAULT
) {
    private val g = geometry
    private val t get() = AetherTuning

    val visualCortex = VisualCortex(3, 128, 128, g.v1Filters, g.v2Filters, g.v3Filters, g.v3Dim, threshold = baseThreshold, facilitation = true)
    val temporalLobe = TemporalLobe(auditoryInputDim, g.temporalDim, threshold = baseThreshold, persistence = AetherTuning.temporalPersistence, facilitation = true)
    val vwfaBridge = LIFCortexLayer(g.v3Dim, auditoryInputDim, threshold = AetherTuning.vwfaThreshold, persistence = AetherTuning.vwfaPersistence, facilitation = true)

    private val sensoryHubDim = g.v3Dim + g.temporalDim
    val integrationLayer = RecurrentLIFCortexLayer(sensoryHubDim, g.parietalDim, threshold = baseThreshold, facilitation = true)
    val hippocampus = HippocampalIndexLayer(g.parietalDim, g.hippocampalDim, threshold = AetherTuning.connectomeHippocampusThreshold)
    val prefrontalCortex = ExecutiveFrontalCortex(g.hippocampalDim, g.cognitiveDim, threshold = AetherTuning.prefrontalThreshold, facilitation = true)

    /** The re-entrant working-memory loops: the PFC's and Broca's last output. */
    var prevPfcSpikes = FloatArray(g.cognitiveDim)
    var prevBrocaSpikes = FloatArray(auditoryInputDim)

    val amygdala = SaliencyAmygdalaLayer(sensoryHubDim, g.amygdalaDim)
    val basalGanglia = GatedStriatalLayer(g.cognitiveDim, g.cognitiveDim, threshold = AetherTuning.connectomeBasalGangliaThreshold)
    /** Over Broca's motor slice only -- see CEREBELLUM_BAND_LOW in the source's constants. */
    val cerebellum = CerebellarSmoothCore(AetherTuning.cerebellumBandHigh - AetherTuning.cerebellumBandLow,
        AetherTuning.cerebellumBandHigh - AetherTuning.cerebellumBandLow)

    val frontalLanguage = FrontalLanguageCortex(g.cognitiveDim, auditoryInputDim, threshold = AetherTuning.frontalLanguageThreshold,
        persistence = AetherTuning.frontalLanguagePersistence, facilitation = true)
    val visualMotorStrip = VisualMotorCortex(g.cognitiveDim, 3, 128, 128, threshold = baseThreshold)

    /** Phoneme -> articulation: the composition point, initialised from the analytic tract prior. */
    val phonemeArticulator = LIFCortexLayer(AetherTuning.phonemeBandWidth, AetherTuning.speechNMels * AetherTuning.articMotorUnits,
        threshold = AetherTuning.frontalLanguageThreshold, persistence = AetherTuning.frontalLanguagePersistence).also { layer ->
        AetherPhonemePrior.load()?.let { prior -> if (prior.size == layer.weights.data.size) layer.weights.data.setFrom(prior) }
    }
    /** How much of the articulatory band comes from phonemes rather than straight from upstream. */
    var phonemeArticulationMix = AetherTuning.phonemeArticulationMixStart

    private val initRng = java.util.Random()
    /** preSMA -> Broca: the syllable frame straight into the motor plan, [FRAME_BAND_WIDTH][cognitive]. */
    val presmaProjection = Matrix(AetherTuning.frameBandWidth, g.cognitiveDim).also { m ->
        for (i in m.data.indices) m.data[i] = (initRng.nextGaussian() * 0.1).toFloat()
    }
    /** The lexical queue: what she just said, decaying per slot, and its learned context projection. */
    var recentWords = FloatArray(AetherTuning.wordBandWidth)
    val lexicalContext = Matrix(AetherTuning.wordBandWidth, g.cognitiveDim).also { m ->
        for (i in m.data.indices) m.data[i] = (initRng.nextGaussian() * AetherTuning.lexicalContextInit).toFloat()
    }

    var dopamineLevel = AetherTuning.dopamineInit
    var habituationPupil = AetherTuning.pupilInit
    /** Set by whoever measures it (the source's `last_spike_density`); the forward pass never does. */
    var lastSpikeDensity = 0f

    /**
     * Acetylcholine, norepinephrine, dopamine and serotonin acting on attention, feedback, thalamic
     * selection, rhythms, the salience network, prefrontal routing and plasticity -- the port of
     * `brain/neuromodulation.py`. Off with [AetherTuning.neuromodEnabled] (`--no-neuromodulation`).
     */
    val neuromod = AetherNeuromodulation(sensoryHubDim, g.v3Dim, g.cognitiveDim)

    /** Diagnostics of the last [forward] / [forwardChunked], as the source keeps them. */
    var lastCharEvidence: Array<FloatArray> = emptyArray(); private set
    var lastBrocaInput: Array<FloatArray> = emptyArray(); private set
    var lastBrocaOutput: Array<FloatArray> = emptyArray(); private set

    val regionalThresholdMap: Map<String, KMutableProperty0<Float>> = mapOf(
        "visual" to (visualCortex.layers[0] as ConvLIFCortexLayer)::thresholdVariable,
        "temporal" to (temporalLobe.primaryAuditory.layers[0] as LIFCortexLayer)::thresholdVariable,
        "parietal" to integrationLayer::thresholdVariable,
        "executive" to (prefrontalCortex.layers[0] as LIFCortexLayer)::thresholdVariable,
        "broca" to (frontalLanguage.brocasArea.layers[0] as LIFCortexLayer)::thresholdVariable,
        "hippocampus" to hippocampus::thresholdVariable,
        "motor_strip" to (visualMotorStrip.layers[0] as LIFCortexLayer)::thresholdVariable
    )
    val regionalTargetMap: Map<String, Float> get() = mapOf(
        "visual" to t.regionalTargetVisual, "temporal" to t.regionalTargetTemporal, "parietal" to t.regionalTargetParietal,
        "executive" to t.regionalTargetExecutive,
        // A neuron COUNT, divided by the width this connectome actually has (see the source).
        "broca" to t.regionalTargetBrocaNeurons / (frontalLanguage.brocasArea.layers[0] as LIFCortexLayer).numNeurons.toFloat(),
        "hippocampus" to t.regionalTargetHippocampus, "motor_strip" to t.regionalTargetMotorStrip
    ).mapValues { it.value * rateScale() }

    /**
     * Phase 2: the targets are per FRAME (0.10 = 10 Hz); an AdEx layer measures its rate per
     * membrane step, so each target is rescaled to the same frequency per SIM_DT_MS step.
     */
    private fun rateScale(): Float = if (neuronModel == "adex") AetherCells.ratePerStepScale() else 1f
    val homeostaticDriftRate: Float get() = t.homeostaticDriftRate

    data class RegionalActivity(
        val visual: Float, val temporal: Float, val parietal: Float, val executive: Float,
        val broca: Float, val vwfa: Float, val hippocampus: Float, val motorStrip: Float,
        val cerebellum: Float, val global: Float
    ) {
        fun asMap(): Map<String, Float> = mapOf(
            "visual" to visual, "temporal" to temporal, "parietal" to parietal, "executive" to executive,
            "broca" to broca, "vwfa" to vwfa, "hippocampus" to hippocampus, "motor_strip" to motorStrip,
            "cerebellum" to cerebellum
        )
    }

    data class ForwardResult(
        val responseBroca: SpikeSequence,
        val imaginedVisual: SpikeSequence,
        val internalDensity: Float,
        val regionalActivity: RegionalActivity
    )

    /**
     * One pass of the whole brain (`brain/connectome.py::BrainConnectome.forward`), statement for
     * statement. [processedVision] null = EYES CLOSED: the visual hierarchy stays silent and its
     * convolutions are skipped, as in the source.
     */
    /** Called with each region's output inside [forward], as an electrode records (the biology suite). */
    var probe: ((String, SpikeSequence) -> Unit)? = null

    /** Regions taken out of circuit: "hippocampus", "basal_ganglia", "cerebellum" -- see [forward]. */
    val lesions = HashSet<String>()

    private fun record(region: String, spikes: SpikeSequence) { probe?.invoke(region, spikes) }

    /**
     * Phase 2: "adex" (conductance synapses, delays, physical time) or "lif" (the original current-
     * based neuron). A new brain is AdEx; a checkpoint saved before Phase 2 loads as LIF ([load]).
     */
    var neuronModel: String = AetherTuning.neuronModel
        set(value) { field = value; cellsConfigured = false }
    private var cellsConfigured = false

    /**
     * Phase 3: an AdEx brain's cortical areas (plus the hippocampus and cerebellar nuclei) run as
     * excitatory/inhibitory microcircuits ([AetherMicrocircuit]). A new brain has them; a checkpoint
     * saved before Phase 3 loads without ([load]).
     */
    var microcircuit: Boolean = AetherTuning.microcircuit
        set(value) { field = value; cellsConfigured = false }

    /**
     * Phase 4: the microcircuits' pyramidal cells have apical dendrites (two compartments; feedback
     * on the tuft, BAC bursts, burst-dependent plasticity). A checkpoint saved before Phase 4 loads
     * with point somata ([load]).
     */
    var dendrites: Boolean = AetherTuning.dendrites
        set(value) { field = value; cellsConfigured = false }

    /**
     * Phase 6: the great loops -- thalamic nuclei as populations ([AetherThalamus]), the cognitive and
     * motor cortico-basal ganglia-thalamic loops ([AetherBasalGanglia]) and the cerebellum proper
     * ([AetherCerebellum]). A new microcircuit brain has them; a checkpoint saved before Phase 6 loads
     * with the old subcortex ([load]).
     */
    var loops: Boolean = AetherTuning.loops
        set(value) { field = value; cellsConfigured = false }

    /**
     * Phase 7: memory and evaluation systems -- the hippocampal formation ([AetherHippocampus]), the
     * amygdala's fear and extinction circuits ([AetherAmygdala]), OFC/ACC/vmPFC ([AetherPrefrontal]) and
     * the salience network ([AetherSalience]). A new brain with loops has them; a checkpoint saved before
     * Phase 7 loads without ([load]).
     */
    var memory: Boolean = AetherTuning.memorySystems
        set(value) { field = value; cellsConfigured = false }
    var formation: AetherHippocampus.Formation? = null; private set

    /**
     * Phase 8: sensory systems -- the retina, V1's orientation columns, the ventral (V2, V4, IT) and dorsal
     * (MT, MST, LIP, FEF, SC) streams, A1 core/belt/parabelt over the cochlea's band, the STS's audiovisual
     * phoneme cells and S1 ([AetherSenses]). A new brain with loops has them; a checkpoint saved before
     * Phase 8 loads without ([load]).
     */
    var sensory: Boolean = AetherTuning.sensorySystems
        set(value) { field = value; cellsConfigured = false }
    var senses: AetherSenses? = null; private set

    /**
     * Phase 9: language and motor control -- the dorsal stream (Spt, the arcuate) onto Broca's phoneme band, the ATL
     * hub over IT, the words and sounds heard and touch, DIVA's error maps feeding the speech cerebellum and the
     * articulatory calibration, and M1, premotor cortex, the spinal cord, the saccadic brainstem and the facial
     * nucleus driving the avatar ([AetherLanguageSystem]). A new brain with sensory systems has them; a checkpoint
     * saved before Phase 9 loads without ([load]).
     */
    var languageMotor: Boolean = AetherTuning.languageMotor
        set(value) { field = value; cellsConfigured = false }
    var language: AetherLanguageSystem? = null; private set
    /**
     * Phase 10: neuromodulation as nuclei -- the locus coeruleus, the VTA with the habenula and RMTg, the dorsal raphe,
     * the basal forebrain, the tuberomammillary, orexin and VLPO cells make the levels the attention system reads;
     * adenosine, the HPA axis, the peptides, endocannabinoids and receptor regulation ([AetherChemistry]). A new
     * brain with memory systems has them; a checkpoint saved before Phase 10 loads without ([load]).
     */
    var chemistry: Boolean = AetherTuning.chemistry
        set(value) { field = value; cellsConfigured = false }
    var chem: AetherChemistry? = null; private set
    /**
     * Phase 11: sleep -- a circadian clock (the SCN), the REM switch within sleep, and a night that consolidates
     * (spindle-coupled ripple replay into the neocortical store, NREM downscaling, REM's emotional reprocessing;
     * [AetherSleep]). Needs the chemistry; a checkpoint saved before Phase 11 loads without ([load]).
     */
    var sleepSystem: Boolean = AetherTuning.sleep
        set(value) { field = value; cellsConfigured = false }
    var sleepCircuit: AetherSleep.SleepCircuit? = null; private set
    /** What the last night did ([sleep]): its stages, rhythms, replay, downscaling and REM. */
    var lastNight: AetherSleep.NightReport? = null; private set
    /**
     * Phase 12: a body -- breathing, the heart, the autonomic reflexes, metabolism, water, temperature, the thyroid,
     * melatonin and the cycle ([AetherBody], owned by the chemistry) -- and the insula that predicts it ([AetherInsula]).
     * Needs the clock; a checkpoint saved before Phase 12 loads without ([load]).
     */
    var bodySystem: Boolean = AetherTuning.body
        set(value) { field = value; cellsConfigured = false }
    var insula: AetherInsula? = null; private set
    var grid: AetherHippocampus.GridCells? = null; private set
    var amygdalaCircuit: AetherAmygdala.Circuit? = null; private set
    var pfcParts: AetherPrefrontal.Parts? = null; private set
    var salienceNet: AetherSalience.Network? = null; private set
    /** The body's velocity (m/s) the grid cells path-integrate ([setSelfMotion]). */
    val selfMotion = FloatArray(2)
    /** An aversive US pending for the next pass ([aversive]); ACC's activity for the next pass's STN. */
    var usLevel = 0f; private set
    var accLevel = 0f; private set
    /** The entorhinal pattern of the last pass: the amygdala's context code. */
    var contextCode = FloatArray(0); private set
    private var replayCount = 0L

    /** Phase 6's modules, by name (empty unless [loops] and a microcircuit brain). */
    val thalamus = LinkedHashMap<String, AetherThalamus.Nucleus>()
    val basalLoops = LinkedHashMap<String, AetherBasalGanglia.Loop>()
    val cerebella = LinkedHashMap<String, AetherCerebellum.Module>()
    /** Each nucleus's layer-6 feedback (Hz per sector), from its partner area's previous pass. */
    val loopL6 = LinkedHashMap<String, FloatArray>()
    /** The speech cerebellum's forward-model prediction of her own voice, per mel channel. */
    var predictedHearing = FloatArray(0)
    /** The cognitive cerebellum's prediction of each prefrontal expert's next activity. */
    var expertPrediction = FloatArray(0)

    /** The microcircuits, by layer binding name (`self.microcircuits`). */
    val microcircuits = LinkedHashMap<String, AetherAdex.Micro>()

    /** Whether the weights are still this brain's own random draw (cleared by [load]): see [configureMicrocircuit]. */
    private var freshWeights = true

    /**
     * Makes every layer an AdEx layer with its cell types and axonal delay lines
     * (`configure_cells`) -- or plain LIF again for a LIF brain. Delays come from the grown
     * positions, or for a hand-wired brain from where development would place the neurons (seed 1),
     * one per synapse from distance over conduction velocity, grouped into DELAY_CLASSES lines.
     * Cell types: layer-5 fates and every fifth hippocampal cell intrinsically bursting, the
     * cerebellar stage its own slow type, the rest regular spiking.
     */
    fun configureCells() {
        cellsConfigured = true
        formation = null; grid = null; amygdalaCircuit = null; pfcParts = null; salienceNet = null
        neuromod.structural = false
        // Phase 7: with the hippocampal formation, the index layer is the entorhinal cortex (no latch).
        hippocampus.episodicLatch = !(memory && loops && microcircuit && neuronModel == "adex")
        for (l in allLayers()) when (l) {
            is LIFCortexLayer -> { l.adex = null; l.plastic = null }        // a LIF brain keeps the rate rule
            is ConvLIFCortexLayer -> { l.adex = null; l.plastic = null }
            is DeconvLIFCortexLayer -> l.adex = null
        }
        neuromod.stepMs = null
        microcircuits.clear()
        neuromod.microcircuit = false
        thalamus.clear(); basalLoops.clear(); cerebella.clear(); loopL6.clear()
        neuromod.thalamic = false
        if (neuronModel != "adex") return
        neuromod.stepMs = AetherTuning.simDtMs
        val genome = AetherGenome.load()
        val um = genome.section("coordinates").getDouble("um_per_unit")
        class Pop(val x: LongArray, val y: LongArray, val z: LongArray, val fate: IntArray)
        class Wired(val blocks: List<Triple<String, Int, Int>>, val post: String, val mask: BooleanArray)
        val pops = LinkedHashMap<String, Pop>()
        val layers = LinkedHashMap<String, Wired>()
        val w = wiring
        if (w != null) {
            for ((name, p) in w.populations) pops[name] = Pop(p.x, p.y, p.z, p.fate)
            for ((name, l) in w.layers) layers[name] = Wired(l.blocks, l.post, l.mask)
        } else {
            val (plan, placed) = AetherDevelopment.placement(genome, 1L, geometry)
            for ((name, p) in placed) pops[name] = Pop(p.x, p.y, p.z, p.fate)
            for (lp in plan.layers) {
                val mask = AetherWiring.bindingOf(this, lp.name).mask
                layers[lp.name] = Wired(lp.blocks.map { Triple(it.pop, it.offset, it.count) }, lp.post, BooleanArray(mask.size) { mask[it] > 0.5f })
            }
        }
        fun xyz(p: Pop, offset: Int, count: Int) = Array(count) { k ->
            doubleArrayOf(p.x[offset + k].toDouble(), p.y[offset + k].toDouble(), p.z[offset + k].toDouble())
        }
        fun typesFor(post: String, n: Int): List<String> {
            if (post == "cerebellum") return List(n) { "CB" }
            if (post == "hippocampus") return List(n) { if (it % 5 == 0) "IB" else "RS" }
            val fate = pops[post]?.fate
            if (fate != null && fate.size == n) return List(n) { if (fate[it] == 1) "IB" else "RS" }
            return List(n) { "RS" }
        }
        val ff = HashMap<LIFCortexLayer, List<AetherCells.DelayLine>>()
        val rec = HashMap<LIFCortexLayer, List<AetherCells.DelayLine>>()
        val types = HashMap<LIFCortexLayer, List<String>>()
        for ((name, wl) in layers) {
            val layer = AetherWiring.bindingOf(this, name).layer
            val post = pops.getValue(wl.post)
            val postXyz = xyz(post, 0, post.x.size)
            val preXyz = wl.blocks.flatMap { (pop, offset, count) -> xyz(pops.getValue(pop), offset, count).toList() }.toTypedArray()
            val same = name.endsWith(".recurrent")
            val steps = AetherCells.delaySteps(AetherCells.conductionDelays(preXyz, postXyz, same, um))
            val lines = AetherCells.delayClasses(steps, wl.mask, AetherTuning.delayClasses)
            if (same) rec[layer] = lines else { ff[layer] = lines; types[layer] = typesFor(wl.post, layer.numNeurons) }
        }
        for (l in allLayers()) when (l) {
            is LIFCortexLayer -> l.adex = AetherAdex.Dense(l, types[l] ?: List(l.numNeurons) { "RS" }, ff[l], rec[l])
            is ConvLIFCortexLayer -> l.adex = AetherAdex.Spatial(l.inC, l.inH, l.inW, l.filters, l.outH, l.outW,
                List(l.filters * l.outH * l.outW) { "RS" })
            is DeconvLIFCortexLayer -> l.adex = AetherAdex.Spatial(l.inC, l.inH, l.inW, l.filters, l.outH, l.outW,
                List(l.filters * l.outH * l.outW) { "RS" })
        }
        if (microcircuit) configureMicrocircuit(genome, layers.mapValues { (_, wl) -> Triple(wl.blocks, wl.post, wl.mask) },
            pops.mapValues { it.value.fate }, types)
        if (loops && microcircuit) configureLoops()
        if (memory && loops && microcircuit) configureMemory()
        senses = if (sensory && loops && microcircuit) AetherSenses(g.v3Dim, wiring?.seed ?: t.loopSeed.toLong()) else null
        language = if (languageMotor && senses != null) AetherLanguageSystem(g.v3Dim, g.temporalDim, wiring?.seed ?: t.loopSeed.toLong()) else null
        configureChemistry()
        configurePlasticity()
    }

    /** The cortical partner whose layer-6 cells feed back onto each nucleus (`LOOP_PARTNERS`). */
    private val loopPartners = linkedMapOf("lgn" to "visual.dense", "mgn" to "temporal.primary_auditory",
        "pulvinar" to "parietal", "md" to "executive.layer3", "vavl" to "broca")

    /**
     * Phase 6 (`_configure_loops`): LGN (retina -> V1), MGN (ears -> A1), pulvinar (visual area -> parietal
     * hub), MD (prefrontal -> prefrontal, gated by the cognitive loop's SNr) and VA/VL (prefrontal ->
     * Broca, gated by the motor loop's GPi); cognitive and motor basal ganglia over the prefrontal
     * experts; the speech cerebellum (Broca's motor command and the heard articulatory band; a zone per
     * motor line and per mel channel) and the cognitive one (the prefrontal output; a zone per expert).
     */
    private fun configureLoops() {
        val groups = neuromod.expertOf.copyOf()
        val experts = neuromod.experts
        val seed = wiring?.seed ?: t.loopSeed.toLong()
        val tps = t.trnPerSector
        thalamus["lgn"] = AetherThalamus.Nucleus("lgn", AetherThalamus.imageBlocksChannelMajor(128, 128, 3, t.lgnBlock).copyOf(visualInputDim), tps)
        thalamus["mgn"] = AetherThalamus.Nucleus("mgn", AetherThalamus.bands(auditoryInputDim, t.mgnBand), tps)
        thalamus["pulvinar"] = AetherThalamus.Nucleus("pulvinar", AetherThalamus.bands(g.v3Dim, t.pulvinarBand), tps)
        thalamus["md"] = AetherThalamus.Nucleus("md", groups, tps)
        thalamus["vavl"] = AetherThalamus.Nucleus("vavl", groups, tps)
        basalLoops["cognitive"] = AetherBasalGanglia.Loop("cognitive", groups, experts, seed = seed)
        basalLoops["motor"] = AetherBasalGanglia.Loop("motor", groups, experts, seed = seed + 1)
        val width = t.cerebellumBandHigh - t.cerebellumBandLow
        val artic = t.speechNMels * t.articMotorUnits
        val a0 = t.articBandLow - t.cerebellumBandLow
        // Microzones where there is a teaching signal: each articulatory line, and each mel channel's sound.
        val zones = artic + t.speechNMels
        val m2o = FloatArray((width + artic) * zones)
        for (j in 0 until artic) m2o[(a0 + j) * zones + j] = 1f
        for (k in 0 until t.speechNMels) for (u in 0 until t.articMotorUnits) m2o[(a0 + k * t.articMotorUnits + u) * zones + artic + k] = 1f
        cerebella["speech"] = AetherCerebellum.Module("speech", width + artic, zones, m2o, seed = seed + 2)
        val member = FloatArray(g.cognitiveDim * experts).also { m -> for (j in 0 until g.cognitiveDim) m[j * experts + groups[j]] = 1f }
        cerebella["cognitive"] = AetherCerebellum.Module("cognitive", g.cognitiveDim, experts, member, expansion = t.cbCognitiveExpansion, seed = seed + 3)
        for ((name, n) in thalamus) loopL6[name] = FloatArray(n.nSectors)
        predictedHearing = FloatArray(t.speechNMels)
        expertPrediction = FloatArray(experts)
        neuromod.thalamic = true
        val (tc, trn) = loopCurrents()
        for (n in thalamus.values) n.reset(tc, trn)          // at rest for the brain's arousal
    }

    /** Phase 7 (`_configure_memory`). */
    private fun configureMemory() {
        val seed = wiring?.seed ?: t.loopSeed.toLong()
        val gc = AetherHippocampus.GridCells(seed = seed + 10)
        grid = gc
        formation = AetherHippocampus.Formation("hpc", g.hippocampalDim, gc.n, seed + 11)
        amygdalaCircuit = AetherAmygdala.Circuit("amy", g.v3Dim + g.temporalDim, g.hippocampalDim, seed + 12)
        pfcParts = AetherPrefrontal.Parts("pfc", neuromod.experts, neuromod.experts)
        salienceNet = AetherSalience.Network("sn")
        contextCode = FloatArray(g.hippocampalDim)
        neuromod.structural = true
    }

    /** What a checkpoint keeps of the memory systems (`memory_persisted`). */
    private fun memoryArrays(): List<FloatArray> {
        val f = formation ?: return emptyList()
        return f.persisted() + amygdalaCircuit!!.persisted() + pfcParts!!.persisted()
    }

    /** The body's velocity (m/s): what the grid cells path-integrate (`set_self_motion`). */
    fun setSelfMotion(vx: Float, vy: Float) { selfMotion[0] = vx; selfMotion[1] = vy }

    // ── Phase 10: neuromodulation as nuclei, and the rest of the chemistry ─────────────────────────────

    private fun configureChemistry() {
        neuromod.nuclear = false
        neuromod.chem = null
        chem = null
        sleepCircuit = null
        insula = null
        for (m in microcircuits.values) m.ecb = null
        if (!(chemistry && formation != null && t.neuromodEnabled)) return
        val seed = wiring?.seed ?: t.loopSeed.toLong()
        val c = AetherChemistry("brain", seed + 14, sleepSystem = sleepSystem, body = bodySystem)
        sleepCircuit = if (sleepSystem) AetherSleep.SleepCircuit("brain", seed + 15) else null
        insula = if (c.bodySystem) AetherInsula() else null
        c.drugs = neuromod.drugs
        neuromod.chem = c
        neuromod.nuclear = true
        for (m in microcircuits.values) m.ecb = AetherChemistry.Endocannabinoids(m.n, c)
        chem = c
        c.settle()
    }

    // ── Phase 12: the body ──────────────────────────────────────────────────────────────────────────────

    /** What the brain is telling the body now (`body_commands`): the central amygdala's output, the stress drive,
     * arousal (phasic noradrenaline and orexin above rest) and oxytocin's safety. */
    fun bodyCommands(): Map<String, Double> {
        val c = chem ?: return emptyMap()
        val fear = max(0.0, amygdala.saliencyState.toDouble() - AetherWiring.decimal(t.amygdalaBaselineFear))
        val orx = c.levelOf("orx").toDouble() - AetherChemistry.REST_LEVEL[4].toDouble()
        val arousal = (c.nePhasic.toDouble() + max(orx, 0.0)).coerceIn(0.0, 1.0)
        val safety = AetherNeuromodulation.occupancy(c.oxytocin, t.kdOtr).toDouble()
        return mapOf("fear" to fear, "stress" to neuromod.stress.toDouble(), "arousal" to arousal, "safety" to safety)
    }

    /** The body over a pass's time (`_body_pass`); the insula then predicts what it feels, and its surprise reaches
     * the salience network and the locus coeruleus next pass. */
    private fun bodyPass(seconds: Double, activity: Double = 0.0): Double {
        val c = chem ?: return 0.0
        val body = c.body ?: return 0.0
        val ins = insula ?: return 0.0
        val cmd = bodyCommands()
        val window = min(max(seconds, AetherWiring.decimal(t.bodyPassMinS)), AetherWiring.decimal(t.bodyPassMaxS))
        body.feel(window, fear = cmd["fear"] ?: 0.0, stress = cmd["stress"] ?: 0.0, arousal = cmd["arousal"] ?: 0.0,
            safety = cmd["safety"] ?: 0.0, activity = activity)
        val clock = c.clock ?: return 0.0
        val sal = ins.observe(body.afferents(clock.drive()), AetherInsula.context(clock.hour, c.awake > 0.5f, body.sinceMealS, body.commands))
        if (t.neuromodEnabled) neuromod.lcExtra += (AetherWiring.decimal(t.interoLc) * sal).toFloat()
        avatarState()?.let { AetherPoseBus.publishBody(AetherPoseBus.Body(it.breathRate.toFloat(), it.breathDepth.toFloat(), it.slump.toFloat(), it.flush.toFloat(), it.arousal.toFloat())) }
        return sal
    }

    /** How she feels in her body (`feeling`), or null without one. */
    class Feeling(val arousal: Double, val valence: Double, val surprise: Double, val hunger: Double, val thirst: Double,
                  val temperature: Double, val heartRate: Double, val breathingRate: Double, val bloodPressure: Double,
                  val glucose: Double, val cycleDay: Double)

    fun feeling(): Feeling? {
        val ins = insula ?: return null
        val b = chem?.body ?: return null
        val v = b.vitals
        return Feeling(ins.arousal, ins.valence, ins.salience, b.hunger, b.thirst, b.coreT, v.hr, v.rr, v.map, b.glucose, b.cycleDay)
    }

    /** What Prism's avatar shows of her body (`avatar_state`): breathing, slump, flush; null without a body. */
    fun avatarState(): AetherBody.Avatar? {
        if (insula == null) return null
        val c = chem ?: return null
        return c.body?.avatar(fatigue = c.adenosine.toDouble())
    }

    /** Social contact (a conversation partner heard, touch): oxytocin, and under threat vasopressin. */
    fun social(contact: Float = 1f, threat: Float = 0f) { if (!cellsConfigured) configureCells(); chem?.social(contact, threat) }

    /**
     * A night's sleep. The chemistry's: the VLPO holds the flip-flop, adenosine clears. With Phase 11's sleep system the
     * night is staged (wake, N1-N3, REM) and does what sleep does to memory: the stages' ripples replay the hippocampus
     * into the neocortical store -- those coupled to spindles teaching it -- the slow waves renormalise the day's
     * potentiation, and REM lessens emotional memories' charge ([lastNight]). States per step (1 awake).
     */
    fun sleep(hours: Double = AetherWiring.decimal(t.nucSleepH)): IntArray {
        if (!cellsConfigured) configureCells()
        val c = chem ?: return IntArray(0)
        val states = c.sleep(hours)
        if (c.sleepSystem) lastNight = night(c)
        return states
    }

    private fun night(c: AetherChemistry): AetherSleep.NightReport {
        val report = AetherSleep.nightReport(c.stageTrace, sleepCircuit ?: AetherSleep.SleepCircuit("brain"))
        formation?.let { f ->
            report.replayed = AetherSleep.consolidate(f, report.ripples, report.coupled, seed = replayCount)
            replayCount++
            val fraction = AetherSleep.downscaleFraction(report.swaHours)
            f.downscale(fraction)
            downscalePlastic(fraction)
            report.downscaled = fraction
        }
        amygdalaCircuit?.let { a ->
            report.remDepotentiated = AetherSleep.remDepotentiation(report.remHours, report.remNe)
            a.depotentiate(report.remDepotentiated)
        }
        return report
    }

    /** NREM renormalises the potentiation the day's plasticity added (`_downscale_plastic`): [fraction] of each synapse's
     * early increase in strength is removed (Tononi & Cirelli 2014); depression and late weights stay. */
    private fun downscalePlastic(fraction: Double) {
        if (fraction <= 0.0) return
        val f = fraction.toFloat()
        fun scale(weights: FloatStore, early: FloatStore) {
            for (k in 0 until min(weights.size, early.size)) {
                val e = early[k]
                if (e * Math.signum(weights[k]) > 0f) { weights[k] = weights[k] - f * e; early[k] = e - f * e }
            }
        }
        for (l in allLayers()) when (l) {
            is LIFCortexLayer -> {
                val s = l.plastic ?: continue
                if (s.earlyStore.allocated) scale(l.weights.data, s.early)
                val rec = l as? RecurrentLIFCortexLayer
                if (rec != null && s.recurrent && s.earlyRecStore.allocated) scale(rec.recurrentWeights.data, s.earlyRec)
            }
            is ConvLIFCortexLayer -> {
                val s = l.plastic ?: continue
                scale(FloatStore.wrap(l.weights), s.early)
            }
        }
    }

    fun sleepPressure(): Float = chem?.adenosine ?: 0f

    /** An aversive event (0..1) delivered at the start of the next pass (`aversive`). */
    fun aversive(level: Float) { if (amygdalaCircuit != null) usLevel = level.coerceIn(0f, 1f) }

    private fun amygdalaPass(hub: SpikeSequence): Float {
        val c = amygdalaCircuit!!
        val steps = hub.steps
        val us = FloatArray(steps) { if (it < t.amyUsSteps) usLevel else 0f }
        var mx = 0f
        for (v in contextCode) mx = max(mx, v)
        val ctx = FloatArray(contextCode.size) { contextCode[it] / (mx + 1e-6f) }
        val cem = c.run(Array(steps) { s -> FloatArray(hub.c) { hub[s].data[it].coerceIn(0f, 1f) } }, us, ctx)
        probe?.let { p -> p("amygdala.cem", SpikeSequence(steps, c.n, 1, 1).also { q -> for (s in 0 until steps) cem[s].copyInto(q[s].data) }) }
        usLevel = 0f
        var fear = c.freezing()
        // Phase 10: oxytocin quiets the central nucleus's output, vasopressin raises it.
        chem?.let { fear = (fear * it.fearScale()).coerceIn(0f, 1f) }
        amygdala.saliencyState = max(t.amygdalaBaselineFear, fear)
        return fear
    }

    private fun formationPass(ec: SpikeSequence): SpikeSequence {
        val f = formation!!; val gc = grid!!
        val steps = ec.steps
        val gridRates = gc.run(Array(steps) { selfMotion.copyOf() })
        val theta = if (t.neuromodEnabled) FloatArray(steps) { neuromod.thetaAt(it) } else null
        f.lesions.clear()
        if ("hippocampus" in lesions) f.lesions.add("hippocampus")
        val ecRows = Array(steps) { ec[it].data }
        val sub = f.run(ecRows, gridRates, theta, if (t.neuromodEnabled) neuromod.ach else t.achBase, hippocampus.encodingGate)
        probe?.let { p -> p("hippocampus.ca3", SpikeSequence(steps, f.n, 1, 1).also { q -> for (s in 0 until steps) f.last.getValue("ca3")[s].copyInto(q[s].data) }) }
        val rates = FloatArray(f.nEc) { j -> var s = 0f; for (row in ecRows) s += row[j]; s / steps }
        rates.copyInto(contextCode)
        val recall = f.corticalRecall(rates)
        if (t.neuromodEnabled) neuromod.novelty = f.novelty
        return SpikeSequence(steps, ec.c, 1, 1).also { q ->
            for (s in 0 until steps) for (j in 0 until f.nEc)
                q[s].data[j] = (ecRows[s][j] + sub[s][j] + t.cortexRecallGain * (recall[j] / t.cortexWMax)).coerceIn(0f, 1f)
        }
    }

    private fun evaluationPass(executive: SpikeSequence, fear: Float) {
        val p = pfcParts!!
        val steps = executive.steps
        val groups = thalamus.getValue("md").tcSector
        val experts = neuromod.experts
        val hz = 1000f / AetherCells.dtMs().toFloat()
        val counts = FloatArray(experts).also { c -> for (gi in groups) c[gi] += 1f }
        val state = Array(steps) { s ->
            FloatArray(experts).also { o ->
                for (j in groups.indices) o[groups[j]] += executive[s].data[j]
                for (e in 0 until experts) o[e] = (o[e] / counts[e] * hz / t.cbCogRefHz).coerceIn(0f, 1f)
            }
        }
        // The motor loop's channels compete in this pass (not when the basal ganglia are lesioned).
        val motor = basalLoops["motor"]?.last?.get("d1")?.takeIf { "basal_ganglia" !in lesions && it.size == steps }
        val choices = if (motor == null) state else Array(steps) { s -> FloatArray(experts) { (motor[s][it] * t.pfcChoiceGain).coerceIn(0f, 1f) } }
        val dip = if (t.neuromodEnabled) max(-neuromod.rpe, 0f) else 0f
        p.run(state, choices, dip, fear)
        accLevel = p.accLevel()
        if (t.neuromodEnabled && neuromod.nuclear) {
            // Phase 10: ACC's conflict and the amygdala's fear excite the LC (its next pass); stress drives the PVN;
            // OFC's expected value of the state is the moment's cue for the VTA.
            neuromod.lcExtra = t.accNeGain * accLevel + t.amyNeGain * fear
            neuromod.stress = (fear + usLevel + max(-neuromod.rpe, 0f)).coerceIn(0f, 1f)
            neuromod.cue = max(p.value, 0f)
        } else if (t.neuromodEnabled) neuromod.boostPhasic(t.accNeGain * accLevel + t.amyNeGain * fear)
    }

    private fun saliencePass(hub: SpikeSequence, fear: Float) {
        val steps = hub.steps
        var touch = 0f
        senses?.let { touch = t.somaSalienceGain * it.touchLevel; it.touchLevel = 0f }   // Phase 8: a touch is salient
        // Phase 12: interoceptive surprise is salient (the anterior insula is the salience network's hub).
        val intero = (insula?.salience ?: 0.0).toFloat() * t.interoSalience
        val event = ((if (t.neuromodEnabled) neuromod.lastEvent else 0f) + t.salAcc * accLevel + t.salAmygdala * fear + touch + intero).coerceIn(0f, 1f)
        var total = 0f
        for (s in 0 until steps) for (v in hub[s].data) total += v
        var task = (total / (steps * hub.c) / t.salTaskRef).coerceIn(0f, 1f)
        if (t.neuromodEnabled) task = (task + t.salListen * neuromod.encoding).coerceIn(0f, 1f)
        val external = salienceNet!!.run(FloatArray(steps) { if (it < t.salEventSteps) event else 0f }, FloatArray(steps) { task })
        if (t.neuromodEnabled) neuromod.external = external
    }

    /** Rest or sleep (`replay`): sharp-wave ripples replay what CA3 holds into the neocortical store. */
    fun replay(events: Int = t.replayEvents): Int {
        val f = formation ?: return 0
        val stream = DevStream(replayCount, "brain/replay")
        val steps = t.rippleMs
        val quiet = Array(steps) { FloatArray(f.nEc) }
        val saved = f.learning
        f.learning = false
        for (e in 0 until events) {
            f.reset()
            f.consolidate(f.run(quiet, null, null, 0f, 0f, AetherHippocampus.rippleCue(stream, e, steps, f.n)))
        }
        f.learning = saved
        f.reset()
        replayCount++
        return events
    }

    /** What a checkpoint keeps of the loops (`loops_persisted`): corticostriatal and parallel-fibre weights. */
    private fun loopArrays(): List<FloatStore> =
        basalLoops.keys.sorted().flatMap { basalLoops.getValue(it).persisted().map { a -> FloatStore.wrap(a) } } +
            cerebella.keys.sorted().flatMap { cerebella.getValue(it).persisted() }

    private fun loopCurrents(): Pair<Float, Float> =
        if (t.neuromodEnabled) neuromod.thalamicCurrents()
        else AetherThalamus.neuromodulatoryCurrents(t.achBase, 0.5f * t.neTonicBase)

    private fun rows(seq: SpikeSequence): Array<FloatArray> = Array(seq.steps) { seq[it].data }

    /** One nucleus over a pass, its relays' spikes written into [into] (a sequence [nTc] wide per step). */
    private fun relay(name: String, driver: Array<FloatArray>, into: SpikeSequence, trnDrive: Float? = null, bg: Array<FloatArray>? = null): SpikeSequence {
        val (tc, trn) = loopCurrents()
        val n = thalamus.getValue(name)
        val ext = trnDrive?.let { d -> FloatArray(n.nSectors) { d } }
        n.run(driver, l6 = loopL6[name], trnDrive = ext, bg = bg, nmTc = tc, nmTrn = trn, into = rows(into))
        probe?.invoke("thalamus.$name", into)
        return into
    }

    /**
     * The LGN's relay of [vision]. [inPlace]: [vision] is this pass's own (the retina's output) and
     * nothing reads it again, so the relay writes over it -- each cell's input is read before its
     * output is written, step by step -- instead of allocating a second full-resolution sequence.
     */
    private fun lgn(vision: SpikeSequence, inPlace: Boolean = false): SpikeSequence {
        val into = if (inPlace) vision else SpikeSequence(vision.steps, vision.c, vision.h, vision.w)
        return relay("lgn", Array(vision.steps) { vision[it].data }, into, trnDrive = trnDrive(0))
    }

    private fun mgn(audio: SpikeSequence): SpikeSequence {
        val low = t.articBandLow; val high = low + t.speechNMels * t.articMotorUnits
        val driver = Array(audio.steps) { s ->
            audio[s].data.copyOf().also { a ->
                if (cerebella.isNotEmpty() && high <= a.size)
                    for (k in low until high) a[k] = max(a[k] - t.cbAttenuation * predictedHearing[(k - low) / t.articMotorUnits], 0f)
            }
        }
        return relay("mgn", driver, SpikeSequence(audio.steps, audio.c, 1, 1), trnDrive = trnDrive(1))
    }

    private fun trnDrive(modality: Int): Float? = if (t.neuromodEnabled) neuromod.trnDrive()[modality] else null

    /** After a pass (`_update_layer6`): each nucleus's layer-6 feedback from its partner area's L6 rates. */
    private fun updateLayer6() {
        for ((name, partner) in loopPartners) {
            val m = microcircuits[partner] ?: continue
            val per = AetherThalamus.layer6Rates(m.layer.lastOutputRate, m.mc.eLamina, thalamus.getValue(name).nSectors) ?: continue
            per.copyInto(loopL6.getValue(name))
        }
    }

    private fun basalGangliaOutput(loop: String, cortex: Array<FloatArray>): Array<FloatArray>? {
        if ("basal_ganglia" in lesions) return null
        val bg = basalLoops.getValue(loop)
        bg.lesions.clear()
        if ("stn" in lesions) bg.lesions.add("stn")
        // Phase 7: ACC's conflict and error signal drives the motor loop's STN harder (post-error slowing).
        val hyper = if (loop == "motor" && pfcParts != null) Array(cortex.size) { s -> FloatArray(cortex[s].size) { cortex[s][it] * (1f + t.accStnGain * accLevel) } } else null
        return bg.run(cortex, daTonic = if (t.neuromodEnabled) neuromod.daTonic else t.bgDaRef, hyper = hyper)
    }

    /** The cognitive loop gates MD, whose relays amplify the selected prefrontal ensembles (`_mediodorsal`). */
    private fun mediodorsal(executive: SpikeSequence): SpikeSequence {
        val steps = executive.steps
        val groups = thalamus.getValue("md").tcSector
        val ex = rows(executive)
        val snr = basalGangliaOutput("cognitive", ex)
        val driver = Array(steps) { s -> FloatArray(g.cognitiveDim) { j -> ex[s][j] + t.cbMdGain * expertPrediction[groups[j]] } }
        val md = rows(relay("md", driver, SpikeSequence(steps, g.cognitiveDim, 1, 1), bg = snr))
        val perChannel = FloatArray(neuromod.experts)
        val counts = FloatArray(neuromod.experts)
        for (j in 0 until g.cognitiveDim) {
            var m = 0f
            for (s in 0 until steps) m += md[s][j]
            perChannel[groups[j]] += m / steps; counts[groups[j]] += 1f
        }
        for (e in perChannel.indices) perChannel[e] = perChannel[e] / counts[e]
        return if (t.neuromodEnabled) neuromod.route(executive, perChannel) else executive
    }

    /** The motor loop gates VA/VL, which relay the plan to Broca (`_motor_thalamus`). */
    private fun motorThalamus(executive: SpikeSequence): SpikeSequence {
        val steps = executive.steps
        val n = g.cognitiveDim
        val w = basalGanglia.weights.data; val mask = basalGanglia.synapticMask.data
        val drive = Array(steps) { s ->
            val x = executive[s].data
            FloatArray(n).also { out ->
                for (i in 0 until basalGanglia.inputSize) { val xi = x[i]; if (xi == 0f) continue; val base = i * n
                    for (j in 0 until n) out[j] += xi * (w[base + j] * mask[base + j]) }
                for (j in 0 until n) out[j] = max(out[j], 0f)
            }
        }
        val gpi = basalGangliaOutput("motor", rows(executive))
        return relay("vavl", drive, SpikeSequence(steps, n, 1, 1), bg = gpi)
    }

    /** Broca's motor slice through the speech cerebellum (`_speech_cerebellum`): each line's gain is 1 plus its push-pull zones' learned signal. */
    private fun speechCerebellum(motor: SpikeSequence, audio: SpikeSequence): SpikeSequence {
        val cb = cerebella.getValue("speech")
        val steps = motor.steps
        val width = motor.c
        val units = t.articMotorUnits; val mels = t.speechNMels
        val a0 = t.articBandLow - t.cerebellumBandLow
        val artic = mels * units
        val mossy = Array(steps) { s -> FloatArray(width + artic) { k ->
            (if (k < width) motor[s].data[k] else audio[s].data[t.articBandLow + k - width]).coerceIn(0f, 1f) } }
        val intended = Array(steps) { s -> FloatArray(mels) { m -> var v = 0f; for (u in 0 until units) v += motor[s].data[a0 + m * units + u]; v / units } }
        val heard = Array(steps) { s -> FloatArray(mels) { m -> var v = 0f; for (u in 0 until units) v += audio[s].data[t.articBandLow + m * units + u]; v / units } }
        var meanIntended = 0f
        for (s in 0 until steps) for (m in 0 until mels) meanIntended += intended[s][m]
        meanIntended /= (steps * mels).toFloat()
        val speaking = if (meanIntended > t.cbSpeakingThreshold) 1f else 0f
        // Phase 9: DIVA's error maps tell the olive (auditory: heard against intended; somatosensory: the configuration
        // made against the phonemes' usual one).
        val p0 = t.phonemeBandLow - t.cerebellumBandLow
        val maps = language?.speechErrors(intended, heard,
            Array(steps) { s -> FloatArray(t.phonemeBandWidth) { motor[s].data[p0 + it] } }, speaking)
        val error = Array(steps) { s -> FloatArray(artic + mels) { k ->
            val e = if (k >= artic) speaking * (heard[s][k - artic] - predictedHearing[k - artic])
                else { val m = k / units; if (maps != null) speaking * t.divaErrorGain * maps[s][m] else speaking * (intended[s][m] - heard[s][m]) }
            t.cbErrorGain * e
        } }
        val dcn = cb.run(mossy, error)
        probe?.let { p -> p("cerebellum.speech", SpikeSequence(steps, cb.nZones, 1, 1).also { q -> for (s in 0 until steps) dcn[s].copyInto(q[s].data) }) }
        val learned = cb.signed(dcn)
        for (m in 0 until mels) predictedHearing[m] = t.cbPredScale * max(learned[artic + m], 0f)
        // Each articulatory line's gain; the other motor lines pass on.
        return SpikeSequence(steps, width, 1, 1).also { q ->
            for (s in 0 until steps) for (k in 0 until width) {
                val gain = if (k >= a0 && k < a0 + artic) (1f + learned[k - a0]).coerceIn(0f, t.cbGainMax) else 1f
                q[s].data[k] = motor[s].data[k] * gain
            }
        }
    }

    /** The prefrontal output through the cognitive cerebellum (`_cognitive_cerebellum`). */
    private fun cognitiveCerebellum(executive: SpikeSequence) {
        val cb = cerebella.getValue("cognitive")
        val steps = executive.steps
        val groups = thalamus.getValue("md").tcSector
        val experts = neuromod.experts
        val hz = 1000f / AetherCells.dtMs().toFloat()
        val activity = FloatArray(experts); val counts = FloatArray(experts)
        for (j in 0 until g.cognitiveDim) {
            var m = 0f
            for (s in 0 until steps) m += executive[s].data[j]
            activity[groups[j]] += m / steps; counts[groups[j]] += 1f
        }
        for (e in 0 until experts) activity[e] = activity[e] / counts[e] * hz
        val err = FloatArray(experts) { t.cbErrorGain * (activity[it] / t.cbCogRefHz - expertPrediction[it]) }
        val mossy = Array(steps) { s -> FloatArray(g.cognitiveDim) { executive[s].data[it].coerceIn(0f, 1f) } }
        val learned = cb.signed(cb.run(mossy, Array(steps) { err }))
        for (e in 0 until experts) expertPrediction[e] = max(learned[e], 0f)
    }

    /** Plasticity-related proteins, 0..1: released by a strong dopamine or noradrenaline event (Phase 5). */
    var proteins = 0f
        private set

    /**
     * Phase 5 (`_configure_plasticity`): every AdEx dense layer's synapses learn by timing into
     * eligibility (the hippocampus by its own rule, cortex elsewhere), V1-V3's kernels too; the
     * cerebellum keeps its delta rule.
     */
    private fun configurePlasticity() {
        for (l in allLayers()) when (l) {
            is LIFCortexLayer -> {
                l.plastic = null
                if (l.adex == null || l is CerebellarSmoothCore) continue
                val rule = if (l === hippocampus) "hippocampus" else "cortex"
                l.plastic = AetherPlasticity.Synapses(rule, l.inputSize, l.numNeurons, l is RecurrentLIFCortexLayer, l.adex?.micro?.mc)
            }
            is ConvLIFCortexLayer -> {
                l.plastic = null
                if (l.adex != null && visualCortex.layers.any { it === l })
                    l.plastic = AetherPlasticity.Spatial("cortex", l.inC, l.inH, l.inW, l.filters, l.outH, l.outW, l.kernel, l.stride)
            }
        }
    }

    fun plasticLayers(): List<AetherLayer> = allLayers().filter {
        (it is LIFCortexLayer && it.plastic != null) || (it is ConvLIFCortexLayer && it.plastic != null)
    }

    /**
     * Phase 5 (`_gate_plasticity`): acetylcholine (M1), noradrenaline (beta) and 5-HT2A gate how much
     * of a pass's timing becomes eligibility -- the neuromodulatory plasticity gain at the pass's
     * start. Dopamine is the third factor, applied afterwards by [applyPlasticity].
     */
    private fun gatePlasticity() {
        val gain = if (t.neuromodEnabled) neuromod.plasticityGain() else 1f
        for (l in allLayers()) when (l) {
            is LIFCortexLayer -> l.plastic?.takeIf { it.active }?.gate = gain
            is ConvLIFCortexLayer -> l.plastic?.takeIf { it.active }?.gate = gain
        }
    }

    /** What [setLearning] last set. */
    var learningActive: Boolean = false
        private set

    /** Phase 4 and 5: whether passes feed plasticity (bursts, and every synapse's timing into eligibility). */
    fun setLearning(active: Boolean) {
        learningActive = active
        setBurstPlasticity(active)
        for (l in allLayers()) when (l) {
            is LIFCortexLayer -> l.plastic?.active = active
            is ConvLIFCortexLayer -> l.plastic?.active = active
        }
        // Phase 6: corticostriatal eligibility, and the cerebellum's climbing-fibre learning.
        for (l in basalLoops.values) l.learning = active
        for (c in cerebella.values) c.learning = active
        formation?.learning = active
        amygdalaCircuit?.learning = active
        // Phase 8: IT's trace rule, V4's and the parabelt's competitive learning, the STS's prototypes.
        senses?.let { it.learning = active; it.it.learning = active }
        // Phase 9: the arcuate's babbling, the ATL hub's concepts, the somatosensory targets.
        language?.learning = active
        // Phase 10: the striatal value predictors learning from their dopamine channels.
        chem?.learning = active
    }

    /** The eligible mask of a dense layer's feed-forward synapses: present, gated, and (in a microcircuit) feed-forward eligible. */
    private fun eligibleMask(l: LIFCortexLayer): AetherPlasticity.MaskAt {
        val n = l.numNeurons
        val mc = l.adex?.micro?.mc
        val sm = l.synapticMask.data
        val gate = l.stdpGate
        return if (mc != null) AetherPlasticity.MaskAt { k -> val i = k / n; val j = k - i * n; sm[k] * gate[j] * (mc.ffRow[i] * mc.ffCol[j]) }
        else AetherPlasticity.MaskAt { k -> sm[k] * gate[k % n] }
    }

    /**
     * Phase 5's three-factor step (`apply_plasticity`): phasic dopamine (the reward prediction error)
     * converts every synapse's eligibility into an early change; a large one or a noradrenaline burst
     * releases proteins; inhibitory synapses onto pyramids take their Vogels update; synaptic scaling
     * nudges each cell's feed-forward weights toward its target rate.
     */
    fun applyPlasticity(dopamine: Float? = null) {
        val da = dopamine ?: if (t.neuromodEnabled) neuromod.rpe else dopamineLevel - 1f
        val burst = if (t.neuromodEnabled) neuromod.nePhasic else 0f
        if (da >= t.prpDaThreshold || burst >= t.prpNeThreshold) proteins = 1f
        for (l in allLayers()) when (l) {
            is LIFCortexLayer -> {
                val s = l.plastic ?: continue
                val rec = l as? RecurrentLIFCortexLayer
                AetherPlasticity.apply(s, l.weights.data, eligibleMask(l), l.adex?.dale ?: false, da, t.plasticityRate,
                    rec?.recurrentWeights?.data, rec?.recurrentMask?.data)
                val n = l.numNeurons
                val w = l.weights.data
                for (j in 0 until n) {
                    val scale = 1f + t.synapticScalingRate * (t.bcmTargetHz - s.rate[j]) / t.bcmTargetHz
                    for (i in 0 until l.inputSize) w[i * n + j] = w[i * n + j] * scale
                }
            }
            is ConvLIFCortexLayer -> {
                val s = l.plastic ?: continue
                val wRef = t.plasticityWRef
                for (k in l.weights.indices) {
                    var dw = t.plasticityRate * da * s.elig[k] * wRef * l.synapticMask[k]
                    if (!(l.adex?.dale ?: false) && l.weights[k] < 0f) dw = -dw
                    l.weights[k] += dw; s.early[k] += dw
                }
            }
        }
        // Phase 6: the same prediction error teaches the corticostriatal synapses -- Go (D1) from
        // bursts, NoGo (D2) from dips, under the tonic dopamine that bounds and masks them.
        val tonic = if (t.neuromodEnabled) neuromod.daTonic else t.bgDaRef
        for (loop in basalLoops.values) loop.apply(da, tonic)
    }

    /** Model time passing (`advance_plasticity_time`): eligibility decays, early changes fade or are captured, proteins decay. */
    fun advancePlasticityTime(elapsedMs: Double) {
        for (l in allLayers()) when (l) {
            is LIFCortexLayer -> {
                val s = l.plastic ?: continue
                val rec = l as? RecurrentLIFCortexLayer
                AetherPlasticity.advance(s, l.weights.data, elapsedMs, proteins, l.permanence.data,
                    rec?.recurrentWeights?.data, rec?.recurrentPermanence?.data)
            }
            is ConvLIFCortexLayer -> {
                val s = l.plastic ?: continue
                AetherPlasticity.advanceArrays(FloatStore.wrap(s.elig), s.early, l.weights, elapsedMs, proteins, l.permanence)
            }
        }
        for (loop in basalLoops.values) loop.advance(elapsedMs)
        formation?.advance(elapsedMs)
        amygdalaCircuit?.advance(elapsedMs)
        proteins *= kotlin.math.exp(-elapsedMs / t.prpTauMs).toFloat()
    }

    /** Every plastic layer's early weights, in a fixed order (saved with the checkpoint). */
    private fun plasticityArrays(): List<AetherPlasticity.OnDemand> = allLayers().flatMap { l ->
        when (l) {
            is LIFCortexLayer -> l.plastic?.persisted() ?: emptyList()
            is ConvLIFCortexLayer -> l.plastic?.persisted() ?: emptyList()
            else -> emptyList()
        }
    }

    /**
     * Phase 3 (`_configure_microcircuit`): Dale's principle everywhere, and each cortical area (plus
     * the hippocampus and the cerebellar nuclei) given its interneurons and laminae. An excitatory
     * cell's lamina is its developmental fate. Feed-forward input reaches a cortical area's L4 and L6
     * from the previous area's L2/3 (a subcortical target also takes L5); sensory and subcortical
     * lines reach it whatever their origin. The other dense layers and the spatial ones keep their
     * cells but obey Dale; V1-V3 get PV feature maps.
     */
    private fun configureMicrocircuit(genome: AetherGenome, layers: Map<String, Triple<List<Triple<String, Int, Int>>, String, BooleanArray>>,
                                      fates: Map<String, IntArray>, types: Map<LIFCortexLayer, List<String>>) {
        val mc = AetherMicrocircuit
        val kind = AetherDevelopment.placement(genome, 1L, geometry).second.mapValues { it.value.kind }
        val seed = wiring?.seed ?: 1L
        for (l in allLayers()) when (l) {
            is LIFCortexLayer -> l.adex?.dale = true
            is ConvLIFCortexLayer -> l.adex?.dale = true
            is DeconvLIFCortexLayer -> l.adex?.dale = true
        }
        for (l in visualCortex.layers) if (l is ConvLIFCortexLayer) l.adex?.pv = AetherAdex.SpatialPV(l.outH, l.outW, l.filters)
        // A new brain's long-range weights start as magnitudes, |w| of their random draw (relu alone
        // would leave half of them silent from birth) -- only before any checkpoint has replaced
        // them, whose silent synapses (driven below zero by learning) stay silent.
        val fresh = freshWeights
        if (fresh) for (l in allLayers()) when (l) {
            is LIFCortexLayer -> for (k in l.weights.data.indices) l.weights.data[k] = abs(l.weights.data[k])
            is ConvLIFCortexLayer -> for (k in l.weights.indices) l.weights[k] = abs(l.weights[k])
            is DeconvLIFCortexLayer -> for (k in l.weights.indices) l.weights[k] = abs(l.weights[k])
        }
        freshWeights = false
        for ((name, wl) in layers) {
            if (name.endsWith(".recurrent")) continue
            val (blocks, post, _) = wl
            val layer = AetherWiring.bindingOf(this, name).layer
            val cortical = kind[post] == "cortex"
            val classes = when {
                post == "hippocampus" -> intArrayOf(mc.PV, mc.SST, mc.VIP)
                post == "cerebellum" -> intArrayOf(mc.PV)
                cortical -> intArrayOf(mc.PV, mc.SST, mc.VIP)
                else -> continue
            }
            val fate = fates[post]
            val eLamina = if (cortical && fate != null && fate.size == layer.numNeurons) fate.copyOf() else IntArray(layer.numNeurons) { mc.L23 }
            // Two-compartment pyramids (Phase 4): the apical laminae of cortex and the hippocampus.
            val pyramidal = cortical || post == "hippocampus"
            val dendritic = FloatArray(layer.numNeurons) {
                if (dendrites && pyramidal && (eLamina[it] == mc.L23 || eLamina[it] == mc.L5 || eLamina[it] == mc.L6)) 1f else 0f
            }
            val rows = ArrayList<Int>()
            for ((pop, offset, count) in blocks) {
                val f = fates[pop]
                for (k in 0 until count) rows.add(if (kind[pop] == "cortex" && f != null) f[offset + k] else -1)
            }
            val allowed = if (cortical) intArrayOf(mc.L23) else intArrayOf(mc.L23, mc.L5)
            val ffRow = BooleanArray(rows.size) { rows[it] < 0 || rows[it] in allowed }
            val ffCol = BooleanArray(layer.numNeurons) { !cortical || eLamina[it] == mc.L4 || eLamina[it] == mc.L6 }
            val circuit = AetherMicrocircuit.Circuit(name, layer.inputSize, eLamina, ffRow, ffCol, seed, classes, dendritic)
            val dense = layer.adex ?: continue
            val micro = AetherAdex.Micro(dense, circuit, types[layer] ?: List(layer.numNeurons) { "RS" })
            dense.micro = micro
            microcircuits[name] = micro
            if (fresh && layer is RecurrentLIFCortexLayer) {
                val rw = layer.recurrentWeights.data
                for (k in rw.indices) rw[k] = abs(rw[k])
            }
        }
        if (t.neuromodEnabled) neuromod.microcircuit = true
    }

    /**
     * Phase 3's top-down routes into one area's microcircuit (`_topdown`): the prefrontal output's
     * L5/L6 cells as feedback onto the area's apical layers (suppressed by M2, gated by the pupil as
     * the old feedback was), and attention as drive onto its VIP cells.
     */
    private fun topdown(name: String, currentGate: Float, feedback: Boolean = true) {
        val micro = microcircuits[name] ?: return
        val circuit = micro.mc
        val pfc = prevPfcSpikes
        val scale: Float
        if (t.neuromodEnabled) {
            circuit.vipDrive = neuromod.vipDrive(pfc)
            scale = neuromod.feedbackScale()
        } else {
            var goal = 0f
            for (x in pfc) goal += x.coerceIn(0f, 1f)
            goal /= pfc.size
            circuit.vipDrive = t.attVipGain * t.attTopdownGain * goal
            scale = 1f
        }
        if (feedback) {
            val source = microcircuits["executive.layer3"]?.mc
            val deep = FloatArray(pfc.size) { j ->
                if (source == null || source.eLamina[j] == AetherMicrocircuit.L5 || source.eLamina[j] == AetherMicrocircuit.L6) pfc[j] else 0f
            }
            val fb = padOrTruncate(deep, circuit.nE)
            for (j in 0 until circuit.nE) circuit.feedback[j] = fb[j] * (t.mcFeedbackGain * (1f - currentGate)) * scale
        }
    }

    /**
     * The connectome on the FRAME clock its senses and voice use: one step of the inputs and
     * outputs is one SPEECH_HOP_MS frame (a mel frame, a motor frame, half a text slot).
     *
     * A LIF brain integrates once per frame, as it always has. An AdEx brain runs on the physical
     * clock -- [AetherCells.substeps] steps of SIM_DT_MS per frame -- so a 60-frame utterance lasts
     * 600 ms of membrane, synaptic and axonal time. Across the boundary: each frame's input arrives
     * in its first step (the same spike count and charge); a frame's output spikes are counted and
     * capped at one; the graded evidence is the frame's peak margin, Broca's drive its frame total;
     * density and regional activity come back per frame.
     */
    fun forward(processedVision: SpikeSequence?, processedAudio: SpikeSequence): ForwardResult {
        if (!cellsConfigured) configureCells()
        val k = if (neuronModel == "adex") AetherCells.substeps() else 1
        if (k <= 1) return forwardSteps(processedVision, processedAudio)
        val r = forwardSteps(processedVision?.let { if (senses != null) toStepsShared(it, k) else toSteps(it, k) }, toSteps(processedAudio, k))
        lastBrocaOutput = framesOf(lastBrocaOutput, k, COUNT)
        lastBrocaInput = framesOf(lastBrocaInput, k, SUM)
        lastCharEvidence = framesOf(lastCharEvidence, k, MAX)
        val a = r.regionalActivity
        val kf = k.toFloat()
        val activity = RegionalActivity(a.visual * kf, a.temporal * kf, a.parietal * kf, a.executive * kf, a.broca * kf,
            a.vwfa * kf, a.hippocampus * kf, a.motorStrip * kf, a.cerebellum * kf, a.global * kf)
        return ForwardResult(toFrames(r.responseBroca, k), toFrames(r.imaginedVisual, k), r.internalDensity * kf, activity)
    }

    private fun toSteps(frames: SpikeSequence, k: Int): SpikeSequence {
        val out = SpikeSequence(frames.steps * k, frames.c, frames.h, frames.w)
        for (t in 0 until frames.steps) out[t * k].copyFrom(frames[t])
        return out
    }

    /**
     * [toSteps] for a picture the retina will read ([AetherSenses.retinaPass] takes only each frame's
     * first membrane step): the frames themselves, and between them one shared empty frame. The same
     * values [toSteps] gives, without allocating nine empty pictures in ten -- at a 10:1 membrane
     * clock that was a 118 MB sequence of mostly zeros per pass.
     */
    /**
     * Lets the last pass's per-step records go (microcircuit trains, layer margins, the formation's
     * spikes) before this pass makes its own: each is read only after the pass that wrote it, and
     * holding the old one while the new one is built doubled them at the moment memory is tightest.
     */
    private fun dropPassHistories() {
        for (m in microcircuits.values) m.dropHistory()
        for (l in allLayers()) if (l is LIFCortexLayer) l.dropMargins()
        formation?.last = emptyMap()
    }

    private fun toStepsShared(frames: SpikeSequence, k: Int): SpikeSequence {
        val empty = SpatialFrame(frames.c, frames.h, frames.w)
        return SpikeSequence.ofFrames(frames.c, frames.h, frames.w, Array(frames.steps * k) { s -> if (s % k == 0) frames[s / k] else empty })
    }

    private fun toFrames(steps: SpikeSequence, k: Int): SpikeSequence {
        val frames = steps.steps / k
        val out = SpikeSequence(frames, steps.c, steps.h, steps.w)
        for (t in 0 until frames) {
            val o = out[t].data
            for (s in 0 until k) { val d = steps[t * k + s].data; for (i in o.indices) o[i] += d[i] }
            for (i in o.indices) o[i] = minOf(o[i], 1f)
        }
        return out
    }

    private fun framesOf(steps: Array<FloatArray>, k: Int, how: Int): Array<FloatArray> {
        if (steps.isEmpty()) return steps
        val width = steps[0].size
        return Array(steps.size / k) { t ->
            val o = if (how == MAX) steps[t * k].copyOf() else FloatArray(width)
            for (s in (if (how == MAX) 1 else 0) until k) {
                val d = steps[t * k + s]
                for (i in 0 until width) o[i] = if (how == MAX) maxOf(o[i], d[i]) else o[i] + d[i]
            }
            if (how == COUNT) for (i in 0 until width) o[i] = minOf(o[i], 1f)
            o
        }
    }

    /** One pass on the membrane clock (`forward_steps`): what [forward] runs, step for step. */
    fun forwardSteps(processedVision: SpikeSequence?, processedAudio: SpikeSequence): ForwardResult {
        if (!cellsConfigured) configureCells()
        val steps = processedAudio.steps
        dropPassHistories()
        gatePlasticity()

        // --- Thalamic gating: the neural pupil ---
        val lastActivity = lastSpikeDensity
        if (lastActivity > t.pupilContractTrigger) habituationPupil += t.pupilContractStep
        else if (lastActivity < t.pupilDilateTrigger) habituationPupil -= t.pupilDilateStep
        habituationPupil = habituationPupil.coerceIn(t.pupilMin, t.pupilMax)
        val currentGate = habituationPupil
        val modulated = t.neuromodEnabled
        val prevPfc = prevPfcSpikes

        // --- Vision, and top-down feedback onto it ---
        // Phase 3: the prefrontal L5/L6 feedback lands on the visual area's apical layers before it
        // runs, and attention drives its VIP cells; without microcircuits, feedback is added after.
        val circuits = microcircuits.isNotEmpty()
        if (circuits && processedVision != null) topdown("visual.dense", currentGate)
        val loopsOn = thalamus.isNotEmpty()
        val sv = senses
        var itSpikes: SpikeSequence? = null
        var visualThought = if (processedVision == null) SpikeSequence(steps, g.v3Dim, 1, 1) else {
            // Phase 8: light reaches the LGN as the retina's ganglion-cell spikes, and V1's columns, the
            // ventral stream to IT and the dorsal stream to MT/MST run on the LGN's relays.
            val retinal = if (sv != null) sv.retinaPass(processedVision, if (neuronModel == "adex") AetherCells.substeps() else 1) else processedVision
            val relayed = if (loopsOn) lgn(retinal, inPlace = sv != null) else retinal
            if (sv != null) itSpikes = sv.ventralDorsal(relayed).also { record("visual.it", it) }
            visualCortex.forward(relayed, currentGate)
        }
        val feedbackGate = 1f - currentGate
        if (!circuits) {
            visualThought = if (modulated) neuromod.apical(visualThought, prevPfc, feedbackGate)
                else SpikeSequence.broadcastAdd(visualThought, padOrTruncate(prevPfc, g.v3Dim), t.pfcFeedbackGain * feedbackGate)
        }

        record("visual", visualThought)
        // --- Reading (VWFA), the phonological loop, and comprehension ---
        // Phase 8: the VWFA reads IT's word forms (ventral occipitotemporal cortex).
        val internalVoice = vwfaBridge.forward(itSpikes ?: visualThought, currentGate)
        val audioStream = SpikeSequence(steps, auditoryInputDim, 1, 1)
        val brocaGain = t.brocaFeedbackGain * feedbackGate
        // Phase 6: the ears reach A1 through the MGN, after the forward model's cancellation of her own voice.
        var heardAudio = if (loopsOn) mgn(processedAudio) else processedAudio
        if (sv != null) {
            // Phase 8: A1's tonotopic core replaces the band; the STS's audiovisual phoneme cells join what is heard.
            val (withCore, stsAud) = sv.auditoryCortex(heardAudio)
            heardAudio = sv.stsPass(stsAud, itSpikes, withCore)
        }
        // Phase 9: the dorsal stream -- Spt holds the phonemes heard, the arcuate carries them towards Broca.
        language?.dorsalPass(heardAudio, prevBrocaSpikes, lesions)
        for (s in 0 until steps) {
            val a = heardAudio[s].data; val v = internalVoice[s].data; val o = audioStream[s].data
            for (i in 0 until auditoryInputDim) o[i] = a[i] + v[i] * t.internalVoiceMix + prevBrocaSpikes[i] * brocaGain
        }
        // Phase 3: attention reaches the auditory association area through its VIP cells, set before it runs.
        if (circuits) topdown("temporal.wernickes_area", currentGate, feedback = dendrites)
        var audioThought = temporalLobe.processComprehension(audioStream, habituationGain = currentGate)
        // Phase 9: the ATL hub binds what is seen, heard and felt; its concepts join the sensory hub.
        language?.let { audioThought = it.semanticPass(audioThought, itSpikes, heardAudio, sv?.touchRegions ?: FloatArray(AetherSomatosensory.REGIONS.size), lesions) }
        record("temporal", audioThought)

        // --- Salience, then neuromodulated attention ---
        // Phase 6: the visual area reaches the parietal hub through the pulvinar.
        val hubVisual = (if (loopsOn && processedVision != null) {
            relay("pulvinar", rows(visualThought), SpikeSequence(steps, visualThought.c, 1, 1), trnDrive = trnDrive(0))
        } else visualThought).also { hub ->
            // Phase 8: IT's object cells join the visual half of the sensory hub.
            itSpikes?.let { its -> for (s2 in 0 until steps) { val a = hub[s2].data; val b = its[s2].data
                for (i in a.indices) a[i] = (a[i] + b[i]).coerceIn(0f, 1f) } }
        }
        var sensoryHub = SpikeSequence.concatFeatures(hubVisual, audioThought)
        // Phase 7: the amygdala's circuits on the sensory hub, the entorhinal pattern as context.
        val fear = if (amygdalaCircuit != null) amygdalaPass(sensoryHub) else { amygdala.forward(sensoryHub); 0f }
        if (modulated) {
            val salience = neuromod.observe(sensoryHub, amygdala.saliencyState)
            if (salienceNet != null) saliencePass(sensoryHub, fear)
            sensoryHub = neuromod.attend(sensoryHub, prevPfc, salience, amygdala.saliencyState)
            val recurrent = neuromod.recurrentScale()
            integrationLayer.recurrentScale = recurrent
            hippocampus.recurrentScale = recurrent
            val noise = neuromod.noiseGain()
            integrationLayer.neuromodNoiseGain = noise
            for (layer in prefrontalCortex.layers) if (layer is LIFCortexLayer) layer.neuromodNoiseGain = noise
        }

        // Phase 3: attention reaches the parietal hub through its VIP cells, not as a gain on its input.
        if (circuits) topdown("parietal", currentGate, feedback = dendrites)

        // --- Parietal integration, memory, the executive ---
        record("parietal_input", sensoryHub)
        val integrated = integrationLayer.forward(sensoryHub, currentGate)
        record("parietal", integrated)
        val hippocampalInput = if (modulated) {
            val gain = neuromod.thetaGain(integrated.steps)
            SpikeSequence(integrated.steps, integrated.c, 1, 1).also { out ->
                for (s in 0 until integrated.steps) for (i in out[s].data.indices) out[s].data[i] = integrated[s].data[i] * gain[s]
            }
        } else integrated
        if ("hippocampus" in lesions) {
            // Bilateral hippocampal lesion: no episodic binding, no CA3 recurrence; the relay stays.
            hippocampus.fastWeights.zero(); hippocampus.encodingGate = 0f; hippocampus.recurrentScale = 0f
        }
        val memoryBoosted = hippocampus.forward(hippocampalInput).let { if (formation != null) formationPass(it) else it }
        record("hippocampus", memoryBoosted)
        var executiveDecision = prefrontalCortex.forward(memoryBoosted, currentGate)
        // Phase 3: gamma is the prefrontal circuit's own, measured from this pass.
        if (modulated) microcircuits["executive.layer3"]?.let { neuromod.observeGamma(it.lastLfp) }
        if (basalLoops.isNotEmpty()) executiveDecision = mediodorsal(executiveDecision)
        else if (modulated) executiveDecision = neuromod.route(executiveDecision)
        if (cerebella.isNotEmpty() && "cerebellum" !in lesions) cognitiveCerebellum(executiveDecision)
        record("executive", executiveDecision)

        // --- Action selection and the motor plan ---
        val gatedIntent = when {
            basalLoops.isNotEmpty() -> motorThalamus(executiveDecision).also { if (pfcParts != null) evaluationPass(executiveDecision, fear) }
            "basal_ganglia" in lesions -> executiveDecision
            else -> basalGanglia.forward(executiveDecision)
        }
        record("basal_ganglia", gatedIntent)
        val brocaWidth = auditoryInputDim
        val drive = Array(steps) { s -> FloatArray(g.cognitiveDim) { gatedIntent[s].data[it] * t.basalGangliaOverdrive } }
        // preSMA: the frame, straight from the input to the motor plan.
        val frameLow = t.frameBandLow; val frameHigh = frameLow + t.frameBandWidth
        if (frameHigh <= processedAudio.c) {
            for (s in 0 until steps) {
                val a = processedAudio[s].data
                for (f in 0 until t.frameBandWidth) {
                    val x = a[frameLow + f]
                    if (x == 0f) continue
                    val base = f * g.cognitiveDim
                    for (j in 0 until g.cognitiveDim) drive[s][j] += x * presmaProjection.data[base + j]
                }
            }
        }
        // Competitive queuing: context from what she just said, and deletion of it.
        val wordLow = t.wordBandLow; val wordHigh = wordLow + t.wordBandWidth
        var deletion: FloatArray? = null
        if (wordHigh <= brocaWidth) {
            val context = FloatArray(g.cognitiveDim)
            for (w in 0 until t.wordBandWidth) {
                val x = recentWords[w]
                if (x == 0f) continue
                val base = w * g.cognitiveDim
                for (j in 0 until g.cognitiveDim) context[j] += x * lexicalContext.data[base + j]
            }
            for (s in 0 until steps) for (j in 0 until g.cognitiveDim) drive[s][j] += context[j]
            deletion = FloatArray(brocaWidth).also { d -> for (w in 0 until t.wordBandWidth) d[wordLow + w] = recentWords[w] * t.lexicalSelfInhibition }
        }
        // Phase 9: the arcuate's and the ATL's currents onto the phoneme and word bands (a negative deletion).
        language?.let { lang ->
            val bias = lang.brocaBias(brocaWidth)
            deletion = (deletion ?: FloatArray(brocaWidth)).also { d -> for (i in 0 until brocaWidth) d[i] -= bias[i] }
        }
        val brocaDrive = SpikeSequence(steps, g.cognitiveDim, 1, 1).also { seq -> for (s in 0 until steps) drive[s].copyInto(seq[s].data) }
        val rawResponse = frontalLanguage.processGenerationPrep(brocaDrive, deletion = deletion)

        // --- The cerebellum smooths the motor slice only ---
        val cbLow = t.cerebellumBandLow; val cbHigh = t.cerebellumBandHigh
        val slice = SpikeSequence(steps, cbHigh - cbLow, 1, 1)
        for (s in 0 until steps) System.arraycopy(rawResponse[s].data, cbLow, slice[s].data, 0, cbHigh - cbLow)
        val smoothed = when {
            "cerebellum" in lesions -> slice
            cerebella.isNotEmpty() -> speechCerebellum(slice, processedAudio)
            else -> cerebellum.forward(slice)
        }
        record("cerebellum", smoothed)
        val responseBroca = SpikeSequence(steps, brocaWidth, 1, 1)
        for (s in 0 until steps) {
            System.arraycopy(rawResponse[s].data, 0, responseBroca[s].data, 0, brocaWidth)
            System.arraycopy(smoothed[s].data, 0, responseBroca[s].data, cbLow, cbHigh - cbLow)
        }

        // --- Composition: the phoneme band drives the mouth ---
        val articLow = t.articBandLow; val articHigh = articLow + t.speechNMels * t.articMotorUnits
        val phonLow = t.phonemeBandLow; val phonHigh = phonLow + t.phonemeBandWidth
        if (phonHigh <= brocaWidth) {
            val phonemes = SpikeSequence(steps, t.phonemeBandWidth, 1, 1)
            for (s in 0 until steps) System.arraycopy(responseBroca[s].data, phonLow, phonemes[s].data, 0, t.phonemeBandWidth)
            val phonemeDrive = phonemeArticulator.forward(phonemes)
            val mix = phonemeArticulationMix
            for (s in 0 until steps) for (k in 0 until articHigh - articLow) {
                responseBroca[s].data[articLow + k] = (1f - mix) * responseBroca[s].data[articLow + k] + mix * phonemeDrive[s].data[k]
            }
        }

        record("broca", responseBroca)
        lastBrocaInput = drive
        lastBrocaOutput = Array(steps) { responseBroca[it].data.copyOf() }
        lastCharEvidence = (frontalLanguage.brocasArea.layers[0] as LIFCortexLayer).marginTrace.map { it.copyOf() }.toTypedArray()

        val internalDensity = (SpikeSequence.mean(executiveDecision) + SpikeSequence.mean(visualThought) + SpikeSequence.mean(integrated)) / 3.0f
        val imaginedVisual = if (processedVision == null) SpikeSequence(steps, 49152, 1, 1) else visualMotorStrip.forward(executiveDecision)

        val activity = RegionalActivity(
            visual = SpikeSequence.mean(visualThought), temporal = SpikeSequence.mean(audioThought),
            parietal = SpikeSequence.mean(integrated), executive = SpikeSequence.mean(executiveDecision),
            broca = SpikeSequence.mean(responseBroca), vwfa = SpikeSequence.mean(internalVoice),
            hippocampus = SpikeSequence.mean(memoryBoosted), motorStrip = SpikeSequence.mean(imaginedVisual),
            cerebellum = SpikeSequence.mean(responseBroca), global = internalDensity
        )

        // --- The lexical queue: decay, then add what was just said ---
        if (wordHigh <= brocaWidth) {
            for (w in 0 until t.wordBandWidth) {
                var spoken = 0f
                for (s in 0 until steps) spoken = maxOf(spoken, responseBroca[s].data[wordLow + w])
                recentWords[w] = recentWords[w] * t.lexicalTraceDecay + spoken
            }
        }

        // --- Re-entry ---
        prevPfcSpikes = executiveDecision[executiveDecision.steps - 1].data.copyOf()
        if (modulated) {
            val keep = 1f - neuromod.resetLevel
            for (i in prevPfcSpikes.indices) prevPfcSpikes[i] *= keep
            neuromod.endChunk(executiveDecision.steps)
            chem?.let { c ->
                // Phase 10: the slow chemistry moves on by the pass and the time to the next one.
                val passed = executiveDecision.steps * AetherCells.dtMs() / 1000.0
                var mean = 0.0; var count = 0
                for (s in 0 until executiveDecision.steps) for (x in executiveDecision[s].data) { mean += x; count++ }
                val activity = mean / max(count, 1) * (1000.0 / AetherCells.dtMs()) / max(AetherWiring.decimal(t.cbCogRefHz), 1e-6)
                c.elapse(passed + AetherWiring.decimal(t.nucInterpassS), activity.coerceIn(0.0, 2.0))
                if (insula != null) bodyPass(passed + AetherWiring.decimal(t.nucInterpassS))
            }
        }
        prevBrocaSpikes = responseBroca[responseBroca.steps - 1].data.copyOf()
        if (loopsOn) updateLayer6()

        publishTelemetry(activity)
        return ForwardResult(responseBroca, imaginedVisual, internalDensity, activity)
    }

    /**
     * [forward] in slot-sized slices, so the re-entrant projections close during an utterance
     * (`forward_chunked`). [encodeSlots]: the listening window -- the hippocampus writes inside it
     * and not while she speaks, scaled by salience and acetylcholine. Diagnostics are re-stitched
     * over the whole utterance; regional activity is averaged over chunks.
     */
    fun forwardChunked(vision: SpikeSequence?, audio: SpikeSequence, chunkSteps: Int = AetherTuning.forwardChunkSteps,
                       encodeSlots: Int? = null): ForwardResult {
        val total = audio.steps
        if (chunkSteps >= total) return forward(vision, audio)
        val brocaParts = ArrayList<SpikeSequence>(); val visualParts = ArrayList<SpikeSequence>()
        val evidence = ArrayList<FloatArray>(); val inputs = ArrayList<FloatArray>(); val outputs = ArrayList<FloatArray>()
        var densitySum = 0f
        val sums = FloatArray(10)
        var chunks = 0
        var start = 0
        while (start < total) {
            val end = minOf(start + chunkSteps, total)
            if (encodeSlots != null) {
                val slot = start / maxOf(1, t.textSlotSteps)
                val window = if (slot < encodeSlots) 1f else t.hippocampusEncodeWhileSpeaking
                var strength = 1f + t.hippocampusSalienceGate * amygdala.saliencyState
                if (t.neuromodEnabled) {
                    neuromod.encoding = window
                    strength *= neuromod.encodingMultiplier()
                }
                hippocampus.encodingGate = window * strength.coerceIn(0.5f, 2f)
            }
            val r = forward(vision?.let { slice(it, start, end) }, slice(audio, start, end))
            brocaParts += r.responseBroca; visualParts += r.imaginedVisual
            evidence += lastCharEvidence; inputs += lastBrocaInput; outputs += lastBrocaOutput
            densitySum += r.internalDensity
            val a = r.regionalActivity
            floatArrayOf(a.visual, a.temporal, a.parietal, a.executive, a.broca, a.vwfa, a.hippocampus, a.motorStrip, a.cerebellum, a.global)
                .forEachIndexed { i, v -> sums[i] += v }
            chunks++
            start = end
        }
        lastCharEvidence = evidence.toTypedArray(); lastBrocaInput = inputs.toTypedArray(); lastBrocaOutput = outputs.toTypedArray()
        val n = chunks.toFloat()
        val activity = RegionalActivity(sums[0] / n, sums[1] / n, sums[2] / n, sums[3] / n, sums[4] / n, sums[5] / n,
            sums[6] / n, sums[7] / n, sums[8] / n, sums[9] / n)
        return ForwardResult(concat(brocaParts), concat(visualParts), densitySum / n, activity)
    }

    private fun slice(seq: SpikeSequence, from: Int, to: Int): SpikeSequence =
        SpikeSequence(to - from, seq.c, seq.h, seq.w).also { out -> for (s in from until to) out[s - from].copyFrom(seq[s]) }

    private fun concat(parts: List<SpikeSequence>): SpikeSequence {
        val first = parts[0]
        val out = SpikeSequence(parts.sumOf { it.steps }, first.c, first.h, first.w)
        var k = 0
        for (p in parts) for (s in 0 until p.steps) out[k++].copyFrom(p[s])
        return out
    }

    /**
     * Supervised motor calibration of the articulatory band -- the cerebellar delta rule
     * (`calibrate_articulation`): dW[i, j] = lr * mean_t(pre[t, i] * (target[t, j] - actual[t, j]))
     * over the articulatory band, skipped for a sample with no acoustic reference. Returns the mean
     * absolute error over the band.
     */
    fun calibrateArticulation(target: SpikeSequence, learningRate: Float = AetherTuning.articCalibrationLr): Float {
        val pre = lastBrocaInput; val post = lastBrocaOutput
        if (pre.isEmpty() || post.isEmpty()) return 0f
        val layer = frontalLanguage.brocasArea.layers[0] as LIFCortexLayer
        val low = t.articBandLow
        val high = minOf(low + t.speechNMels * t.articMotorUnits, layer.numNeurons)
        val steps = minOf(pre.size, post.size, target.steps)
        var speakable = false
        for (s in 0 until steps) for (j in low until high) if (target[s].data[j] > 0f) speakable = true
        var errSum = 0f
        val error = Array(steps) { s -> FloatArray(layer.numNeurons).also { e ->
            for (j in low until high) e[j] = target[s].data[j] - post[s][j]
        } }
        val lang = language
        if (lang != null && low + t.speechNMels * t.articMotorUnits <= layer.numNeurons) {
            // Phase 9: the error is the auditory error map's output -- its cells compare, on the 1 ms clock, the sound meant
            // with the sound made, per mel channel; their signed rate is the climbing-fibre error.
            val units = t.articMotorUnits
            val perMel = { x: (Int) -> FloatArray -> Array(steps) { s -> FloatArray(t.speechNMels) { m -> var v = 0f
                for (u in 0 until units) v += x(s)[low + m * units + u]; v / units } } }
            val k = if (neuronModel == "adex") AetherCells.substeps() else 1
            val signed = lang.calibrationError(perMel { post[it] }, perMel { target[it].data }, k)
            for (s in 0 until steps) for (m in 0 until t.speechNMels) for (u in 0 until units) error[s][low + m * units + u] = signed[s][m]
        }
        for (s in 0 until steps) for (j in 0 until layer.numNeurons) errSum += kotlin.math.abs(error[s][j])
        if (speakable) {
            val pairs = maxOf(steps, 1).toFloat()
            for (i in 0 until layer.inputSize) {
                for (j in low until high) {
                    var acc = 0f
                    for (s in 0 until steps) acc += pre[s][i] * error[s][j]
                    val idx = i * layer.numNeurons + j
                    layer.weights.data[idx] += learningRate * (acc / pairs) * layer.synapticMask.data[idx]
                }
            }
        }
        return errSum / (steps * layer.numNeurons).toFloat()
    }

    private fun padOrTruncate(v: FloatArray, width: Int): FloatArray = FloatArray(width) { if (it < v.size) v[it] else 0f }

    private fun publishTelemetry(activity: RegionalActivity) {
        val tel = AetherTelemetry
        tel.phase = "generating"
        tel.live = true
        tel.dopamine = dopamineLevel
        tel.setActivity(AetherTelemetry.Region.VISUAL, activity.visual)
        tel.setActivity(AetherTelemetry.Region.VWFA, activity.vwfa)
        tel.setActivity(AetherTelemetry.Region.TEMPORAL, activity.temporal)
        tel.setActivity(AetherTelemetry.Region.PARIETAL, activity.parietal)
        tel.setActivity(AetherTelemetry.Region.HIPPOCAMPUS, activity.hippocampus)
        tel.setActivity(AetherTelemetry.Region.EXECUTIVE, activity.executive)
        tel.setActivity(AetherTelemetry.Region.BASAL_GANGLIA, activity.executive)
        tel.setActivity(AetherTelemetry.Region.BROCA, activity.broca)
        tel.setActivity(AetherTelemetry.Region.CEREBELLUM, activity.cerebellum)
        tel.setActivity(AetherTelemetry.Region.MOTOR_STRIP, activity.motorStrip)
        tel.setActivity(AetherTelemetry.Region.AMYGDALA, amygdala.saliencyState)

        tel.setTraffic(AetherTelemetry.Pathway.VISUAL_VWFA, activity.vwfa)
        tel.setTraffic(AetherTelemetry.Pathway.VWFA_TEMPORAL, activity.vwfa)
        tel.setTraffic(AetherTelemetry.Pathway.VISUAL_PARIETAL, activity.visual)
        tel.setTraffic(AetherTelemetry.Pathway.TEMPORAL_PARIETAL, activity.temporal)
        tel.setTraffic(AetherTelemetry.Pathway.PARIETAL_AMYGDALA, amygdala.saliencyState)
        tel.setTraffic(AetherTelemetry.Pathway.PARIETAL_HIPPOCAMPUS, activity.parietal)
        tel.setTraffic(AetherTelemetry.Pathway.HIPPOCAMPUS_EXECUTIVE, activity.hippocampus)
        tel.setTraffic(AetherTelemetry.Pathway.EXECUTIVE_BASAL_GANGLIA, activity.executive)
        tel.setTraffic(AetherTelemetry.Pathway.BASAL_GANGLIA_BROCA, activity.broca)
        tel.setTraffic(AetherTelemetry.Pathway.BROCA_CEREBELLUM, activity.cerebellum)
        tel.setTraffic(AetherTelemetry.Pathway.EXECUTIVE_MOTOR_STRIP, activity.motorStrip)
        tel.commit()
    }

    /**
     * Every layer of a region, not just its first: each layer regulates ITSELF from its own
     * measured output rate (`regional_layer_map`), so sensor and actuator sit on the same stage.
     */
    private val regionalLayerMap: Map<String, List<AetherLayer>> = mapOf(
        "visual" to visualCortex.layers.toList(),
        "temporal" to temporalLobe.layers.toList(),
        "parietal" to listOf(integrationLayer),
        "executive" to prefrontalCortex.layers.toList(),
        "broca" to frontalLanguage.layers.toList(),
        "hippocampus" to listOf(hippocampus),
        "motor_strip" to visualMotorStrip.layers.toList()
    )

    /**
     * Per-layer intrinsic-excitability regulation (`apply_homeostatic_regulation`): too loud ->
     * threshold up, too quiet -> down, clipped. As in the source, a layer whose forward does not
     * record a rate reads 0 and drifts down; the deconvolutions keep no rate and are skipped.
     * [activity] is accepted for callers and telemetry; it does not drive the loop.
     */
    @Suppress("UNUSED_PARAMETER")
    fun applyHomeostaticRegulation(activity: RegionalActivity) {
        val targets = regionalTargetMap
        for ((region, layers) in regionalLayerMap) {
            val target = targets[region] ?: t.regionalTargetFallback
            for (layer in layers) {
                when (layer) {
                    is ConvLIFCortexLayer -> layer.thresholdVariable = regulated(layer.thresholdVariable, layer.lastOutRate, target)
                    is LIFCortexLayer -> layer.thresholdVariable = regulated(layer.thresholdVariable, layer.meanOutputRate, target)
                    else -> {}
                }
            }
        }
    }

    private fun regulated(current: Float, rate: Float, target: Float): Float {
        val drift = ((rate - target) * homeostaticDriftRate).coerceIn(-t.homeostaticDriftClip, t.homeostaticDriftClip)
        return (current + drift).coerceIn(t.regionalThresholdFloor, t.regionalThresholdCeiling)
    }

    fun allLayers(): List<AetherLayer> {
        val layers = ArrayList<AetherLayer>()
        layers.addAll(visualCortex.layers)
        layers.addAll(temporalLobe.layers)
        layers.add(vwfaBridge)
        layers.add(integrationLayer)
        layers.add(hippocampus)
        layers.addAll(prefrontalCortex.layers)
        layers.add(amygdala)
        layers.add(basalGanglia)
        layers.add(cerebellum)
        layers.addAll(frontalLanguage.layers)
        layers.addAll(visualMotorStrip.layers)
        layers.add(phonemeArticulator)
        return layers
    }

    fun updateHebbianTraces() {
        for (l in allLayers()) l.updateHebbianTrace()
        // A grown brain's calcium trace for the next sleep's structural plasticity.
        wiring?.recordActivity(this)
    }

    /** What this brain grew from its genome (Phase 0); null for a hand-wired brain. */
    var wiring: AetherWiring? = null
        private set

    /**
     * Grows this brain's wiring from the genome and installs it -- what a NEW Aether does at birth.
     * [seed] 0 draws a fresh one, so every new brain is an individual; it is recorded in the wiring
     * and saved with the model. [knockouts] switch genes off for an experiment.
     */
    fun develop(seed: Long = 0L, knockouts: List<String> = emptyList(), genome: AetherGenome = AetherGenome.load(),
                scaleWeights: Boolean = true): AetherWiring {
        val g = if (knockouts.isEmpty()) genome else genome.withKnockouts(knockouts)
        val s = if (seed != 0L) seed else (java.security.SecureRandom().nextInt() and 0x7FFFFFFF).toLong().coerceAtLeast(1L)
        return AetherDevelopment.grow(g, s, geometry).also { adoptWiring(it, scaleWeights) }
    }

    /**
     * A brand-new Aether wires itself (Phase 0). Its seed is kept in [seedFile] beside the weights,
     * so until the first save carries the grown wiring every launch regrows the SAME individual
     * rather than a new one each time.
     */
    fun beBorn(seedFile: java.io.File): AetherWiring {
        val kept = runCatching { seedFile.readText().trim().toLong() }.getOrNull()?.takeIf { it != 0L }
        val seed = kept ?: (java.security.SecureRandom().nextInt() and 0x7FFFFFFF).toLong().coerceAtLeast(1L).also { s ->
            runCatching { seedFile.parentFile?.mkdirs(); seedFile.writeText(s.toString()) }
        }
        // A genome rebuilt from BrainSpan beside the weights (AetherGenomeBuilder) takes precedence.
        return develop(seed, genome = AetherGenome.loadPreferred(seedFile.parentFile ?: java.io.File(".")))
    }

    /** Installs an already-grown wiring (a parity fixture, a reload). */
    fun adoptWiring(w: AetherWiring, scaleWeights: Boolean) {
        w.applyTo(this, scaleWeights)
        wiring = w
        // The delay lines follow the grown positions and masks.
        cellsConfigured = false
    }

    /**
     * One sleep's synaptic remodelling. A grown brain follows Butz & van Ooyen's homeostatic element
     * rule ([AetherWiring.rewire]); a hand-wired one keeps the old threshold prune then grow.
     * Returns (removed, formed).
     */
    fun structuralPlasticity(): Pair<Int, Int> = wiring?.rewire(this) ?: (prune() to grow())

    fun applyStdp(learningRate: Float = t.stdpLearningRate, decay: Float = t.stdpDecay, metabolicTax: Float = t.stdpMetabolicTax) {
        // An AdEx brain learns by Phase 5's three-factor rules; a LIF brain keeps this rate rule.
        if (plasticLayers().isNotEmpty()) { applyPlasticity(); return }
        // Three-factor plasticity: dopamine multiplies every update; ACh, phasic NE and 5-HT2A scale it too.
        val lr = if (t.neuromodEnabled) learningRate * neuromod.plasticityGain() else learningRate
        for (l in allLayers()) l.applyStdp(lr, decay, metabolicTax, dopamineLevel)
    }

    /**
     * Phase 4: whether forward passes accumulate burst-dependent plasticity (Payeur et al. 2021) on
     * the two-compartment layers. Off by default (it costs a pass's worth of outer products); the
     * biological trainer switches it on.
     */
    fun setBurstPlasticity(active: Boolean) {
        if (!cellsConfigured) configureCells()
        for (m in microcircuits.values) m.bdspActive = active
    }

    /**
     * Applies and clears the burst-dependent plasticity accumulated since the last call on the
     * feed-forward synapses onto two-compartment cells: potentiation where a cell burst more than
     * its running burst probability predicts, depression where it burst less. Scaled, like STDP, by
     * the neuromodulatory plasticity gain.
     */
    fun applyBurstPlasticity(learningRate: Float = t.bdspRate) {
        val lr = if (t.neuromodEnabled) learningRate * neuromod.plasticityGain() else learningRate
        for (m in microcircuits.values) if (m.bdspActive) m.applyBurstPlasticity(lr)
    }

    /** How the last step went, as a dopamine level (1 = as expected). */
    fun reportOutcome(reward: Float) {
        if (t.neuromodEnabled) {
            neuromod.observeOutcome(reward)
            pfcParts?.let { p ->
                if (chem != null) {
                    // Phase 10: the prediction error is the VTA's; OFC learns the outcome's hedonic value (liking).
                    p.learn(neuromod.lastLiking - 1f)
                    aversive(max(-neuromod.rpe - t.amyUsThreshold, 0f) * t.amyUsGain)
                } else {
                    // Phase 7: OFC's value of the state replaces the running average in the prediction error;
                    // a large negative surprise is aversive (the amygdala's US on the next pass).
                    val delta = p.learn(reward - 1f)
                    neuromod.rpe = delta
                    aversive(max(-delta - t.amyUsThreshold, 0f) * t.amyUsGain)
                }
            }
        }
    }

    fun prune(threshold: Float = t.pruneThreshold): Int = allLayers().sumOf { it.prune(threshold) }
    fun grow(threshold: Float = t.growThreshold): Int = allLayers().sumOf { it.grow(threshold) }

    /**
     * Experimental ANN-baseline-conversion feature (see `AetherAnnBaseline`): rescales every
     * weight/bias array by [scale], equivalent to having constructed with `initStddev * scale`.
     * Reuses [AetherAkef.exportNamed], whose tensors write back into the layers. Call ONLY immediately
     * after construction, on a connectome that has never been trained.
     */
    fun applyCalibratedInitScale(scale: Float) {
        // The source scales get_variables(), which the amygdala (an observer, never trained) is not in.
        for (tensor in AetherAkef.exportNamed(this)) {
            if (tensor.name.startsWith("amygdala.")) continue
            // Scaled, then written back: a placed layer's tensor reads as a copy (see NamedTensor).
            val values = tensor.data
            for (i in values.indices) values[i] *= scale
            tensor.assign(values)
        }
    }

    /**
     * Experimental (--attention-cooccurrence-prior): blends Broca's output-weight COLUMNS toward
     * each other for character pairs the teacher's attention relates, then restores each column's
     * norm -- direction only, never magnitude. Mirrors `apply_cooccurrence_prior`. Call ONLY
     * immediately after construction, as [applyCalibratedInitScale].
     */
    fun applyCooccurrencePrior(cooccurrence: Map<Pair<Int, Int>, Float>, strength: Float = 0.3f) {
        if (cooccurrence.isEmpty()) return
        val weights = (frontalLanguage.brocasArea.layers[0] as LIFCortexLayer).weights
        val rows = weights.rows
        val cols = weights.cols

        fun columnNorm(m: Matrix, j: Int): Float {
            var sumSq = 0f
            for (i in 0 until rows) { val v = m[i, j]; sumSq += v * v }
            return kotlin.math.sqrt(sumSq)
        }

        val originalNorms = FloatArray(cols) { j -> columnNorm(weights, j) }
        // A heap scratch copy, not a Matrix: a Matrix is placed by AetherStore, and Prism Swap's
        // brain mapping only grows -- a full-size temporary per call would use it up.
        val updated = weights.data.copyOf()
        fun upd(i: Int, j: Int) = updated[i * cols + j]
        fun setUpd(i: Int, j: Int, v: Float) { updated[i * cols + j] = v }

        for ((pair, pairStrength) in cooccurrence) {
            val (a, b) = pair
            if (a == b || a < 0 || b < 0 || a >= cols || b >= cols) continue
            val blend = (strength * pairStrength).coerceIn(0f, strength)
            for (i in 0 until rows) {
                val wa = weights[i, a]
                val wb = weights[i, b]
                setUpd(i, b, (1f - blend) * wb + blend * wa)
                setUpd(i, a, (1f - blend) * wa + blend * wb)
            }
        }
        for (j in 0 until cols) {
            var sumSq = 0f
            for (i in 0 until rows) { val v = upd(i, j); sumSq += v * v }
            val newNorm = kotlin.math.sqrt(sumSq)
            val original = originalNorms[j]
            if (newNorm > 1e-8f && original > 1e-8f) {
                val scale = original / newNorm
                for (i in 0 until rows) setUpd(i, j, upd(i, j) * scale)
            }
        }
        weights.data.setFrom(updated)
    }

    /**
     * Ends an utterance (`reset_state`): membranes, the re-entrant loops and the lexical queue
     * are cleared; the pupil goes to PUPIL_MIN (where the loop settles, since nothing in dialogue
     * sets [lastSpikeDensity]) and the amygdala's salience to its initial level; the
     * neuromodulators' per-conversation state is reset. The hippocampal trace is KEPT -- see
     * [resetEpisodic].
     */
    fun resetState() {
        visualCortex.resetState(); temporalLobe.resetState(); integrationLayer.resetState()
        vwfaBridge.resetState(); prefrontalCortex.resetState(); visualMotorStrip.resetState()
        hippocampus.resetState(); basalGanglia.resetState(); amygdala.resetState()
        cerebellum.resetState(); frontalLanguage.resetState(); phonemeArticulator.resetState()
        prevPfcSpikes.fill(0f)
        prevBrocaSpikes.fill(0f)
        recentWords.fill(0f)
        habituationPupil = t.pupilMin
        amygdala.saliencyState = t.amygdalaSaliencyInit
        neuromod.resetEpisode()
        // Phase 6: the loops' membranes and conductances go with the rest (the relays to rest at the
        // brain's arousal, read after the neuromodulators' reset), and the cortical feedback and
        // cerebellar predictions belong to the utterance that made them.
        val (tc, trn) = loopCurrents()
        for (n in thalamus.values) n.reset(tc, trn)
        for (l in basalLoops.values) l.reset()
        for (c in cerebella.values) c.reset()
        predictedHearing.fill(0f); expertPrediction.fill(0f)
        for (l6 in loopL6.values) l6.fill(0f)
        formation?.reset(); amygdalaCircuit?.reset(); pfcParts?.reset(); salienceNet?.reset()
        accLevel = 0f; usLevel = 0f
        senses?.reset()
        language?.reset()
    }

    /** Phase 8, between passes: where the eyes go (row, col in the 128-pixel frame), or null to hold fixation. */
    fun saccade(steps: Int = t.saccadeWindowMs): Pair<Float, Float>? {
        val made = senses?.saccade(steps) ?: return null
        language?.let { lang ->
            // Phase 9: the colliculus's choice is the brainstem's goal: the frame is centred on where she looks.
            val field = t.sensoryFieldDeg / 128f
            lang.gazeGoal = floatArrayOf(lang.gaze[0] + (made.second - 64f) * field, lang.gaze[1] - (made.first - 64f) * field)
        }
        return made
    }

    /**
     * Phase 9, between passes: the motor system for [steps] ms -- the eyes where the colliculus chose (the head taking
     * a large shift), premotor goals moving the arms ([reach], [holdPosture]), the face showing the phoneme being said
     * and what she feels -- then S1 feels the posture reached. Returns the avatar's pose (joint angles and gaze in
     * degrees, the face's action units per side), or null without the motor system.
     */
    fun act(steps: Int = t.motorActMs): Map<String, Any>? {
        if (!cellsConfigured) configureCells()
        val lang = language ?: return null
        // Phase 18: walking somewhere, she looks where she is going (the head leads the body into a turn).
        if (locomotion.goal != null) lang.gazeGoal = floatArrayOf(AetherLocomotion.gazeYawFor(locomotion.bearing), -8f)
        // Phase 10: the smile shows liking (the opioid hedonic impact), not the dopamine prediction error.
        return lang.act(senses, prevBrocaSpikes, amygdala.saliencyState - t.amygdalaBaselineFear, if (t.neuromodEnabled) neuromod.joy() else 0f, lesions, steps)
    }

    /**
     * Phase 18: the locomotor circuit (posterior parietal goal, basal ganglia gate, MLR, reticulospinal steering). Its
     * state is its own, so the host steps it ([locomote]) without the brain's lock, at the rate the body needs.
     */
    val locomotion = AetherLocomotion()

    /** Steps [locomotion] [dtMs] ms under the amygdala's fear and the tonic dopamine, and publishes its command. */
    fun locomote(dtMs: Float): AetherPoseBus.Locomotion {
        val fear = (amygdala.saliencyState - t.amygdalaBaselineFear).coerceIn(0f, 1f)
        val command = locomotion.step(dtMs, fear, dopamineLevel)
        AetherPoseBus.publishLocomotion(command)
        return command
    }

    /** Phase 9: premotor cortex's goal for a hand ([side] 0 left, 1 right; metres from the shoulder, x forward, y up), or null to rest it. */
    fun reach(side: Int, x: Float?, y: Float?) { if (!cellsConfigured) configureCells(); language?.reach(side, x, y) }

    /** Phase 9: joint goals in degrees by name (`core/motor.py` DOFS); the rest keep where they are. */
    fun holdPosture(angles: Map<String, Float>) { if (!cellsConfigured) configureCells(); language?.holdPosture(angles) }

    /** Phase 9: the avatar's last pose ([act]), or null. */
    fun pose(): Map<String, Any>? = language?.lastPose

    /** Phase 8: the body's touch and posture (Phase 12's avatar supplies them); the joint angles S1 reports. */
    fun feel(contacts: List<AetherSomatosensory.Contact>, angles: Array<DoubleArray>? = null, steps: Int = t.somaFeelMs): DoubleArray? =
        senses?.feel(contacts, angles, steps)

    /**
     * Clears the hippocampal fast-weight trace -- the only thing that carries context BETWEEN the
     * turns of a conversation. Deliberately separate from [resetState]: membranes clear every
     * turn, the episodic trace only between conversations (`reset_state(episodic=True)`).
     */
    fun resetEpisodic() {
        hippocampus.fastWeights.fill(0f)
        // Phase 7: awake rest after an episode replays it into the neocortex; then its episodic weights go.
        formation?.let { replay(t.replayEventsAwake); it.forget() }
    }

    /** Broca's graded output from the most recent forward pass, as [t][neuron]; null before one has run. */
    fun lastBrocaEvidence(): Array<FloatArray>? =
        (frontalLanguage.layers.firstOrNull() as? LIFCortexLayer)?.evidenceTrace()

    /** Runs one conversational turn with the eyes closed and hands back Broca's evidence. */
    fun runForEvidence(auditory: Array<FloatArray>, timeSteps: Int): Array<FloatArray> {
        val width = auditory.firstOrNull()?.size ?: return emptyArray()
        val stream = SpikeSequence(timeSteps, width, 1, 1)
        for (s in 0 until minOf(timeSteps, auditory.size)) {
            val frame = stream[s]
            for (n in 0 until minOf(width, auditory[s].size)) frame.data[n] = auditory[s][n]
        }
        forward(null, stream)
        return lastBrocaEvidence() ?: emptyArray()
    }

    fun zeroGrad() { for (l in allLayers()) l.zeroGrad() }
    fun applyGradients(lr: Float) { for (l in allLayers()) l.applyGradients(lr) }

    /** V1/retina diagnostic capture -- the first ConvLIFCortexLayer's gated/raw input from its most recent forward pass. */
    fun getRetinalView(): Pair<SpatialFrame, SpatialFrame>? {
        val entry = visualCortex.layers[0] as? ConvLIFCortexLayer ?: return null
        return entry.lastGatedInput to entry.lastRawInput
    }

    fun getPermanenceMap(): Map<String, Float> {
        val regions: Map<String, List<Any>> = mapOf(
            "visual" to visualCortex.layers, "temporal" to temporalLobe.layers,
            "parietal" to listOf(integrationLayer), "executive" to prefrontalCortex.layers,
            "broca" to frontalLanguage.layers, "hippocampus" to listOf(hippocampus),
            "motor_strip" to visualMotorStrip.layers, "cerebellum" to listOf(cerebellum)
        )
        val map = LinkedHashMap<String, Float>()
        for ((region, layerList) in regions) {
            val perms = ArrayList<Float>()
            for (layer in layerList) {
                when (layer) {
                    is LIFCortexLayer -> perms.add(meanOf(layer.permanence.data))
                    is ConvLIFCortexLayer -> perms.add(layer.permanence.average().toFloat())
                }
                if (layer is RecurrentLIFCortexLayer) perms.add(meanOf(layer.recurrentPermanence.data))
            }
            map[region] = if (perms.isEmpty()) 0f else perms.average().toFloat()
        }
        map["global"] = if (map.isEmpty()) 0f else map.values.average().toFloat()
        return map
    }

    /** A store's mean in double precision, as `FloatArray.average()` computes it (NaN when empty). */
    private fun meanOf(p: FloatStore): Float {
        if (p.size == 0) return Float.NaN
        var s = 0.0
        for (i in 0 until p.size) s += p[i]
        return (s / p.size).toFloat()
    }

    // ── Persistence -- Kotlin-native format, not numpy-compatible. ──────────────────────────────

    private fun layerArrays(layers: List<AetherLayer>): List<FloatStore> {
        val out = ArrayList<FloatStore>()
        for (l in layers) {
            when (l) {
                is LIFCortexLayer -> { out.add(l.weights.data); out.add(FloatStore.wrap(l.biases)) }
                is ConvLIFCortexLayer -> { out.add(FloatStore.wrap(l.weights)); out.add(FloatStore.wrap(l.biases)) }
                else -> {}
            }
            if (l is RecurrentLIFCortexLayer) out.add(l.recurrentWeights.data)
        }
        return out
    }

    /** The blocks a version-1 file holds: every layer before the phoneme articulator existed. */
    private fun legacyArrays(): List<FloatStore> = layerArrays(allLayers().filter { it !== phonemeArticulator })

    /**
     * Added in version 2: the composition point, the preSMA and lexical projections, the mix, and
     * the imagery deconvolutions (trainable in the source, whose get_variables() includes them).
     */
    private fun extraArrays(mix: FloatArray): List<FloatStore> {
        val deconvs = visualMotorStrip.layers.filterIsInstance<DeconvLIFCortexLayer>().flatMap { listOf(FloatStore.wrap(it.weights), FloatStore.wrap(it.biases)) }
        return layerArrays(listOf(phonemeArticulator)) + listOf(presmaProjection.data, lexicalContext.data, FloatStore.wrap(mix)) + deconvs
    }

    fun save(file: File) {
        // Configure first: a new brain's first configuration turns its weights into magnitudes, and
        // the file must hold the weights this brain runs with.
        if (!cellsConfigured) configureCells()
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.writeUTF(MAGIC)
            out.writeInt(FORMAT_VERSION)
            out.writeInt(visualInputDim)
            out.writeInt(auditoryInputDim)
            val arrays = legacyArrays() + extraArrays(floatArrayOf(phonemeArticulationMix))
            out.writeInt(arrays.size)
            for (arr in arrays) {
                out.writeInt(arr.size)
                for (i in 0 until arr.size) out.writeFloat(arr[i])
            }
            // After every trainable block: the neuromodulators' learned maps (value, routing bias).
            neuromod.write(out)
            // Format 3: the grown wiring, if this brain grew one (positions, synapses, strengths).
            val w = wiring
            out.writeBoolean(w != null)
            w?.writeTo(out)
            // Format 4: the neuron model the weights were trained with.
            out.writeUTF(neuronModel)
            // Format 5: the circuit (Phase 3) -- whether its areas are microcircuits, and their own
            // trainable weights (each column's local block, then the feed-forward inhibition), by name.
            if (!cellsConfigured) configureCells()
            out.writeBoolean(microcircuits.isNotEmpty())
            val circuitArrays = circuitArrays()
            out.writeInt(circuitArrays.size)
            for (arr in circuitArrays) { out.writeInt(arr.size); for (i in 0 until arr.size) out.writeFloat(arr[i]) }
            // Format 6: whether the circuits' pyramids have dendrites (Phase 4). Last, so an older
            // reader stops before it.
            out.writeBoolean(microcircuits.isNotEmpty() && dendrites)
            // Format 7: Phase 5's early (not yet consolidated) weight changes.
            val early = plasticityArrays()
            out.writeInt(early.size)
            for (store in early) {
                out.writeInt(store.size)
                val arr = store.orNull
                if (arr != null) for (i in 0 until arr.size) out.writeFloat(arr[i]) else repeat(store.size) { out.writeFloat(0f) }
            }
            // Format 8: Phase 6's loops, and their learned weights (corticostriatal, parallel-fibre).
            val hasLoops = loops && thalamus.isNotEmpty()
            out.writeBoolean(hasLoops)
            if (hasLoops) {
                val arrays = loopArrays()
                out.writeInt(arrays.size)
                for (arr in arrays) { out.writeInt(arr.size); for (i in 0 until arr.size) out.writeFloat(arr[i]) }
            }
            // Format 9: Phase 7's memory systems and their learned weights.
            val hasMemory = formation != null
            out.writeBoolean(hasMemory)
            if (hasMemory) {
                val arrays = memoryArrays()
                out.writeInt(arrays.size)
                for (arr in arrays) { out.writeInt(arr.size); for (v in arr) out.writeFloat(v) }
            }
            // Format 10: Phase 8's sensory systems and their learned weights.
            val sv = senses
            out.writeBoolean(sv != null)
            if (sv != null) {
                val arrays = sv.persisted()
                out.writeInt(arrays.size)
                for (arr in arrays) { out.writeInt(arr.size); for (v in arr) out.writeFloat(v) }
            }
            // Format 11: Phase 9's language and motor systems and their learned weights.
            val lang = language
            out.writeBoolean(lang != null)
            if (lang != null) {
                val arrays = lang.persisted()
                out.writeInt(arrays.size)
                for (arr in arrays) { out.writeInt(arr.size); for (v in arr) out.writeFloat(v) }
            }
            // Format 13: Phase 11's sleep system (written first, so a load can build the chemistry it needs) ...
            val c = chem
            val sleepOn = c?.sleepSystem == true
            out.writeBoolean(sleepOn)
            // Format 14: Phase 12's body (likewise first).
            val bodyOn = c?.bodySystem == true
            out.writeBoolean(bodyOn)
            // Format 12: Phase 10's chemistry and its slow state (value predictors, receptors, adenosine, the HPA
            // axis, peptides).
            out.writeBoolean(c != null)
            if (c != null) {
                val arrays = c.persisted()
                out.writeInt(arrays.size)
                for (arr in arrays) { out.writeInt(arr.size); for (v in arr) out.writeFloat(v) }
            }
            // ... and its state: the clock, REM pressure, the stage.
            if (sleepOn) { val st = c!!.sleepState(); out.writeInt(st.size); for (v in st) out.writeDouble(v) }
            // ... and the body's state, the awakening response and the insula's learned predictions.
            if (bodyOn) {
                val st = c!!.body!!.state() + doubleArrayOf(c.car) + insula!!.state()
                out.writeInt(st.size); for (v in st) out.writeDouble(v)
            }
        }
    }

    /** Every microcircuit's trainable arrays in a fixed order (`microcircuit_variables`). */
    private fun circuitArrays(): List<FloatStore> =
        microcircuits.keys.sorted().flatMap { name -> val mc = microcircuits.getValue(name).mc; mc.recurrent + listOf(mc.ffInhibitory) }

    /**
     * @return false (and leaves the connectome untouched) on any format/geometry mismatch -- the
     * source's "restart from infancy" fallback. A version-1 file loads every block it has; the
     * blocks added since (phoneme articulator, preSMA, lexical context, deconvolutions) keep their
     * fresh values.
     */
    fun load(file: File): Boolean {
        if (!file.exists()) return false
        return try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readUTF() != MAGIC) return false
                val version = input.readInt()
                if (version !in 1..FORMAT_VERSION) return false
                if (input.readInt() != visualInputDim || input.readInt() != auditoryInputDim) return false
                val mix = FloatArray(1) { phonemeArticulationMix }
                val arrays = if (version == 1) legacyArrays() else legacyArrays() + extraArrays(mix)
                if (input.readInt() != arrays.size) return false
                // Read everything first, assign only once the whole file has checked out.
                val staged = ArrayList<FloatArray>(arrays.size)
                for (arr in arrays) {
                    val size = input.readInt()
                    if (size != arr.size) return false
                    val values = FloatArray(size)
                    for (i in 0 until size) {
                        val v = input.readFloat()
                        if (!v.isFinite()) return false
                        values[i] = v
                    }
                    staged.add(values)
                }
                for ((target, values) in arrays.zip(staged)) target.setFrom(values)
                freshWeights = false
                phonemeArticulationMix = mix[0]
                // Older files stop before the neuromodulators' maps; those start fresh.
                try { neuromod.read(input) } catch (_: java.io.EOFException) { }
                // Format 3 carries the grown wiring; its masks go back on WITHOUT rescaling the
                // weights, which were trained on exactly this wiring. Formats 1-2 are hand-wired.
                // A file cut short before it (as the older-file test does) is simply hand-wired.
                try {
                    if (version >= 3 && input.readBoolean()) adoptWiring(AetherWiring.readFrom(input), scaleWeights = false)
                } catch (_: java.io.EOFException) { }
                // Format 4 records the neuron model; anything older was trained as LIF and stays LIF.
                neuronModel = if (version >= 4) (try { input.readUTF() } catch (_: java.io.EOFException) { "lif" }) else "lif"
                // Format 5 records the circuit; anything older was trained on point-neuron regions
                // with signed weights, and keeps that circuit.
                microcircuit = version >= 5 && (try { input.readBoolean() } catch (_: java.io.EOFException) { false })
                if (version < 5) dendrites = false
                // Format 8 records the loops (last in the file); anything older keeps the old subcortex.
                if (version < 8) loops = false
                if (version < 9) memory = false
                if (version < 10) sensory = false
                if (version < 11) languageMotor = false
                if (version < 12) chemistry = false
                if (version < 13) sleepSystem = false
                if (version < 14) bodySystem = false
                var stagedCircuit: List<FloatArray> = emptyList()
                var stagedEarly: List<FloatArray>? = null
                if (version >= 5) {
                    // The circuits' arrays do not depend on their dendrites: read them against the
                    // circuits as built, then the dendrites (format 6; older files had point somata),
                    // then rebuild with those and restore the arrays into them.
                    configureCells()
                    val count = input.readInt()
                    if (count != circuitArrays().size) return false
                    stagedCircuit = circuitArrays().map { target ->
                        val size = input.readInt()
                        if (size != target.size) return false
                        FloatArray(size) { input.readFloat().also { v -> if (!v.isFinite()) return false } }
                    }
                    val saved = version >= 6 && (try { input.readBoolean() } catch (_: java.io.EOFException) { false })
                    if (saved != dendrites) { dendrites = saved; configureCells() }      // rebuild only if it differs
                    val targets = circuitArrays()
                    if (targets.size != stagedCircuit.size || targets.zip(stagedCircuit).any { (a, b) -> a.size != b.size }) return false
                    for ((target, values) in targets.zip(stagedCircuit)) target.setFrom(values)
                }
                if (version >= 7) {
                    if (!cellsConfigured) configureCells()
                    val targets = plasticityArrays()
                    val count = try { input.readInt() } catch (_: java.io.EOFException) { -1 }
                    if (count >= 0) {
                        if (count != targets.size) return false
                        val staged = targets.map { target ->
                            val size = input.readInt()
                            if (size != target.size) return false
                            FloatArray(size) { input.readFloat().also { v -> if (!v.isFinite()) return false } }
                        }
                        for ((target, values) in targets.zip(staged))
                            if (target.allocated || values.any { it != 0f }) target.get().setFrom(values)
                        stagedEarly = staged
                    }
                }
                if (version >= 8) {
                    val saved = try { input.readBoolean() } catch (_: java.io.EOFException) { false }
                    if (saved != (loops && thalamus.isNotEmpty())) {
                        // Rebuild with the file's loops; the circuits' and early arrays do not depend on
                        // them, so they go back into the rebuilt brain as read.
                        loops = saved
                        configureCells()
                        val circuitTargets = circuitArrays()
                        if (circuitTargets.size != stagedCircuit.size) return false
                        for ((target, values) in circuitTargets.zip(stagedCircuit)) target.setFrom(values)
                        stagedEarly?.let { early ->
                            for ((target, values) in plasticityArrays().zip(early))
                                if (target.allocated || values.any { it != 0f }) target.get().setFrom(values)
                        }
                    }
                    if (saved) {
                        val targets = loopArrays()
                        val count = input.readInt()
                        if (count != targets.size) return false
                        val staged = targets.map { target ->
                            val size = input.readInt()
                            if (size != target.size) return false
                            FloatArray(size) { input.readFloat().also { v -> if (!v.isFinite()) return false } }
                        }
                        for ((target, values) in targets.zip(staged)) target.setFrom(values)
                    }
                }
                if (version >= 9) {
                    val saved = try { input.readBoolean() } catch (_: java.io.EOFException) { false }
                    if (saved != (formation != null)) {
                        // Rebuild with the file's memory systems; the arrays read so far do not depend on them.
                        val loopsNow = loopArrays().map { it.copyOf() }
                        val circuitsNow = circuitArrays().map { it.copyOf() }
                        val earlyNow = plasticityArrays().map { it.orNull?.copyOf() }
                        memory = saved
                        configureCells()
                        for ((target, values) in circuitArrays().zip(circuitsNow)) target.setFrom(values)
                        for ((target, values) in loopArrays().zip(loopsNow)) target.setFrom(values)
                        for ((target, values) in plasticityArrays().zip(earlyNow)) if (values != null) target.get().setFrom(values)
                    }
                    if (saved) {
                        val targets = memoryArrays()
                        val count = input.readInt()
                        if (count != targets.size) return false
                        val staged = targets.map { target ->
                            val size = input.readInt()
                            if (size != target.size) return false
                            FloatArray(size) { input.readFloat().also { v -> if (!v.isFinite()) return false } }
                        }
                        for ((target, values) in targets.zip(staged)) values.copyInto(target)
                    }
                }
                if (version >= 10) {
                    val saved = try { input.readBoolean() } catch (_: java.io.EOFException) { false }
                    if (saved != (senses != null)) {
                        // Rebuild with the file's sensory systems; the arrays read so far do not depend on them.
                        val loopsNow = loopArrays().map { it.copyOf() }
                        val circuitsNow = circuitArrays().map { it.copyOf() }
                        val earlyNow = plasticityArrays().map { it.orNull?.copyOf() }
                        val memoryNow = memoryArrays().map { it.copyOf() }
                        sensory = saved
                        configureCells()
                        for ((target, values) in circuitArrays().zip(circuitsNow)) target.setFrom(values)
                        for ((target, values) in loopArrays().zip(loopsNow)) target.setFrom(values)
                        for ((target, values) in memoryArrays().zip(memoryNow)) values.copyInto(target)
                        for ((target, values) in plasticityArrays().zip(earlyNow)) if (values != null) target.get().setFrom(values)
                    }
                    val sv = senses
                    if (saved && sv == null) {
                        // Senses this brain cannot have (a LIF or point-neuron brain): their weights are skipped.
                        repeat(input.readInt()) { repeat(input.readInt()) { input.readFloat() } }
                    } else if (saved && sv != null) {
                        val targets = sv.persisted()
                        val count = input.readInt()
                        if (count != targets.size) return false
                        val staged = targets.map { target ->
                            val size = input.readInt()
                            if (size != target.size) return false
                            FloatArray(size) { input.readFloat().also { v -> if (!v.isFinite()) return false } }
                        }
                        for ((target, values) in targets.zip(staged)) values.copyInto(target)
                    }
                }
                if (version >= 11) {
                    val saved = try { input.readBoolean() } catch (_: java.io.EOFException) { false }
                    if (saved != (language != null)) {
                        // Rebuild with the file's language and motor systems; the arrays read so far do not depend on them.
                        val loopsNow = loopArrays().map { it.copyOf() }
                        val circuitsNow = circuitArrays().map { it.copyOf() }
                        val earlyNow = plasticityArrays().map { it.orNull?.copyOf() }
                        val memoryNow = memoryArrays().map { it.copyOf() }
                        val sensesNow = senses?.persisted()?.map { it.copyOf() }
                        languageMotor = saved
                        configureCells()
                        for ((target, values) in circuitArrays().zip(circuitsNow)) target.setFrom(values)
                        for ((target, values) in loopArrays().zip(loopsNow)) target.setFrom(values)
                        for ((target, values) in memoryArrays().zip(memoryNow)) values.copyInto(target)
                        for ((target, values) in plasticityArrays().zip(earlyNow)) if (values != null) target.get().setFrom(values)
                        if (sensesNow != null) senses?.persisted()?.zip(sensesNow)?.forEach { (target, values) -> values.copyInto(target) }
                    }
                    val lang = language
                    if (saved && lang == null) {
                        repeat(input.readInt()) { repeat(input.readInt()) { input.readFloat() } }
                    } else if (saved && lang != null) {
                        val targets = lang.persisted()
                        val count = input.readInt()
                        if (count != targets.size) return false
                        val staged = targets.map { target ->
                            val size = input.readInt()
                            if (size != target.size) return false
                            FloatArray(size) { input.readFloat().also { v -> if (!v.isFinite()) return false } }
                        }
                        for ((target, values) in targets.zip(staged)) values.copyInto(target)
                    }
                }
                if (version >= 12) {
                    val sleepSaved = if (version >= 13) input.readBoolean() else false
                    val bodySaved = if (version >= 14) input.readBoolean() else false
                    val saved = try { input.readBoolean() } catch (_: java.io.EOFException) { false }
                    if (saved != (chem != null) || (saved && (chem?.sleepSystem != sleepSaved || chem?.bodySystem != bodySaved))) {
                        // Rebuild with the file's chemistry; the arrays read so far do not depend on it.
                        val loopsNow = loopArrays().map { it.copyOf() }
                        val circuitsNow = circuitArrays().map { it.copyOf() }
                        val earlyNow = plasticityArrays().map { it.orNull?.copyOf() }
                        val memoryNow = memoryArrays().map { it.copyOf() }
                        val sensesNow = senses?.persisted()?.map { it.copyOf() }
                        val langNow = language?.persisted()?.map { it.copyOf() }
                        chemistry = saved
                        sleepSystem = sleepSaved
                        bodySystem = bodySaved
                        configureCells()
                        for ((target, values) in circuitArrays().zip(circuitsNow)) target.setFrom(values)
                        for ((target, values) in loopArrays().zip(loopsNow)) target.setFrom(values)
                        for ((target, values) in memoryArrays().zip(memoryNow)) values.copyInto(target)
                        for ((target, values) in plasticityArrays().zip(earlyNow)) if (values != null) target.get().setFrom(values)
                        if (sensesNow != null) senses?.persisted()?.zip(sensesNow)?.forEach { (target, values) -> values.copyInto(target) }
                        if (langNow != null) language?.persisted()?.zip(langNow)?.forEach { (target, values) -> values.copyInto(target) }
                    }
                    val c = chem
                    if (saved && c == null) {
                        repeat(input.readInt()) { repeat(input.readInt()) { input.readFloat() } }
                    } else if (saved && c != null) {
                        val count = input.readInt()
                        if (count != c.persisted().size) return false
                        val staged = List(count) { FloatArray(input.readInt()) { input.readFloat().also { v -> if (!v.isFinite()) return false } } }
                        c.adoptPersisted(staged)
                    }
                    if (sleepSaved) {
                        val st = DoubleArray(input.readInt()) { input.readDouble() }
                        chem?.setSleepState(st)
                    }
                    if (bodySaved) {
                        val st = DoubleArray(input.readInt()) { input.readDouble() }
                        val c = chem
                        val b = c?.body
                        val ins = insula
                        if (c != null && b != null && ins != null) {
                            val n = b.state().size
                            b.setState(st.copyOfRange(0, n))
                            c.car = st[n]
                            ins.setState(st.copyOfRange(n + 1, st.size))
                        }
                    }
                }
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val MAGIC = "AetherConnectome"
        private const val FORMAT_VERSION = 14
        private const val COUNT = 0
        private const val SUM = 1
        private const val MAX = 2
    }
}
