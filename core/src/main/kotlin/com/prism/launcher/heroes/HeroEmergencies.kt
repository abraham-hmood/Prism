package com.prism.launcher.heroes

import kotlin.math.roundToInt

/**
 * Every emergency the game can produce: 260-odd situations, each in four stages, over a thousand in
 * all, on a 1..100 severity scale.
 *
 * ## Why stages rather than a thousand hand-written lines
 *
 * A dispatcher does not get "kitchen fire" once; they get it reported, confirmed, escalating and
 * critical, and those are genuinely different calls with different severities. Writing each base
 * situation once with what it needs, what is dangerous about it and where it can happen, and then
 * staging it, gives the thousand emergencies the game asks for without a thousand chances to get a
 * hazard wrong.
 *
 * A row is: title | base severity | needs (power:weight) | hazards | where | cause | what it leaves.
 * Places are the map's own POI categories ([com.prism.launcher.maps.PoiCategory] names, shortened),
 * TWN for a whole settlement, ANY for anywhere.
 */
data class EmergencyType(
    val index: Int,
    val title: String,
    val baseSeverity: Int,
    val needs: Map<Power, Float>,
    val hazards: Set<Weakness>,
    val places: Set<String>,
    val cause: Cause,
    val scar: ScarKind,
)

/** One of the four stages of an [EmergencyType]; this is what the game calls an emergency. */
data class Emergency(val id: Int, val type: EmergencyType, val stage: Stage) {
    val severity: Int = stage.severityOf(type.baseSeverity)
    val title: String get() = if (stage == Stage.CONFIRMED) type.title else "${type.title} — ${stage.label}"
}

enum class Stage(val label: String, val multiplier: Float) {
    REPORTED("Reported", 0.6f),
    CONFIRMED("Confirmed", 1.0f),
    ESCALATING("Escalating", 1.35f),
    CRITICAL("Critical", 1.75f);

    fun severityOf(base: Int): Int = (base * multiplier).roundToInt().coerceIn(1, 100)
    fun next(): Stage? = entries.getOrNull(ordinal + 1)
}

object HeroEmergencies {

    /** The place code a town-wide emergency uses. */
    const val TOWN = "TWN"
    const val ANYWHERE = "ANY"

    private val PLACE_CODES = mapOf(
        "PRK" to "PARK", "FOD" to "FOOD", "CAF" to "CAFE", "HLT" to "HEALTH", "POL" to "POLICE",
        "FST" to "FIRE", "SCH" to "SCHOOL", "LIB" to "LIBRARY", "HTL" to "HOTEL", "CUL" to "CULTURE",
        "SHP" to "SHOP", "BNK" to "BANK", "FUL" to "FUEL", "PKG" to "PARKING", "TRN" to "TRANSIT",
        "WOR" to "WORSHIP", "OTH" to "OTHER", "TWN" to TOWN, "ANY" to ANYWHERE,
    )

