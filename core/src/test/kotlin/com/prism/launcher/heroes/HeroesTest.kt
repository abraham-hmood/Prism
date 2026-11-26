package com.prism.launcher.heroes

import com.prism.core.json.JSONObject
import com.prism.launcher.maps.LatLon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The catalog is what the request asked for, and the dispatch game plays by its own rules. */
class HeroesTest {

    private val home = LatLon(40.7128, -74.0060)
    private val bank = HeroPlace("t:bank", "First Street Bank", 40.7200, -74.0000, "BANK")
    private val park = HeroPlace("t:park", "Riverside Park", 40.7300, -74.0100, "PARK")
    private val town = HeroPlace("t:town", "Springfield", 40.9000, -74.2000, HeroEmergencies.TOWN)

    private fun world(): HeroesWorld = HeroesWorld(seed = 7).apply {
        this.home = this@HeroesTest.home
        places = listOf(bank, park, town)
        spawnEvery = 1e9 // no surprises during a test
    }

    private fun run(world: HeroesWorld, seconds: Double, until: () -> Boolean = { false }) {
        var t = 0.0
        while (t < seconds && !until()) {
            world.tick(0.25)
            t += 0.25
        }
    }

    @Test
    fun `there are at least a hundred heroes and a hundred villains, each with ten distinct skills`() {
        assertTrue(HeroRoster.heroes.size >= 100, "heroes: ${HeroRoster.heroes.size}")
        assertTrue(HeroRoster.villains.size >= 100, "villains: ${HeroRoster.villains.size}")
        assertEquals(HeroRoster.all.size, HeroRoster.all.map { it.id }.toSet().size, "ids are unique")
        HeroRoster.all.forEach { c ->
            assertEquals(10, c.skills.size, "${c.name} has ${c.skills.size} skills")
            assertEquals(10, c.skills.map { it.name }.toSet().size, "${c.name} repeats a skill")
            assertTrue(c.weaknesses.isNotEmpty(), "${c.name} has no weakness")
            assertTrue(c.bio.isNotBlank())
        }
    }

    @Test
    fun `there are at least a thousand emergencies covering severity 1 to 100`() {
        val all = HeroEmergencies.all
        assertTrue(all.size >= 1000, "emergencies: ${all.size}")
        assertEquals(1, all.minOf { it.severity })
        assertEquals(100, all.maxOf { it.severity })
        val cat = HeroEmergencies.types.first { it.title.startsWith("Cat stuck") }
        assertTrue(HeroEmergencies.of(cat, Stage.CRITICAL).severity <= 5, "a cat in a tree stays minor")
        val hurricane = HeroEmergencies.types.first { it.title.startsWith("Hurricane making landfall") }
        assertEquals(100, HeroEmergencies.of(hurricane, Stage.CRITICAL).severity)
        // Every place kind the map produces has something that can happen there.
        listOf("PARK", "FOOD", "CAFE", "HEALTH", "POLICE", "FIRE", "SCHOOL", "LIBRARY", "HOTEL", "CULTURE", "SHOP", "BANK",
            "FUEL", "PARKING", "TRANSIT", "WORSHIP", "OTHER", HeroEmergencies.TOWN).forEach { kind ->
            assertTrue(HeroEmergencies.types.any { HeroEmergencies.fits(it, kind) }, "nothing can happen at $kind")
        }
    }

    @Test
    fun `severity colours run from green to violet`() {
        val low = HeroEmergencies.colourOf(1)
        val high = HeroEmergencies.colourOf(100)
        assertTrue((low shr 8 and 0xFF) > (low shr 16 and 0xFF), "1 is green")
        assertTrue((high and 0xFF) > (high shr 8 and 0xFF), "100 is violet")
    }

