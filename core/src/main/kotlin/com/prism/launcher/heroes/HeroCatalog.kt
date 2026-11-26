package com.prism.launcher.heroes

/**
 * The vocabulary of Heroes: what a character can do, what hurts them, and what their powers can
 * cause when they are pointed the wrong way.
 *
 * ## Why powers are a fixed vector
 *
 * An emergency is matched against a team, and a team is a handful of people with very different
 * gifts. Reducing every gift to the same fourteen numbers is what lets "a speedster and a medic" be
 * compared with "one flying strongman" for a collapsed bridge without a rule per pair. The numbers are
 * on a 0..~12 scale: 10 is the best in the world at that thing, 3 is a trained professional.
 */
enum class Power(val code: String, val label: String) {
    STRENGTH("STR", "Strength"),
    SPEED("SPD", "Speed"),
    FLIGHT("FLY", "Flight"),
    DURABILITY("DUR", "Durability"),
    COMBAT("CBT", "Combat"),
    RESCUE("RSC", "Rescue"),
    MEDICINE("MED", "Medicine"),
    TECH("TEC", "Tech"),
    INTELLECT("INT", "Intellect"),
    SUPPRESSION("SUP", "Suppression"),
    ELEMENTS("ELE", "Elements"),
    PSYCHIC("PSY", "Psychic"),
    MYSTIC("MYS", "Mystic"),
    STEALTH("STL", "Stealth");

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun of(code: String): Power = byCode[code] ?: error("Unknown power '$code'")
    }
}

/**
 * Something a character is vulnerable to, and a hazard an emergency can carry.
 *
 * The two are the same list on purpose: an emergency that is ON FIRE is dangerous to the hero who
 * fears fire, and the scale of that danger is the magnitude of the weakness (0..1).
 */
enum class Weakness(val code: String, val label: String) {
    FIRE("FIR", "Fire"),
    COLD("COL", "Cold"),
    ELECTRICITY("ELC", "Electricity"),
    WATER("WAT", "Water"),
    MAGIC("MAG", "Magic"),
    PSYCHIC("PSY", "Mind attacks"),
    SONIC("SON", "Sonic"),
    TOXINS("TOX", "Toxins"),
    RADIATION("RAD", "Radiation"),
    DARKNESS("DRK", "Darkness"),
    LIGHT("LIT", "Bright light"),
    STARSHARD("STA", "Starshard"),
    CROWDS("CRW", "Crowds"),
    FATIGUE("FAT", "Fatigue"),
    RECKLESSNESS("RCK", "Recklessness");

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun of(code: String): Weakness = byCode[code] ?: error("Unknown weakness '$code'")
    }
}

/**
 * What kind of power can START an emergency. Villains induce the emergencies whose cause is one of
 * theirs; an [ACCIDENT] is something nobody can cause on purpose (a cat up a tree, a heart attack).
 */
enum class Cause(val label: String) {
    ACCIDENT("Accident"),
    FIRE("Fire"),
    ICE("Ice"),
    WATER("Water"),
    STORM("Storm"),
    QUAKE("Earthquake"),
    TECH("Technology"),
    TOXIC("Toxins"),
    PSYCHIC("Mind control"),
    MYSTIC("Sorcery"),
    BRUTE("Brute force"),
    CRIME("Crime"),
    CHAOS("Chaos"),
    SONIC("Sound"),
    ELECTRIC("Electricity"),
    NATURE("Nature"),
    SHADOW("Darkness"),
    GRAVITY("Gravity"),
    COSMIC("Cosmic energy"),
    TIME("Time"),
}

/**
 * What an emergency leaves behind on the map. Every emergency leaves something -- even a cat
 * rescue leaves a small mark -- because the map is the history of the game.
 */
enum class ScarKind {
    MARK, SCORCH, SMOKE, FLOOD, CRATER, FROST, TOXIC, RUBBLE, CRACKS, BURN, GROWTH, DEBRIS, SHADOW, GLASS, RIFT,
}

/** One of a character's ten skills: the power it raises, and the weakness that grows to pay for it. */
data class Skill(val name: String, val power: Power, val strain: Weakness)

