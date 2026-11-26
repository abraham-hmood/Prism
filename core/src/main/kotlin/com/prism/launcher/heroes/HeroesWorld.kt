package com.prism.launcher.heroes

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.maps.LatLon
import com.prism.launcher.maps.MapGeo
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/** A real place an emergency can happen at: an OSM point of interest, or a whole settlement ([HeroEmergencies.TOWN]). */
data class HeroPlace(val id: String, val name: String, val lat: Double, val lon: Double, val kind: String) {
    fun point() = LatLon(lat, lon)
}

/** Boosters bought with skill points. Every one has a price beyond the points: see [HeroesWorld.useBooster]. */
enum class BoosterType(val label: String, val cost: Double, val seconds: Double, val blurb: String) {
    HEALTH("Health booster", 0.15, 0.0, "+45 health now"),
    ENERGY("Energy booster", 0.12, 0.0, "Refills energy"),
    SPEED("Speed booster", 0.15, 300.0, "Travel 1.8× faster for 5 minutes"),
    ATTACK("Attack booster", 0.2, 300.0, "+30% combat and effectiveness for 5 minutes"),
    SHIELD("Shield booster", 0.2, 300.0, "−40% damage taken for 5 minutes"),
}

/** A character's progress. The catalog's [Character] never changes; this does. */
class CharacterState(val id: String) {
    val skillLevels = IntArray(10)
    val extraWeakness = HashMap<Weakness, Float>()
    var skillPoints = 0.0
    var health = 100f
    var energy = 100f
    /** Game-clock second until which the character is out: recovering (hero) or locked up (villain). */
    var outUntil = 0.0
    val boosters = HashMap<BoosterType, Int>()
    val active = HashMap<BoosterType, Double>()
    var missions = 0
    var wins = 0
    /**
     * Whether this character has changed sides: a hero a stronger villain turned into one of their
     * goons, or a villain stronger heroes brought over. Their side is the catalogue's, flipped.
     */
    var turned = false
}

enum class UnitState { ROUTING, TRAVELLING, ON_SCENE, RETURNING }

/** A character out on the map. */
class FieldUnit(
    val id: String,
    val characterId: String,
    var state: UnitState,
    var targetId: String?,
    var home: LatLon,
    var position: LatLon,
    val flying: Boolean,
    /** Whether the game controls this unit (an AI hero in villain mode, a villain in hero mode). */
    val ai: Boolean,
) {
    var path: List<LatLon> = emptyList()
    var pathLength = 0.0
    var departedAt = 0.0
    var travelSeconds = 1.0
    var routingSince = 0.0
}

enum class IncidentStatus { OPEN, RESOLVED, FAILED }

class Incident(
    val id: String,
    var emergencyId: Int,
    val place: HeroPlace,
    val createdAt: Double,
) {
    var stageSince = createdAt
    var progress = 0.0
    var status = IncidentStatus.OPEN
    var closedAt = 0.0
    /** A villain at the scene who has to be beaten before the work can be finished (hero mode). */
    var villainId: String? = null
    var villainHealth = 0f
    /** The player's villain who caused this (villain mode), or null for a random emergency. */
    var causedBy: String? = null
    /** When the AI heroes will pick this up (villain mode). */
    var aiDispatchAt = 0.0
    /** Heroes the villain here has turned, fighting for them now (in the order they fell). */
    val goons = ArrayList<String>()
    /** A hero was turned here and has not been brought back yet: the scene calls for "Hero down". */
    var heroDown = false
    val emergency: Emergency get() = HeroEmergencies.byId(emergencyId)!!
    val severity: Int get() = emergency.severity
}

enum class PlotStatus { TRAVELLING, INDUCING, DONE, FOILED }

/** A villain-mode scheme: villains travel to a place and start an emergency, while heroes try to stop them. */
class Plot(val id: String, val emergencyId: Int, val place: HeroPlace, val villainIds: List<String>, val createdAt: Double) {
    var status = PlotStatus.TRAVELLING
    var progress = 0.0
    var heroesSent = false
    val emergency: Emergency get() = HeroEmergencies.byId(emergencyId)!!
}

enum class StrikeStatus { TRAVELLING, FIGHTING, VILLAINS_WON, HERO_WON, CALLED_OFF }

/** The emergency services that come once an emergency is over, from real stations near the player. */
enum class ServiceKind(val label: String, val stationKind: String, val speed: Double) {
    FIRE("Firefighters", "FIRE", 6.0),
    AMBULANCE("Paramedics", "HEALTH", 8.0),
    POLICE("Police", "POLICE", 9.0),
}

/** One fire engine, ambulance or police car: out from its station to a scene and back. */
class Responder(val id: String, val kind: ServiceKind, val stationName: String, val station: LatLon, val sceneId: String, var position: LatLon) {
    var state = UnitState.TRAVELLING
    var path: List<LatLon> = emptyList()
    var pathLength = 0.0
    var departedAt = 0.0
    var travelSeconds = 1.0
    var health = 100f
    var work = 0.0
}

/**
 * What an emergency leaves behind when it is over: damage for the firefighters to repair, injured people for the
 * paramedics, and -- if heroes and villains are still fighting there -- people for the police to apprehend.
 */
class Aftermath(val id: String, val incidentId: String, val place: HeroPlace, val at: Double, var injured: Int, val scarId: String?, var damageLeft: Double) {
    /** Heroes and villains were still fighting when it ended: they fight on until one side is down or the police arrive. */
    var brawl = false
}

/**
 * A villain-mode strike: the player's villains sent after one hero. The hero holds where they are -- at the heroes'
 * base, or wherever in the field they were -- and the villains travel there and fight them. The losing side changes
 * sides: if the villains win the hero becomes a villain; if the hero wins, every villain in the strike becomes a hero.
 */
class Strike(val id: String, val heroId: String, val villainIds: List<String>, val where: LatLon, val createdAt: Double) {
    var status = StrikeStatus.TRAVELLING
    var closedAt = 0.0
}

/** Something an emergency left on the map. Kept for good: the map is the game's history. */
data class Scar(
    val id: String,
    val lat: Double,
    val lon: Double,
    val kind: ScarKind,
    val severity: Int,
    val radiusMetres: Double,
    val title: String,
    val seed: Int,
    val villain: Boolean,
)

data class WorldEvent(val at: Double, val text: String, val important: Boolean)

/**
 * The game itself, with no Android in it: emergencies appearing, characters travelling to them,
 * resolving them or failing, villains scheming, and the scars all of that leaves.
 *
 * Time is the game clock in seconds, advanced by [tick]. Nothing here touches the network: a unit
 * that needs a road route asks for one through [pendingRoutes] and gets it with [applyRoute], and
 * falls back to a straight line after [ROUTE_TIMEOUT] seconds, so the game plays the same offline.
 */
class HeroesWorld(seed: Long = System.nanoTime()) {

    var random = Random(seed)
    var clock = 0.0
        private set
    var mode = Side.HERO
    var reputation = 0.0
    var notoriety = 0.0
    var resolved = 0
    var failed = 0
    var plotsDone = 0
    var plotsFoiled = 0

    /** Where the player is: the heroes' base, or the villains' lair. */
    var home: LatLon = LatLon(0.0, 0.0)
    /** Where the AI heroes come from in villain mode; a different town from the lair when there is one. */
    var heroBase: LatLon? = null
    /** Where the villains hole up in hero mode (in villain mode the lair is [home]). */
    var villainLair: LatLon? = null

    var places: List<HeroPlace> = emptyList()

    val states = HashMap<String, CharacterState>()
    val incidents = LinkedHashMap<String, Incident>()
    val units = LinkedHashMap<String, FieldUnit>()
    val plots = LinkedHashMap<String, Plot>()
    val strikes = LinkedHashMap<String, Strike>()
    val responders = LinkedHashMap<String, Responder>()
    val aftermaths = LinkedHashMap<String, Aftermath>()
    val scars = ArrayList<Scar>()
    val events = ArrayList<WorldEvent>()
    private var nextId = 1
    private var nextSpawnAt = 8.0

    /** Seconds between new emergencies, on average. */
    var spawnEvery = 40.0
    var maxOpen = 10

    fun state(id: String): CharacterState = states.getOrPut(id) { CharacterState(id) }

    private fun newId(prefix: String) = "$prefix${nextId++}"

    private fun log(text: String, important: Boolean = false) {
        events += WorldEvent(clock, text, important)
        if (events.size > 200) events.subList(0, events.size - 200).clear()
    }

    // ---- What a character can do right now ----------------------------------------------------

    fun weakness(c: Character, w: Weakness): Float =
        ((c.weaknesses[w] ?: 0f) + (states[c.id]?.extraWeakness?.get(w) ?: 0f)).coerceIn(0f, 0.95f)

    fun weaknesses(c: Character): Map<Weakness, Float> =
        Weakness.entries.mapNotNull { w -> weakness(c, w).takeIf { it > 0f }?.let { w to it } }.toMap()

