package org.qgisplatform.mobile.map

import org.json.JSONObject
import kotlin.math.ln
import kotlin.math.tan
import kotlin.math.PI

/** Web Mercator metres per logical screen pixel, matching the web client's 256px identify window. */
data class IdentifyPoint(val longitude: Double, val latitude: Double, val resolution: Double) {
    init { require(longitude.isFinite() && latitude.isFinite() && latitude in -MERCATOR_LIMIT..MERCATOR_LIMIT && resolution.isFinite() && resolution > 0) }
    fun bbox(): String {
        val halfWorld = 20037508.342789244
        val x = longitude * halfWorld / 180
        val y = ln(tan((90 + latitude) * PI / 360)) * halfWorld / PI
        val span = resolution * 128
        return listOf(x - span, y - span, x + span, y + span).joinToString(",")
    }
}

data class IdentifiedFeature(val layerName: String, val layerTitle: String, val id: String, val attributes: List<Pair<String, String>>, val formItems: List<IdentifyFormItem>? = null, val form: QgisForm? = null)
data class IdentifyState(val point: IdentifyPoint, val loading: Boolean = true,
    val features: List<IdentifiedFeature> = emptyList(), val error: MapError? = null)

object IdentifyParser {
    fun parse(text: String, layers: List<MapLayer>): List<IdentifiedFeature> {
        try {
            val root = JSONObject(text)
            if (root.optString("type") != "FeatureCollection") throw MapFailure(MapError.INVALID_RESPONSE)
            val features = root.getJSONArray("features")
            return (0 until minOf(features.length(), 50)).map { index ->
                val feature = features.getJSONObject(index)
                if (feature.optString("type") != "Feature") throw MapFailure(MapError.INVALID_RESPONSE)
                val id = feature.opt("id")?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty().take(512)
                val layer = layers.sortedByDescending { it.name.length }.firstOrNull {
                    id.startsWith(it.name + ".") || feature.optString("layer") == it.name
                } ?: layers.singleOrNull()
                val properties = feature.optJSONObject("properties")
                val attributes = properties?.keys()?.asSequence()?.take(100)?.map { key ->
                    val value = properties.opt(key)
                    key.take(256) to (if (value == null || value == JSONObject.NULL) "—" else value.toString().let {
                        if (it.length > 4096) it.take(4096) + "…" else it
                    })
                }?.toList().orEmpty()
                IdentifiedFeature(layer?.name.orEmpty(), layer?.title.orEmpty(), id, attributes, layer?.form?.display(attributes), layer?.form)
            }.sortedBy { if (it.layerName.equals("parcels", ignoreCase = true)) 0 else 1 }
        } catch (e: MapFailure) { throw e }
        catch (_: Exception) { throw MapFailure(MapError.INVALID_RESPONSE) }
    }
}
