package org.qgisplatform.mobile.map

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import org.qgisplatform.mobile.connection.PlatformOrigin

/** Public native sources only. Credential-bearing/unsupported sources fall back to platform WMS. */
data class NativeTileSource(val template: String, val tileSize: Int, val minZoom: Int = 0, val maxZoom: Int = 22)

object MapTileSources {
    fun parse(value: JSONObject?): NativeTileSource? {
        value ?: return null
        val template = value.optString("url").trim()
        val url = template.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null ||
            url.queryParameterNames.any { it.startsWith("_mobile_") }) return null
        return when (value.optString("type")) {
            "xyz" -> {
                if (!listOf("{x}", "{y}", "{z}").all { template.contains(it) }) return null
                if (Regex("\\{[^}]+\\}").findAll(template).any { it.value !in setOf("{x}", "{y}", "{z}", "{ratio}") }) return null
                val min = value.optInt("minZoom", 0)
                val max = value.optInt("maxZoom", 22)
                if (min !in 0..22 || max !in min..24) return null
                NativeTileSource(template, 256, min, max)
            }
            "arcgis-mapserver" -> {
                val base = url.newBuilder().apply {
                    if (!url.encodedPath.trimEnd('/').endsWith("/export", ignoreCase = true))
                        encodedPath(url.encodedPath.trimEnd('/') + "/export")
                    addQueryParameter("bbox", "{bbox-epsg-3857}")
                    addQueryParameter("bboxSR", "3857"); addQueryParameter("imageSR", "3857")
                    addQueryParameter("size", "512,512"); addQueryParameter("format", "png32")
                    addQueryParameter("transparent", "true"); addQueryParameter("f", "image")
                }.build().toString().replace("%7B", "{").replace("%7D", "}")
                NativeTileSource(base, 512)
            }
            else -> null
        }
    }

    fun platformTemplate(platform: String, project: String, layer: String, session: String): String =
        MapRepository.serviceUrl(platform, project, linkedMapOf(
            "SERVICE" to "WMS", "REQUEST" to "GetMap", "VERSION" to "1.1.1", "FORMAT" to "image/png",
            "TRANSPARENT" to "TRUE", "SRS" to "EPSG:3857", "WIDTH" to "512", "HEIGHT" to "512",
            "LAYERS" to layer, "STYLES" to "", "_mobile_session" to session,
        )).toString() + "&BBOX={bbox-epsg-3857}"

    // Same-origin sources may need platform authentication; route them through its WMS gateway.
    fun nativeFor(layer: MapLayer, platform: String): NativeTileSource? = layer.nativeSource?.takeUnless {
        val url = it.template.toHttpUrlOrNull()
        val origin = PlatformOrigin.parse(platform).url
        url != null && url.scheme == origin.scheme && url.host == origin.host && url.port == origin.port
    }
}
