package org.qgisplatform.mobile.map

import android.util.Xml
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader

object MapMetadataParser {
    private class Layer(val depth: Int, val visible: Boolean) {
        var name = ""
        var title = ""
        var bounds: MapBounds? = null
        val geo = mutableMapOf<String, Double>()
        val children = mutableListOf<Layer>()
        var attribution = ""
        var opacity = 1f
        var queryable = false
    }

    fun parse(xml: String): MapMetadata {
        if (xml.contains("<!DOCTYPE", ignoreCase = true) || xml.contains("<!ENTITY", ignoreCase = true)) {
            throw MapFailure(MapError.INVALID_RESPONSE)
        }
        val parser = Xml.newPullParser().apply { setInput(StringReader(xml)) }
        val stack = mutableListOf<Layer>()
        var root: Layer? = null
        var geographicDepth = -1
        var attributionDepth = -1
        var drawingOrder = emptyList<String>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                val name = parser.name.substringAfter(':')
                when {
                    name in listOf("ServiceException", "ExceptionText") -> throw MapFailure(MapError.INVALID_PROJECT)
                    name == "Layer" -> {
                        val visible = parser.getAttributeValue(null, "visible") !in listOf("0", "false") &&
                            (stack.lastOrNull()?.visible ?: true)
                        val layer = Layer(parser.depth, visible).apply {
                            queryable = parser.getAttributeValue(null, "queryable")?.let { it in listOf("1", "true") }
                                ?: stack.lastOrNull()?.queryable ?: false
                            opacity = (parser.getAttributeValue(null, "opacity")?.toFloatOrNull() ?: 1f).coerceIn(0f, 1f)
                        }
                        stack.lastOrNull()?.children?.add(layer)
                        if (root == null) root = layer
                        stack.add(layer)
                    }
                    name == "LayerDrawingOrder" -> drawingOrder = parser.nextText().split(',').map(String::trim).filter(String::isNotBlank)
                    stack.isNotEmpty() -> {
                        val layer = stack.last()
                        when {
                            name == "EX_GeographicBoundingBox" -> geographicDepth = parser.depth
                            name in listOf("westBoundLongitude", "eastBoundLongitude", "southBoundLatitude", "northBoundLatitude") && geographicDepth > 0 ->
                                parser.nextText().toDoubleOrNull()?.let { layer.geo[name] = it }
                            name == "Attribution" -> attributionDepth = parser.depth
                            name == "Title" && attributionDepth > 0 -> layer.attribution = parser.nextText().trim()
                            name == "Name" && parser.depth == layer.depth + 1 -> layer.name = parser.nextText().trim()
                            name == "Title" && parser.depth == layer.depth + 1 -> layer.title = parser.nextText().trim()
                            name == "BoundingBox" || name == "LatLonBoundingBox" -> {
                                val values = listOf("minx", "miny", "maxx", "maxy").map { parser.getAttributeValue(null, it)?.toDoubleOrNull() }
                                if (values.all { it != null }) {
                                    val v = values.map { it!! }
                                    val crs = parser.getAttributeValue(null, "CRS") ?: parser.getAttributeValue(null, "SRS")
                                    val box = runCatching {
                                        when {
                                            crs == "EPSG:3857" -> MapBounds.fromMercator(v[0], v[1], v[2], v[3])
                                            crs == "CRS:84" || name == "LatLonBoundingBox" -> MapBounds.geographic(v[0], v[1], v[2], v[3])
                                            else -> null
                                        }
                                    }.getOrNull()
                                    if (layer.bounds == null && box != null) layer.bounds = box
                                }
                            }
                        }
                    }
                }
            } else if (event == XmlPullParser.END_TAG) {
                when (parser.name.substringAfter(':')) {
                    "EX_GeographicBoundingBox" -> geographicDepth = -1
                    "Attribution" -> attributionDepth = -1
                    "Layer" -> {
                        val layer = stack.removeAt(stack.lastIndex)
                        val g = layer.geo
                        if (g.size == 4) runCatching {
                            MapBounds.geographic(g.getValue("westBoundLongitude"), g.getValue("southBoundLatitude"),
                                g.getValue("eastBoundLongitude"), g.getValue("northBoundLatitude"))
                        }.getOrNull()?.let { layer.bounds = it }
                    }
                }
            }
            event = parser.next()
        }
        val project = root ?: throw MapFailure(MapError.INVALID_RESPONSE)
        fun leaves(layer: Layer): List<Layer> = if (layer.children.isEmpty()) listOf(layer) else layer.children.flatMap(::leaves)
        val leaves = leaves(project).filter { it.name.isNotBlank() }.distinctBy { it.name }
        if (leaves.isEmpty()) throw MapFailure(MapError.NO_LAYERS)
        val order = if (drawingOrder.isEmpty()) leaves.asReversed() else {
            val lookup = leaves.associateBy { it.name }
            drawingOrder.mapNotNull { lookup[it] } + leaves.asReversed().filter { it.name !in drawingOrder }
        }
        val extent = project.bounds ?: leaves.firstNotNullOfOrNull { it.bounds } ?: throw MapFailure(MapError.INVALID_RESPONSE)
        return MapMetadata(project.title, order.map { MapLayer(it.name, it.title.ifBlank { it.name }, it.visible, opacity = it.opacity, queryable = it.queryable) },
            extent, leaves.filter { it.visible }.map { it.attribution }.filter { it.isNotBlank() }.distinct().joinToString(" · "))
    }

    fun enrich(metadata: MapMetadata, json: String): MapMetadata {
        val root = JSONObject(json)
        val entries = root.optJSONArray("layers")
        val details = (0 until (entries?.length() ?: 0)).mapNotNull { entries?.optJSONObject(it) }
        val groups = mutableMapOf<String, String>()
        fun visit(node: JSONObject, parent: String?) {
            val group = if (node.optBoolean("mutuallyExclusive")) node.optString("id").ifBlank { node.optString("name") } else parent
            if (node.optString("type") == "layer" && group != null) groups[node.optString("id")] = group
            val children = node.optJSONArray("children")
            for (i in 0 until (children?.length() ?: 0)) children?.optJSONObject(i)?.let { visit(it, group) }
        }
        root.optJSONObject("tree")?.let { visit(it, null) }
        return metadata.copy(extent = initialExtent(json) ?: metadata.extent, layers = metadata.layers.map { layer ->
            val matches = details.filter {
                it.optString("shortName").ifBlank { it.optString("name") } == layer.name
            }
            val detail = matches.singleOrNull()
            layer.copy(nativeSource = MapTileSources.parse(detail?.optJSONObject("nativeSource")),
                form = QgisForm.parse(detail?.optJSONObject("form")),
                projectLayerId = detail?.optString("id").orEmpty(),
                exclusiveGroup = detail?.let { groups[it.optString("id")] })
        })
    }

    fun initialExtent(json: String): MapBounds? = runCatching {
        val extent = JSONObject(json).optJSONObject("initialExtent") ?: return@runCatching null
        if (extent.optString("crs") != "EPSG:3857") return@runCatching null
        MapBounds.fromMercator(extent.getDouble("xmin"), extent.getDouble("ymin"), extent.getDouble("xmax"), extent.getDouble("ymax"))
    }.getOrNull()
}