/**
 * A family of powers. A character is a primary theme at full strength plus a secondary at half,
 * which is how 200 characters come out of 30 themes without two of them having the same kit.
 */
data class Theme(
    val id: String,
    val label: String,
    val powers: Map<Power, Float>,
    val causes: Set<Cause>,
    val skills: List<Skill>,
)

/** What a character looks like; the same description paints the map icon and the portrait prompt. */
data class Look(
    val suit: Int,
    val accent: Int,
    val emblem: Emblem,
    val mask: Mask,
    val cape: Boolean,
    val build: Build,
    val hair: Int,
    /** 0 (lightest) .. 5 (darkest); [Look.SKIN] gives the colour. */
    val skin: Int,
    val glow: Boolean,
) {
    companion object {
        val SKIN = intArrayOf(
            0xFFF6D7C3.toInt(), 0xFFEBC0A0.toInt(), 0xFFD49E7A.toInt(),
            0xFFAE7651.toInt(), 0xFF7D5034.toInt(), 0xFF4F3121.toInt(),
        )
    }
}

enum class Emblem { BOLT, STAR, WING, WEB, SHIELD, FLAME, SNOW, EYE, HAMMER, ARROW, LEAF, WAVE, MOON, SUN, SKULL, ATOM, CROWN, CLAW, GEAR, FEATHER, DIAMOND, SPIRAL, HOURGLASS, NOTE, DROP, MOUNTAIN, HEART, CROSS, PAW, ORB, HORNS }
enum class Mask { NONE, DOMINO, COWL, HELMET, HOOD, VISOR, FULL, HORNS }
enum class Build { SLIM, ATHLETIC, BULKY }
enum class Gender { FEMALE, MALE, NEUTRAL }
enum class Side { HERO, VILLAIN }

/** A hero or villain as the catalog defines them; their progress lives in [CharacterState]. */
data class Character(
    val id: String,
    val name: String,
    val side: Side,
    val primary: Theme,
    val secondary: Theme,
    val tier: Int,
    val gender: Gender,
    val look: Look,
    val bio: String,
    /** Starting weaknesses, magnitude 0..1. */
    val weaknesses: Map<Weakness, Float>,
    val skills: List<Skill>,
) {
    /** Base powers before skills and boosters: primary at full strength, secondary at half, scaled by tier. */
    val basePowers: FloatArray by lazy {
        val scale = TIER_SCALE[(tier - 1).coerceIn(0, TIER_SCALE.size - 1)]
        FloatArray(Power.entries.size) { i ->
            val p = Power.entries[i]
            ((primary.powers[p] ?: 0f) + 0.5f * (secondary.powers[p] ?: 0f)).coerceAtMost(12f) * scale
        }
    }

    /** What this character's powers can cause, for a villain choosing what to do to a place. */
    val causes: Set<Cause> get() = primary.causes + secondary.causes

    fun power(p: Power): Float = basePowers[p.ordinal]

    companion object {
        val TIER_SCALE = floatArrayOf(0.7f, 0.85f, 1.0f, 1.12f, 1.25f)
    }
}

/**
 * The thirty themes. Each lists its powers (0..10), what it can cause, and ten skills.
 *
 * A skill's strain is the price of training it: speedsters burn out ([Weakness.FATIGUE]), fire
 * users become vulnerable to water, mind-readers to other minds. Training is never free, which is
 * the trade the player makes every time they press "+".
 */
object Themes {

    private fun theme(id: String, label: String, powers: String, causes: String, skills: String): Theme = Theme(
        id = id,
        label = label,
        powers = powers.split(',').associate { part ->
            val (code, value) = part.trim().split(':')
            Power.of(code) to value.toFloat()
        },
        causes = if (causes.isBlank()) emptySet() else causes.split(',').map { Cause.valueOf(it.trim()) }.toSet(),
        skills = skills.split(';').map { entry ->
            val (name, power, strain) = entry.trim().split(':')
            Skill(name, Power.of(power), Weakness.of(strain))
        }.also { require(it.size == 10) { "$id has ${it.size} skills" } },
    )

