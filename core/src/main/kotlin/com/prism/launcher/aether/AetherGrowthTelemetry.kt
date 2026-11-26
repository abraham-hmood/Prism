package com.prism.launcher.aether

/**
 * Watching a brain grow (Phase 0) -- AetherCortex's `brain/development/observe.py`. Development
 * emits these events as it places neurons, sends growth cones, forms synapses, refines them with
 * spontaneous waves, prunes them, and later rewires them in sleep; the connectome view
 * ([AetherBrainView] in the app) draws them.
 *
 * Observation only reads development's state -- no random draws, no writes -- so a brain grown
 * while watched is bit for bit the brain grown unwatched. With nobody listening the event builders
 * never run. The log keeps the latest growth so a view opened afterwards can replay it.
 */
object AetherGrowthTelemetry {

    sealed class Event {
        /** A new growth began; [populations] are (name, structure, size). */
        class Begin(val seed: Long, val populations: List<Triple<String, String, Int>>) : Event()
        /** [points] are (x, y, z, cortical depth) of an even sample of the population's neurons. */
        class Placed(val population: String, val structure: String, val size: Int, val points: List<LongArray>) : Event()
        /** [paths] are (x0, y0, z0, x1, y1, z1): soma to the first branch's growth-cone landing site. */
        class Axons(val layer: String, val block: Int, val pre: String, val post: String, val paths: List<LongArray>) : Event()
        class Formed(val layer: String, val synapses: Long) : Event()
        class Synaptogenesis(val substep: Int, val total: Long) : Event()
        /** One spontaneous wave: retina (c0, c1, radius), cochlea (centre, width). */
        class Wave(val index: Int, val retina: LongArray, val cochlea: LongArray, val total: Long) : Event()
        class Pruning(val pass: Int, val total: Long) : Event()
        class Capped(val total: Long, val layers: Map<String, Long>) : Event()
        class Done(val synapses: Long, val populations: Int, val layers: Int) : Event()
        /** One sleep's structural plasticity: per layer (retracted, formed). */
        class Rewire(val epoch: Int, val retracted: Long, val formed: Long, val layers: Map<String, Pair<Long, Long>>) : Event()
    }

    const val POINTS_PER_POPULATION = 240
    const val PATHS_PER_BLOCK = 24
    private const val LOG_LIMIT = 6000

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(Event) -> Unit>()
    private val log = ArrayList<Event>()

    /** Bumped on every event, so a view can tell something changed without copying the log. */
    @Volatile var sequence: Long = 0L; private set

    /** Whether to collect at all: the app turns this on (a view, the training screen). */
    @Volatile var recording: Boolean = false

    fun listen(listener: (Event) -> Unit): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    fun active(): Boolean = recording || listeners.isNotEmpty()

    /** Bumped when a new growth begins (and its log restarts). */
    @Volatile var generation: Long = 0L; private set

    fun emit(event: Event) {
        synchronized(log) {
            if (event is Event.Begin) { log.clear(); generation++ }
            log.add(event)
            if (log.size > LOG_LIMIT) log.subList(0, log.size - LOG_LIMIT).clear()
        }
        sequence++
        for (l in listeners) runCatching { l(event) }   // a broken viewer must never break development
    }

    /** The current growth's events, in order. */
    fun snapshot(): List<Event> = synchronized(log) { ArrayList(log) }

    /** An even sample of k indices out of n. */
    fun sample(n: Int, k: Int): IntArray = if (n <= k) IntArray(n) { it } else IntArray(k) { ((it.toLong() * n) / k).toInt() }
}
