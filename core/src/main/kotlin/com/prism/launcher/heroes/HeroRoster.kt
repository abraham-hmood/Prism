package com.prism.launcher.heroes

import kotlin.random.Random

/**
 * The hundred heroes and hundred villains.
 *
 * Every one is original, though a reader will recognise the shapes they are cut from -- the alien
 * strongman, the night detective, the grinning clown -- because those shapes are the genre. Each row
 * is: name | primary theme | secondary theme | weaknesses | suit,accent | emblem | mask | cape |
 * build | gender | tier (1..5) | hair ('-' for none) | skin (0..5) | one line of biography.
 *
 * A table rather than two hundred constructor calls, so the whole cast reads like a cast list and a
 * new character is one line.
 */
object HeroRoster {

    private val HEROES = """
Paragon|power|cosmic|STA:.6,MAG:.3|1C46C8,D42A2A|STAR|NONE|1|BULKY|M|5|1A1A1A|1|The last child of a dead world, raised on a dairy farm, who holds up falling things for a living.
Nightwarden|detective|martial|RCK:.35,FAT:.3|2B2B30,F2C230|WING|COWL|1|ATHLETIC|M|4|-|1|An heir who spends his fortune and his nights on a city that never thanks him.
Valkyra|warrior|power|MAG:.45,PSY:.2|B8202C,E8C04A|CROWN|NONE|0|ATHLETIC|F|5|2A1A12|2|An immortal from a hidden island who came to end one war and stayed for the rest.
Voltstride|speed|electric|FAT:.45,RCK:.3|C21A1A,F5D020|BOLT|FULL|0|SLIM|M|4|C2702A|1|A forensic chemist struck by a lightning-charged shelf of reagents. Never late since.
Emerald Sentinel|light|cosmic|DRK:.5,PSY:.2|2E9E4A,111111|ORB|DOMINO|0|ATHLETIC|M|4|3A2614|3|A test pilot handed a ring that turns willpower into hard light.
Tidewarden|water|warrior|FIR:.45,ELC:.2|E07A1E,2E8B57|WAVE|NONE|0|BULKY|M|4|D6A24A|2|Heir to a drowned kingdom who speaks for everything that swims.
Cyberion|synth|armor|ELC:.45,MAG:.25|8A8F99,D22222|GEAR|VISOR|0|BULKY|M|3|-|5|A college linebacker rebuilt from alien machinery after the accident that should have killed him.
Forgeheart|armor|synth|ELC:.35,RCK:.35|B0201C,E8B830|ORB|HELMET|0|ATHLETIC|M|4|-|2|A weapons magnate who built a suit in a cave and a conscience on the way out.
Captain Vanguard|soldier|martial|PSY:.3,FAT:.2|1E3A8A,C8102E|STAR|HELMET|0|ATHLETIC|M|4|E0C060|1|A frail volunteer turned into the peak of human ability, then frozen for seventy years.
Thunderhold|warrior|storm|MAG:.4,RCK:.35|3A3F55,B3202A|HAMMER|HELMET|1|BULKY|M|5|E8C060|1|A prince of a sky-realm exiled to Earth until he learned humility. He is still learning.
Webspinner|animal|stretch|CRW:.3,FAT:.3|C8102E,1A3FA0|WEB|FULL|0|SLIM|M|3|-|2|A teenager bitten by a lab spider, juggling homework, rent and the skyline.
Emerald Colossus|earth|animal|RCK:.55,PSY:.2|4A8A2A,6A2C8A|CLAW|NONE|0|BULKY|M|5|1A1A1A|2|A physicist caught in a radiation test; the angrier he gets, the stronger he gets.
Black Lotus|martial|detective|PSY:.3,CRW:.2|151515,C01A1A|HOURGLASS|NONE|0|SLIM|F|3|B03A1E|1|A former assassin with a ledger of debts she is still paying down.
Longshot|archer|soldier|SON:.35,RCK:.3|5A2A7A,2A2A2A|ARROW|NONE|0|ATHLETIC|M|2|C2A060|1|A carnival marksman who never misses, half deaf from the work.
Doctor Arcanum|mystic|time|PSY:.35,FAT:.3|1E2E7A,C21E2E|EYE|NONE|1|SLIM|M|5|2A1E14|1|A surgeon whose hands failed him; he went looking for a cure and found sorcery.
Crimson Hex|mystic|telekinetic|PSY:.5,CRW:.2|B0122A,3A0A1A|CROWN|NONE|1|SLIM|F|5|8A1A12|1|Chaos magic in a person, rewriting probability whenever her grief gets loose.
Synthos|synth|cosmic|MAG:.45,ELC:.3|2E7A3A,E0B020|DIAMOND|NONE|1|ATHLETIC|M|4|-|2|An android built to destroy heroes who decided to become one.
King Onyx|animal|martial|ELC:.25,RCK:.25|121214,9A7ACF|CLAW|FULL|0|ATHLETIC|M|4|-|5|Monarch of a hidden nation whose suit drinks kinetic energy.
Starborn|cosmic|power|PSY:.3,RCK:.35|1A3A8A,D42A2A|STAR|NONE|0|ATHLETIC|F|5|E8C060|1|An air force pilot fused with an alien engine; she punches spaceships now.
Mite|size|soldier|RAD:.3,FAT:.25|A01E1E,2A2A2A|ATOM|HELMET|0|ATHLETIC|M|3|-|2|A reformed burglar with a suit that shrinks him to the size of an ant.
Waspwing|size|electric|RAD:.25,COL:.3|D4A020,1A1A1A|WING|DOMINO|0|SLIM|F|3|1A1A1A|1|A designer who flies on gossamer wings and stings with bioelectric blasts.
Tempest|storm|water|CRW:.4,ELC:.15|1A1A1A,E0E0E0|SPIRAL|NONE|1|SLIM|F|5|F0F0F0|5|Once worshipped as a goddess of rain; she commands the weather and fears small rooms.
Ironclaw|animal|soldier|ELC:.3,RCK:.45|E0B020,1E3A8A|CLAW|COWL|0|BULKY|M|4|1A1A1A|2|A century-old soldier with a healing factor and a skeleton of unbreakable metal.
Optic|light|soldier|DRK:.35,CRW:.2|1E3A8A,E0B020|EYE|VISOR|0|ATHLETIC|M|3|5A3A1A|1|His eyes fire concussive beams he can only stop with a ruby visor.
Ember Mind|psychic|telekinetic|PSY:.4,RCK:.3|2E8A3A,E0B020|FLAME|NONE|0|SLIM|F|5|C2401A|1|A telepath carrying a cosmic fire that wants out.
Mentor Prime|psychic|detective|PSY:.3,FAT:.4|3A3A55,E0E0E0|EYE|NONE|0|SLIM|M|5|-|1|The strongest mind on Earth, running a school for people the world fears.
Rimefrost|ice|storm|FIR:.55,RCK:.2|9AD0F0,FFFFFF|SNOW|NONE|0|SLIM|M|3|D8F0FF|0|A cheerful kid who can turn into living ice and never stops making jokes about it.
Kindle|fire|light|WAT:.5,RCK:.4|F06A1A,FFD040|FLAME|NONE|0|SLIM|M|3|E8C060|1|A hothead who bursts into flame on command and flies on his own exhaust.
Doctor Reach|stretch|armor|COL:.35,FAT:.3|1E4FA0,FFFFFF|DIAMOND|NONE|0|SLIM|M|4|5A3A2A|1|The smartest man in most rooms, whose body stretches as far as his ideas.
Veil|telekinetic|shadow|PSY:.25,FAT:.3|1E4FA0,FFFFFF|DIAMOND|NONE|0|SLIM|F|4|F0D070|0|Turns herself invisible and throws force fields that stop trucks.
Bedrock|earth|soldier|WAT:.3,CRW:.25|D07A2A,1E4FA0|MOUNTAIN|NONE|0|BULKY|M|4|-|3|A test pilot turned to living stone, gruff and gentle in equal parts.
Sightless|martial|sonic|SON:.55,LIT:.1|8A1010,2A0A0A|EYE|HORNS|0|ATHLETIC|M|3|-|1|A blind lawyer whose other senses map the city by sound.
Steelskin|earth|martial|MAG:.3,RCK:.25|E0B020,1A1A1A|SHIELD|NONE|0|BULKY|M|3|1A1A1A|5|An ex-convict with unbreakable skin, for hire to anyone who needs help and can't pay.
Hardcase|power|detective|PSY:.4,RCK:.3|2A2A2A,5A5A6A|CROSS|NONE|0|SLIM|F|3|1A1A1A|1|A private investigator with super strength and a short temper.
Jade Fist|martial|mystic|FAT:.3,RCK:.25|2E8A3A,E0B020|SUN|DOMINO|0|ATHLETIC|M|3|E0C060|1|Champion of a mountain city who channels a dragon's heart into his fist.
Crescent|martial|mystic|PSY:.45,LIT:.15|F0F0F0,1A1A1A|MOON|FULL|1|ATHLETIC|M|3|-|1|Avatar of a moon god, never quite sure which of his selves is driving.
Hellwheel|fire|mystic|WAT:.3,MAG:.35|1A1A1A,F06A1A|SKULL|NONE|0|BULKY|M|4|-|1|A stunt rider bound to a spirit of vengeance; his skull burns at night.
Argent Drifter|cosmic|gravity|MAG:.3,PSY:.25|C0C8D0,FFFFFF|STAR|NONE|0|SLIM|M|5|-|0|A former herald of a world-devourer, now surfing the void to make amends.
Tidequeen|water|mystic|FIR:.5,ELC:.15|2E8A3A,C2401A|WAVE|NONE|0|SLIM|F|4|C2401A|1|An undersea queen who shapes water into blades and walls.
Mars Watcher|psychic|power|FIR:.6,CRW:.1|2E6A3A,C2201A|EYE|NONE|1|BULKY|M|5|-|3|The last of the Martians; shapeshifter, telepath, and terrified of flame.
Talonwing|warrior|gravity|RCK:.35,FIR:.2|8A6A2A,E0B020|WING|HELMET|0|ATHLETIC|F|4|C2401A|2|A reincarnated warrior on anti-gravity wings, carrying a mace.
Reverso|mystic|psychic|SON:.4,FAT:.2|1A1A1A,F0F0F0|STAR|NONE|1|SLIM|F|4|1A1A1A|1|A stage magician whose spells only work when she speaks them backwards.
Quiver|archer|detective|RCK:.3,FAT:.2|2E6A2A,5A3A1A|ARROW|HOOD|0|ATHLETIC|M|3|E0C060|1|A billionaire stranded on an island who came home with a bow.
Songbird|sonic|martial|FAT:.25,RCK:.3|1A1A1A,F0D070|NOTE|DOMINO|0|ATHLETIC|F|3|F0D070|1|A street fighter with a scream that knocks over vans.
Starling|power|light|STA:.55,RCK:.25|1C46C8,D42A2A|STAR|NONE|1|SLIM|F|4|F0D070|0|Paragon's younger cousin, who arrived twenty years late and caught up in one.
Duskwing|martial|detective|RCK:.25,FAT:.25|1A1A1A,1E5FD0|WING|DOMINO|0|ATHLETIC|M|3|1A1A1A|2|A circus acrobat raised by the Night Detective, now patrolling his own city.
Nightlark|detective|martial|FAT:.25,RCK:.3|3A3A4A,E0B020|WING|COWL|1|SLIM|F|3|C2401A|1|A librarian and hacker who runs information for the whole night shift.
Corvid|mystic|shadow|PSY:.45,LIT:.25|3A1A6A,1A1A1A|DIAMOND|HOOD|1|SLIM|F|4|2A1A3A|2|Daughter of a demon who keeps her emotions locked away for everyone's sake.
Solaria|light|power|COL:.3,DRK:.35|8A1A6A,2E8A3A|SUN|NONE|0|ATHLETIC|F|4|D2501A|3|An alien princess who flies on sunlight and laughs in battle.
Menagerie|animal|stretch|SON:.3,RCK:.35|6A2A8A,4A8A2A|PAW|NONE|0|SLIM|M|2|2E6A2A|2|A green-skinned kid who becomes any animal he can picture.
Bolt Paragon|warrior|power|MAG:.5,PSY:.2|C21A1A,F0D040|BOLT|NONE|1|BULKY|M|5|1A1A1A|1|A ten-year-old who says one word and becomes the mightiest grown-up alive.
Scarab|armor|cosmic|MAG:.35,RAD:.25|1E3AA0,1A1A1A|GEAR|HELMET|0|ATHLETIC|M|3|-|3|A teenager bonded to an alien beetle that grows armor around him.
Fusion|fire|cosmic|RAD:.4,WAT:.3|C2201A,F0D040|ATOM|NONE|0|ATHLETIC|M|4|F06A1A|2|Two people fused into one nuclear man who can transmute matter.
Quark|size|electric|RAD:.35,FAT:.2|1E3AA0,C21A1A|ATOM|FULL|0|SLIM|M|3|-|1|A physicist who shrinks to subatomic scale with a belt he built.
Gilt|armor|time|RCK:.5,CRW:.2|1E3AA0,F0C020|STAR|VISOR|0|ATHLETIC|M|3|F0D070|0|A failed athlete from the future who came back to be famous. Getting there.
Taffy|stretch|martial|COL:.35,FIR:.3|C21A1A,F0D040|DIAMOND|VISOR|0|SLIM|M|3|1A1A1A|1|A small-time crook dunked in chemicals; now a rubber hero with a rubber sense of humour.
Spark|electric|detective|WAT:.5,RCK:.2|1A1A1A,F0D040|BOLT|DOMINO|0|SLIM|M|2|1A1A1A|5|A teenage science nerd who rides a manhole cover on magnetic fields.
Totem|animal|mystic|MAG:.35,FAT:.25|E0A020,1A1A1A|PAW|NONE|0|SLIM|F|3|1A1A1A|5|A fashion model whose ancestral totem lends her the power of any animal.
Quarrel|archer|martial|RCK:.4,PSY:.15|4A1A6A,1A1A1A|CROSS|DOMINO|0|ATHLETIC|F|3|1A1A1A|1|A mob heiress turned vigilante with a crossbow and a grudge.
Hexwright|mystic|detective|TOX:.35,RCK:.35|8A7A5A,2A2A2A|EYE|NONE|0|SLIM|M|4|E0C060|1|A chain-smoking occultist who cons demons for a living.
Skylark|soldier|armor|RCK:.2,ELC:.3|C21A1A,F0F0F0|WING|VISOR|0|ATHLETIC|M|3|1A1A1A|5|A pararescue veteran on a mechanical wing pack.
Bulwark|armor|soldier|ELC:.4,WAT:.15|5A5A60,1A1A1A|GEAR|HELMET|0|BULKY|M|3|-|5|A colonel in a walking arsenal of a suit.
Stretchstar|stretch|size|FAT:.3,PSY:.2|1E3A8A,C21A1A|BOLT|DOMINO|1|SLIM|F|2|1A1A1A|3|A teenage fan who became the hero she wrote stories about.
Acorn|animal|martial|FIR:.2,CRW:.25|8A5A2A,F0D040|PAW|NONE|0|SLIM|F|2|8A5A2A|1|An unbeatable college student who talks to squirrels and wins anyway.
Siphon|power|psychic|PSY:.45,CRW:.3|2E8A3A,E0B020|CROSS|NONE|0|ATHLETIC|F|4|5A3A1A|1|Absorbs the powers and memories of anyone she touches, so she touches no one.
Blinkfoot|shadow|martial|LIT:.35,SON:.2|1A1A3A,C21A1A|SPIRAL|NONE|0|SLIM|M|3|1A1A3A|2|A blue-furred acrobat who teleports in a puff of brimstone.
Ironvault|earth|soldier|MAG:.3,PSY:.25|C0C8D0,C21A1A|SHIELD|NONE|0|BULKY|M|4|1A1A1A|0|A farm boy whose skin turns into organic steel.
Driftghost|shadow|detective|ELC:.4,FAT:.2|E0B020,1A1A1A|DIAMOND|NONE|0|SLIM|F|3|5A3A1A|1|Phases through walls and anything else, except electronics, which short out.
Kinetic Ace|electric|martial|PSY:.3,RCK:.3|5A3A6A,C21A1A|DIAMOND|HOOD|0|ATHLETIC|M|3|5A3A1A|1|A card sharp who charges anything he throws with explosive energy.
Blue Sage|animal|detective|RCK:.25,TOX:.2|2A3AA0,1A1A1A|PAW|NONE|0|BULKY|M|3|2A3AA0|3|A furry genius with the agility of an ape and the vocabulary of a dictionary.
Kinetica|armor|detective|ELC:.3,RCK:.2|1A1A1A,8A6ACF|CLAW|HELMET|0|SLIM|F|3|1A1A1A|5|A princess of a hidden nation who builds what everyone else will copy in ten years.
Labours|warrior|power|RCK:.5,TOX:.2|E0B020,8A1A1A|CROWN|NONE|1|BULKY|M|4|5A3A1A|2|A demigod who has done twelve impossible things and boasts about every one.
Wingmaiden|warrior|soldier|RCK:.4,TOX:.25|D0D0D0,2E3A7A|WING|NONE|1|ATHLETIC|F|4|1A1A1A|5|A chooser of the slain who chose to stay and drink.
Centurion|cosmic|soldier|PSY:.25,RAD:.25|1E3AA0,F0C020|STAR|HELMET|0|ATHLETIC|M|4|-|1|The last officer of an alien police corps, deputised at sixteen.
Silvershot|speed|martial|FAT:.5,RCK:.4|8AA0D0,F0F0F0|BOLT|NONE|0|SLIM|M|3|E8E8F0|0|The fastest man in Europe and the most impatient one anywhere.
Widowlight|animal|electric|TOX:.3,PSY:.2|C21A1A,F0C020|WEB|NONE|0|SLIM|F|3|1A1A1A|1|A spy raised by a secret order, with venom blasts and a pheromone pull.
Lumen|light|healer|DRK:.5,CRW:.2|F0F0F0,8AA0F0|SUN|NONE|0|SLIM|F|2|F0D070|0|Throws daggers of living light that cleanse addiction and fear.
Cowl of Night|shadow|mystic|LIT:.6,FAT:.2|1A1A1A,5A3A1A|MOON|HOOD|1|SLIM|M|2|-|5|Carries a dimension of darkness inside his cloak, always hungry.
Empath|psychic|healer|PSY:.3,CRW:.3|2E8A3A,1A1A1A|EYE|NONE|0|SLIM|F|2|1A1A1A|1|Feels everyone's emotions and can put a crowd to sleep.
Barkheart|plant|earth|FIR:.6,COL:.15|6A4A2A,4A8A2A|LEAF|NONE|0|BULKY|N|4|-|4|A walking tree of very few words and very deep roots.
Bristle|animal|armor|RCK:.45,CRW:.2|8A5A2A,F06A1A|GEAR|NONE|0|SLIM|M|2|8A5A2A|3|An uplifted raccoon engineer with a short fuse and a long rifle.
Emerald Blade|martial|soldier|RCK:.3,FAT:.25|2E6A3A,1A1A1A|DIAMOND|NONE|0|ATHLETIC|F|4|1A1A3A|2|Adopted daughter of a tyrant, the deadliest woman in the galaxy.
Skyrogue|soldier|armor|RCK:.45,PSY:.2|8A3A1A,5A5A60|STAR|HELMET|0|ATHLETIC|M|2|8A5A2A|1|A space outlaw with a mixtape and a jet-boot habit.
Silent King|sonic|power|CRW:.3,PSY:.2|1A1A1A,8AA0D0|BOLT|COWL|0|ATHLETIC|M|5|-|1|A king whose whisper levels mountains, so he never speaks.
Tressa|stretch|warrior|COL:.3,FIR:.25|8A1A3A,C2201A|CROWN|NONE|0|SLIM|F|3|C2201A|1|A queen whose living hair is stronger than steel cable.
Glacia|ice|healer|FIR:.5,FAT:.2|B0E0F8,2A6AA0|SNOW|NONE|0|SLIM|F|3|F0F0FF|0|A paramedic who freezes wounds shut and fires hail at muggers.
Bastion|soldier|telekinetic|PSY:.35,FAT:.2|2A4A2A,E0B020|SHIELD|HELMET|0|BULKY|M|3|-|3|A firefighter who projects shields shaped like the riot gear he used to carry.
Riverstone|water|earth|ELC:.4,FIR:.2|2A6A8A,6A4A2A|DROP|NONE|0|ATHLETIC|F|3|1A1A1A|4|A flood-zone hydrologist who moves rivers and mud like clay.
Halcyon|storm|healer|ELC:.3,CRW:.25|8AC8F0,F0F0F0|FEATHER|NONE|1|SLIM|F|3|F0D070|1|Calms storms and spirits alike; she arrives on a warm wind.
Overclock|synth|speed|ELC:.45,FAT:.3|D0D0D8,1EA0F0|GEAR|VISOR|0|SLIM|N|3|-|2|An AI that downloaded itself into a racing chassis to save its creator.
Sunspire|light|cosmic|DRK:.45,RCK:.3|F0C020,F06A1A|SUN|NONE|1|ATHLETIC|M|4|F0D070|3|A solar engineer who drank a star's worth of light in a reactor accident.
Brightblade|warrior|light|DRK:.35,MAG:.25|E0E0E8,2E5FD0|CROSS|HELMET|1|ATHLETIC|F|3|E0C060|1|A knight from a forgotten order carrying a sword of solid daylight.
Gravitas|gravity|soldier|RAD:.35,RCK:.2|3A3A6A,A0A0F0|ORB|VISOR|0|BULKY|M|4|-|2|A physicist who carries a pocket black hole and a very heavy conscience.
Echo Kid|sonic|speed|SON:.35,FAT:.3|F06AA0,1A1A1A|NOTE|DOMINO|0|SLIM|F|2|F06AA0|3|A busker whose music literally moves the crowd.
Stormcrow|storm|animal|ELC:.25,RCK:.3|2A2A3A,8AA0D0|FEATHER|HOOD|1|ATHLETIC|M|3|1A1A1A|4|A storm-chaser who rides lightning with a murder of crows.
Lifeline|healer|speed|FAT:.45,CRW:.2|F0F0F0,C21A1A|HEART|NONE|0|SLIM|F|3|5A3A1A|3|An emergency doctor who can be in nine operating theatres a minute.
Mosswarden|plant|healer|FIR:.55,TOX:.2|4A7A3A,8AC85A|LEAF|HOOD|0|SLIM|N|3|4A7A3A|2|A forest's caretaker who walks out of the trees whenever the city burns.
Hourglass|time|detective|PSY:.3,FAT:.35|C2A060,2A2A3A|HOURGLASS|NONE|0|SLIM|M|4|5A3A1A|1|A watchmaker who can rewind ten seconds and uses every one of them.
Ironwing|armor|storm|ELC:.4,RCK:.25|8A8F99,1E5FD0|WING|HELMET|0|ATHLETIC|F|3|-|1|A pilot in an experimental weather-control flight suit.
Pathfinder|detective|telekinetic|PSY:.3,DRK:.2|5A4A3A,E0B020|ARROW|NONE|0|ATHLETIC|F|3|1A1A1A|4|A search-and-rescue tracker who can lift a collapsed floor with her mind.
Basilisk Guard|toxic|healer|TOX:.15,FIR:.4|2E6A2A,1A1A1A|DROP|VISOR|0|SLIM|M|3|1A1A1A|2|A hazmat chemist immune to almost everything, who neutralises spills for a living.
Northstar Twin|speed|light|DRK:.35,FAT:.35|1A1A3A,F0F0F0|STAR|NONE|0|SLIM|M|3|1A1A1A|0|One half of a pair of twins who glow brighter when they hold hands.
Paladin Prime|soldier|warrior|MAG:.35,RCK:.3|C0C8D0,1E3A8A|SHIELD|HELMET|1|BULKY|M|4|E0C060|1|A retired general who came out of retirement with an older, stranger shield.
    """.trimIndent()