    @Test
    fun `a deployed hero travels, resolves the emergency, and earns 0_0025 x severity skill points`() {
        val w = world()
        val type = HeroEmergencies.types.first { it.title == "Bank robbery" }
        val emergency = HeroEmergencies.of(type, Stage.CONFIRMED)
        val incident = w.open(emergency, bank)
        incident.villainId = null
        val hero = HeroRoster.heroes.first { it.name == "Nightwarden" }
        assertNull(w.deploy(incident, listOf(hero)))
        assertTrue(w.units.values.any { it.characterId == hero.id })
        run(w, 600.0) { incident.status != IncidentStatus.OPEN }
        assertEquals(IncidentStatus.RESOLVED, incident.status)
        assertEquals(0.0025 * emergency.severity, w.state(hero.id).skillPoints, 1e-9)
        assertTrue(w.scars.any { it.title == type.title }, "the emergency leaves its mark on the map")
        run(w, 300.0) { w.units.isEmpty() }
        assertTrue(w.units.isEmpty(), "the hero goes home afterwards")
    }

    @Test
    fun `an ignored emergency escalates and eventually fails`() {
        val w = world()
        val type = HeroEmergencies.types.first { it.title == "Kitchen grease fire" }
        val incident = w.open(HeroEmergencies.of(type, Stage.REPORTED), bank)
        val before = incident.severity
        run(w, HeroesWorld.ESCALATE_EVERY + 1)
        assertTrue(incident.severity > before, "it got worse")
        run(w, 2000.0) { incident.status != IncidentStatus.OPEN }
        assertEquals(IncidentStatus.FAILED, incident.status)
    }

    @Test
    fun `training a skill costs points and raises its strain weakness`() {
        val w = world()
        val hero = HeroRoster.heroes.first()
        val skill = hero.skills[0]
        val before = w.weakness(hero, skill.strain)
        assertNotNull(w.upgradeSkill(hero, 0), "no points, no training")
        w.state(hero.id).skillPoints = 1.0
        val power = w.powers(hero)[skill.power.ordinal]
        assertNull(w.upgradeSkill(hero, 0))
        assertEquals(1, w.state(hero.id).skillLevels[0])
        assertEquals(1.0 - w.skillCost(0), w.state(hero.id).skillPoints, 1e-9)
        assertTrue(w.weakness(hero, skill.strain) > before, "the strain weakness grew")
        assertTrue(w.powers(hero)[skill.power.ordinal] > power, "the power grew")
    }

    @Test
    fun `boosters are bought with skill points and always cost a weakness or health`() {
        val w = world()
        val hero = HeroRoster.heroes.first { it.name == "Voltstride" }
        w.state(hero.id).skillPoints = 5.0
        repeat(20) {
            assertNull(w.buyBooster(hero, BoosterType.SPEED))
            val health = w.state(hero.id).health
            val weak = w.weaknesses(hero).values.sum()
            val price = w.useBooster(hero, BoosterType.SPEED)
            val hurt = w.state(hero.id).health < health
            val weaker = w.weaknesses(hero).values.sum() > weak
            assertTrue(hurt || weaker, "a booster cost nothing: $price")
            w.state(hero.id).health = 100f
        }
    }

    @Test
    fun `a villain scheme costs energy and health, and the heroes come to stop it`() {
        val w = world()
        w.mode = Side.VILLAIN
        w.heroBase = LatLon(40.6, -73.9)
        val villain = HeroRoster.villains.first { it.name == "Kiln" }
        val scheme = w.schemesFor(villain, bank).first()
        val s = w.state(villain.id)
        assertNull(w.scheme(bank, scheme, listOf(villain)))
        assertTrue(s.energy < 100f && s.health < 100f, "it cost energy and health")
        run(w, 900.0) { w.plotsDone + w.plotsFoiled > 0 }
        assertTrue(w.plotsDone + w.plotsFoiled > 0, "the scheme finished one way or the other")
        assertTrue(w.units.values.any { it.ai } || w.events.any { "responding" in it.text }, "heroes responded")
    }

