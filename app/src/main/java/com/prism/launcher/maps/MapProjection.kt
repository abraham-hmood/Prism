package com.prism.launcher.maps

import kotlin.math.PI
import kotlin.math.cos

/**
 * One frame's mapping from latitude and longitude to the map view's pixels.
 *
 * Handed to [OsmMapView.overlay] so anything drawn over the map lines up with the tiles exactly,
 * including at the edges of the Mercator projection where a degree of latitude is not a fixed size.
 */
class MapProjection(val zoom: Int, private val left: Double, private val top: Double) {
    fun x(lon: Double): Float = (MapGeo.lonToWorldX(lon, zoom) - left).toFloat()
    fun y(lat: Double): Float = (MapGeo.latToWorldY(lat, zoom) - top).toFloat()

    /** Ground metres covered by one pixel at [lat]. */
    fun metresPerPixel(lat: Double): Double =
        cos(lat * PI / 180.0) * 2 * PI * 6_378_137.0 / MapGeo.worldScale(zoom)

    fun pixels(metres: Double, lat: Double): Float = (metres / metresPerPixel(lat)).toFloat()

    fun toLatLon(x: Float, y: Float): LatLon =
        LatLon(MapGeo.worldYToLat(top + y, zoom), MapGeo.worldXToLon(left + x, zoom))
}