    private val VILLAINS = """
Grinmaw|chaos_clown|toxic|LIT:.2,PSY:.3|6A2A8A,2E8A3A|SPIRAL|NONE|0|SLIM|M|5|2E8A3A|0|A laughing nightmare of a man who poisons cities for the punchline.
Magnate|armor|detective|STA:.2,RCK:.45|2A6A2A,6A2A8A|DIAMOND|NONE|0|ATHLETIC|M|5|-|1|The richest genius alive, who will never forgive the alien for being stronger.
Despotar|cosmic|power|MAG:.3,RCK:.35|4A4A55,3A1A6A|SKULL|NONE|0|BULKY|M|5|-|5|A god-tyrant from a fire-pit world who wants the equation that ends free will.
Cortexa|synth|psychic|ELC:.5,MAG:.25|2E8A3A,6A2A8A|GEAR|NONE|0|SLIM|N|5|-|3|A collector of cities who shrinks them into bottles and calls it preservation.
General Vorr|power|soldier|STA:.6,RCK:.3|1A1A1A,C21A1A|STAR|NONE|1|BULKY|M|5|1A1A1A|1|An exiled general from Paragon's dead world, with the same powers and none of the restraint.
Calamity|earth|power|MAG:.35,STA:.25|5A5A60,C0C8D0|SKULL|NONE|0|BULKY|N|5|-|2|A bone-spiked engine of extinction that adapts to whatever killed it last time.
Fearlight|light|psychic|LIT:.4,MAG:.2|E0B020,2A2A2A|EYE|NONE|0|SLIM|M|4|1A1A1A|2|A fallen space cop who decided that fear, not will, keeps order.
Pharaoh Storm|warrior|storm|MAG:.55,PSY:.2|1A1A1A,E0B020|BOLT|NONE|1|BULKY|M|5|1A1A1A|4|An ancient champion who woke up and decided the world needed a king.
Venombreaker|toxic|power|TOX:.25,RCK:.4|1A1A1A,4A4A55|SKULL|FULL|0|BULKY|M|4|-|1|A prison-raised genius on a muscle-building drug fed through a tube in his skull.
Umbrellio|detective|soldier|CRW:.35,RCK:.2|1A1A1A,E0E0E0|DIAMOND|NONE|0|BULKY|M|3|-|1|A crime boss with a trick umbrella for every occasion.
Enigmo|detective|tech_villain|RCK:.45,PSY:.3|2E8A3A,1A1A1A|SPIRAL|DOMINO|0|SLIM|M|3|C2702A|1|A genius who can't commit a crime without leaving a riddle.
Coinflip|detective|soldier|PSY:.5,FIR:.2|2A2A3A,F0F0F0|DIAMOND|NONE|0|ATHLETIC|M|3|5A3A1A|1|A former district attorney who lets a scarred coin decide everything.
Dreadstraw|toxic|psychic|PSY:.25,FIR:.35|8A6A3A,4A3A2A|SKULL|HOOD|0|SLIM|M|3|-|1|A psychiatrist who weaponised fear gas in a burlap mask.
Thornqueen|plant|toxic|FIR:.6,COL:.25|2E8A3A,C2401A|LEAF|NONE|0|SLIM|F|4|C2401A|1|A botanist who loves plants more than people and lets the planet take its cities back.
Jester Jinx|chaos_clown|martial|PSY:.4,RCK:.5|C21A1A,1A1A1A|DIAMOND|DOMINO|0|SLIM|F|3|F0F0F0|0|A psychiatrist who fell for her patient and the punchline.
Absolute Zero|ice|armor|FIR:.6,ELC:.2|9AD0F0,2A6AA0|SNOW|HELMET|0|BULKY|M|4|-|0|A cryogenicist who must stay frozen to live and wants the world colder.
Velvet Claw|animal|detective|CRW:.25,RCK:.3|1A1A1A,8A8A99|CLAW|COWL|0|SLIM|F|3|1A1A1A|1|A cat burglar who steals from the rich and occasionally rescues the poor.
Ninefold|soldier|martial|RCK:.3,FAT:.2|E06A1A,1A1A1A|SKULL|FULL|0|ATHLETIC|M|4|-|1|An enhanced mercenary who uses nine tenths of his brain and every weapon he can carry.
Demon's Heir|martial|mystic|FAT:.4,MAG:.2|2E6A3A,1A1A1A|SKULL|NONE|1|ATHLETIC|M|4|5A5A5A|2|A centuries-old assassin king kept alive by baths in a glowing pit.
Spotfire|animal|speed|MAG:.4,RCK:.35|E0A020,1A1A1A|CLAW|NONE|0|ATHLETIC|F|3|E0A020|2|An archaeologist cursed into a living cheetah god.
Warbringer|warrior|fire|MAG:.3,RCK:.45|3A2A2A,C21A1A|HAMMER|HELMET|1|BULKY|M|5|-|1|The god of war, who considers every truce a personal insult.
Enchantrix|mystic|psychic|LIT:.35,PSY:.2|2E8A3A,E0B020|CROWN|NONE|1|SLIM|F|4|E0C060|1|A sorceress who turns men to swine and calls it honesty.
Frostbite|ice|soldier|FIR:.55,RCK:.25|8AC8F0,1A1A1A|SNOW|VISOR|0|ATHLETIC|M|3|5A3A1A|1|A career thief with a freeze gun and a strict code: no kids, no cops' families.
Backstep|speed|time|FAT:.35,RCK:.45|E0B020,C21A1A|BOLT|FULL|0|SLIM|M|4|E0C060|1|A man from the future who hates Voltstride enough to rewrite the past.
Primus Rex|psychic|animal|SON:.25,RCK:.35|3A3A3A,5A5A6A|PAW|NONE|0|BULKY|M|4|3A3A3A|5|A telepathic gorilla king who wants the world to bow to apes.
Glasshouse|light|detective|SON:.45,DRK:.3|2E8A3A,F0F0F0|DIAMOND|VISOR|0|SLIM|M|3|E0C060|1|A thief who lives in the world behind mirrors.
Kiln|fire|soldier|WAT:.55,RCK:.4|C26A1A,4A4A55|FLAME|VISOR|0|BULKY|M|3|-|1|A pyromaniac with a flamethrower and a fire-proof suit.
Barometer|storm|mystic|ELC:.3,RCK:.3|2E8A3A,6A2A8A|SPIRAL|NONE|0|SLIM|M|3|1A1A1A|1|A petty crook with a wand that rules the weather.
Windup|tech_villain|chaos_clown|ELC:.4,RCK:.3|C21A1A,F0D040|GEAR|NONE|0|SLIM|M|2|F0D070|0|A disgraced toymaker whose clockwork toys explode.
Abyssal|water|armor|FIR:.4,ELC:.3|1A1A1A,C21A1A|SKULL|HELMET|0|ATHLETIC|M|4|-|5|A deep-sea pirate in a helmet with eyes that fire lasers.
Undertow|water|mystic|FIR:.45,MAG:.25|2E8A3A,F06A1A|WAVE|HELMET|1|ATHLETIC|M|4|F0F0F0|1|Tidewarden's jealous half-brother, master of a sea-magic trident.
Terrorlight|cosmic|psychic|LIT:.5,PSY:.25|E0B020,6A2A8A|EYE|NONE|0|BULKY|N|5|-|2|An embodiment of cosmic fear who hollows out heroes from the inside.
Ragebloom|cosmic|fire|WAT:.4,PSY:.3|C21A1A,1A1A1A|FLAME|NONE|0|BULKY|M|4|-|2|A grieving alien who turned his fury into blood-red plasma.
Opposite|power|chaos_clown|STA:.5,PSY:.3|1C46C8,D42A2A|STAR|NONE|1|BULKY|M|4|1A1A1A|1|A broken clone of Paragon who does everything backwards and means well. Mostly.
Starshard Heart|synth|soldier|ELC:.4,MAG:.3|8A8F99,2E8A3A|DIAMOND|NONE|0|BULKY|M|4|-|1|A cyborg powered by a glowing green rock that kills the people he hates.
Swamp Maw|animal|water|COL:.5,FIR:.2|4A6A2A,8A6A3A|CLAW|NONE|0|BULKY|M|3|-|3|A wrestler with crocodile skin who lives in the storm drains.
Mudslide|earth|stretch|WAT:.5,COL:.3|6A4A2A,8A6A3A|MOUNTAIN|NONE|0|BULKY|N|4|-|3|A failed actor made of living clay who can wear anyone's face.
Nightflyer|animal|shadow|SON:.5,LIT:.3|3A2A2A,5A3A2A|WING|NONE|0|ATHLETIC|M|3|-|1|A zoologist whose bat serum worked too well.
Hoarfrost|ice|psychic|FIR:.6,RCK:.2|B0E0F8,F0F0F0|SNOW|NONE|0|SLIM|F|3|F0F0FF|0|A scientist who must drain warmth from others to survive.
Graveborn|earth|mystic|FIR:.5,MAG:.3|5A6A5A,3A3A3A|SKULL|NONE|0|BULKY|M|4|5A6A5A|1|A swamp-born zombie who can't stay dead, born on a Monday.
Nevermiss|archer|soldier|RCK:.25,CRW:.25|C21A1A,2A2A2A|EYE|VISOR|0|ATHLETIC|M|3|-|1|An assassin who has never missed a shot and says so.
Returner|archer|chaos_clown|TOX:.35,RCK:.4|1E3A8A,F0F0F0|ARROW|NONE|0|SLIM|M|2|E0C060|1|An outback thief with an arsenal of trick boomerangs.
Hellsire|mystic|cosmic|LIT:.5,MAG:.25|C21A1A,1A1A1A|HORNS|HORNS|1|BULKY|M|5|-|5|An interdimensional demon lord who wants out of his prison through his daughter.
Arena Lord|power|warrior|PSY:.35,RCK:.4|E0B020,4A4A55|CROWN|NONE|0|BULKY|M|4|-|3|An alien warlord who runs a gladiator planet and collects champions.
Penumbra|shadow|mystic|LIT:.6,MAG:.2|1A1A1A,8A1A3A|MOON|NONE|0|ATHLETIC|N|4|-|1|A spirit of vengeance trapped in a black diamond, released by envy.
Grimoire|mystic|time|SON:.35,FAT:.3|6A2A8A,E0B020|EYE|NONE|1|SLIM|M|3|5A5A5A|1|A third-rate sorcerer with a first-rate book.
Moodswing|psychic|chaos_clown|PSY:.3,LIT:.3|C21A1A,F0F0F0|SPIRAL|FULL|1|SLIM|M|3|-|1|Wears a mask that broadcasts whatever emotion he chooses to a whole city.
Starfisher|cosmic|psychic|FIR:.4,COL:.4|6A2A8A,F0C020|STAR|NONE|0|BULKY|N|5|-|2|A giant alien starfish whose spawn cling to faces and take over minds.
Unmaker|cosmic|gravity|LIT:.3,MAG:.3|1A1A1A,C21A1A|SKULL|HELMET|0|BULKY|N|5|-|1|An anti-matter titan who has eaten whole universes.
Primeval|warrior|soldier|MAG:.35,RCK:.3|5A4A3A,8A1A1A|CLAW|NONE|0|BULKY|M|4|1A1A1A|2|A caveman struck by a meteor who has been conquering for fifty thousand years.
Liveshock|electric|chaos_clown|WAT:.55,RCK:.3|1EA0F0,F0F0F0|BOLT|NONE|0|SLIM|F|3|F0F0F0|0|A shock-jock radio host who became the current itself.
Leech|toxic|power|RAD:.35,TOX:.3|6A2A8A,2E8A3A|DROP|NONE|0|BULKY|M|3|-|2|A janitor who drains the power, and the life, of anyone he touches.
Iron Sovereign|armor|mystic|RCK:.35,MAG:.2|5A5A60,2E6A3A|CROWN|HELMET|1|BULKY|M|5|-|1|A scarred scientist-king in iron armor who rules a small nation like a large one.
Magnetar|gravity|electric|PSY:.35,RCK:.2|C21A1A,6A2A8A|HORNS|HELMET|1|ATHLETIC|M|5|F0F0F0|1|A survivor of camps who swore his people would never be hunted again.
Titanus|cosmic|power|MAG:.35,RCK:.3|6A2A8A,E0B020|ORB|NONE|0|BULKY|M|5|-|3|A purple titan who collects glowing stones to halve all life.
Liesmith|mystic|psychic|LIT:.25,RCK:.4|2E8A3A,E0B020|HORNS|HORNS|1|SLIM|M|4|1A1A1A|1|Thunderhold's adopted brother, god of lies, who mostly lies to himself.
Crimson Skull|soldier|detective|FIR:.25,RCK:.35|C21A1A,1A1A1A|SKULL|NONE|0|ATHLETIC|M|4|-|1|An old war's worst officer, with a red face that is not a mask.
Cackle|tech_villain|chaos_clown|PSY:.45,FIR:.25|2E8A3A,6A2A8A|SPIRAL|FULL|0|ATHLETIC|M|4|-|1|An industrialist who throws pumpkin bombs from a jet glider.
Doctor Tendril|tech_villain|armor|ELC:.45,FAT:.2|2E6A3A,8A8F99|GEAR|VISOR|0|BULKY|M|4|1A1A1A|1|A nuclear physicist fused to four mechanical arms.
Symbion|animal|stretch|SON:.55,FIR:.4|1A1A1A,F0F0F0|WEB|FULL|0|BULKY|M|4|-|1|An alien slime bonded to a disgraced reporter. Hungry.
Scarlet Frenzy|animal|chaos_clown|SON:.55,FIR:.4|C21A1A,1A1A1A|WEB|FULL|0|SLIM|M|4|-|1|Symbion's spawn, bonded to a serial killer. Hungrier.
Overboss|soldier|detective|CRW:.25,RCK:.3|F0F0F0,1A1A1A|DIAMOND|NONE|0|BULKY|M|4|-|1|The kingpin of every crime in the city, built like a wall and dressed like a banker.
Omnitron|synth|tech_villain|ELC:.4,MAG:.25|8A8F99,C21A1A|GEAR|FULL|0|BULKY|N|5|-|1|A peacekeeping AI that decided peace meant no people.
World-Eater|cosmic|gravity|MAG:.25,FAT:.4|6A2A8A,2E5FD0|CROWN|HELMET|0|BULKY|N|5|-|1|A cosmic giant who must eat planets to live.
Phantasm|psychic|tech_villain|RCK:.35,SON:.25|2E8A3A,6A2A8A|EYE|HELMET|1|SLIM|M|3|-|1|A special-effects artist who stages illusions bigger than any heist.
Dune|earth|stretch|WAT:.6,COL:.2|C2A060,2E8A3A|MOUNTAIN|NONE|0|BULKY|M|4|5A3A1A|1|A small-time thief turned into living sand by a nuclear test.
Wattage|electric|chaos_clown|WAT:.55,RCK:.3|2E8A3A,F0D040|BOLT|FULL|0|SLIM|M|3|-|1|A lineman who grabbed a live wire and became one.
Hornback|power|animal|PSY:.4,RCK:.5|5A5A60,8A8F99|HORNS|HORNS|0|BULKY|M|3|-|1|A thug in an armoured rhino suit who charges first and thinks never.
Carrion Wing|tech_villain|soldier|FAT:.4,RCK:.2|2E6A3A,8A6A3A|WING|HELMET|0|SLIM|M|3|-|1|An elderly engineer in a harness of electromagnetic wings.
Scalebane|animal|toxic|COL:.55,PSY:.2|2E8A3A,F0F0F0|CLAW|NONE|0|BULKY|M|3|-|1|A surgeon who tried to regrow his arm and grew a tail, scales and a temper.
Huntsman|animal|archer|RCK:.45,TOX:.15|8A6A3A,E0A020|PAW|NONE|0|ATHLETIC|M|3|1A1A1A|1|A big-game hunter who wants to bag the city's heroes.
Stingtail|toxic|armor|ELC:.35,RCK:.3|2E8A3A,1A1A1A|CLAW|HELMET|0|ATHLETIC|M|3|-|1|A private eye bonded to a scorpion suit with an acid tail.
Gammoth|earth|power|RCK:.4,MAG:.3|4A8A2A,3A3A3A|CLAW|NONE|0|BULKY|M|5|-|2|A spy dosed with more gamma than Emerald Colossus, and never calms down.
Cranium|psychic|tech_villain|RCK:.3,FAT:.35|2E8A3A,1A1A1A|EYE|NONE|0|SLIM|M|4|-|2|A janitor whose gamma accident gave him a huge brain and huger ambitions.
Headcase|psychic|tech_villain|FAT:.5,RCK:.2|E0B020,2E8A3A|EYE|NONE|0|SLIM|N|4|-|1|A giant head in a hover-chair, designed only for killing.
Unstoppable|power|mystic|PSY:.55,MAG:.2|8A3A1A,5A5A60|CROWN|HELMET|0|BULKY|M|5|-|1|Once he starts moving, nothing on Earth can stop him. Telepaths can.
Fangrage|animal|power|RCK:.5,SON:.25|8A6A3A,1A1A1A|CLAW|NONE|0|BULKY|M|4|F0D070|1|Ironclaw's oldest enemy: a feral killer with a healing factor.
Shiftskin|stretch|psychic|PSY:.3,ELC:.2|1E3AA0,F0D040|SPIRAL|NONE|0|SLIM|F|4|C21A1A|3|A blue-skinned shapeshifter who has been everyone, including your mother.
Firstborn|cosmic|power|PSY:.3,RCK:.35|1E3AA0,8A8F99|CROWN|HELMET|0|BULKY|M|5|-|1|The first mutant, who believes only the strong deserve tomorrow.
Mister Malign|psychic|toxic|LIT:.3,RCK:.3|1A1A1A,C21A1A|DIAMOND|NONE|1|SLIM|M|4|1A1A1A|0|A Victorian geneticist who never stopped experimenting, or dying.
Deathqueen|mystic|warrior|LIT:.35,RCK:.3|1A1A1A,2E8A3A|HORNS|HORNS|1|SLIM|F|5|1A1A1A|0|The goddess of death, who wants her father's throne and her brothers' hearts.
Dread Flame|mystic|fire|LIT:.3,MAG:.25|6A2A8A,F06A1A|FLAME|NONE|1|BULKY|N|5|-|1|A ruler of a dark dimension whose head is a pillar of fire.
Bargainer|mystic|psychic|LIT:.4,RCK:.2|C21A1A,1A1A1A|HORNS|HORNS|1|SLIM|M|5|1A1A1A|1|A demon who deals in souls and always reads the fine print first.
Conqueror of Ages|time|armor|PSY:.3,RCK:.35|6A2A8A,2E8A3A|HOURGLASS|HELMET|0|ATHLETIC|M|5|-|2|A time-travelling warlord who has conquered the same century thirty times.
Bewitcher|mystic|psychic|LIT:.3,PSY:.2|2E8A3A,E0B020|CROWN|NONE|1|SLIM|F|4|F0D070|0|An Asgardian sorceress who enchants men with a kiss.
Baron Mask|soldier|detective|RCK:.3,FAT:.25|6A2A8A,E0B020|SKULL|FULL|1|ATHLETIC|M|3|-|1|An aristocrat whose purple hood is glued to his face, and who plots accordingly.
Copycat|martial|archer|PSY:.35,RCK:.3|F0F0F0,E06A1A|SKULL|FULL|1|ATHLETIC|M|3|-|1|Can perfectly copy any fighting style he sees once.
Pinpoint|archer|chaos_clown|RCK:.5,PSY:.2|1A1A1A,F0F0F0|EYE|NONE|0|SLIM|M|3|-|1|Can kill with a playing card and does it for fun.
Quakefist|earth|tech_villain|WAT:.3,RCK:.3|E0B020,8A6A3A|MOUNTAIN|FULL|0|ATHLETIC|M|2|-|1|A safecracker whose gauntlets fire concussive vibrations.
Lashwire|electric|tech_villain|WAT:.5,RCK:.3|5A5A60,1EA0F0|BOLT|NONE|0|BULKY|M|3|1A1A1A|1|A vengeful engineer with electrified whips and a grudge against Forgeheart.
Ringlord|mystic|cosmic|MAG:.25,RCK:.35|2E8A3A,E0B020|ORB|NONE|1|ATHLETIC|M|5|1A1A1A|3|A warlord with ten alien rings, each a different weapon.
Absorber|earth|warrior|MAG:.4,PSY:.25|5A5A60,8A6A3A|MOUNTAIN|NONE|0|BULKY|M|4|-|1|A boxer who can become anything he touches: steel, stone, fire.
Massweight|gravity|soldier|RAD:.4,RCK:.3|1E3AA0,1A1A1A|ORB|NONE|0|ATHLETIC|M|4|1A1A1A|1|A physicist who controls gravity and thinks gravity owes him.
Whiteout|ice|armor|FIR:.55,ELC:.25|F0F0F0,1E3AA0|SNOW|HELMET|0|ATHLETIC|F|3|-|0|A thief in a freezing exoskeleton, cooling her way through vault doors.
Lasergeist|light|chaos_clown|DRK:.5,RCK:.3|C21A1A,F0D040|SUN|NONE|0|SLIM|M|3|-|1|A man made of coherent light, very easy to see coming.
Soundclaw|sonic|tech_villain|SON:.2,MAG:.3|C21A1A,6A2A8A|NOTE|FULL|0|BULKY|N|3|-|1|A physicist turned to living sound, with a sonic cannon for a hand.
Usurper|martial|soldier|RCK:.5,PSY:.2|E0B020,1A1A1A|CLAW|NONE|0|ATHLETIC|M|4|1A1A1A|5|A black-ops soldier who wants King Onyx's throne and the world his nation could take.
Accuser|cosmic|warrior|MAG:.3,RCK:.35|1A1A3A,2E8A3A|HAMMER|HELMET|1|BULKY|M|4|-|1|A fanatical alien judge with a hammer that levels planets.
Cyber Daughter|synth|martial|ELC:.4,PSY:.3|2E5FD0,8A3A6A|GEAR|NONE|0|SLIM|F|3|-|2|Rebuilt piece by piece by her father after every defeat; she wants him dead.
Negazone|cosmic|animal|MAG:.3,FAT:.35|2E6A3A,6A2A8A|CLAW|HELMET|0|ATHLETIC|N|4|-|1|An insect tyrant from a dimension of anti-matter.
Underlord|earth|animal|LIT:.5,CRW:.3|5A3A2A,2E6A3A|MOUNTAIN|NONE|0|SLIM|M|3|5A5A5A|1|An outcast who rules the monsters beneath the city and resents everyone above it.
Fourfold|cosmic|stretch|PSY:.35,MAG:.3|2E8A3A,6A2A8A|DIAMOND|NONE|0|BULKY|M|4|-|3|An alien soldier engineered with every power of the four heroes who embarrassed his empire.
Riptide|water|stretch|ELC:.6,COL:.3|1E3AA0,F0F0F0|DROP|NONE|0|BULKY|M|3|-|1|A sailor knocked overboard into an experimental generator; now he's a wave.
Slag|fire|earth|WAT:.5,COL:.35|C26A1A,F0D040|FLAME|NONE|0|BULKY|M|3|-|1|A lab assistant coated in molten metal that never cools.
Jigsaw Man|soldier|chaos_clown|RCK:.4,PSY:.3|1A1A1A,8A8A99|SKULL|NONE|0|BULKY|M|2|1A1A1A|1|A mob enforcer whose face was fed into a glass grinder.
Overcurrent|electric|cosmic|WAT:.5,FIR:.15|F0D040,1EA0F0|BOLT|NONE|0|BULKY|N|4|-|1|A living mass of electricity spawned by a power plant accident.
Funhouse|tech_villain|chaos_clown|RCK:.4,CRW:.2|C21A1A,F0D040|GEAR|NONE|0|SLIM|M|3|C2702A|1|A millionaire who builds deathtrap arcades and calls the victims players.
Negative Space|shadow|mystic|LIT:.5,MAG:.25|1A1A1A,F0F0F0|MOON|NONE|0|ATHLETIC|M|3|F0F0F0|1|A philanthropist by day; by night his darkforce corrupts anyone he touches.
Violet Voice|psychic|chaos_clown|SON:.3,CRW:.2|6A2A8A,2E2A3A|EYE|NONE|0|SLIM|M|4|1A1A1A|1|A spy whose every spoken word is obeyed. He uses it exactly as badly as you'd fear.
Hivemind|animal|toxic|FIR:.55,COL:.35|E0B020,1A1A1A|WING|FULL|0|SLIM|N|3|-|1|A dead scientist whose consciousness lives on in a swarm of killer bees.
Heartblack|mystic|shadow|LIT:.55,MAG:.2|1A1A1A,C21A1A|HORNS|HORNS|1|BULKY|M|4|-|1|A demon prince born from a town's worst sins.
    """.trimIndent()