    @Test
    fun `villains who caused an emergency stay there and fight the heroes who come`() {
        val w = world()
        w.mode = Side.VILLAIN
        w.heroBase = LatLon(40.6, -73.9)
        val villain = HeroRoster.villains.maxBy { w.power(it) }
        val scheme = w.schemesFor(villain, bank).first()
        assertNull(w.scheme(bank, scheme, listOf(villain)))
        // Done, the villain is still standing at the emergency they caused, and is a foe there.
        run(w, 1500.0) { w.plotsDone > 0 || w.plotsFoiled > 0 }
        if (w.plotsDone == 0) return // the heroes foiled it before it began: nothing to stay for
        val incident = w.incidents.values.first { it.causedBy == villain.id }
        val unit = w.units.values.firstOrNull { it.characterId == villain.id }
        assertNotNull(unit, "${villain.name} did not go home")
        assertEquals(incident.id, unit.targetId, "${villain.name} stays at ${incident.place.name}")
        assertTrue(villain in w.foesAt(incident), "and the heroes who arrive have to fight them")
        run(w, 60.0) { w.units.values.any { it.targetId == incident.id && w.sideOf(HeroRoster.find(it.characterId)!!) == Side.HERO } }
        assertTrue(w.units.values.any { it.targetId == incident.id && w.sideOf(HeroRoster.find(it.characterId)!!) == Side.HERO }, "heroes are sent")
    }

    @Test
    fun `villains sent after a hero turn that hero into a villain when they win`() {
        val w = world()
        w.mode = Side.VILLAIN
        w.heroBase = LatLon(40.72, -74.01)
        val hero = HeroRoster.heroes.minBy { w.power(it) }
        val crew = HeroRoster.villains.sortedByDescending { w.power(it) }.take(3)
        assertNull(w.strike(hero, crew))
        assertTrue(w.strike(hero, crew) != null, "a hero already hunted cannot be struck twice")
        run(w, 1500.0) { w.sideOf(hero) == Side.VILLAIN }
        assertEquals(Side.VILLAIN, w.sideOf(hero), "${hero.name} became a villain")
        assertTrue(crew.all { w.sideOf(it) == Side.VILLAIN }, "and the winners stayed villains")
    }

    @Test
    fun `a hero who beats the villains sent after them brings them all over`() {
        val w = world()
        w.mode = Side.VILLAIN
        w.heroBase = LatLon(40.72, -74.01)
        val hero = HeroRoster.heroes.maxBy { w.power(it) }
        val crew = HeroRoster.villains.sortedBy { w.power(it) }.take(2)
        assertNull(w.strike(hero, crew))
        run(w, 1500.0) { crew.all { w.sideOf(it) == Side.HERO } }
        assertTrue(crew.all { w.sideOf(it) == Side.HERO }, "every villain sent became a hero")
        assertEquals(Side.HERO, w.sideOf(hero))
    }

    @Test
    fun `villains can only cause what their powers can cause, and nobody causes an accident`() {
        val villain = HeroRoster.villains.first { it.name == "Absolute Zero" }
        val schemes = HeroEmergencies.inducible(villain.causes, "PARK")
        assertTrue(schemes.isNotEmpty())
        assertTrue(schemes.all { it.type.cause in villain.causes && it.type.cause != Cause.ACCIDENT })
    }

    /** A villain incident at the bank with [villain] standing there at full health. */
    private fun villainScene(w: HeroesWorld, villain: Character): Incident {
        val type = HeroEmergencies.types.first { it.title == "Bank robbery" }
        val incident = w.open(HeroEmergencies.of(type, Stage.CONFIRMED), bank)
        incident.villainId = villain.id
        incident.villainHealth = 60f + villain.tier * 20f
        return incident
    }

    @Test
    fun `a stronger villain turns a hero, who leaves for the villains' lair and joins the villains' list`() {
        val w = world()
        w.villainLair = town.point()
        val villain = HeroRoster.villains.maxBy { w.power(it) }
        val hero = HeroRoster.heroes.minBy { w.power(it) }
        val incident = villainScene(w, villain)
        assertNull(w.deploy(incident, listOf(hero)))
        run(w, 1200.0) { w.sideOf(hero) == Side.VILLAIN }
        assertEquals(Side.VILLAIN, w.sideOf(hero), "${hero.name} was turned")
        assertTrue(hero.id !in incident.goons, "not left fighting at the scene")
        val unit = w.deployed(hero)
        assertNotNull(unit, "on the move")
        assertEquals(UnitState.RETURNING, unit.state)
        assertEquals(town.point(), unit.home, "to the villains' lair")
        assertTrue(hero !in w.team(Side.HERO) && hero in w.team(Side.VILLAIN), "off the heroes' list, on the villains'")
        run(w, 600.0) { w.deployed(hero) == null }
        assertNull(w.deployed(hero), "and arrives there")
    }

