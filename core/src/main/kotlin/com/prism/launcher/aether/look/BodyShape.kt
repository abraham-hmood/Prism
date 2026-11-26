package com.prism.launcher.aether.look

import com.prism.core.json.JSONObject

/**
 * Aether's body and face as changed from the scan: a value per [BodyCatalog] modifier that is not at
 * its default (sliders -1..1, choices as an index into their options; 0 is always "as scanned").
 */
class BodyShape(values: Map<String, Float> = emptyMap()) {

    val values: Map<String, Float> = values.filterValues { it != 0f }

    fun slider(id: String): Float = values[id] ?: 0f

    fun choice(id: String): Int = (values[id] ?: 0f).toInt()

    fun with(id: String, value: Float): BodyShape = BodyShape(values + (id to value))

    val isScanned: Boolean get() = values.isEmpty()

    fun toJson(): JSONObject = JSONObject().apply { values.forEach { (k, v) -> put(k, v.toDouble()) } }

    override fun equals(other: Any?): Boolean = other is BodyShape && other.values == values
    override fun hashCode(): Int = values.hashCode()

    companion object {
        val SCANNED = BodyShape()

        fun fromJson(o: JSONObject?): BodyShape {
            if (o == null) return SCANNED
            val map = HashMap<String, Float>()
            o.keys().forEach { k -> if (BodyCatalog.modifier(k) != null) map[k] = o.optDouble(k, 0.0).toFloat() }
            return BodyShape(map)
        }
    }
}