    private val TABLE = """
Cat stuck in a tree|2|RSC:3,FLY:1|-|PRK,OTH|ACCIDENT|MARK
Person locked out of their home|2|TEC:2,STL:1|-|OTH,HTL|ACCIDENT|MARK
Kite tangled in power lines|3|FLY:2,TEC:1|ELC|PRK|ACCIDENT|MARK
Lost child at the market|4|PSY:2,INT:2,RSC:1|CRW|SHP,PRK|ACCIDENT|MARK
Dog fallen into a storm drain|4|RSC:3,STR:1|WAT|PRK,PKG|ACCIDENT|MARK
Duckling family blocking traffic|3|RSC:2,SPD:1|-|PRK,TRN|ACCIDENT|MARK
Car keys dropped down an elevator shaft|3|RSC:2,TEC:1|-|HTL,PKG|ACCIDENT|MARK
Balloon escaped with a toddler's name on it|2|FLY:3|-|PRK|ACCIDENT|MARK
Shopping cart runaway on a hill|4|SPD:3,STR:1|-|SHP,PKG|ACCIDENT|MARK
Toddler locked in a car|7|TEC:2,STR:2,RSC:2|FIR|PKG,SHP|ACCIDENT|MARK
Tourist stuck on a statue|5|FLY:2,RSC:2|-|CUL|ACCIDENT|MARK
Swarm of bees in a playground|6|SUP:2,RSC:2|TOX|PRK,SCH|NATURE|MARK
Escaped zoo penguin|4|SPD:2,RSC:2|COL|CUL,PRK|ACCIDENT|MARK
Snake loose in a library|5|RSC:2,STL:1|TOX|LIB|NATURE|MARK
Pickpocket on the train|5|SPD:2,CBT:1,STL:1|CRW|TRN|CRIME|MARK
Purse snatching|5|SPD:3,CBT:1|-|SHP,PRK,TRN|CRIME|MARK
Graffiti crew on the town hall|4|STL:2,SPD:1|-|CUL,OTH|CRIME|MARK
Shoplifting ring|6|STL:2,INT:2,CBT:1|-|SHP|CRIME|MARK
Bicycle theft spree|4|SPD:2,INT:1|-|PRK,TRN,SCH|CRIME|MARK
Noise complaint turned shouting match|3|PSY:2,CBT:1|CRW,SON|FOD,OTH|ACCIDENT|MARK
Food truck fire|9|SUP:3,RSC:1|FIR|FOD,PKG|FIRE|SCORCH
Overflowing fountain|5|TEC:2,ELE:1|WAT|PRK,CUL|WATER|FLOOD
Fallen tree across the road|7|STR:3,RSC:1|-|PRK,TRN,OTH|NATURE|DEBRIS
Elevator stuck between floors|8|TEC:2,STR:2,RSC:2|CRW|HTL,SHP,HLT|ACCIDENT|MARK
Power outage on one block|8|TEC:3,ELE:1|ELC|OTH,SHP|ELECTRIC|BURN
Burst water main|10|STR:2,TEC:2,SUP:1|WAT|OTH,SHP,PKG|WATER|FLOOD
Hiker lost in the woods|9|FLY:2,INT:2,RSC:2|COL,FAT|PRK|ACCIDENT|MARK
Kayaker swept downstream|10|RSC:3,SPD:1,FLY:1|WAT|PRK|WATER|MARK
Swimmer in trouble|9|RSC:3,SPD:2|WAT|PRK,HTL|WATER|MARK
Heat stroke at the bus stop|6|MED:3,RSC:1|FIR|TRN|ACCIDENT|MARK
Allergic reaction at a restaurant|7|MED:3,SPD:1|-|FOD,CAF|ACCIDENT|MARK
Heart attack at the gym|11|MED:4,SPD:2|-|PRK,SHP|ACCIDENT|MARK
Choking diner|6|MED:3,SPD:1|-|FOD,CAF|ACCIDENT|MARK
Broken leg on a climbing wall|7|MED:2,RSC:2|-|PRK|ACCIDENT|MARK
Wedding party stuck in a cable car|12|FLY:2,RSC:3,TEC:1|CRW|CUL,PRK|ACCIDENT|MARK
Scaffolding collapse|16|STR:3,RSC:3,MED:1|-|OTH,SHP,CUL|ACCIDENT|RUBBLE
Window washer platform dangling|13|FLY:3,RSC:2|-|HTL,BNK,SHP|ACCIDENT|MARK
Car crash at an intersection|14|RSC:2,MED:2,STR:1|FIR|TRN,PKG,FUL|ACCIDENT|DEBRIS
Motorbike pile-up|16|MED:3,RSC:2,STR:1|FIR|TRN,FUL|ACCIDENT|DEBRIS
Bus breakdown in a tunnel|12|TEC:2,RSC:2|CRW,TOX|TRN|ACCIDENT|SMOKE
Kitchen grease fire|12|SUP:3,RSC:1|FIR,TOX|FOD,CAF|FIRE|SCORCH
House fire|20|SUP:3,RSC:3,MED:1|FIR,TOX|OTH|FIRE|SCORCH
Apartment block fire|30|SUP:4,RSC:4,FLY:2,MED:1|FIR,TOX,CRW|HTL,OTH|FIRE|SCORCH
Warehouse fire|26|SUP:4,STR:1,RSC:1|FIR,TOX|SHP,OTH|FIRE|SCORCH
School science lab fire|18|SUP:3,RSC:2,MED:1|FIR,TOX,CRW|SCH|FIRE|SCORCH
Library fire|18|SUP:3,RSC:2|FIR,TOX|LIB|FIRE|SCORCH
Museum fire threatening the collection|24|SUP:4,RSC:2,STL:1|FIR,TOX|CUL|FIRE|SCORCH
Hotel fire|32|SUP:4,RSC:4,FLY:2|FIR,TOX,CRW|HTL|FIRE|SCORCH
Hospital wing fire|34|SUP:4,RSC:4,MED:3|FIR,TOX,CRW|HLT|FIRE|SCORCH
Petrol station fire|30|SUP:5,RSC:2|FIR,TOX|FUL|FIRE|SCORCH
Fuel tanker on fire|36|SUP:5,STR:2,RSC:2|FIR,TOX|FUL,TRN|FIRE|SCORCH
Parking garage fire|24|SUP:4,RSC:2|FIR,TOX|PKG|FIRE|SCORCH
Church fire|22|SUP:3,RSC:2|FIR|WOR|FIRE|SCORCH
Brush fire on the edge of town|26|SUP:4,ELE:2,FLY:1|FIR,FAT|PRK,TWN|FIRE|SCORCH
Wildfire|52|SUP:5,ELE:4,FLY:3,RSC:3|FIR,TOX,FAT|TWN,PRK|FIRE|SCORCH
Firestorm engulfing a district|58|SUP:6,ELE:5,RSC:4,FLY:3|FIR,TOX,FAT,CRW|TWN|FIRE|SCORCH
Smoke-filled subway station|20|RSC:3,SUP:2,MED:1|TOX,CRW,DRK|TRN|FIRE|SMOKE
Gas leak in a restaurant|14|TEC:2,RSC:2,INT:1|TOX,FIR|FOD,CAF|ACCIDENT|SMOKE
Gas main explosion|34|RSC:4,STR:3,MED:2,SUP:2|FIR,TOX|OTH,SHP|FIRE|CRATER
Chemical spill on the highway|30|SUP:3,TEC:2,MED:2|TOX,FIR|TRN,FUL|TOXIC|TOXIC
Chlorine leak at the pool|18|SUP:2,MED:3,RSC:2|TOX|PRK,HTL|TOXIC|TOXIC
Carbon monoxide in a school|20|MED:3,RSC:3,INT:1|TOX,CRW|SCH|TOXIC|TOXIC
Contaminated water supply|36|INT:3,MED:4,TEC:2|TOX,CRW|TWN|TOXIC|TOXIC
Food poisoning outbreak|22|MED:4,INT:2|TOX,CRW|FOD,SCH,HTL|TOXIC|TOXIC
Pandemic cluster at a hospital|44|MED:6,INT:3,RSC:2|TOX,CRW,FAT|HLT|TOXIC|TOXIC
Radiation leak at a research lab|46|TEC:4,SUP:3,MED:3,DUR:2|RAD,TOX|SCH,HLT,OTH|TOXIC|TOXIC
Nuclear plant meltdown|60|TEC:6,SUP:5,DUR:4,MED:3,FLY:2|RAD,FIR,TOX,FAT|TWN|TOXIC|TOXIC
Toxic sludge flowing into a river|32|SUP:3,ELE:3,TEC:2|TOX,WAT|PRK,TWN|TOXIC|TOXIC
Pesticide drift over a school|20|SUP:2,MED:3,ELE:1|TOX,CRW|SCH|TOXIC|TOXIC
Acid rain over the old town|34|ELE:4,SUP:3,MED:2|TOX|TWN|TOXIC|TOXIC
Flash flood in an underpass|22|RSC:4,SUP:2,STR:1|WAT|TRN,PKG|WATER|FLOOD
Flooded basement apartments|16|RSC:3,SUP:2,TEC:1|WAT,ELC|OTH,HTL|WATER|FLOOD
River bursting its banks|40|SUP:4,ELE:4,RSC:4,STR:2|WAT,FAT|TWN,PRK|WATER|FLOOD
Dam failure|58|STR:5,SUP:5,ELE:4,RSC:4,FLY:2|WAT,FAT,CRW|TWN|WATER|FLOOD
Storm surge on the waterfront|46|SUP:4,ELE:4,RSC:4,STR:2|WAT,ELC,FAT|TWN,HTL|WATER|FLOOD
Tsunami warning|56|SPD:4,RSC:5,FLY:3,ELE:3|WAT,CRW,FAT|TWN|WATER|FLOOD
Ferry taking on water|36|RSC:5,STR:3,SUP:2,FLY:1|WAT,COL,CRW|TRN|WATER|FLOOD
Car plunged into a river|18|RSC:4,STR:2,SPD:1|WAT,COL|PRK,TRN|ACCIDENT|FLOOD
Ice rink cracking under skaters|14|RSC:3,ELE:2|COL,WAT|PRK,CUL|ICE|FROST
Children through the ice on a pond|20|RSC:4,SPD:2,MED:1|COL,WAT|PRK|ICE|FROST
Blizzard stranding motorists|36|RSC:4,ELE:3,FLY:2,DUR:2|COL,FAT|TWN,TRN|ICE|FROST
Ice storm downing power lines|34|TEC:3,ELE:3,SUP:2|COL,ELC,FAT|TWN|ICE|FROST
Avalanche over a ski road|40|RSC:5,STR:3,ELE:3,FLY:2|COL,FAT|TWN,PRK|ICE|FROST
Flash freeze across the city|48|ELE:5,SUP:4,RSC:3,MED:2|COL,FAT,CRW|TWN|ICE|FROST
Frozen pipes bursting in a hospital|22|TEC:3,SUP:2,MED:2|COL,WAT|HLT|ICE|FROST
Hail storm smashing cars|18|ELE:3,DUR:2,RSC:1|-|TWN,PKG|STORM|DEBRIS
Thunderstorm with lightning strikes|22|ELE:3,TEC:2,RSC:2|ELC,WAT|TWN,PRK|STORM|BURN
Lightning strike on a church steeple|16|SUP:2,RSC:2,FLY:1|ELC,FIR|WOR|ELECTRIC|BURN
Microburst flattening a fairground|30|RSC:4,STR:3,MED:2|CRW,WAT|PRK,CUL|STORM|DEBRIS
Waterspout coming ashore|34|ELE:4,FLY:2,RSC:3|WAT,CRW|PRK,TWN|STORM|DEBRIS
Tornado touching down|50|ELE:5,RSC:4,STR:3,FLY:3|CRW,FAT,WAT|TWN|STORM|DEBRIS
Tornado outbreak|58|ELE:6,RSC:5,STR:4,FLY:4,SPD:2|CRW,FAT,WAT|TWN|STORM|DEBRIS
Hurricane making landfall|60|ELE:6,RSC:6,STR:5,FLY:4,SUP:3|WAT,CRW,FAT,ELC|TWN|STORM|DEBRIS
Tropical storm flooding streets|44|ELE:4,RSC:4,SUP:4|WAT,ELC,FAT|TWN|STORM|FLOOD
Dust storm blinding a highway|26|ELE:3,RSC:3,MED:1|TOX,DRK|TRN,FUL|STORM|DEBRIS
Heatwave overwhelming the hospitals|38|MED:5,SUP:3,ELE:2|FIR,CRW,FAT|HLT,TWN|STORM|SCORCH
Drought fire risk|28|ELE:4,SUP:3|FIR,FAT|TWN,PRK|NATURE|SCORCH
Sinkhole swallowing a car park|28|STR:3,RSC:3,ELE:2|-|PKG,SHP|QUAKE|CRATER
Sinkhole under a house|20|RSC:3,STR:2,ELE:1|-|OTH|QUAKE|CRATER
Landslide over the main road|36|STR:4,ELE:4,RSC:3|FAT|TRN,TWN|QUAKE|RUBBLE
Mudslide burying homes|42|STR:4,RSC:5,ELE:3,MED:2|WAT,FAT|TWN|QUAKE|RUBBLE
Minor earthquake|24|RSC:3,STR:2,MED:1|CRW|TWN|QUAKE|CRACKS
Earthquake|50|RSC:5,STR:5,MED:4,ELE:2|CRW,FAT|TWN|QUAKE|CRACKS
Major earthquake with aftershocks|60|RSC:6,STR:6,MED:5,ELE:3,FLY:2|CRW,FAT,FIR|TWN|QUAKE|CRACKS
Volcanic ash cloud|44|ELE:5,MED:3,FLY:2|TOX,FIR,FAT|TWN|QUAKE|SMOKE
Lava flow toward town|56|ELE:6,SUP:5,STR:3,RSC:4|FIR,TOX,FAT|TWN|QUAKE|SCORCH
Building collapse|40|STR:5,RSC:5,MED:3,PSY:1|CRW,FAT|OTH,HTL,SHP|QUAKE|RUBBLE
Bridge collapse with traffic on it|52|STR:6,FLY:4,RSC:5,MED:3|WAT,CRW|TRN,TWN|QUAKE|RUBBLE
Highway overpass cracking|30|STR:4,TEC:2,RSC:2|-|TRN|QUAKE|CRACKS
Stadium roof collapse|46|STR:5,RSC:5,MED:4|CRW,FAT|PRK,CUL|QUAKE|RUBBLE
Crane toppling onto a street|30|STR:5,FLY:2,RSC:2|CRW|OTH,SHP|ACCIDENT|RUBBLE
Mine collapse with miners trapped|44|STR:4,RSC:5,ELE:3,MED:2|DRK,TOX,FAT|TWN|QUAKE|RUBBLE
Tunnel cave-in|38|STR:5,RSC:4,ELE:2|DRK,CRW|TRN|QUAKE|RUBBLE
Train derailment|44|STR:4,RSC:5,MED:4|FIR,CRW|TRN|ACCIDENT|DEBRIS
Runaway train|40|SPD:5,STR:5,TEC:2|CRW|TRN|TECH|DEBRIS
Subway train stuck in the dark|22|TEC:3,RSC:3,PSY:1|DRK,CRW|TRN|ELECTRIC|MARK
Airliner with failed landing gear|46|FLY:5,STR:5,TEC:3|FIR,CRW|TRN,TWN|TECH|DEBRIS
Small plane crash|34|RSC:4,MED:4,SUP:2|FIR,TOX|PRK,TWN|ACCIDENT|CRATER
Helicopter down on a rooftop|28|RSC:4,SUP:2,FLY:2|FIR|HLT,HTL|ACCIDENT|SCORCH
Hot air balloon drifting into power lines|18|FLY:4,TEC:1|ELC|PRK|ACCIDENT|BURN
Space debris falling on the city|50|FLY:5,STR:4,DUR:3,INT:2|FIR,RAD|TWN|COSMIC|CRATER
Meteor shower|54|FLY:5,STR:4,DUR:4,ELE:2|FIR,RAD|TWN|COSMIC|CRATER
City-killer asteroid on approach|60|FLY:6,STR:6,DUR:5,INT:4,TEC:3|RAD,FAT|TWN|COSMIC|CRATER
Satellite crashing into the suburbs|42|FLY:4,STR:3,TEC:3|RAD,FIR|TWN|COSMIC|CRATER
Solar flare frying the grid|46|TEC:5,ELE:4,INT:3|ELC,RAD,LIT|TWN|COSMIC|BURN
City-wide blackout|40|TEC:5,ELE:3,INT:2|DRK,CRW,ELC|TWN|ELECTRIC|BURN
Hospital generator failure|30|TEC:4,MED:4,ELE:2|ELC,FAT|HLT|ELECTRIC|BURN
Downed high-voltage line|20|TEC:3,ELE:2,DUR:1|ELC|TRN,OTH|ELECTRIC|BURN
Transformer explosion|22|TEC:3,SUP:2|ELC,FIR|OTH,SHP|ELECTRIC|BURN
Traffic lights hacked citywide|28|TEC:4,INT:3,SPD:2|CRW|TWN,TRN|TECH|MARK
Bank cyberattack|24|TEC:4,INT:4|-|BNK|TECH|MARK
Ransomware at the hospital|32|TEC:5,INT:4,MED:2|FAT|HLT|TECH|MARK
Hacked self-driving cars|32|TEC:4,SPD:3,STR:2|CRW|TRN,PKG|TECH|DEBRIS
Rogue drone swarm|30|TEC:3,CBT:3,FLY:2|ELC|TWN,PRK|TECH|DEBRIS
Malfunctioning factory robot|22|TEC:3,STR:2,CBT:2|ELC|OTH,SHP|TECH|DEBRIS
Giant robot rampage|50|STR:5,CBT:5,TEC:4,DUR:3|ELC,FIR,CRW|TWN|TECH|RUBBLE
Killer robot army|58|CBT:6,STR:5,TEC:5,DUR:4|ELC,FIR,CRW,FAT|TWN|TECH|RUBBLE
AI taking over the power grid|48|TEC:6,INT:5,PSY:1|ELC|TWN|TECH|BURN
Satellite weapon targeting the city|56|TEC:6,FLY:4,INT:4|RAD,LIT|TWN|TECH|CRATER
Bank robbery|20|CBT:3,STL:2,INT:2|CRW|BNK|CRIME|MARK
Armed bank robbery with hostages|32|CBT:4,PSY:3,STL:3,SPD:2|CRW|BNK|CRIME|MARK
Armoured car heist|26|CBT:4,SPD:3,STR:2|-|BNK,TRN|CRIME|DEBRIS
Jewellery store smash-and-grab|14|SPD:3,CBT:2|-|SHP|CRIME|GLASS
Museum art heist|22|STL:3,INT:4,CBT:1|-|CUL|CRIME|MARK
Casino robbery|28|CBT:3,STL:3,INT:3|CRW|HTL,CUL|CRIME|MARK
High-speed car chase|20|SPD:4,STR:2,FLY:1|CRW|TRN,FUL|CRIME|DEBRIS
Getaway boat in the harbour|20|SPD:3,ELE:2,CBT:2|WAT|TRN,TWN|CRIME|MARK
Hostage situation at a hotel|34|PSY:4,CBT:3,STL:3|CRW|HTL|CRIME|MARK
Hostage standoff at a school|40|PSY:5,CBT:3,STL:3,MED:1|CRW|SCH|CRIME|MARK
Gang shootout|30|CBT:5,DUR:3,MED:2|CRW,SON|OTH,PKG|CRIME|DEBRIS
Mob war in the docklands|38|CBT:5,INT:3,DUR:3|FIR,CRW|TWN,TRN|CRIME|DEBRIS
Prison riot|40|CBT:5,PSY:3,DUR:3|CRW,FIR|POL,TWN|CRIME|SMOKE
Prison break|42|CBT:5,SPD:3,INT:3,STL:2|CRW|POL,TWN|CRIME|RUBBLE
Police station under siege|36|CBT:5,DUR:3,STL:2|CRW,FIR|POL|CRIME|DEBRIS
Kidnapping in progress|26|SPD:3,INT:3,CBT:2,STL:2|-|PRK,SCH,SHP|CRIME|MARK
Drug lab explosion|28|SUP:3,MED:3,CBT:1|TOX,FIR|OTH|TOXIC|TOXIC
Smuggling ring at the port|24|INT:3,STL:3,CBT:2|WAT|TRN,TWN|CRIME|MARK
Counterfeit medicine racket|18|INT:3,MED:2,STL:1|TOX|HLT,SHP|CRIME|MARK
Arms deal in the car park|22|CBT:3,STL:3,INT:1|-|PKG|CRIME|MARK
Vandals torching parked cars|18|SUP:2,SPD:2,CBT:1|FIR|PKG|FIRE|SCORCH
Street race through downtown|16|SPD:4,STR:1|CRW|TRN,FUL|CRIME|DEBRIS
Stolen tanker heading for the tunnel|36|SPD:4,STR:4,TEC:2|FIR,TOX|TRN,FUL|CRIME|SCORCH
Bomb threat at the train station|34|TEC:4,INT:4,PSY:2,DUR:2|FIR,CRW|TRN|CRIME|MARK
Bomb found at the stadium|42|TEC:5,INT:4,DUR:3,SPD:2|FIR,CRW|PRK,CUL|CRIME|CRATER
Bomb on a bus|38|SPD:5,TEC:4,DUR:2|FIR,CRW|TRN|CRIME|CRATER
Dirty bomb threat|52|TEC:5,INT:5,SUP:3,DUR:3|RAD,CRW|TWN|TOXIC|TOXIC
Poisoned reservoir|46|INT:4,MED:5,TEC:3|TOX|TWN|TOXIC|TOXIC
Riot after the big match|30|PSY:4,CBT:3,DUR:2|CRW,FIR|PRK,TWN|CHAOS|SMOKE
Panic stampede at a concert|32|PSY:4,RSC:4,MED:3|CRW,SON|CUL,PRK|CHAOS|MARK
Mass brawl at the festival|22|CBT:3,PSY:3|CRW|PRK,CUL|CHAOS|MARK
Looting after the storm|26|CBT:3,PSY:3,STL:1|CRW|SHP,TWN|CHAOS|GLASS
Crowd crush at the station|30|PSY:4,RSC:4,STR:2|CRW|TRN|CHAOS|MARK
Laughing gas released in a mall|30|MED:4,SUP:3,PSY:2|TOX,CRW|SHP|CHAOS|TOXIC
Clown gang hijacking a parade|28|CBT:4,PSY:2,SPD:2|CRW,TOX|CUL,PRK|CHAOS|DEBRIS
Booby-trapped toy shop|24|TEC:4,STL:2,DUR:2|FIR|SHP|CHAOS|SCORCH
Exploding piñatas at a children's party|16|TEC:3,SPD:2,MED:1|FIR,CRW|PRK,FOD|CHAOS|SCORCH
Fear gas over the hospital|36|MED:4,PSY:4,SUP:2|PSY,TOX,CRW|HLT|PSYCHIC|TOXIC
Mass hypnosis at a rally|34|PSY:6,INT:2|PSY,CRW|PRK,CUL|PSYCHIC|MARK
Mind-controlled commuters|36|PSY:6,CBT:2,STL:2|PSY,CRW|TRN|PSYCHIC|MARK
Hallucination epidemic|40|PSY:5,MED:4,INT:2|PSY,CRW|TWN|PSYCHIC|SHADOW
Telepathic broadcast driving people mad|46|PSY:7,INT:3,TEC:2|PSY,SON,CRW|TWN|PSYCHIC|SHADOW
Sleeping sickness over a neighbourhood|30|PSY:4,MED:4|PSY|TWN,OTH|PSYCHIC|SHADOW
Possession at the cathedral|30|MYS:5,PSY:3|MAG,PSY|WOR|MYSTIC|SHADOW
Summoning circle in the museum|32|MYS:5,INT:2,CBT:2|MAG,DRK|CUL|MYSTIC|RIFT
Demon breaking into our world|50|MYS:6,CBT:5,DUR:3|MAG,FIR,DRK|TWN,WOR|MYSTIC|RIFT
Haunted hotel driving guests out|20|MYS:4,PSY:2|MAG,DRK|HTL|MYSTIC|SHADOW
Cursed artefact awakening|28|MYS:5,INT:3|MAG|CUL,LIB|MYSTIC|RIFT
Zombie outbreak|46|CBT:5,MYS:3,MED:3,DUR:3|TOX,CRW,FAT|TWN,HLT|MYSTIC|TOXIC
Undead rising in the cemetery|34|MYS:5,CBT:4|MAG,DRK|WOR,PRK|MYSTIC|RIFT
Dimensional rift over the park|48|MYS:6,INT:4,DUR:3|MAG,RAD|PRK,TWN|MYSTIC|RIFT
Portal spilling monsters|52|CBT:6,MYS:5,DUR:4|MAG,CRW,FAT|TWN|MYSTIC|RIFT
Spell turning people to stone|38|MYS:6,MED:3|MAG|CUL,PRK|MYSTIC|RUBBLE
Eternal night over the city|50|MYS:5,ELE:4,PSY:3|DRK,MAG,CRW|TWN|SHADOW|SHADOW
Shadow creatures in the subway|34|CBT:4,MYS:3,ELE:2|DRK,MAG|TRN|SHADOW|SHADOW
Living darkness swallowing a street|36|ELE:4,MYS:4,CBT:2|DRK,MAG|OTH,SHP|SHADOW|SHADOW
Blinding light weapon on a rooftop|30|CBT:4,DUR:3,STL:2|LIT|HTL,BNK|COSMIC|BURN
Time loop trapping a block|42|INT:5,MYS:5|MAG,PSY,FAT|OTH,TWN|TIME|RIFT
Time freeze over the square|46|MYS:5,INT:4,SPD:3|MAG|CUL,TWN|TIME|RIFT
Dinosaurs pulled out of time|50|CBT:5,STR:4,RSC:3,MYS:2|CRW|PRK,CUL|TIME|RIFT
Ageing ray on the retirement home|28|MED:4,MYS:3,CBT:2|MAG,RAD|HLT|TIME|RIFT
Gravity reversal downtown|46|ELE:5,STR:4,FLY:4,RSC:3|CRW,FAT|TWN|GRAVITY|CRACKS
Crushing gravity well|48|ELE:5,STR:5,DUR:4|RAD,FAT|TWN,OTH|GRAVITY|CRATER
Floating buses|26|FLY:4,STR:3,RSC:2|CRW|TRN|GRAVITY|MARK
Building torn from its foundations|52|STR:6,FLY:5,RSC:4|CRW,FAT|OTH,HTL|GRAVITY|CRATER
Black hole on the loose|60|ELE:6,INT:5,DUR:5,FLY:4|RAD,STA,FAT|TWN|GRAVITY|CRATER
Sonic weapon shattering windows|28|SUP:3,CBT:3,DUR:2|SON,CRW|SHP,HTL|SONIC|GLASS
Deafening siren hijacked|20|TEC:3,SUP:2|SON|TWN,POL|SONIC|MARK
Sonic quake under the bridge|40|ELE:4,STR:4,SUP:2|SON,FAT|TRN|SONIC|CRACKS
Glass tower shattering|36|RSC:4,STR:3,FLY:3|SON,CRW|BNK,HTL|SONIC|GLASS
Opera house brought down by a note|34|SUP:3,RSC:4,STR:2|SON,CRW|CUL|SONIC|GLASS
Magnetic storm wrecking cars|40|ELE:4,STR:3,TEC:3|ELC,CRW|TWN,PKG|ELECTRIC|DEBRIS
Living lightning in the power plant|42|ELE:5,TEC:4,DUR:3|ELC,FIR|TWN|ELECTRIC|BURN
Electrified water supply|36|TEC:4,ELE:3,MED:2|ELC,WAT|TWN|ELECTRIC|BURN
Electrical fire in the server farm|26|SUP:3,TEC:3|ELC,FIR,TOX|OTH,BNK|ELECTRIC|SCORCH
Killer plants overrunning a park|34|ELE:4,CBT:3,SUP:3|TOX|PRK|NATURE|GROWTH
Vines tearing apart a building|38|STR:4,ELE:4,SUP:2|TOX|OTH,CUL|NATURE|GROWTH
Spore cloud over the hospital|40|MED:5,SUP:3,ELE:2|TOX,CRW|HLT|NATURE|TOXIC
Pollen madness in the botanic garden|28|PSY:3,MED:3,SUP:2|TOX,PSY|PRK,CUL|NATURE|GROWTH
Overgrowth swallowing a neighbourhood|46|ELE:5,SUP:4,STR:3|TOX,FAT|TWN|NATURE|GROWTH
Animal stampede through town|30|PSY:3,SPD:3,RSC:3|CRW|TWN,PRK|NATURE|DEBRIS
Escaped tiger at the zoo|22|CBT:3,STL:2,RSC:2|-|CUL,PRK|NATURE|MARK
Giant insect swarm|38|ELE:4,SUP:4,CBT:2|TOX,CRW|TWN,PRK|NATURE|GROWTH
Rabid animals in the suburbs|20|CBT:3,MED:2,SPD:2|TOX|OTH,PRK|NATURE|MARK
Shark attack at the beach|22|RSC:4,CBT:2,SPD:2|WAT|PRK,HTL|NATURE|MARK
Whale stranded on the beach|16|STR:4,RSC:2,ELE:1|WAT|PRK|NATURE|MARK
Sea monster in the harbour|48|CBT:5,STR:5,ELE:3,DUR:3|WAT,CRW|TRN,TWN|WATER|FLOOD
Giant monster rising from the bay|58|CBT:6,STR:6,DUR:5,FLY:3|WAT,CRW,FAT|TWN|BRUTE|RUBBLE
Kaiju on the highway|60|CBT:6,STR:6,DUR:6,FLY:4,ELE:3|CRW,FAT,FIR|TWN|BRUTE|RUBBLE
Super-strong brute smashing cars|34|CBT:5,STR:5,DUR:3|CRW|PKG,TRN|BRUTE|DEBRIS
Rampage through the shopping district|38|CBT:5,STR:4,DUR:3,RSC:2|CRW|SHP|BRUTE|RUBBLE
Supervillain bank vault break-in|30|CBT:4,STR:3,INT:2|-|BNK|BRUTE|RUBBLE
Wrecking spree on the bridge|42|CBT:5,STR:5,RSC:3|CRW,WAT|TRN|BRUTE|RUBBLE
Armoured villain attacking a convoy|34|CBT:5,TEC:3,DUR:3|ELC|TRN|TECH|DEBRIS
Supervillain duel in the square|40|CBT:6,DUR:4,RSC:2|CRW,FIR|CUL,TWN|BRUTE|CRATER
Villain siege on city hall|48|CBT:6,DUR:4,PSY:2,INT:2|CRW,FIR|CUL,POL|CHAOS|RUBBLE
Doomsday device countdown|56|TEC:6,INT:6,CBT:3,SPD:3|RAD,FIR,FAT|TWN|TECH|CRATER
Shrink ray on the skyline|40|TEC:5,INT:4,FLY:2|RAD|TWN|TECH|RIFT
City sealed under an energy dome|54|ELE:5,TEC:5,STR:4,CBT:3|RAD,ELC,CRW|TWN|COSMIC|RIFT
Alien scout ship landing|44|CBT:5,TEC:4,PSY:2,DUR:3|RAD,CRW|PRK,TWN|COSMIC|CRATER
Alien invasion fleet|60|CBT:6,FLY:6,DUR:5,TEC:4,STR:4|RAD,FIR,CRW,FAT|TWN|COSMIC|CRATER
Cosmic beam drilling into the planet|58|FLY:6,ELE:5,DUR:5,CBT:4|RAD,STA,FIR|TWN|COSMIC|CRATER
Energy being draining the power plant|46|ELE:5,TEC:4,MYS:2|ELC,RAD|TWN|COSMIC|BURN
Starshard meteorite in a school yard|30|SUP:3,DUR:3,STL:2|STA,RAD|SCH|COSMIC|CRATER
Mutant power surge at a school|26|PSY:4,MED:3,DUR:2|CRW,RAD|SCH|CHAOS|BURN
Teenager losing control of their powers|20|PSY:4,MED:2,DUR:2|CRW,FIR|SCH,PRK|CHAOS|SCORCH
Superpowered toddler tantrum|10|PSY:3,DUR:2,RSC:1|SON|PRK,FOD|CHAOS|MARK
Lab accident creates a living blob|30|SUP:3,INT:3,CBT:2|TOX|SCH,HLT|TOXIC|TOXIC
Mutated rats in the sewers|24|CBT:3,SUP:2,STL:2|TOX,DRK|OTH,FOD|TOXIC|TOXIC
Clone army escaping a lab|42|CBT:5,INT:3,STL:2|CRW|SCH,OTH|TECH|DEBRIS
Snow in summer|14|ELE:3,SUP:1|COL|PRK,TWN|ICE|FROST
Ice wall across the boulevard|26|STR:4,SUP:3|COL|TRN,SHP|ICE|FROST
Freeze ray on the ice cream parlour|10|SUP:2,CBT:2|COL|FOD,CAF|ICE|FROST
Snowman army|18|SUP:3,CBT:2|COL|PRK,SCH|ICE|FROST
Frozen harbour trapping ships|36|ELE:4,STR:4,SUP:2|COL|TRN,TWN|ICE|FROST
Thermal bomb melting the glacier|44|ELE:5,SUP:5,TEC:3|WAT,COL,FAT|TWN|FIRE|FLOOD
Fire tornado|48|SUP:5,ELE:5,FLY:2|FIR,FAT|TWN,PRK|FIRE|SCORCH
Pyromaniac torching shops|24|SUP:3,CBT:3,SPD:2|FIR|SHP|FIRE|SCORCH
Flaming car hurled through a café|18|SUP:3,RSC:2,STR:1|FIR,CRW|CAF,FOD|FIRE|SCORCH
Heat ray on the bank|26|CBT:3,DUR:3,SUP:2|FIR,LIT|BNK|FIRE|SCORCH
Sudden whirlpool in the bay|30|ELE:4,RSC:4,FLY:2|WAT|TRN,TWN|WATER|FLOOD
Water tower burst|16|SUP:2,RSC:2,STR:2|WAT|OTH,PRK|WATER|FLOOD
Rain that won't stop|34|ELE:5,SUP:3|WAT,FAT|TWN|STORM|FLOOD
Fog bank hiding a bank job|20|ELE:3,INT:2,CBT:2|DRK|BNK|STORM|SMOKE
Lightning storm over the stadium|32|ELE:4,TEC:2,RSC:3|ELC,CRW|PRK,CUL|STORM|BURN
Hurricane-force winds downtown|50|ELE:5,STR:4,RSC:4,FLY:3|CRW,FAT|TWN|STORM|DEBRIS
Weather machine run amok|52|TEC:5,ELE:5,INT:3,FLY:3|ELC,WAT,COL|TWN|STORM|DEBRIS
Market stall collapse|5|STR:2,RSC:1|-|SHP|ACCIDENT|MARK
Grandmother stuck on a roof|4|FLY:2,RSC:2|-|OTH|ACCIDENT|MARK
Horse loose on the motorway|8|SPD:2,RSC:2,PSY:1|-|TRN|ACCIDENT|MARK
Tour bus lost in the hills|6|INT:2,FLY:2|-|TRN,TWN|ACCIDENT|MARK
Pet parrot escaped|2|FLY:2,RSC:1|-|PRK,OTH|ACCIDENT|MARK
Ferris wheel jammed|10|TEC:2,FLY:2,RSC:2|CRW|PRK,CUL|ACCIDENT|MARK
Roller coaster stalled upside down|20|TEC:3,FLY:3,RSC:3,STR:1|CRW|PRK,CUL|TECH|MARK
Bouncy castle blown away with kids|14|FLY:3,RSC:3,SPD:1|CRW|PRK,SCH|STORM|MARK
Lorry jack-knifed across lanes|16|STR:3,RSC:2,TEC:1|FIR|TRN,FUL|ACCIDENT|DEBRIS
Bridge jumper|14|PSY:4,FLY:2,RSC:2|-|TRN,PRK|ACCIDENT|MARK
Window cleaner trapped on a skyscraper|12|FLY:3,RSC:2|-|BNK,HTL|ACCIDENT|MARK
Missing hiker in a cave|14|RSC:3,INT:2,STL:1|DRK,COL|PRK|ACCIDENT|MARK
Mountain rescue|18|FLY:4,RSC:3,MED:2|COL,FAT|PRK,TWN|ACCIDENT|MARK
Plane emergency landing on the highway|38|FLY:4,STR:4,TEC:2,RSC:2|FIR,CRW|TRN|ACCIDENT|DEBRIS
Ammunition depot explosion|44|SUP:4,RSC:4,DUR:3,MED:3|FIR,SON|TWN|FIRE|CRATER
Fireworks factory explosion|36|SUP:4,RSC:3,MED:3|FIR,SON|OTH,SHP|FIRE|CRATER
Grain silo explosion|28|RSC:4,SUP:3,STR:2|FIR,TOX|TWN|FIRE|CRATER
Oil refinery fire|50|SUP:6,ELE:3,RSC:3,DUR:3|FIR,TOX,FAT|TWN,FUL|FIRE|SCORCH
Oil spill in the bay|40|SUP:4,ELE:4,TEC:3|TOX,WAT|TRN,TWN|TOXIC|TOXIC
Ship run aground on the rocks|32|STR:4,RSC:4,ELE:2|WAT,COL|TRN,TWN|ACCIDENT|DEBRIS
Cruise ship on fire|46|SUP:5,RSC:5,FLY:3,MED:3|FIR,WAT,CRW|TRN,TWN|FIRE|SCORCH
Submarine trapped on the seabed|42|STR:4,RSC:4,ELE:3,DUR:3|WAT,COL,DRK|TWN|WATER|FLOOD
Astronauts stranded in orbit|48|FLY:6,TEC:4,DUR:4|RAD,COL|TWN|COSMIC|MARK
""".trimIndent()