    fun powers(c: Character): FloatArray {
        val s = states[c.id]
        val out = c.basePowers.copyOf()
        if (s != null) c.skills.forEachIndexed { i, skill -> out[skill.power.ordinal] += SKILL_STEP * s.skillLevels[i] }
        return out
    }

    private fun boosted(c: Character, type: BoosterType): Boolean =
        (states[c.id]?.active?.get(type) ?: -1.0) > clock

    /** 0..1: how well [c] suits [emergency], counting hazards they are weak to. */
    fun fit(c: Character, emergency: Emergency): Float {
        val p = powers(c)
        var total = 0f
        var weight = 0f
        emergency.type.needs.forEach { (power, w) ->
            total += w * min(p[power.ordinal], 12f)
            weight += w
        }
        var fit = if (weight > 0f) total / (weight * 10f) else 0f
        emergency.type.hazards.forEach { h -> fit *= (1f - 0.6f * weakness(c, h)) }
        return fit.coerceIn(0f, 1f)
    }

    /** Work done per second by [c] at [emergency]. */
    private fun effectiveness(c: Character, emergency: Emergency): Float {
        val s = state(c.id)
        var e = 10f * fit(c, emergency) * (0.4f + 0.6f * s.health / 100f)
        if (s.energy < 5f) e *= 0.5f
        if (boosted(c, BoosterType.ATTACK)) e *= 1.3f
        return e
    }

    private fun attack(c: Character): Float {
        val p = powers(c)
        val s = state(c.id)
        var a = p[Power.COMBAT.ordinal] + 0.5f * p[Power.STRENGTH.ordinal] + 0.4f * p[Power.ELEMENTS.ordinal] +
            0.3f * p[Power.MYSTIC.ordinal] + 0.3f * p[Power.PSYCHIC.ordinal]
        a *= 0.4f + 0.6f * s.health / 100f
        if (boosted(c, BoosterType.ATTACK)) a *= 1.3f
        return a
    }

    /** Health lost per second, before shields, to a hit of [raw] strength. */
    private fun hurt(c: Character, raw: Float): Float {
        val dur = powers(c)[Power.DURABILITY.ordinal]
        var d = raw * (1f - dur / 25f).coerceIn(0.15f, 1f) * (1f + weakness(c, Weakness.RECKLESSNESS))
        if (boosted(c, BoosterType.SHIELD)) d *= 0.6f
        return d
    }

    fun available(c: Character): Boolean {
        val s = state(c.id)
        return units.values.none { it.characterId == c.id } && s.outUntil <= clock && s.health >= 10f
    }

    fun deployed(c: Character): FieldUnit? = units.values.firstOrNull { it.characterId == c.id }

    // ---- Sides ---------------------------------------------------------------------------------

    /** The side [c] fights for now: the catalogue's, unless they have been turned. */
    fun sideOf(c: Character): Side {
        val turned = states[c.id]?.turned == true
        return if (turned) (if (c.side == Side.HERO) Side.VILLAIN else Side.HERO) else c.side
    }

    /** Everyone fighting for [side] now, heroes a villain turned and villains the heroes won over included. */
    fun team(side: Side): List<Character> = HeroRoster.all.filter { sideOf(it) == side }

    /** How strong [c] is in a fight right now: their attack, their toughness, and how hurt they are. */
    fun power(c: Character): Float {
        val p = powers(c)
        return (attack(c) + 0.5f * p[Power.DURABILITY.ordinal]) * (0.5f + 0.5f * state(c.id).health / 100f)
    }

    /** Where each side gathers: the heroes' base and the villains' lair, whichever side the player is on. */
    fun lairOf(side: Side): LatLon = when (side) {
        Side.HERO -> if (mode == Side.HERO) home else heroBase ?: home
        Side.VILLAIN -> if (mode == Side.VILLAIN) home else villainLair ?: home
    }

    /**
     * Changes [c]'s side, says so, and sends them to their new side's lair -- out of the fight and off the old side's
     * list (the lists are [team], which reads the side). [at] is where they are when they are not out on the map
     * themselves (a villain who was part of an emergency, a hero at their base).
     */
    private fun turn(c: Character, toVillain: Boolean, where: String, at: LatLon? = null) {
        val s = state(c.id)
        s.turned = !s.turned
        val lair = lairOf(if (toVillain) Side.VILLAIN else Side.HERO)
        val unit = deployed(c)
        if (unit != null) {
            unit.home = lair
            goTo(unit, lair)
        } else if (at != null) {
            val flying = powers(c)[Power.FLIGHT.ordinal] >= 4f
            val u = FieldUnit(newId("u"), c.id, UnitState.RETURNING, null, lair, at, flying, ai = (if (toVillain) Side.VILLAIN else Side.HERO) != mode)
            units[u.id] = u
            applyPath(u, listOf(at, lair))
        }
        log(if (toVillain) "${c.name} has been turned at $where. They join the villains and head for the villains' lair." else
            "${c.name} has come over to the heroes at $where and heads for the heroes' base.", true)
    }

    /** Sends [unit] straight to [where], out of whatever it was doing. */
    private fun goTo(unit: FieldUnit, where: LatLon) {
        unit.state = UnitState.RETURNING
        unit.targetId = null
        applyPath(unit, listOf(unit.position, where))
    }

    // ---- Training and boosters ----------------------------------------------------------------

    fun skillCost(level: Int): Double = 0.1 * (level + 1)

    /**
     * Raises one skill by a level. The price is skill points plus a permanent rise in that skill's
     * strain weakness, which is the whole point: every gain makes the character easier to hurt.
     */
    fun upgradeSkill(c: Character, index: Int): String? {
        val s = state(c.id)
        val level = s.skillLevels[index]
        if (level >= MAX_SKILL) return "${c.skills[index].name} is already at its highest level."
        val cost = skillCost(level)
        if (s.skillPoints + 1e-9 < cost) return "Needs %.2f skill points; ${c.name} has %.3f.".format(cost, s.skillPoints)
        s.skillPoints -= cost
        s.skillLevels[index] = level + 1
        val strain = c.skills[index].strain
        s.extraWeakness[strain] = (s.extraWeakness[strain] ?: 0f) + STRAIN_STEP
        log("${c.name} trained ${c.skills[index].name} to level ${level + 1}; ${strain.label.lowercase()} hurts them more now.")
        return null
    }

    fun buyBooster(c: Character, type: BoosterType): String? {
        val s = state(c.id)
        if (s.skillPoints + 1e-9 < type.cost) return "Needs %.2f skill points; ${c.name} has %.3f.".format(type.cost, s.skillPoints)
        s.skillPoints -= type.cost
        s.boosters[type] = (s.boosters[type] ?: 0) + 1
        return null
    }

    /**
     * Uses a booster. Its cost is chosen at random: either one of the character's weaknesses grows
     * (sometimes a brand-new one), or the booster itself hurts them. Returns what it cost, in words.
     */
    fun useBooster(c: Character, type: BoosterType): String {
        val s = state(c.id)
        val owned = s.boosters[type] ?: 0
        if (owned <= 0) return "${c.name} has no ${type.label.lowercase()}."
        s.boosters[type] = owned - 1
        when (type) {
            BoosterType.HEALTH -> s.health = (s.health + 45f).coerceAtMost(100f)
            BoosterType.ENERGY -> s.energy = 100f
            else -> s.active[type] = clock + type.seconds
        }
        val price = if (random.nextBoolean()) {
            val pool = weaknesses(c).keys.toList().ifEmpty { Weakness.entries }
            val w = if (random.nextFloat() < 0.75f) pool.random(random) else Weakness.entries.random(random)
            val amount = 0.04f + random.nextFloat() * 0.04f
            s.extraWeakness[w] = (s.extraWeakness[w] ?: 0f) + amount
            "${w.label} weakness +${(amount * 100).toInt()}%"
        } else {
            val damage = 8f + random.nextFloat() * 12f
            s.health = (s.health - damage).coerceAtLeast(1f)
            "${damage.toInt()} damage"
        }
        log("${c.name} used a ${type.label.lowercase()}. It cost them: $price.")
        return price
    }

    // ---- Deploying -----------------------------------------------------------------------------

    /** Sends [team] to [incident]. Returns why not, or null when they are on their way. */
    fun deploy(incident: Incident, team: List<Character>, ai: Boolean = false): String? {
        if (incident.status != IncidentStatus.OPEN) return "That emergency is over."
        val ready = team.filter { available(it) }
        if (ready.isEmpty()) return "Nobody in that team is free."
        val from = if (ai && mode == Side.VILLAIN) heroBase ?: home else home
        ready.forEach { c -> launch(c, incident.id, from, incident.place.point(), ai) }
        if (!ai) log("${ready.joinToString { it.name }} ${if (ready.size == 1) "is" else "are"} heading to ${incident.emergency.type.title.lowercase()} at ${incident.place.name}.")
        return null
    }