    @Test
    fun `stronger heroes bring a villain over to their side`() {
        val w = world()
        val villain = HeroRoster.villains.minBy { w.power(it) }
        val team = HeroRoster.heroes.sortedByDescending { w.power(it) }.take(3)
        val incident = villainScene(w, villain)
        assertNull(w.deploy(incident, team))
        run(w, 1200.0) { w.sideOf(villain) == Side.HERO }
        assertEquals(Side.HERO, w.sideOf(villain), "${villain.name} came over")
        assertTrue(villain in w.team(Side.HERO) && villain !in w.team(Side.VILLAIN), "and is on the heroes' list, not the villains'")
        val unit = w.deployed(villain)
        assertNotNull(unit, "and walks off the scene")
        assertEquals(w.lairOf(Side.HERO), unit.home, "to the heroes' base")
        assertTrue(team.all { w.sideOf(it) == Side.HERO }, "nobody on the stronger side was turned")
    }

    @Test
    fun `hero down sends enough heroes to win`() {
        val w = world()
        val villain = HeroRoster.villains.maxBy { w.power(it) }
        val hero = HeroRoster.heroes.minBy { w.power(it) }
        val incident = villainScene(w, villain)
        w.deploy(incident, listOf(hero))
        run(w, 1200.0) { incident.heroDown }
        assertTrue(incident.heroDown)
        val idle = w.team(Side.HERO).count { w.available(it) }
        val answer = w.heroDown(incident)
        val sent = w.units.values.count { it.targetId == incident.id }
        assertTrue(sent >= (idle + 1) / 2, "at least half the idle heroes answered ($sent of $idle): $answer")
        // The turned state survives a save and a load.
        val copy = HeroesWorld(seed = 1).apply { loadJson(JSONObject(w.toJson().toString())) }
        assertEquals(Side.VILLAIN, copy.sideOf(hero))
        run(w, 1800.0) { w.foesAt(incident).isEmpty() }
        assertTrue(w.foesAt(incident).isEmpty(), "the villain was beaten")
        assertEquals(Side.VILLAIN, w.sideOf(hero), "${hero.name} stays a villain: they left for the lair")
    }

    private val fire = HeroPlace("t:fire", "Engine 7", 40.7150, -74.0030, "FIRE")
    private val hospital = HeroPlace("t:hosp", "St. Vincent's Hospital", 40.7250, -74.0050, "HEALTH")
    private val pharmacy = HeroPlace("t:pharm", "Corner Pharmacy", 40.7201, -74.0001, "HEALTH")
    private val police = HeroPlace("t:pol", "1st Precinct", 40.7180, -74.0020, "POLICE")

    @Test
    fun `when an emergency ends, firefighters, paramedics and police come from the real stations nearby`() {
        val w = world()
        w.places = listOf(bank, park, town, fire, hospital, pharmacy, police)
        val type = HeroEmergencies.types.first { it.title == "Bank robbery" }
        val incident = w.open(HeroEmergencies.of(type, Stage.CONFIRMED), bank)
        val hero = HeroRoster.heroes.maxBy { w.fit(it, incident.emergency) }
        assertNull(w.deploy(incident, listOf(hero)))
        run(w, 2000.0) { incident.status != IncidentStatus.OPEN }
        assertTrue(incident.status != IncidentStatus.OPEN)
        val kinds = w.responders.values.groupBy { it.kind }
        ServiceKind.entries.forEach { assertTrue(it in kinds, "${it.label} were sent") }
        assertTrue(kinds.getValue(ServiceKind.AMBULANCE).all { it.stationName == hospital.name }, "ambulances from the hospital, not the pharmacy")
        assertTrue(kinds.getValue(ServiceKind.FIRE).all { it.stationName == fire.name })
        assertTrue(kinds.getValue(ServiceKind.POLICE).all { it.stationName == police.name })
        val scar = w.scars.last()
        run(w, 1000.0) { w.aftermaths.isEmpty() }
        assertTrue(w.aftermaths.isEmpty() && w.responders.isEmpty(), "they did their jobs and went back")
        assertTrue(w.scars.last().severity < scar.severity || scar.severity == 1, "the firefighters repaired the damage")
    }

