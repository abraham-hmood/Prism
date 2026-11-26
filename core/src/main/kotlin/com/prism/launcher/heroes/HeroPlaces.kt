package com.prism.launcher.heroes

import com.prism.core.PrismPlatform
import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.maps.LatLon
import com.prism.launcher.maps.MapBounds
import com.prism.launcher.maps.MapServices
import com.prism.launcher.maps.MapStore
import java.io.File
import kotlin.math.cos
import kotlin.random.Random

/**
 * Where Heroes happens: the player's state or province, and the real places in it.
 *
 * ## Online, cached, and offline
 *
 * Online, the region comes from Nominatim and the places from Overpass: the points of interest
 * around the player, the cities and towns of the region, and the points of interest of the biggest
 * of those. All of it is cached, so the second session starts at once and a session with the radio
 * off still has every place the last one found.
 *
 * With no cache and no connection, the game falls back to the map the player downloaded (an offline
 * area on the Map page): its bounds become the region, and its spots are real coordinates on that
 * map, named for the area they are in rather than given invented names.
 */
object HeroPlaces {

    data class Atlas(
        val region: String,
        val country: String,
        val bounds: MapBounds?,
        val places: List<HeroPlace>,
        val fetchedAt: Long,
        /** True when this came from a downloaded map rather than from the map services. */
        val offline: Boolean,
    )

    private fun dir(): File = File(PrismPlatform.host.dataDir(), "heroes").apply { mkdirs() }
    private fun atlasFile() = File(dir(), "atlas.json")

    fun cached(): Atlas? = runCatching {
        val file = atlasFile()
        if (!file.isFile) return null
        fromJson(JSONObject(file.readText()))
    }.getOrNull()

    /**
     * Fetches the region and its places around [home], reporting each step, and caches the result.
     * Returns null when nothing could be fetched (offline), so the caller keeps what it has.
     *
     * Overpass can take the best part of a minute per question, so the game does not wait for all of
     * them: [partial] receives the atlas as it grows -- the region's outline first, then the places
     * near the player, then the towns -- and play starts as soon as there is somewhere to play.
     */
    fun build(home: LatLon, step: (String) -> Unit = {}, partial: (Atlas) -> Unit = {}): Atlas? {
        step("Finding your state or province…")
        val region = MapServices.region(home.lat, home.lon)
        val bounds = region?.bounds ?: around(home, 0.6)
        val places = LinkedHashMap<String, HeroPlace>()
        fun snapshot() = Atlas(
            region = region?.name ?: "Your area",
            country = region?.country.orEmpty(),
            bounds = bounds,
            places = places.values.toList(),
            fetchedAt = System.currentTimeMillis(),
            offline = false,
        )
        if (region != null) partial(snapshot())
        step("Finding places near you…")
        MapServices.placesOfInterest(around(home, 0.05), 220, MIRRORS).getOrNull()?.forEach { poi ->
            places[poi.id] = HeroPlace(poi.id, poi.name, poi.lat, poi.lon, poi.category.name)
        }
        // The emergency services, asked for on their own: in a busy area the general query's cap fills up with shops
        // and cafes before it reaches them. Their real positions are where the game's fire crews, paramedics and
        // police set out from.
        step("Finding fire stations, hospitals and police near you…")
        MapServices.placesOfInterest(around(home, 0.25), 150, MIRRORS, onlyAmenities = "fire_station|police|hospital").getOrNull()?.forEach { poi ->
            places[poi.id] = HeroPlace(poi.id, poi.name, poi.lat, poi.lon, poi.category.name)
        }
        if (places.size < FEW) {
            // Overpass is busy or down: ask Nominatim by kind of place instead, slowly.
            step("Finding places near you (the slow way)…")
            NEARBY_KINDS.forEach { kind ->
                politely { MapServices.searchWithin(kind, around(home, 0.08), 15) }.forEach { poi ->
                    places[poi.id] = HeroPlace(poi.id, poi.name, poi.lat, poi.lon, poi.category.name)
                }
            }
        }
        if (places.isNotEmpty()) partial(snapshot())
        step("Finding the towns of ${region?.name ?: "the area"}…")
        val towns = MapServices.settlements(bounds, 80, MIRRORS).getOrNull().orEmpty().ifEmpty {
            // A bounding box takes in the neighbours too; the address says which state a town is in.
            (politely { MapServices.searchWithin("city", bounds, 40) } + politely { MapServices.searchWithin("town", bounds, 40) })
                .filter { region == null || it.address.contains(region.name) }
                .distinctBy { it.name }
        }
        towns.forEach { t -> places[t.id] = HeroPlace(t.id, t.name, t.lat, t.lon, HeroEmergencies.TOWN) }
        if (towns.isNotEmpty()) partial(snapshot())
        // The biggest few towns get their own streets, so a call across the state is to a real
        // building there and not only to the town's centre point.
        towns.take(5).forEachIndexed { i, town ->
            step("Mapping ${town.name} (${i + 1} of ${minOf(5, towns.size)})…")
            val found = MapServices.placesOfInterest(around(LatLon(town.lat, town.lon), 0.025), 60, MIRRORS).getOrNull().orEmpty().ifEmpty {
                if (i < 3) TOWN_KINDS.flatMap { kind -> politely { MapServices.searchWithin(kind, around(LatLon(town.lat, town.lon), 0.04), 8) } } else emptyList()
            }
            found.forEach { poi -> places[poi.id] = HeroPlace(poi.id, poi.name, poi.lat, poi.lon, poi.category.name) }
        }
        if (places.isEmpty() && region == null) return null
        val atlas = snapshot()
        save(atlas)
        return atlas
    }