    private fun launch(c: Character, targetId: String, from: LatLon, to: LatLon, ai: Boolean): FieldUnit {
        val p = powers(c)
        val flying = p[Power.FLIGHT.ordinal] >= 4f
        val unit = FieldUnit(newId("u"), c.id, UnitState.ROUTING, targetId, from, from, flying, ai)
        unit.routingSince = clock
        units[unit.id] = unit
        state(c.id).missions++
        if (flying) applyPath(unit, listOf(from, to))
        return unit
    }

    /** Units waiting for a road route: (unit id, from, to). */
    fun pendingRoutes(): List<Triple<String, LatLon, LatLon>> = units.values.filter { it.state == UnitState.ROUTING }.mapNotNull { u ->
        val to = targetPoint(u) ?: return@mapNotNull null
        Triple(u.id, u.position, to)
    }

    fun applyRoute(unitId: String, points: List<LatLon>) {
        val unit = units[unitId] ?: return
        if (unit.state != UnitState.ROUTING || points.size < 2) return
        val to = targetPoint(unit) ?: return
        // The router snaps to the nearest road; the last few metres to the door are walked.
        applyPath(unit, listOf(unit.position) + points + listOf(to))
    }

    private fun targetPoint(u: FieldUnit): LatLon? =
        incidents[u.targetId]?.place?.point() ?: plots[u.targetId]?.place?.point() ?: strikes[u.targetId]?.where

    private fun applyPath(unit: FieldUnit, points: List<LatLon>) {
        unit.path = points
        unit.pathLength = pathLength(points)
        unit.departedAt = clock
        unit.travelSeconds = travelSeconds(HeroRoster.find(unit.characterId)!!, unit.pathLength, unit.flying)
        unit.state = if (unit.state == UnitState.RETURNING) UnitState.RETURNING else UnitState.TRAVELLING
    }

    /**
     * How long a trip takes. Not real time -- a state is hundreds of kilometres across -- but it
     * grows with distance (as the square root, so far calls are slow without being hopeless) and
     * shrinks with speed, so a speedster really is the one to send across the state.
     */
    fun travelSeconds(c: Character, metres: Double, flying: Boolean): Double {
        val p = powers(c)
        var speed = p[Power.SPEED.ordinal]
        if (flying) speed = max(speed, p[Power.FLIGHT.ordinal] * 0.9f)
        speed = max(speed, 1f)
        var t = 3.0 + sqrt(metres) / (2.0 + speed * 0.8)
        if (boosted(c, BoosterType.SPEED)) t /= 1.8
        return t
    }

    private fun pathLength(points: List<LatLon>): Double =
        points.zipWithNext().sumOf { (a, b) -> MapGeo.distanceMetres(a, b) }