    val ALL: List<Theme> = listOf(
        theme("speed", "Speedster", "SPD:10,RSC:6,CBT:4,DUR:3,STL:2", "CHAOS,ELECTRIC",
            "Quick Step:SPD:FAT;Afterimage Dodge:DUR:FAT;Vortex Run:SUP:FAT;Rapid Evacuation:RSC:FAT;Phase Vibration:STL:RCK;" +
                "Hundred-Fist Flurry:CBT:RCK;Momentum Bank:SPD:ELC;Friction Shield:DUR:FIR;Rapid Triage:MED:FAT;Relay Sprint:RSC:CRW"),
        theme("power", "Powerhouse", "STR:10,FLY:8,DUR:10,SPD:6,CBT:6,RSC:5", "BRUTE,QUAKE",
            "Mountain Lift:STR:STA;Sky Patrol:FLY:FAT;Steel Skin:DUR:STA;Thunderclap:CBT:RCK;Freezing Breath:SUP:COL;" +
                "Heat Vision:CBT:LIT;Catch the Falling:RSC:CRW;Sonic Boom Flight:SPD:SON;X-Ray Sight:INT:RAD;Gentle Hands:MED:RCK"),
        theme("armor", "Armored Engineer", "TEC:10,FLY:6,DUR:6,CBT:6,INT:8,STR:5", "TECH,ELECTRIC",
            "Repulsor Array:CBT:ELC;Thruster Tuning:FLY:ELC;Plate Upgrade:DUR:WAT;Field Workshop:TEC:FAT;Targeting Suite:INT:ELC;" +
                "Foam Dispensers:SUP:WAT;Exo Lift:STR:ELC;Drone Swarm:RSC:ELC;Medical Payload:MED:ELC;Cloaking Plates:STL:RCK"),
        theme("detective", "Night Detective", "INT:9,STL:9,CBT:8,TEC:6,DUR:3,RSC:3", "CRIME,SHADOW",
            "Deductive Leap:INT:FAT;Shadow Walk:STL:LIT;Grapple Line:RSC:RCK;Utility Belt:TEC:FAT;Brawler's Instinct:CBT:RCK;" +
                "Forensic Kit:INT:TOX;Smoke Pellets:STL:TOX;Armored Cape:DUR:FIR;Field Medicine:MED:FAT;Interrogation:PSY:RCK"),
        theme("archer", "Marksman", "CBT:7,STL:6,INT:5,TEC:4,RSC:4,SPD:3", "CRIME",
            "Trick Arrows:TEC:RCK;Dead Eye:CBT:FAT;Rope Arrow:RSC:RCK;Rooftop Run:SPD:FAT;Foam Arrow:SUP:RCK;" +
                "Silent Draw:STL:CRW;Ricochet Shot:INT:RCK;Net Arrow:CBT:CRW;Flare Arrow:ELE:LIT;Tourniquet Training:MED:FAT"),
        theme("martial", "Martial Artist", "CBT:9,SPD:5,STL:6,DUR:4,RSC:3", "CRIME",
            "Iron Palm:CBT:RCK;Flowing Step:SPD:FAT;Ghost Stance:STL:LIT;Bone Conditioning:DUR:FAT;Pressure Points:MED:RCK;" +
                "Crowd Control Forms:CBT:CRW;Wall Run:RSC:RCK;Inner Calm:PSY:MAG;Disarm:CBT:RCK;Chi Breath:SUP:FAT"),
        theme("mystic", "Sorcerer", "MYS:10,PSY:5,INT:6,ELE:5,FLY:3,MED:4", "MYSTIC,SHADOW,TIME",
            "Warding Circle:DUR:MAG;Astral Projection:PSY:MAG;Portal Weave:SPD:MAG;Healing Rune:MED:MAG;Elemental Binding:ELE:MAG;" +
                "Spell Library:INT:FAT;Banishment:MYS:DRK;Levitation Charm:FLY:MAG;Rain Calling:SUP:MAG;Mirror Dimension:STL:PSY"),
        theme("psychic", "Telepath", "PSY:10,INT:7,STL:5,MED:3,RSC:3", "PSYCHIC,CHAOS",
            "Mind Link:PSY:PSY;Calm the Crowd:RSC:CRW;Thought Shield:DUR:PSY;Precog Flash:INT:PSY;Illusion Veil:STL:PSY;" +
                "Pain Dampening:MED:PSY;Psychic Lance:CBT:PSY;Search the Rubble:RSC:FAT;Memory Read:INT:PSY;Mass Persuasion:PSY:CRW"),
        theme("telekinetic", "Telekinetic", "PSY:7,STR:7,FLY:6,RSC:6,DUR:4,SUP:3", "GRAVITY,CHAOS,BRUTE",
            "Mind Lift:STR:PSY;Kinetic Bubble:DUR:PSY;Self Levitation:FLY:PSY;Debris Sweep:RSC:FAT;Force Push:CBT:PSY;" +
                "Fine Control:MED:PSY;Pressure Seal:SUP:PSY;Catch Volley:DUR:FAT;Bridge Hold:RSC:CRW;Mental Focus:INT:FAT"),
        theme("fire", "Pyrokinetic", "ELE:9,CBT:7,FLY:5,DUR:4,SUP:3", "FIRE",
            "Flame Lance:CBT:WAT;Heat Draw:SUP:WAT;Jet Flight:FLY:WAT;Ember Skin:DUR:COL;Furnace Core:ELE:WAT;" +
                "Smoke Sight:INT:TOX;Cauterize:MED:WAT;Firewall:DUR:WAT;Thermal Lift:FLY:COL;Backdraft Control:SUP:COL"),
        theme("ice", "Cryokinetic", "ELE:8,SUP:8,DUR:5,CBT:5,RSC:4", "ICE",
            "Ice Bridge:RSC:FIR;Flash Freeze:SUP:FIR;Frost Armor:DUR:FIR;Hail Barrage:CBT:FIR;Ice Slide:SPD:FIR;" +
                "Cold Snap:ELE:FIR;Cryo Stasis:MED:FIR;Snow Blind:STL:LIT;Glacier Wall:DUR:FAT;Thin Air Chill:SUP:FAT"),
        theme("water", "Tidecaller", "ELE:7,SUP:8,RSC:7,STR:6,DUR:5,SPD:4", "WATER,STORM",
            "Tidal Rescue:RSC:FIR;Water Jet:SUP:FIR;Deep Dive:DUR:FIR;Current Ride:SPD:ELC;Riptide Grip:STR:ELC;" +
                "Wave Wall:DUR:FAT;Sea Speech:PSY:CRW;Flood Draw:SUP:ELC;Pressure Punch:CBT:FIR;Hydration Healing:MED:FIR"),
        theme("storm", "Stormbringer", "ELE:10,FLY:7,CBT:6,SUP:5,RSC:3", "STORM,ELECTRIC,WATER",
            "Wind Rider:FLY:FAT;Lightning Call:CBT:WAT;Rain Squall:SUP:FAT;Calm the Sky:ELE:MAG;Fog Bank:STL:FAT;" +
                "Gale Lift:RSC:FAT;Static Sense:INT:ELC;Thunder Armor:DUR:WAT;Pressure Drop:ELE:FAT;Eye of the Storm:DUR:RCK"),
        theme("electric", "Voltaic", "ELE:8,TEC:6,CBT:7,SPD:6,DUR:3", "ELECTRIC,TECH",
            "Arc Bolt:CBT:WAT;Grid Sense:TEC:WAT;Magnetic Glide:FLY:WAT;Power Restore:TEC:FAT;Defibrillate:MED:WAT;" +
                "Overload:CBT:RCK;Static Field:DUR:WAT;Lightning Step:SPD:WAT;EMP Pulse:TEC:ELC;Conduction:ELE:WAT"),
        theme("earth", "Geokinetic", "ELE:8,STR:8,DUR:9,RSC:5,CBT:5", "QUAKE,BRUTE",
            "Stone Skin:DUR:WAT;Tremor Sense:INT:SON;Rock Wall:DUR:FAT;Earth Lift:STR:FAT;Sinkhole Seal:SUP:FAT;" +
                "Boulder Throw:CBT:RCK;Sand Burrow:STL:WAT;Mudslide Stop:RSC:WAT;Quake Dampening:ELE:FAT;Crystal Growth:ELE:SON"),
        theme("plant", "Verdant", "ELE:7,MED:7,RSC:6,STL:5,DUR:4", "NATURE,TOXIC",
            "Vine Lash:CBT:FIR;Root Cradle:RSC:FIR;Healing Sap:MED:FIR;Pollen Haze:STL:FIR;Bark Skin:DUR:FIR;" +
                "Forest Speech:INT:COL;Thorn Wall:DUR:FIR;Spore Purge:SUP:TOX;Rapid Bloom:ELE:COL;Sun Feeding:MED:DRK"),
        theme("animal", "Feral", "CBT:8,SPD:6,STL:7,DUR:5,STR:5,MED:3", "BRUTE,NATURE",
            "Claw Strike:CBT:RCK;Keen Nose:INT:TOX;Pounce:SPD:RCK;Regenerating Hide:DUR:FAT;Pack Call:RSC:CRW;" +
                "Night Vision:STL:LIT;Wall Climb:RSC:RCK;Berserk:STR:RCK;Lick the Wound:MED:TOX;Silent Hunt:STL:SON"),
        theme("size", "Size-Shifter", "STR:7,STL:7,TEC:6,DUR:5,RSC:5,INT:5", "BRUTE,TECH",
            "Giant Step:STR:FAT;Shrink Infiltration:STL:RCK;Quantum Suit:TEC:RAD;Ant Command:RSC:CRW;Size Punch:CBT:RCK;" +
                "Micro Surgery:MED:FAT;Mass Shift:DUR:FAT;Particle Calculus:INT:RAD;Giant Catch:RSC:FAT;Bullet Hop:SPD:RCK"),
        theme("stretch", "Elastic", "RSC:8,DUR:7,STL:5,CBT:5,INT:5", "CHAOS",
            "Long Reach:RSC:COL;Bounce Body:DUR:COL;Shape Mimic:STL:FIR;Rubber Net:RSC:FIR;Coil Strike:CBT:COL;" +
                "Parachute Form:FLY:COL;Seal Leak:SUP:COL;Body Bridge:RSC:FAT;Absorb Impact:DUR:FIR;Surgical Fingers:MED:COL"),
        theme("sonic", "Sonic", "ELE:6,CBT:7,SUP:5,INT:5,RSC:3", "SONIC,CHAOS",
            "Canary Cry:CBT:SON;Echolocation:INT:SON;Sound Barrier:DUR:SON;Resonant Shatter:STR:SON;Sonic Fire Snuff:SUP:SON;" +
                "Subsonic Calm:PSY:SON;Siren Call:RSC:CRW;Sound Glide:FLY:SON;Pressure Wave:CBT:SON;Quiet Zone:STL:SON"),
        theme("light", "Photon", "ELE:7,FLY:7,SPD:7,CBT:6,STL:3", "COSMIC,FIRE",
            "Light Speed Hop:SPD:DRK;Hard Light Wall:DUR:DRK;Laser Precision:CBT:DRK;Lantern Beacon:RSC:DRK;Prism Bend:STL:DRK;" +
                "Solar Flight:FLY:DRK;Healing Glow:MED:DRK;Blinding Flash:CBT:LIT;Light Construct:STR:MAG;Spectrum Scan:INT:DRK"),
        theme("shadow", "Umbral", "STL:10,MYS:5,CBT:6,SPD:5,PSY:3", "SHADOW,CRIME",
            "Shadow Step:SPD:LIT;Darkness Cloak:STL:LIT;Shade Blades:CBT:LIT;Night Terror:PSY:LIT;Umbral Bind:CBT:MAG;" +
                "Gloom Shield:DUR:LIT;Silent Room:STL:SON;Dark Sight:INT:LIT;Shadow Pocket:RSC:LIT;Eclipse:ELE:LIT"),
        theme("gravity", "Graviton", "ELE:7,STR:8,FLY:8,DUR:6,CBT:5", "GRAVITY,QUAKE",
            "Weightless Field:RSC:RAD;Crush Well:CBT:RAD;Float Debris:STR:FAT;Orbit Flight:FLY:RAD;Mass Anchor:DUR:RAD;" +
                "Lensing Veil:STL:RAD;Tidal Pull:SUP:RAD;Slow Fall:RSC:FAT;Event Horizon:CBT:RCK;Graviton Sense:INT:RAD"),
        theme("healer", "Medic", "MED:10,RSC:7,PSY:4,DUR:4,INT:5", "TOXIC",
            "Laying On Hands:MED:FAT;Triage Sense:INT:FAT;Pain Transfer:DUR:FAT;Mass Revival:MED:CRW;Antitoxin Touch:SUP:TOX;" +
                "Calm Words:PSY:CRW;Field Hospital:RSC:FAT;Bone Knit:MED:RAD;Plague Ward:DUR:TOX;Second Wind:RSC:FAT"),
        theme("cosmic", "Cosmic", "ELE:8,FLY:9,DUR:8,STR:7,CBT:7,MYS:4", "COSMIC,GRAVITY",
            "Star Flight:FLY:STA;Nova Blast:CBT:RCK;Cosmic Shield:DUR:STA;Matter Shaping:ELE:MAG;Stellar Lift:STR:STA;" +
                "Void Breathing:DUR:RAD;Cosmic Awareness:INT:PSY;Radiant Mend:MED:STA;Starlight Snuff:SUP:STA;Pulsar Sweep:RSC:RAD"),
        theme("warrior", "Mythic Warrior", "STR:8,CBT:9,DUR:8,FLY:4,MYS:4,ELE:4", "BRUTE,STORM,MYSTIC",
            "Hammer Throw:CBT:MAG;Divine Constitution:DUR:MAG;Lasso of Candor:PSY:MAG;Shield Wall:DUR:FAT;War Cry:RSC:CRW;" +
                "Godly Strength:STR:MAG;Sky Leap:FLY:RCK;Battle Healing:MED:MAG;Thunder Strike:ELE:WAT;Ancient Tactics:INT:RCK"),
        theme("soldier", "Super-Soldier", "CBT:8,DUR:6,RSC:7,STR:6,INT:6,SPD:4", "CRIME",
            "Shield Throw:CBT:FAT;Serum Endurance:DUR:FAT;Command Presence:RSC:CRW;Tactical Plan:INT:FAT;Combat Medic:MED:FAT;" +
                "Parachute Drop:FLY:RCK;Breach and Clear:STR:RCK;Squad Cover:DUR:RCK;Night Ops:STL:FAT;Evac Protocol:RSC:FAT"),
        theme("toxic", "Toxicologist", "ELE:6,INT:7,MED:5,STL:4,CBT:5", "TOXIC,NATURE",
            "Venom Spit:CBT:TOX;Antidote Craft:MED:TOX;Gas Cloud:STL:TOX;Acid Touch:STR:TOX;Lab Genius:INT:TOX;" +
                "Chemical Armor:DUR:FIR;Neutralizer:SUP:TOX;Pheromone Pull:PSY:TOX;Toxic Sense:INT:TOX;Corrosive Spray:CBT:FIR"),
        theme("synth", "Synthezoid", "TEC:8,DUR:8,STR:6,FLY:5,INT:8,CBT:5", "TECH,ELECTRIC",
            "Density Shift:DUR:ELC;Solar Gem Beam:CBT:ELC;Network Dive:TEC:ELC;Self Repair:DUR:ELC;Phase Through:STL:ELC;" +
                "Calculation Engine:INT:ELC;Hover Mode:FLY:ELC;Hydraulic Arms:STR:WAT;Medical Database:MED:ELC;Rescue Protocols:RSC:ELC"),
        theme("time", "Chronomancer", "INT:8,MYS:7,SPD:6,STL:5,PSY:4", "TIME,MYSTIC",
            "Rewind Moment:MED:FAT;Haste:SPD:FAT;Freeze Frame:SUP:FAT;Future Glimpse:INT:PSY;Paradox Shield:DUR:MAG;" +
                "Slow Field:CBT:FAT;Age Debris:STR:MAG;Time Pocket:RSC:FAT;Loop Lock:CBT:MAG;Temporal Fade:STL:MAG"),
    )

    private val byId = ALL.associateBy { it.id }
    fun of(id: String): Theme = byId[id] ?: error("Unknown theme '$id'")
}
