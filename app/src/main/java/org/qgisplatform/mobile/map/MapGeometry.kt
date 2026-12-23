package org.qgisplatform.mobile.map

import kotlin.math.*

const val MERCATOR_LIMIT = 85.0511287798066
private const val HALF_WORLD = 20037508.342789244

data class MapBounds(val west: Double, val south: Double, val east: Double, val north: Double) {
    init {
        require(listOf(west, south, east, north).all { it.isFinite() })
        require(west < east && east - west <= 360.001 && south < north)
        require(south >= -MERCATOR_LIMIT && north <= MERCATOR_LIMIT)
    }
    fun mercatorBbox(): String = listOf(
        west * HALF_WORLD / 180, projectLatitude(south), east * HALF_WORLD / 180, projectLatitude(north),
    ).joinToString(",")

    companion object {
        private fun projectLatitude(latitude: Double) = ln(tan((90 + latitude) * PI / 360)) * HALF_WORLD / PI
        fun geographic(west: Double, south: Double, east: Double, north: Double) = MapBounds(
            west, south.coerceIn(-MERCATOR_LIMIT, MERCATOR_LIMIT), east, north.coerceIn(-MERCATOR_LIMIT, MERCATOR_LIMIT),
        )
        fun fromMercator(xmin: Double, ymin: Double, xmax: Double, ymax: Double) = geographic(
            xmin * 180 / HALF_WORLD, atan(sinh(ymin * PI / HALF_WORLD)) * 180 / PI,
            xmax * 180 / HALF_WORLD, atan(sinh(ymax * PI / HALF_WORLD)) * 180 / PI,
        )
    }
}

data class MapViewport(val bounds: MapBounds, val width: Int, val height: Int, val dpi: Int) {
    init { require(width in 1..2048 && height in 1..2048 && dpi in 72..384) }
    companion object {
        fun fit(bounds: MapBounds, width: Int, height: Int, pixelRatio: Float): MapViewport {
            require(width > 0 && height > 0 && pixelRatio.isFinite() && pixelRatio > 0)
            val scale = min(1.0, 2048.0 / max(width, height))
            return MapViewport(bounds, max(1, (width * scale).roundToInt()), max(1, (height * scale).roundToInt()),
                (96 * pixelRatio * scale).roundToInt().coerceIn(72, 384))
        }
    }
}

data class MapLayer(val name: String, val title: String, val visible: Boolean,
    val nativeSource: NativeTileSource? = null, val exclusiveGroup: String? = null, val opacity: Float = 1f, val queryable: Boolean = false, val form: QgisForm? = null, val projectLayerId: String = "")
data class MapMetadata(val title: String, val layers: List<MapLayer>, val extent: MapBounds, val attribution: String = "") {
    val identifyLayers get() = layers.filter { it.visible && it.queryable && it.nativeSource == null }.asReversed()
    val visibleLayers get() = layers.filter { it.visible }.map { it.name }
}

enum class MapError { NETWORK, ACCESS_DENIED, INVALID_RESPONSE, INVALID_PROJECT, NO_LAYERS, RENDERER }
class MapFailure(val reason: MapError) : Exception()