    /**
     * The game's world when there is no cache and no connection: the newest downloaded map area.
     * Null when the player has downloaded nothing either.
     */
    fun fromDownloadedMap(home: LatLon?): Atlas? {
        val areas = runCatching { MapStore.offlineAreas() }.getOrDefault(emptyList()).filter { it.downloaded > 0 }
        if (areas.isEmpty()) return null
        val area = areas.firstOrNull { a -> home != null && boundsOf(a).contains(home.lat, home.lon) } ?: areas.maxBy { it.at }
        val bounds = boundsOf(area)
        val random = Random(area.id.hashCode())
        val places = ArrayList<HeroPlace>()
        // Saved places inside the area are real names; use them first.
        runCatching { MapStore.favorites() }.getOrDefault(emptyList()).filter { bounds.contains(it.lat, it.lon) }.forEach {
            places += HeroPlace("fav:${it.id}", it.name, it.lat, it.lon, "OTHER")
        }
        places += HeroPlace("area:${area.id}", area.name, bounds.centre.lat, bounds.centre.lon, HeroEmergencies.TOWN)
        val kinds = listOf("OTHER", "SHOP", "PARK", "FOOD", "TRANSIT", "PARKING", "SCHOOL", "HOTEL")
        repeat(60) { i ->
            val lat = bounds.south + random.nextDouble() * (bounds.north - bounds.south)
            val lon = bounds.west + random.nextDouble() * (bounds.east - bounds.west)
            places += HeroPlace("spot:${area.id}:$i", "A street in ${area.name}", lat, lon, kinds[i % kinds.size])
        }
        return Atlas(area.name, "", bounds, places, System.currentTimeMillis(), offline = true)
    }

    /**
     * Overpass mirrors to try per question. The Map page tries all four, which is right for one
     * viewport; a game asking seven questions would wait minutes on a bad day before its fallback.
     */
    private const val MIRRORS = 2

    /** Fewer places than this near the player means Overpass let us down. */
    private const val FEW = 25

    /** A cached atlas this thin is refetched rather than played on. */
    const val THIN = 20