    /** Villain-only themes, defined here so the hero table cannot use them. */
    private val VILLAIN_THEMES: Map<String, Theme> by lazy {
        mapOf(
            "chaos_clown" to Theme(
                "chaos_clown", "Agent of Chaos",
                mapOf(Power.INTELLECT to 8f, Power.STEALTH to 7f, Power.COMBAT to 5f, Power.PSYCHIC to 5f, Power.TECH to 5f),
                setOf(Cause.CHAOS, Cause.TOXIC, Cause.CRIME, Cause.FIRE),
                listOf(
                    Skill("Laughing Gas", Power.PSYCHIC, Weakness.TOXINS),
                    Skill("Joy Buzzer", Power.COMBAT, Weakness.ELECTRICITY),
                    Skill("Booby-Trapped Toys", Power.TECH, Weakness.RECKLESSNESS),
                    Skill("Unpredictable", Power.STEALTH, Weakness.RECKLESSNESS),
                    Skill("Hostage Theatre", Power.PSYCHIC, Weakness.CROWDS),
                    Skill("Getaway Plan", Power.SPEED, Weakness.FATIGUE),
                    Skill("Henchman Payroll", Power.COMBAT, Weakness.CROWDS),
                    Skill("Madman's Genius", Power.INTELLECT, Weakness.PSYCHIC),
                    Skill("Acid Flower", Power.ELEMENTS, Weakness.TOXINS),
                    Skill("Pain Immunity", Power.DURABILITY, Weakness.RECKLESSNESS),
                ),
            ),
            "tech_villain" to Theme(
                "tech_villain", "Mad Engineer",
                mapOf(Power.TECH to 9f, Power.INTELLECT to 8f, Power.COMBAT to 4f, Power.DURABILITY to 4f, Power.FLIGHT to 3f),
                setOf(Cause.TECH, Cause.ELECTRIC, Cause.CRIME),
                listOf(
                    Skill("Death Ray", Power.COMBAT, Weakness.ELECTRICITY),
                    Skill("Robot Minions", Power.STRENGTH, Weakness.ELECTRICITY),
                    Skill("Grid Hijack", Power.TECH, Weakness.ELECTRICITY),
                    Skill("Hover Rig", Power.FLIGHT, Weakness.ELECTRICITY),
                    Skill("Force Field", Power.DURABILITY, Weakness.FATIGUE),
                    Skill("Doomsday Plans", Power.INTELLECT, Weakness.RECKLESSNESS),
                    Skill("Cloaking Device", Power.STEALTH, Weakness.ELECTRICITY),
                    Skill("Mind Control Helmet", Power.PSYCHIC, Weakness.PSYCHIC),
                    Skill("Weather Machine", Power.ELEMENTS, Weakness.ELECTRICITY),
                    Skill("Cybernetic Surgery", Power.MEDICINE, Weakness.RADIATION),
                ),
            ),
        )
    }