    val types: List<EmergencyType> by lazy {
        TABLE.lines().filter { it.isNotBlank() }.mapIndexed { index, line ->
            val f = line.split('|')
            require(f.size == 7) { "Bad emergency row: $line" }
            EmergencyType(
                index = index,
                title = f[0],
                baseSeverity = f[1].toInt(),
                needs = f[2].split(',').associate { part ->
                    val (code, w) = part.split(':')
                    Power.of(code) to w.toFloat()
                },
                hazards = if (f[3] == "-") emptySet() else f[3].split(',').map { Weakness.of(it) }.toSet(),
                places = f[4].split(',').map { PLACE_CODES[it] ?: error("Unknown place code '$it' in $line") }.toSet(),
                cause = Cause.valueOf(f[5]),
                scar = ScarKind.valueOf(f[6]),
            )
        }
    }

    /** Every emergency: four stages of every type. Ids are stable: type index × 4 + stage. */
    val all: List<Emergency> by lazy {
        types.flatMap { type -> Stage.entries.map { stage -> Emergency(type.index * 4 + stage.ordinal, type, stage) } }
    }

    fun byId(id: Int): Emergency? = all.getOrNull(id)
    fun of(type: EmergencyType, stage: Stage): Emergency = all[type.index * 4 + stage.ordinal]