    private val NEARBY_KINDS = listOf(
        "hospital", "school", "park", "bank", "restaurant", "cafe", "police", "fire station", "hotel",
        "museum", "library", "supermarket", "fuel", "parking", "station", "church",
    )
    private val TOWN_KINDS = listOf("hospital", "school", "park", "bank", "restaurant")

    /** Nominatim's usage policy is one request a second; this keeps to it. */
    private fun <T> politely(call: () -> List<T>): List<T> {
        Thread.sleep(1_100)
        return runCatching(call).getOrDefault(emptyList())
    }

    private fun boundsOf(area: MapStore.OfflineArea): MapBounds =
        area.bounds ?: run {
            val dLat = area.radiusKm / 111.0
            val dLon = area.radiusKm / (111.0 * cos(Math.toRadians(area.lat)).coerceAtLeast(0.1))
            MapBounds(area.lat - dLat, area.lon - dLon, area.lat + dLat, area.lon + dLon)
        }

    private fun around(p: LatLon, degrees: Double): MapBounds {
        val dLon = degrees / cos(Math.toRadians(p.lat)).coerceAtLeast(0.1)
        return MapBounds(p.lat - degrees, p.lon - dLon, p.lat + degrees, p.lon + dLon)
    }

    private fun save(atlas: Atlas) {
        runCatching {
            val tmp = File(dir(), "atlas.json.tmp")
            tmp.writeText(toJson(atlas).toString())
            if (!tmp.renameTo(atlasFile())) {
                atlasFile().delete()
                tmp.renameTo(atlasFile())
            }
        }
    }

    fun toJson(atlas: Atlas): JSONObject = JSONObject().apply {
        put("region", atlas.region)
        put("country", atlas.country)
        atlas.bounds?.let { put("bounds", JSONArray().put(it.south).put(it.west).put(it.north).put(it.east)) }
        put("at", atlas.fetchedAt)
        put("places", JSONArray().apply {
            atlas.places.forEach { p ->
                put(JSONArray().put(p.id).put(p.name).put(p.lat).put(p.lon).put(p.kind))
            }
        })
    }

    fun fromJson(o: JSONObject): Atlas {
        val b = o.optJSONArray("bounds")
        val bounds = if (b != null && b.length() == 4) MapBounds(b.getDouble(0), b.getDouble(1), b.getDouble(2), b.getDouble(3)) else null
        val list = o.optJSONArray("places")
        val places = if (list == null) emptyList() else (0 until list.length()).mapNotNull { i ->
            val a = list.optJSONArray(i) ?: return@mapNotNull null
            HeroPlace(a.optString(0), a.optString(1), a.optDouble(2), a.optDouble(3), a.optString(4))
        }
        return Atlas(o.optString("region"), o.optString("country"), bounds, places, o.optLong("at"), offline = false)
    }
}

/** The saved game. One file, written whole, in Prism's data folder. */
object HeroesStore {
    private fun file() = File(File(PrismPlatform.host.dataDir(), "heroes").apply { mkdirs() }, "world.json")

    /**
     * The saved game, read and parsed but not applied: the caller applies it with
     * [HeroesWorld.loadJson] on the thread that owns the world (the UI thread draws it every frame).
     */
    fun read(): JSONObject? = runCatching {
        val f = file()
        if (!f.isFile) return null
        JSONObject(f.readText())
    }.getOrNull()

    fun load(world: HeroesWorld): Long? {
        val root = read() ?: return null
        world.loadJson(root)
        return root.optLong("savedAt").takeIf { it > 0 }
    }

    fun save(world: HeroesWorld) {
        runCatching {
            val root = world.toJson()
            root.put("savedAt", System.currentTimeMillis())
            val tmp = File(file().parentFile, "world.json.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(file())) {
                file().delete()
                tmp.renameTo(file())
            }
        }.onFailure { PrismPlatform.log.warn("PrismHeroes", "Could not save Heroes: ${it.message}") }
    }
}