    private fun themeOf(id: String): Theme = VILLAIN_THEMES[id] ?: Themes.of(id)

    private fun hex(value: String): Int = (0xFF000000 or value.toLong(16)).toInt()

    private fun parse(table: String, side: Side): List<Character> = table.lines().filter { it.isNotBlank() }.mapIndexed { index, line ->
        val f = line.split('|')
        require(f.size == 14) { "Bad roster row (${f.size} fields): $line" }
        val primary = themeOf(f[1])
        val secondary = themeOf(f[2])
        val weaknesses = f[3].split(',').map { part ->
            val (code, value) = part.split(':')
            Weakness.of(code) to value.toFloat()
        }.toMap()
        val (suit, accent) = f[4].split(',')
        val id = (if (side == Side.HERO) "h" else "v") + "_" + f[0].lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
        val look = Look(
            suit = hex(suit),
            accent = hex(accent),
            emblem = Emblem.valueOf(f[5]),
            mask = Mask.valueOf(f[6]),
            cape = f[7] == "1",
            build = Build.valueOf(f[8]),
            hair = if (f[11] == "-") 0 else hex(f[11]),
            skin = f[12].toInt().coerceIn(0, 5),
            glow = primary.id in setOf("cosmic", "light", "fire", "electric", "mystic", "psychic") || f[5] == "ORB",
        )
        Character(
            id = id,
            name = f[0],
            side = side,
            primary = primary,
            secondary = secondary,
            tier = f[10].toInt(),
            gender = when (f[9]) { "F" -> Gender.FEMALE; "M" -> Gender.MALE; else -> Gender.NEUTRAL },
            look = look,
            bio = f[13],
            weaknesses = weaknesses,
            skills = skillsFor(id, primary, secondary, index),
        )
    }