    /** True when an emergency of [type] can happen at a place of [kind] (a PoiCategory name or [TOWN]). */
    fun fits(type: EmergencyType, kind: String): Boolean =
        ANYWHERE in type.places || kind in type.places ||
            // A town-wide disaster can be centred on anything in town, but a cat cannot be up a
            // tree in a bank: only the reverse direction is allowed.
            (kind != TOWN && TOWN in type.places && type.baseSeverity >= 40)

    /** What a villain with [causes] can do to a place of [kind], mildest first. */
    fun inducible(causes: Set<Cause>, kind: String): List<Emergency> =
        all.filter { it.type.cause != Cause.ACCIDENT && it.type.cause in causes && fits(it.type, kind) }
            .sortedBy { it.severity }

    /** The severity colour: green for a cat in a tree, through yellow and red, to violet for the end of the world. */
    fun colourOf(severity: Int): Int {
        val stops = intArrayOf(0xFF34C759.toInt(), 0xFFFFD60A.toInt(), 0xFFFF9F0A.toInt(), 0xFFFF3B30.toInt(), 0xFFAF52DE.toInt())
        val t = ((severity.coerceIn(1, 100) - 1) / 99f) * (stops.size - 1)
        val i = t.toInt().coerceAtMost(stops.size - 2)
        val f = t - i
        fun lerp(a: Int, b: Int, shift: Int): Int {
            val x = (a shr shift) and 0xFF
            val y = (b shr shift) and 0xFF
            return (x + (y - x) * f).roundToInt().coerceIn(0, 255) shl shift
        }
        val a = stops[i]
        val b = stops[i + 1]
        return (0xFF shl 24) or lerp(a, b, 16) or lerp(a, b, 8) or lerp(a, b, 0)
    }
}