    private fun pointAlong(points: List<LatLon>, distance: Double): LatLon {
        var left = distance
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            val d = MapGeo.distanceMetres(a, b)
            if (left <= d || i == points.size - 2) {
                val f = if (d <= 0.0) 1.0 else (left / d).coerceIn(0.0, 1.0)
                return LatLon(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f)
            }
            left -= d
        }
        return points.last()
    }

    private fun sendHome(unit: FieldUnit) {
        unit.state = UnitState.RETURNING
        unit.targetId = null
        val back = if (unit.path.size >= 2) unit.path.reversed() else listOf(unit.position, unit.home)
        applyPath(unit, listOf(unit.position) + back.drop(1))
    }

    // ---- Villain plots -------------------------------------------------------------------------

    /** What [villain] can do to [place], mildest first. */
    fun schemesFor(villain: Character, place: HeroPlace): List<Emergency> = HeroEmergencies.inducible(villain.causes, place.kind)

    fun plotCost(emergency: Emergency, team: Int): Pair<Float, Float> {
        val energy = (5f + emergency.severity * 0.5f) / team
        val health = emergency.severity * 0.1f / team
        return energy to health
    }

    /** Starts a villain-mode scheme. Each villain pays energy and health up front. */
    fun scheme(place: HeroPlace, emergency: Emergency, team: List<Character>): String? {
        val ready = team.filter { available(it) }
        if (ready.isEmpty()) return "Nobody in that crew is free."
        if (ready.none { emergency.type.cause in it.causes }) return "None of them can cause ${emergency.type.title.lowercase()}."
        val (energy, health) = plotCost(emergency, ready.size)
        ready.firstOrNull { state(it.id).energy < energy }?.let { return "${it.name} needs ${energy.toInt()} energy for this." }
        ready.forEach { c ->
            val s = state(c.id)
            s.energy -= energy
            s.health = (s.health - health).coerceAtLeast(1f)
        }
        val plot = Plot(newId("p"), emergency.id, place, ready.map { it.id }, clock)
        plots[plot.id] = plot
        ready.forEach { c -> launch(c, plot.id, home, place.point(), ai = false) }
        log("${ready.joinToString { it.name }} set out to cause ${emergency.type.title.lowercase()} at ${place.name}.")
        return null
    }

    // ---- Strikes on a hero ---------------------------------------------------------------------

    /** Where [hero] is now: on the map if they are out, otherwise at the heroes' base. */
    fun whereIs(hero: Character): LatLon = deployed(hero)?.position ?: heroBase ?: home

    /** Whether [hero] can be struck now: a hero, not already the target of a strike, not out of action. */
    fun strikable(hero: Character): String? = when {
        mode != Side.VILLAIN -> "Strikes are a villain-mode move."
        sideOf(hero) != Side.HERO -> "${hero.name} is on your side already."
        strikes.values.any { it.heroId == hero.id && it.status in setOf(StrikeStatus.TRAVELLING, StrikeStatus.FIGHTING) } -> "${hero.name} is already being hunted."
        state(hero.id).outUntil > clock -> "${hero.name} is out of action for now."
        else -> null
    }

    /**
     * Sends [villains] after [hero]. The hero holds their ground where they are (a hero in the field stops where they
     * stand) while the villains travel there. Returns why not, or null when they are on their way.
     */
    fun strike(hero: Character, villains: List<Character>): String? {
        strikable(hero)?.let { return it }
        val crew = villains.filter { sideOf(it) == Side.VILLAIN && available(it) }
        if (crew.isEmpty()) return "Pick at least one free villain."
        val existing = deployed(hero)
        val where = existing?.position ?: heroBase ?: home
        val strike = Strike(newId("k"), hero.id, crew.map { it.id }, where, clock)
        strikes[strike.id] = strike
        // The hero holds where they are: drawn back from whatever they were doing, or stepping out of the base.
        if (existing != null) {
            existing.targetId = strike.id
            existing.state = UnitState.ON_SCENE
            existing.path = emptyList()
        } else {
            val u = FieldUnit(newId("u"), hero.id, UnitState.ON_SCENE, strike.id, where, where, flying = false, ai = true)
            units[u.id] = u
        }
        crew.forEach { launch(it, strike.id, home, where, ai = false) }
        log("${crew.joinToString { it.name }} ${if (crew.size == 1) "is" else "are"} going after ${hero.name}.", true)
        return null
    }

    /** Odds, as the two sides' strength: (the villains', the hero's). */
    fun strikeOdds(hero: Character, villains: List<Character>): Pair<Float, Float> =
        villains.sumOf { power(it).toDouble() }.toFloat() to power(hero)

    private fun tickStrike(strike: Strike, dt: Double) {
        if (strike.status != StrikeStatus.TRAVELLING && strike.status != StrikeStatus.FIGHTING) return
        val hero = HeroRoster.find(strike.heroId) ?: return endStrike(strike, StrikeStatus.CALLED_OFF)
        val heroUnit = units.values.firstOrNull { it.characterId == hero.id && it.targetId == strike.id }
        val villainUnits = units.values.filter { it.targetId == strike.id && it.characterId != hero.id }
        if (heroUnit == null || villainUnits.isEmpty()) return endStrike(strike, StrikeStatus.CALLED_OFF)
        val arrived = villainUnits.filter { it.state == UnitState.ON_SCENE }.mapNotNull { HeroRoster.find(it.characterId) }
        if (arrived.isEmpty()) return
        if (strike.status == StrikeStatus.TRAVELLING) {
            strike.status = StrikeStatus.FIGHTING
            log("${arrived.joinToString { it.name }} caught up with ${hero.name}. The fight is on.", true)
        }
        // Blows both ways, as in every fight: shared out over whoever is standing on the other side.
        val toVillains = attack(hero) * 0.6 / arrived.size
        arrived.forEach { v -> damage(v, hurt(v, toVillains.toFloat()) * dt.toFloat()) }
        val toHero = arrived.sumOf { attack(it).toDouble() } * 0.5
        damage(hero, hurt(hero, toHero.toFloat()) * dt.toFloat())
        // A villain who drops is out of this fight (home to lick their wounds) -- until the end decides their side.
        arrived.filter { state(it.id).health <= 0f }.forEach { v ->
            state(v.id).health = 1f
            villainUnits.firstOrNull { it.characterId == v.id }?.let { sendHome(it) }
        }
        val standing = units.values.count { it.targetId == strike.id && it.characterId != hero.id }
        when {
            state(hero.id).health <= 0f -> endStrike(strike, StrikeStatus.VILLAINS_WON)
            standing == 0 && villainUnits.none { it.state == UnitState.TRAVELLING || it.state == UnitState.ROUTING } -> endStrike(strike, StrikeStatus.HERO_WON)
        }
    }

    private fun endStrike(strike: Strike, outcome: StrikeStatus) {
        strike.status = outcome
        strike.closedAt = clock
        val hero = HeroRoster.find(strike.heroId)
        val place = "the fight with ${hero?.name ?: "a hero"}"
        when (outcome) {
            StrikeStatus.VILLAINS_WON -> hero?.let { h ->
                // The villains won: the hero is one of them now.
                turn(h, toVillain = true, where = place, at = strike.where)
                state(h.id).health = 50f
                notoriety += 2.0 + h.tier
            }
            StrikeStatus.HERO_WON -> {
                // The hero won: every villain who came after them is a hero now.
                strike.villainIds.mapNotNull { HeroRoster.find(it) }.filter { sideOf(it) == Side.VILLAIN }.forEach { v ->
                    turn(v, toVillain = false, where = place, at = strike.where)
                    state(v.id).health = max(state(v.id).health, 30f)
                }
                hero?.let { state(it.id).wins++ }
            }
            StrikeStatus.CALLED_OFF -> log("The hunt for ${hero?.name ?: "a hero"} was called off.")
            else -> Unit
        }
        units.values.filter { it.targetId == strike.id }.toList().forEach { sendHome(it) }
    }

    // ---- Spawning ------------------------------------------------------------------------------

    /** A new random emergency at a real place, weighted so small ones are common and disasters rare. */
    fun spawn(): Incident? {
        if (places.isEmpty()) return null
        val place = pickPlace() ?: return null
        val candidates = HeroEmergencies.types.filter { HeroEmergencies.fits(it, place.kind) }
        if (candidates.isEmpty()) return null
        val weights = candidates.map { exp(-it.baseSeverity / 18.0) }
        var roll = random.nextDouble() * weights.sum()
        var type = candidates.last()
        for (i in candidates.indices) {
            roll -= weights[i]
            if (roll <= 0) { type = candidates[i]; break }
        }
        val stageRoll = random.nextFloat()
        val stage = when {
            stageRoll < 0.5f -> Stage.REPORTED
            stageRoll < 0.85f -> Stage.CONFIRMED
            stageRoll < 0.97f -> Stage.ESCALATING
            else -> Stage.CRITICAL
        }
        return open(HeroEmergencies.of(type, stage), place)
    }

    fun open(emergency: Emergency, place: HeroPlace, causedBy: String? = null): Incident {
        val incident = Incident(newId("i"), emergency.id, place, clock)
        incident.causedBy = causedBy
        // HERO MODE: a villain is sometimes still at the scene of an emergency they could have
        // caused, and has to be beaten before the clean-up can finish.
        if (mode == Side.HERO && causedBy == null && emergency.type.cause != Cause.ACCIDENT && random.nextFloat() < VILLAIN_ON_SCENE) {
            team(Side.VILLAIN).filter { emergency.type.cause in it.causes && state(it.id).outUntil <= clock && deployed(it) == null }
                .randomOrNull(random)?.let { v ->
                    incident.villainId = v.id
                    incident.villainHealth = villainMaxHealth(v)
                }
        }
        if (mode == Side.VILLAIN) incident.aiDispatchAt = clock + 4.0 + random.nextDouble() * 10.0
        incidents[incident.id] = incident
        val who = incident.villainId?.let { HeroRoster.find(it)?.name }?.let { " $it is there." }.orEmpty()
        log("${emergency.title} at ${place.name} (severity ${emergency.severity}).$who", emergency.severity >= 50)
        return incident
    }

    private fun villainMaxHealth(v: Character) = 60f + v.tier * 20f

    private fun pickPlace(): HeroPlace? {
        if (places.isEmpty()) return null
        // Most calls are close to home; the rest are anywhere in the state.
        val near = places.filter { MapGeo.distanceMetres(it.point(), home) < 15_000 }
        val pool = if (near.isNotEmpty() && random.nextFloat() < 0.6f) near else places
        return pool.random(random)
    }

    // ---- The clock -----------------------------------------------------------------------------

    fun tick(dt: Double) {
        if (dt <= 0) return
        clock += dt
        if (clock >= nextSpawnAt) {
            if (incidents.values.count { it.status == IncidentStatus.OPEN } < maxOpen) spawn()
            nextSpawnAt = clock + spawnEvery * (0.5 + random.nextDouble())
        }
        moveUnits(dt)
        plots.values.toList().forEach { tickPlot(it, dt) }
        strikes.values.toList().forEach { tickStrike(it, dt) }
        incidents.values.toList().forEach { tickIncident(it, dt) }
        aftermaths.values.toList().forEach { tickAftermath(it, dt) }
        moveResponders()
        recover(dt)
        // Forget closed incidents and plots after a while; their scars stay.
        incidents.values.removeAll { it.status != IncidentStatus.OPEN && clock - it.closedAt > 30 && aftermaths.values.none { a -> a.incidentId == it.id } }
        plots.values.removeAll { (it.status == PlotStatus.DONE || it.status == PlotStatus.FOILED) && units.values.none { u -> u.targetId == it.id } }
        strikes.values.removeAll { it.status != StrikeStatus.TRAVELLING && it.status != StrikeStatus.FIGHTING && units.values.none { u -> u.targetId == it.id } }
    }

    private fun moveUnits(dt: Double) {
        units.values.toList().forEach { u ->
            when (u.state) {
                UnitState.ROUTING -> if (clock - u.routingSince > ROUTE_TIMEOUT) {
                    val to = targetPoint(u)
                    if (to == null) units.remove(u.id) else applyPath(u, listOf(u.position, to))
                }
                UnitState.TRAVELLING, UnitState.RETURNING -> {
                    val f = ((clock - u.departedAt) / u.travelSeconds).coerceIn(0.0, 1.0)
                    u.position = pointAlong(u.path, f * u.pathLength)
                    val c = HeroRoster.find(u.characterId)!!
                    state(c.id).energy = (state(c.id).energy - 0.1f * dt.toFloat()).coerceAtLeast(0f)
                    if (f >= 1.0) {
                        if (u.state == UnitState.RETURNING) units.remove(u.id)
                        else arrive(u)
                    }
                }
                // Standing at something that is gone (a strike from before the game was closed): home.
                UnitState.ON_SCENE -> if (targetPoint(u) == null) sendHome(u)
            }
        }
    }

    private fun arrive(u: FieldUnit) {
        val incident = incidents[u.targetId]
        val plot = plots[u.targetId]
        val strike = strikes[u.targetId]
        when {
            incident != null && incident.status == IncidentStatus.OPEN -> u.state = UnitState.ON_SCENE
            plot != null && plot.status in setOf(PlotStatus.TRAVELLING, PlotStatus.INDUCING) -> u.state = UnitState.ON_SCENE
            strike != null && strike.status in setOf(StrikeStatus.TRAVELLING, StrikeStatus.FIGHTING) -> u.state = UnitState.ON_SCENE
            else -> sendHome(u)
        }
    }

    private fun onScene(id: String) = units.values.filter { it.targetId == id && it.state == UnitState.ON_SCENE }

    private fun tickIncident(incident: Incident, dt: Double) {
        if (incident.status != IncidentStatus.OPEN) return
        // The heroes here (villains who caused it may be standing here too: they are foes, see foesAt).
        val crew = onScene(incident.id).filter { u -> HeroRoster.find(u.characterId)?.let { sideOf(it) } == Side.HERO }
        val emergency = incident.emergency
        val heroesComing = units.values.any { u -> u.targetId == incident.id && HeroRoster.find(u.characterId)?.let { sideOf(it) } == Side.HERO }
        if (mode == Side.VILLAIN && incident.aiDispatchAt in 0.0..clock && !heroesComing) {
            incident.aiDispatchAt = -1.0
            dispatchAiHeroes(incident.id, emergency, incident.place)
        }
        val fighting = crew.isNotEmpty() && foesAt(incident).isNotEmpty()
        if (crew.isEmpty() || fighting) {
            // Nobody working it -- nobody there, or everyone there fighting: it gets worse, and if it is left at its
            // worst, it is lost (and whoever is still fighting is left for the police).
            if (clock - incident.stageSince > ESCALATE_EVERY) {
                val next = emergency.stage.next()
                if (next != null) {
                    incident.emergencyId = HeroEmergencies.of(emergency.type, next).id
                    incident.stageSince = clock
                    log("${incident.emergency.title} at ${incident.place.name} — now severity ${incident.severity}.", incident.severity >= 50)
                } else if (clock - incident.stageSince > FAIL_AFTER) {
                    close(incident, IncidentStatus.FAILED)
                    return
                }
            }
            if (!fighting) return
        }
        val heroes = crew.map { HeroRoster.find(it.characterId)!! }
        // A villain at the scene -- and any heroes they have turned -- fight back, and nothing else
        // gets done until they are all down.
        if (foesAt(incident).isNotEmpty()) {
            fight(incident, crew, heroes, dt)
            return
        }
        // The work, and what it costs the people doing it.
        val sorted = heroes.map { effectiveness(it, emergency) }.sortedDescending()
        val team = sorted.mapIndexed { i, e -> e / (1f + 0.3f * i) }.sum()
        incident.progress += dt * team / workOf(emergency)
        heroes.forEach { h ->
            val s = state(h.id)
            val exposure = 0.4f + 2f * emergency.type.hazards.sumOf { weakness(h, it).toDouble() }.toFloat()
            damage(h, hurt(h, emergency.severity / 100f * exposure) * dt.toFloat())
            s.energy = (s.energy - 0.6f * dt.toFloat()).coerceAtLeast(0f)
        }
        checkDowned(incident.id)
        if (incident.progress >= 1.0) close(incident, IncidentStatus.RESOLVED)
    }

    fun workOf(emergency: Emergency): Double = 30.0 + emergency.severity * 8.0

    /**
     * The villain at [incident] (while still standing), every goon they have turned there, and -- villain mode -- the
     * player's villains who caused it and stayed to fight the heroes who come.
     */
    fun foesAt(incident: Incident): List<Character> {
        val out = ArrayList<Character>()
        incident.villainId?.let { HeroRoster.find(it) }?.takeIf { incident.villainHealth > 0f }?.let { out += it }
        incident.goons.mapNotNull { HeroRoster.find(it) }.forEach { out += it }
        onScene(incident.id).mapNotNull { HeroRoster.find(it.characterId) }
            .filter { sideOf(it) == Side.VILLAIN && it !in out && state(it.id).health > 0f }.forEach { out += it }
        return out
    }

    /** Health of a foe at [incident], 0..1 of their full health. */
    fun foeHealth(incident: Incident, c: Character): Float =
        if (c.id == incident.villainId) incident.villainHealth / villainMaxHealth(c) else state(c.id).health / 100f

    /**
     * Heroes against the villain and their goons. Whoever falls is decided by who is STRONGER: a hero
     * who drops facing a stronger villain side is turned into a goon and fights their old team; a foe
     * who drops facing stronger heroes is brought over -- a villain becomes a hero, a goon is
     * themselves again. Otherwise the fallen just leave the fight (recovering, or locked up).
     */
    private fun fight(incident: Incident, crew: List<FieldUnit>, heroes: List<Character>, dt: Double) {
        val foes = foesAt(incident)
        val heroPower = heroes.sumOf { power(it).toDouble() }
        val foePower = foes.sumOf { power(it).toDouble() }
        // Heroes' blows, shared out over the foes.
        val dealt = heroes.sumOf { attack(it).toDouble() } * 0.6 / foes.size
        foes.forEach { f ->
            val hit = (dealt * dt * (1 - powers(f)[Power.DURABILITY.ordinal] / 30.0).coerceAtLeast(0.2)).toFloat()
            if (f.id == incident.villainId) incident.villainHealth -= hit else damage(f, hit)
        }
        // The foes' blows, shared out over the heroes.
        val taken = foes.sumOf { attack(it).toDouble() } * 0.5 / heroes.size
        heroes.forEach { h -> damage(h, hurt(h, taken.toFloat()) * dt.toFloat()) }

        // Foes who fell.
        foes.forEach { f ->
            val down = if (f.id == incident.villainId) incident.villainHealth <= 0f else state(f.id).health <= 0f
            if (!down) return@forEach
            val s = state(f.id)
            if (f.id == incident.villainId) incident.villainHealth = 0f else incident.goons.remove(f.id)
            // A villain who caused this and stayed to fight walks off the scene, whatever becomes of them.
            units.values.firstOrNull { it.characterId == f.id && it.targetId == incident.id }?.let { sendHome(it) }
            if (heroPower > power(f) * 2f) {
                // Beaten by a stronger side: brought over, and off to the heroes' base.
                turn(f, toVillain = false, where = incident.place.name, at = incident.place.point())
                s.health = 30f
                s.outUntil = clock + 120
            } else {
                s.health = max(s.health, 1f)
                s.outUntil = clock + 600
                log("${f.name} was beaten at ${incident.place.name} and locked up.", true)
            }
        }
        // Heroes who fell.
        crew.forEach { u ->
            val h = HeroRoster.find(u.characterId)!!
            val s = state(h.id)
            if (s.health > 0f) return@forEach
            if (foePower > heroPower && foesAt(incident).isNotEmpty()) {
                // Beaten by a stronger side: turned, and off to the villains' lair.
                turn(h, toVillain = true, where = incident.place.name, at = incident.place.point())
                s.health = 60f
                // The scene still calls for "Hero down": a hero was lost here.
                incident.heroDown = true
            } else {
                s.health = 1f
                s.outUntil = clock + 180.0
                log("${h.name} is down and pulling out to recover.", true)
                sendHome(u)
            }
        }
        if (foesAt(incident).isEmpty()) {
            if (incident.heroDown) log("The villains at ${incident.place.name} are beaten.", true)
            incident.heroDown = false
        }
    }

    /**
     * "Hero down": every hero in the field near [incident] is called in, and half the heroes waiting
     * at base -- or, if half is not enough, as many more as it takes for the heroes sent to clearly
     * outmatch the villain and the goons. Returns what happened.
     */
    fun heroDown(incident: Incident): String {
        if (incident.status != IncidentStatus.OPEN) return "That emergency is over."
        val foes = foesAt(incident)
        if (foes.isEmpty()) return "Nobody there needs saving now."
        val target = incident.place.point()
        // Heroes already out nearby, unless they are in a fight of their own.
        val nearby = units.values.filter { u ->
            val c = HeroRoster.find(u.characterId) ?: return@filter false
            sideOf(c) == Side.HERO && u.targetId != incident.id && MapGeo.distanceMetres(u.position, target) < NEARBY_METRES &&
                (incidents[u.targetId]?.let { foesAt(it).isEmpty() } ?: true)
        }
        nearby.forEach { u ->
            u.targetId = incident.id
            u.home = home
            u.path = emptyList()
            u.state = UnitState.ROUTING
            u.routingSince = clock
            if (u.flying) applyPath(u, listOf(u.position, target))
        }
        var sent = nearby.mapNotNull { HeroRoster.find(it.characterId) }.sumOf { power(it).toDouble() } +
            onScene(incident.id).mapNotNull { HeroRoster.find(it.characterId) }.sumOf { power(it).toDouble() }
        val needed = foes.sumOf { power(it).toDouble() } * 2.5
        val idle = team(Side.HERO).filter { available(it) }.sortedByDescending { power(it) }
        val chosen = ArrayList<Character>()
        for (c in idle) {
            if (chosen.size >= (idle.size + 1) / 2 && sent >= needed) break
            chosen += c
            sent += power(c)
        }
        chosen.forEach { launch(it, incident.id, home, target, ai = false) }
        val names = (nearby.mapNotNull { HeroRoster.find(it.characterId)?.name } + chosen.map { it.name })
        log("Hero down at ${incident.place.name}! ${names.size} heroes answering.", true)
        return if (names.isEmpty()) "No heroes are free to answer." else
            "${names.size} heroes answering: ${names.take(6).joinToString()}${if (names.size > 6) " and ${names.size - 6} more" else ""}."
    }

    private fun damage(c: Character, amount: Float) {
        val s = state(c.id)
        s.health = (s.health - amount).coerceAtLeast(0f)
    }

    /** A character at zero health is out of the fight: home to recover (heroes) or into a cell (villains). */
    private fun checkDowned(targetId: String) {
        onScene(targetId).forEach { u ->
            val c = HeroRoster.find(u.characterId)!!
            val s = state(c.id)
            if (s.health <= 0f) {
                s.health = 1f
                s.outUntil = clock + if (sideOf(c) == Side.VILLAIN) 600.0 else 180.0
                log(if (sideOf(c) == Side.VILLAIN) "${c.name} was captured." else "${c.name} is down and pulling out to recover.", true)
                sendHome(u)
            }
        }
    }

    private fun close(incident: Incident, status: IncidentStatus) {
        incident.status = status
        incident.closedAt = clock
        val emergency = incident.emergency
        val crew = units.values.filter { it.targetId == incident.id }
        if (status == IncidentStatus.RESOLVED) {
            resolved++
            val earned = SP_PER_SEVERITY * emergency.severity
            crew.filter { u -> u.state == UnitState.ON_SCENE && HeroRoster.find(u.characterId)?.let { sideOf(it) } == Side.HERO }.forEach { u ->
                val s = state(u.characterId)
                s.skillPoints += earned
                s.wins++
            }
            if (mode == Side.HERO) reputation += emergency.severity / 4.0
            log("${emergency.type.title} at ${incident.place.name} is under control. +%.4f skill points each.".format(earned), emergency.severity >= 40)
        } else {
            failed++
            if (mode == Side.HERO) reputation = max(0.0, reputation - emergency.severity / 5.0)
            log("${emergency.type.title} at ${incident.place.name} got out of hand.", true)
        }
        val scar = leaveScar(incident.place, emergency, villain = incident.causedBy != null || incident.villainId != null)
        // Heroes and villains still fighting when it ends stay and fight on -- until one side is down, or the police
        // arrive and take whoever is still there. Everyone else goes home.
        val heroesHere = crew.filter { it.state == UnitState.ON_SCENE && HeroRoster.find(it.characterId)?.let { c -> sideOf(c) } == Side.HERO }
        val brawl = heroesHere.isNotEmpty() && foesAt(incident).isNotEmpty()
        crew.forEach { u -> if (!(brawl && u.state == UnitState.ON_SCENE)) sendHome(u) }
        dispatchServices(incident, scar, brawl)
    }

    private fun tickPlot(plot: Plot, dt: Double) {
        if (plot.status == PlotStatus.DONE || plot.status == PlotStatus.FOILED) return
        val crew = onScene(plot.id).filter { sideOf(HeroRoster.find(it.characterId)!!) == Side.VILLAIN }
        val heroes = onScene(plot.id).filter { sideOf(HeroRoster.find(it.characterId)!!) == Side.HERO }
        val emergency = plot.emergency
        if (crew.isEmpty()) {
            if (plot.status == PlotStatus.INDUCING || units.values.none { it.targetId == plot.id && sideOf(HeroRoster.find(it.characterId)!!) == Side.VILLAIN }) {
                foil(plot)
            }
            return
        }
        if (plot.status == PlotStatus.TRAVELLING) {
            plot.status = PlotStatus.INDUCING
            log("${crew.joinToString { HeroRoster.find(it.characterId)!!.name }} began causing ${emergency.type.title.lowercase()} at ${plot.place.name}.")
        }
        if (!plot.heroesSent) {
            plot.heroesSent = true
            dispatchAiHeroes(plot.id, emergency, plot.place, fight = true)
        }
        val villains = crew.map { HeroRoster.find(it.characterId)!! }
        val rate = villains.sumOf { Character.TIER_SCALE[(it.tier - 1).coerceIn(0, 4)].toDouble() } / (6.0 + emergency.severity * 0.3)
        // Heroes on the scene slow the scheme as well as fighting the villains behind it.
        plot.progress += dt * rate * (if (heroes.isEmpty()) 1.0 else 0.5)
        if (heroes.isNotEmpty()) {
            val heroChars = heroes.map { HeroRoster.find(it.characterId)!! }
            val toVillains = heroChars.sumOf { attack(it).toDouble() } * 0.6 / villains.size
            villains.forEach { v -> damage(v, hurt(v, toVillains.toFloat()) * dt.toFloat()) }
            val toHeroes = villains.sumOf { attack(it).toDouble() } * 0.5 / heroChars.size
            heroChars.forEach { h -> damage(h, hurt(h, toHeroes.toFloat()) * dt.toFloat()) }
            // The same rule as a hero-mode fight: whoever falls to a stronger side is turned.
            val villainPower = villains.sumOf { power(it).toDouble() }
            val heroPower = heroChars.sumOf { power(it).toDouble() }
            onScene(plot.id).forEach { u ->
                val c = HeroRoster.find(u.characterId)!!
                val s = state(c.id)
                if (s.health > 0f) return@forEach
                val wasVillain = sideOf(c) == Side.VILLAIN
                val stronger = if (wasVillain) heroPower > power(c) * 2f else villainPower > heroPower
                if (!stronger) return@forEach
                turn(c, toVillain = !wasVillain, where = plot.place.name, at = plot.place.point())
                s.health = if (wasVillain) 30f else 60f
                if (wasVillain) s.outUntil = clock + 120
            }
            checkDowned(plot.id)
        }
        if (onScene(plot.id).none { sideOf(HeroRoster.find(it.characterId)!!) == Side.VILLAIN }) {
            foil(plot)
            return
        }
        if (plot.progress >= 1.0) {
            plot.status = PlotStatus.DONE
            plotsDone++
            val earned = SP_PER_SEVERITY * emergency.severity
            villains.forEach { v ->
                state(v.id).skillPoints += earned
                state(v.id).wins++
            }
            notoriety += emergency.severity / 4.0
            log("${emergency.type.title} at ${plot.place.name}: done. +%.4f skill points each.".format(earned), true)
            val incident = open(emergency, plot.place, causedBy = villains.first().id)
            // The villains stay at the emergency they caused, to fight the heroes as they arrive; the heroes who failed
            // to stop it go home, and fresh ones are called to the scene.
            onScene(plot.id).forEach { u ->
                if (sideOf(HeroRoster.find(u.characterId)!!) == Side.VILLAIN) { u.targetId = incident.id; u.state = UnitState.ON_SCENE }
                else sendHome(u)
            }
            log("${villains.joinToString { it.name }} ${if (villains.size == 1) "stays" else "stay"} at ${plot.place.name} to meet the heroes.", true)
            incident.aiDispatchAt = clock + 2.0
        }
    }

    private fun foil(plot: Plot) {
        plot.status = PlotStatus.FOILED
        plotsFoiled++
        log("The heroes stopped ${plot.emergency.type.title.lowercase()} at ${plot.place.name}.", true)
        units.values.filter { it.targetId == plot.id }.forEach { sendHome(it) }
    }

    // ---- Emergency services ---------------------------------------------------------------------

    /** The real stations of [kind] (fire stations, hospitals, police stations among the places), nearest [to] first. */
    fun stations(kind: ServiceKind, to: LatLon? = null): List<HeroPlace> {
        var all = places.filter { it.kind == kind.stationKind }
        // Pharmacies and clinics share the health category; ambulances come from hospitals where there are any.
        if (kind == ServiceKind.AMBULANCE) all.filter { HOSPITAL.containsMatchIn(it.name) }.takeIf { it.isNotEmpty() }?.let { all = it }
        return if (to == null) all else all.sortedBy { MapGeo.distanceMetres(it.point(), to) }
    }

    /**
     * Once [incident] is over: firefighters from the nearest fire station to repair the damage, paramedics from the
     * nearest hospital for the injured, police from the nearest police station to take anyone still fighting there.
     */
    private fun dispatchServices(incident: Incident, scar: Scar, brawl: Boolean) {
        val severity = incident.severity
        val injured = 1 + severity / 12 + (if (incident.heroDown) 1 else 0)
        val a = Aftermath(newId("a"), incident.id, incident.place, clock, injured, scar.id, damageLeft = 10.0 + severity * 1.5)
        a.brawl = brawl
        aftermaths[a.id] = a
        val counts = mapOf(
            ServiceKind.FIRE to (1 + severity / 40).coerceAtMost(4),
            ServiceKind.AMBULANCE to ((injured + 2) / 3).coerceIn(1, 3),
            ServiceKind.POLICE to (if (brawl) 2 + severity / 30 else 1).coerceAtMost(5),
        )
        val sent = ArrayList<String>()
        counts.forEach { (kind, n) ->
            val station = stations(kind, incident.place.point()).firstOrNull() ?: return@forEach
            repeat(n) {
                val r = Responder(newId("r"), kind, station.name, station.point(), a.id, station.point())
                setOff(r, listOf(station.point(), incident.place.point()), UnitState.TRAVELLING)
                responders[r.id] = r
            }
            sent += "${kind.label.lowercase()} from ${station.name}"
        }
        if (sent.isNotEmpty()) log("${sent.joinToString(", ").replaceFirstChar { it.uppercase() }} on the way to ${incident.place.name}.", brawl)
    }

    private fun setOff(r: Responder, path: List<LatLon>, state: UnitState) {
        r.path = path
        r.pathLength = pathLength(path)
        r.departedAt = clock
        r.travelSeconds = 3.0 + sqrt(r.pathLength) / (2.0 + r.kind.speed * 0.8)
        r.state = state
        r.work = 0.0
    }

    private fun moveResponders() {
        responders.values.toList().forEach { r ->
            if (r.state != UnitState.TRAVELLING && r.state != UnitState.RETURNING) return@forEach
            val f = ((clock - r.departedAt) / r.travelSeconds).coerceIn(0.0, 1.0)
            r.position = pointAlong(r.path, f * r.pathLength)
            if (f < 1.0) return@forEach
            if (r.state == UnitState.RETURNING) {
                responders.remove(r.id)
                if (r.kind == ServiceKind.AMBULANCE && r.work > 0) log("Paramedics brought the injured to ${r.stationName}.")
            } else r.state = UnitState.ON_SCENE
        }
    }

    private fun sendBack(r: Responder) = setOff(r, listOf(r.position, r.station), UnitState.RETURNING)

    /** Who is still at [a]'s scene: the heroes and villains who were fighting there when it ended. */
    private fun lingering(a: Aftermath): List<FieldUnit> =
        units.values.filter { it.targetId == a.incidentId && it.state == UnitState.ON_SCENE }

    private fun tickAftermath(a: Aftermath, dt: Double) {
        val incident = incidents[a.incidentId]
        val here = responders.values.filter { it.sceneId == a.id }
        val onScene = here.filter { it.state == UnitState.ON_SCENE }
        val police = onScene.filter { it.kind == ServiceKind.POLICE }

        // The fight goes on until one side is down -- or the police are there to stop it.
        if (a.brawl && incident != null) {
            val stay = lingering(a)
            val heroes = stay.filter { HeroRoster.find(it.characterId)?.let { c -> sideOf(c) } == Side.HERO }
            val foes = foesAt(incident)
            if (heroes.isEmpty() || foes.isEmpty()) {
                // One side beat the other: the winners leave before the police get there.
                a.brawl = false
                stay.forEach { sendHome(it) }
                if (incident.villainId != null && incident.villainHealth > 0f) incident.villainHealth = 0f
                if (police.isEmpty()) log("The fight at ${a.place.name} was over before the police arrived.")
            } else if (police.isEmpty()) {
                fight(incident, heroes, heroes.map { HeroRoster.find(it.characterId)!! }, dt)
            } else {
                arrest(a, incident, police, dt)
            }
        }

        // Firefighters repair the damage; paramedics load the injured and take them to hospital.
        onScene.filter { it.kind == ServiceKind.FIRE }.let { crew ->
            if (crew.isNotEmpty() && a.damageLeft > 0) {
                a.damageLeft -= dt * crew.size
                if (a.damageLeft <= 0) {
                    repair(a)
                    crew.forEach { sendBack(it) }
                }
            } else crew.forEach { sendBack(it) }
        }
        onScene.filter { it.kind == ServiceKind.AMBULANCE }.forEach { r ->
            r.work += dt
            if (r.work >= LOAD_SECONDS) {
                val taken = minOf(a.injured, 3)
                a.injured -= taken
                if (taken > 0) log("Paramedics took $taken injured from ${a.place.name} to ${r.stationName}.")
                sendBack(r)
                if (taken == 0) r.work = 0.0
            }
        }
        if (!a.brawl) police.forEach { sendBack(it) }
        if (!a.brawl && responders.values.none { it.sceneId == a.id }) aftermaths.remove(a.id)
    }

    /**
     * The police at a fight that outlasted its emergency: they take on both sides, and both sides can fight them. Whoever
     * falls is apprehended and locked up; if the police are beaten, whoever is left gets away.
     */
    private fun arrest(a: Aftermath, incident: Incident, police: List<Responder>, dt: Double) {
        val people = ArrayList<Pair<Character, FieldUnit?>>()
        lingering(a).forEach { u -> HeroRoster.find(u.characterId)?.let { people += it to u } }
        incident.villainId?.let { HeroRoster.find(it) }?.takeIf { incident.villainHealth > 0f && people.none { p -> p.first.id == it.id } }
            ?.let { people += it to null }
        if (people.isEmpty()) { a.brawl = false; return }
        // The officers' blows, shared out; every character's blows, shared out over the officers.
        val dealt = police.size * POLICE_ATTACK / people.size
        people.forEach { (c, _) ->
            val hit = (dealt * dt * (1 - powers(c)[Power.DURABILITY.ordinal] / 30.0).coerceAtLeast(0.2)).toFloat()
            if (c.id == incident.villainId) incident.villainHealth -= hit * 1.5f else damage(c, hit)
        }
        val back = people.sumOf { (c, _) -> attack(c).toDouble() } * 0.5 / police.size
        police.forEach { it.health -= (back * dt).toFloat() }
        val station = police.first().stationName
        people.forEach { (c, u) ->
            val down = if (c.id == incident.villainId) incident.villainHealth <= 0f else state(c.id).health <= 0f
            if (!down) return@forEach
            val s = state(c.id)
            s.health = max(s.health, 1f)
            s.outUntil = clock + JAIL_SECONDS
            if (c.id == incident.villainId) incident.villainHealth = 0f
            u?.let { units.remove(it.id) }
            log("${c.name} was apprehended by the police at ${a.place.name} and taken to $station.", true)
        }
        police.filter { it.health <= 0f }.forEach { r ->
            responders.remove(r.id)
            log("A police officer was hurt at ${a.place.name}.")
        }
        if (responders.values.none { it.sceneId == a.id && it.kind == ServiceKind.POLICE && it.health > 0f }) {
            // The police were beaten: whoever is left gets away.
            lingering(a).forEach { u -> HeroRoster.find(u.characterId)?.let { log("${it.name} fought off the police at ${a.place.name} and got away.", true) }; sendHome(u) }
            if (incident.villainHealth > 0f) incident.villainHealth = 0f
            a.brawl = false
        }
    }

    /** The firefighters' repair: the scar is made smaller and lighter, never erased (the map is the game's history). */
    private fun repair(a: Aftermath) {
        val i = scars.indexOfFirst { it.id == a.scarId }
        if (i >= 0) {
            val s = scars[i]
            scars[i] = s.copy(severity = (s.severity / 3).coerceAtLeast(1), radiusMetres = s.radiusMetres * 0.5)
        }
        log("Firefighters repaired the damage at ${a.place.name}.")
    }

    /** The AI heroes' response: the best free heroes for the job, more of them for worse emergencies. */
    private fun dispatchAiHeroes(targetId: String, emergency: Emergency, place: HeroPlace, fight: Boolean = false) {
        val count = 1 + emergency.severity / 30
        val free = team(Side.HERO).filter { available(it) }
        val chosen = free.sortedByDescending { if (fight) attack(it) else fit(it, emergency) }.take(count)
        val from = heroBase ?: home
        chosen.forEach { launch(it, targetId, from, place.point(), ai = true) }
        if (chosen.isNotEmpty()) log("${chosen.joinToString { it.name }} ${if (chosen.size == 1) "is" else "are"} responding at ${place.name}.")
    }

    private fun recover(dt: Double) {
        val busy = units.values.map { it.characterId }.toHashSet()
        states.values.forEach { s ->
            if (s.id in busy) return@forEach
            s.health = (s.health + 0.35f * dt.toFloat()).coerceAtMost(100f)
            s.energy = (s.energy + 0.6f * dt.toFloat()).coerceAtMost(100f)
            s.active.entries.removeAll { it.value <= clock }
        }
    }

    /** Health and energy recovered while the game was closed, capped at two hours' worth. */
    fun recoverWhileAway(seconds: Double) = recover(min(seconds, 7200.0))

    // ---- Scars ---------------------------------------------------------------------------------

    fun scarRadius(severity: Int): Double = 15.0 + severity.toDouble().pow(1.6) * 1.5

    private fun leaveScar(place: HeroPlace, emergency: Emergency, villain: Boolean): Scar {
        val scar = Scar(
            id = newId("s"),
            lat = place.lat,
            lon = place.lon,
            kind = emergency.type.scar,
            severity = emergency.severity,
            radiusMetres = scarRadius(emergency.severity),
            title = emergency.type.title,
            seed = random.nextInt(),
            villain = villain,
        )
        scars += scar
        if (scars.size > MAX_SCARS) {
            // The map keeps its history, but not forever at full detail: the smallest old marks go first.
            val drop = scars.withIndex().sortedWith(compareBy({ it.value.severity }, { it.index })).first().index
            scars.removeAt(drop)
        }
        return scar
    }

    // ---- Saving --------------------------------------------------------------------------------

    fun toJson(): JSONObject {
        val root = JSONObject()
        root.put("v", 1)
        root.put("clock", clock)
        root.put("mode", mode.name)
        root.put("reputation", reputation)
        root.put("notoriety", notoriety)
        root.put("resolved", resolved)
        root.put("failed", failed)
        root.put("plotsDone", plotsDone)
        root.put("plotsFoiled", plotsFoiled)
        root.put("nextId", nextId)
        root.put("nextSpawnAt", nextSpawnAt)
        root.put("home", point(home))
        heroBase?.let { root.put("heroBase", point(it)) }
        villainLair?.let { root.put("villainLair", point(it)) }
        val chars = JSONArray()
        states.values.forEach { s ->
            chars.put(JSONObject().apply {
                put("id", s.id)
                put("levels", JSONArray().apply { s.skillLevels.forEach { put(it) } })
                put("weak", JSONObject().apply { s.extraWeakness.forEach { (w, v) -> put(w.name, v.toDouble()) } })
                put("sp", s.skillPoints)
                put("health", s.health.toDouble())
                put("energy", s.energy.toDouble())
                put("out", s.outUntil)
                put("boosters", JSONObject().apply { s.boosters.forEach { (b, n) -> put(b.name, n) } })
                put("active", JSONObject().apply { s.active.forEach { (b, t) -> put(b.name, t) } })
                put("missions", s.missions)
                put("wins", s.wins)
                if (s.turned) put("turned", true)
            })
        }
        root.put("characters", chars)
        root.put("incidents", JSONArray().apply {
            incidents.values.filter { it.status == IncidentStatus.OPEN }.forEach { i ->
                put(JSONObject().apply {
                    put("id", i.id); put("e", i.emergencyId); put("place", place(i.place)); put("created", i.createdAt)
                    put("stageSince", i.stageSince); put("progress", i.progress)
                    i.villainId?.let { put("villain", it) }; put("villainHealth", i.villainHealth.toDouble())
                    i.causedBy?.let { put("causedBy", it) }; put("aiAt", i.aiDispatchAt)
                    if (i.goons.isNotEmpty()) put("goons", JSONArray().apply { i.goons.forEach { put(it) } })
                    if (i.heroDown) put("heroDown", true)
                })
            }
        })
        root.put("plots", JSONArray().apply {
            plots.values.filter { it.status == PlotStatus.TRAVELLING || it.status == PlotStatus.INDUCING }.forEach { p ->
                put(JSONObject().apply {
                    put("id", p.id); put("e", p.emergencyId); put("place", place(p.place)); put("created", p.createdAt)
                    put("villains", JSONArray().apply { p.villainIds.forEach { put(it) } })
                    put("status", p.status.name); put("progress", p.progress); put("heroesSent", p.heroesSent)
                })
            }
        })
        root.put("units", JSONArray().apply {
            units.values.forEach { u ->
                put(JSONObject().apply {
                    put("id", u.id); put("c", u.characterId); put("state", u.state.name); u.targetId?.let { put("target", it) }
                    put("home", point(u.home)); put("pos", point(u.position)); put("flying", u.flying); put("ai", u.ai)
                    put("path", JSONArray().apply { u.path.forEach { put(point(it)) } })
                    put("departed", u.departedAt); put("travel", u.travelSeconds); put("routing", u.routingSince)
                })
            }
        })
        root.put("scars", JSONArray().apply {
            scars.forEach { s ->
                put(JSONObject().apply {
                    put("id", s.id); put("lat", s.lat); put("lon", s.lon); put("kind", s.kind.name); put("sev", s.severity)
                    put("r", s.radiusMetres); put("title", s.title); put("seed", s.seed); put("villain", s.villain)
                })
            }
        })
        return root
    }

    private fun point(p: LatLon) = JSONArray().put(p.lat).put(p.lon)
    private fun pointOf(a: JSONArray?) = if (a == null || a.length() < 2) null else LatLon(a.getDouble(0), a.getDouble(1))
    private fun place(p: HeroPlace) = JSONObject().apply { put("id", p.id); put("name", p.name); put("lat", p.lat); put("lon", p.lon); put("kind", p.kind) }
    private fun placeOf(o: JSONObject) = HeroPlace(o.optString("id"), o.optString("name"), o.optDouble("lat"), o.optDouble("lon"), o.optString("kind"))

    fun loadJson(root: JSONObject) {
        clock = root.optDouble("clock")
        mode = runCatching { Side.valueOf(root.optString("mode", "HERO")) }.getOrDefault(Side.HERO)
        reputation = root.optDouble("reputation")
        notoriety = root.optDouble("notoriety")
        resolved = root.optInt("resolved")
        failed = root.optInt("failed")
        plotsDone = root.optInt("plotsDone")
        plotsFoiled = root.optInt("plotsFoiled")
        nextId = root.optInt("nextId", 1)
        nextSpawnAt = root.optDouble("nextSpawnAt", clock + 8)
        pointOf(root.optJSONArray("home"))?.let { home = it }
        heroBase = pointOf(root.optJSONArray("heroBase"))
        villainLair = pointOf(root.optJSONArray("villainLair"))
        states.clear()
        root.optJSONArray("characters")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val s = CharacterState(o.optString("id"))
                o.optJSONArray("levels")?.let { l -> for (k in 0 until min(10, l.length())) s.skillLevels[k] = l.optInt(k) }
                o.optJSONObject("weak")?.let { w -> w.keys().forEach { k -> runCatching { s.extraWeakness[Weakness.valueOf(k)] = w.optDouble(k).toFloat() } } }
                s.skillPoints = o.optDouble("sp")
                s.health = o.optDouble("health", 100.0).toFloat()
                s.energy = o.optDouble("energy", 100.0).toFloat()
                s.outUntil = o.optDouble("out")
                o.optJSONObject("boosters")?.let { b -> b.keys().forEach { k -> runCatching { s.boosters[BoosterType.valueOf(k)] = b.optInt(k) } } }
                o.optJSONObject("active")?.let { b -> b.keys().forEach { k -> runCatching { s.active[BoosterType.valueOf(k)] = b.optDouble(k) } } }
                s.missions = o.optInt("missions")
                s.wins = o.optInt("wins")
                s.turned = o.optBoolean("turned")
                if (HeroRoster.find(s.id) != null) states[s.id] = s
            }
        }
        incidents.clear()
        root.optJSONArray("incidents")?.let { arr ->
            for (k in 0 until arr.length()) {
                val o = arr.optJSONObject(k) ?: continue
                val e = o.optInt("e")
                if (HeroEmergencies.byId(e) == null) continue
                val i = Incident(o.optString("id"), e, placeOf(o.optJSONObject("place") ?: continue), o.optDouble("created"))
                i.stageSince = o.optDouble("stageSince", i.createdAt)
                i.progress = o.optDouble("progress")
                i.villainId = o.optString("villain").ifBlank { null }
                i.villainHealth = o.optDouble("villainHealth").toFloat()
                i.causedBy = o.optString("causedBy").ifBlank { null }
                i.aiDispatchAt = o.optDouble("aiAt")
                o.optJSONArray("goons")?.let { g -> for (n in 0 until g.length()) g.optString(n).takeIf { HeroRoster.find(it) != null }?.let { i.goons += it } }
                i.heroDown = o.optBoolean("heroDown")
                incidents[i.id] = i
            }
        }
        plots.clear()
        root.optJSONArray("plots")?.let { arr ->
            for (k in 0 until arr.length()) {
                val o = arr.optJSONObject(k) ?: continue
                val ids = o.optJSONArray("villains")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                val p = Plot(o.optString("id"), o.optInt("e"), placeOf(o.optJSONObject("place") ?: continue), ids, o.optDouble("created"))
                p.status = runCatching { PlotStatus.valueOf(o.optString("status")) }.getOrDefault(PlotStatus.TRAVELLING)
                p.progress = o.optDouble("progress")
                p.heroesSent = o.optBoolean("heroesSent")
                plots[p.id] = p
            }
        }
        units.clear()
        root.optJSONArray("units")?.let { arr ->
            for (k in 0 until arr.length()) {
                val o = arr.optJSONObject(k) ?: continue
                if (HeroRoster.find(o.optString("c")) == null) continue
                val u = FieldUnit(
                    o.optString("id"), o.optString("c"),
                    runCatching { UnitState.valueOf(o.optString("state")) }.getOrDefault(UnitState.RETURNING),
                    o.optString("target").ifBlank { null },
                    pointOf(o.optJSONArray("home")) ?: home, pointOf(o.optJSONArray("pos")) ?: home,
                    o.optBoolean("flying"), o.optBoolean("ai"),
                )
                o.optJSONArray("path")?.let { p -> u.path = (0 until p.length()).mapNotNull { pointOf(p.optJSONArray(it)) } }
                u.pathLength = pathLength(u.path)
                u.departedAt = o.optDouble("departed")
                u.travelSeconds = o.optDouble("travel", 1.0)
                u.routingSince = o.optDouble("routing")
                units[u.id] = u
            }
        }
        scars.clear()
        root.optJSONArray("scars")?.let { arr ->
            for (k in 0 until arr.length()) {
                val o = arr.optJSONObject(k) ?: continue
                scars += Scar(
                    o.optString("id"), o.optDouble("lat"), o.optDouble("lon"),
                    runCatching { ScarKind.valueOf(o.optString("kind")) }.getOrDefault(ScarKind.MARK),
                    o.optInt("sev"), o.optDouble("r"), o.optString("title"), o.optInt("seed"), o.optBoolean("villain"),
                )
            }
        }
    }

    companion object {
        const val SP_PER_SEVERITY = 0.0025
        const val SKILL_STEP = 0.6f
        const val STRAIN_STEP = 0.05f
        const val MAX_SKILL = 10
        const val ROUTE_TIMEOUT = 6.0
        const val ESCALATE_EVERY = 90.0
        const val FAIL_AFTER = 150.0
        const val VILLAIN_ON_SCENE = 0.15f
        /** How far from a "Hero down" scene a hero already out on the map is called in from. */
        const val NEARBY_METRES = 8_000.0
        const val MAX_SCARS = 800
        /** Each police officer's blows, per second, shared over everyone still fighting at a scene. */
        const val POLICE_ATTACK = 9.0
        /** How long an apprehended character is locked up (seconds). */
        const val JAIL_SECONDS = 900.0
        /** How long paramedics take to load the injured at a scene. */
        const val LOAD_SECONDS = 8.0
        private val HOSPITAL = Regex("hospital|medical cent|infirmary|emergency", RegexOption.IGNORE_CASE)
    }
}