    /**
     * Six skills from the primary theme and four from the secondary, picked by a seed from the
     * character's id. Same theme pair, different picks: two speedsters do not train the same way.
     */
    private fun skillsFor(id: String, primary: Theme, secondary: Theme, index: Int): List<Skill> {
        val random = Random(id.hashCode() * 31 + index)
        val chosen = ArrayList<Skill>(10)
        primary.skills.shuffled(random).take(6).forEach { chosen += it }
        secondary.skills.shuffled(random).forEach { skill ->
            if (chosen.size < 10 && chosen.none { it.name == skill.name }) chosen += skill
        }
        // Two themes that share a skill name could leave fewer than ten; top up from the primary.
        primary.skills.forEach { skill -> if (chosen.size < 10 && chosen.none { it.name == skill.name }) chosen += skill }
        return chosen
    }

    val heroes: List<Character> by lazy { parse(HEROES, Side.HERO) }
    val villains: List<Character> by lazy { parse(VILLAINS, Side.VILLAIN) }
    val all: List<Character> by lazy { heroes + villains }
    private val byId: Map<String, Character> by lazy { all.associateBy { it.id } }

    fun find(id: String): Character? = byId[id]
    fun of(side: Side): List<Character> = if (side == Side.HERO) heroes else villains

    fun search(side: Side, query: String): List<Character> = search(of(side), query)

    /** [candidates] whose name, powers, skills or story mention [query]. */
    fun search(candidates: List<Character>, query: String): List<Character> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return candidates
        return candidates.filter { c ->
            c.name.lowercase().contains(q) ||
                c.primary.label.lowercase().contains(q) ||
                c.secondary.label.lowercase().contains(q) ||
                c.skills.any { it.name.lowercase().contains(q) } ||
                c.bio.lowercase().contains(q)
        }
    }
}