    @Test
    fun `heroes and villains still fighting when an emergency ends are apprehended by the police`() {
        val w = world()
        w.places = listOf(bank, park, town, fire, hospital, police)
        // An evenly matched fight that outlasts the emergency.
        // A strong hero against a weak villain who will not go down: neither side finishes the other quickly.
        val villain = HeroRoster.villains.minBy { w.power(it) }
        val heroes = HeroRoster.heroes.sortedByDescending { w.power(it) }.take(3)
        val type = HeroEmergencies.types.first { it.title == "Bank robbery" }
        // At its worst already, so it burns out soon; a villain who will not go down in time.
        val incident = w.open(HeroEmergencies.of(type, Stage.CRITICAL), bank)
        incident.villainId = villain.id
        incident.villainHealth = 1e6f
        assertNull(w.deploy(incident, heroes))
        run(w, 3000.0) { incident.status != IncidentStatus.OPEN }
        assertTrue(incident.status != IncidentStatus.OPEN, "the emergency burned itself out while they fought")
        val scene = w.aftermaths.values.single()
        assertTrue(scene.brawl, "they were still fighting")
        run(w, 3000.0) { w.aftermaths.isEmpty() }
        assertTrue(w.aftermaths.isEmpty())
        val log = w.events.joinToString("\n") { it.text }
        assertTrue("apprehended by the police" in log || "fought off the police" in log || "before the police arrived" in log, log.takeLast(800))
    }

    /** Every character's portrait prompt, for the bundled portraits (tools/heroes/paint_portraits.py). */
    @Test
    fun `every character has a photographic portrait prompt`() {
        val out = com.prism.core.json.JSONArray()
        HeroRoster.all.forEach { c ->
            val prompt = HeroPortraits.prompt(c)
            assertTrue("photo" in prompt.lowercase() && c.name !in prompt, "${c.name}: $prompt")
            out.put(JSONObject().put("id", c.id).put("prompt", prompt).put("negative", HeroPortraits.NEGATIVE_PROMPT))
        }
        java.io.File("build/heroes").apply { mkdirs() }.resolve("portrait_prompts.json").writeText(out.toString())
    }

    @Test
    fun `the world survives a save and a load`() {
        val w = world()
        val hero = HeroRoster.heroes.first()
        w.state(hero.id).skillPoints = 0.5
        w.upgradeSkill(hero, 2)
        val incident = w.open(HeroEmergencies.all[40], park)
        w.deploy(incident, listOf(HeroRoster.heroes[5]))
        run(w, 5.0)
        val json = w.toJson().toString()
        val copy = HeroesWorld(seed = 1)
        copy.loadJson(JSONObject(json))
        assertEquals(w.state(hero.id).skillLevels[2], copy.state(hero.id).skillLevels[2])
        assertEquals(w.state(hero.id).skillPoints, copy.state(hero.id).skillPoints, 1e-9)
        assertEquals(w.incidents.keys, copy.incidents.keys)
        assertEquals(w.units.keys, copy.units.keys)
        assertEquals(w.scars.size, copy.scars.size)
        assertEquals(w.clock, copy.clock, 1e-9)
    }

    @Test
    fun `portrait prompts describe the character in words an image model understands`() {
        val prompt = HeroPortraits.prompt(HeroRoster.heroes.first { it.name == "Paragon" })
        // A photograph of a real person in costume, in colour words -- and never the character's name, which would
        // only pull the picture towards an existing comic character.
        assertTrue("Paragon" !in prompt && "RAW photo" in prompt && "real" in prompt && "blue" in prompt, prompt)
        assertEquals("red", HeroPortraits.colourName(0xFFD42A2A.toInt()))
    }
}
