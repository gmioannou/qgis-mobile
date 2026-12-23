package org.qgisplatform.mobile.map

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.qgisplatform.mobile.auth.AuthFailure

/** Resolve dependent value relations from raw WFS codes, never from WMS display strings. */
internal object IdentifyRelations {
    suspend fun resolve(features: List<IdentifiedFeature>, metadata: MapMetadata,
        request: suspend (Map<String, String>) -> String): List<IdentifiedFeature> {
        val cache = mutableMapOf<Map<String, String>, JSONObject?>()
        suspend fun properties(parameters: Map<String, String>): JSONObject? {
            if (cache.containsKey(parameters)) return cache[parameters]
            val result = try {
                val collection = JSONObject(request(parameters))
                val entries = collection.optJSONArray("features")
                // Ambiguous results must never be treated as a successful name lookup.
                if (entries?.length() == 1) entries.optJSONObject(0)?.optJSONObject("properties") else null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (auth: AuthFailure) { throw auth }
            catch (failure: MapFailure) {
                if (failure.reason == MapError.ACCESS_DENIED) throw failure
                null
            } catch (_: Exception) { null }
            cache[parameters] = result
            return result
        }
        val base = mapOf("SERVICE" to "WFS", "VERSION" to "1.1.0", "REQUEST" to "GetFeature",
            "OUTPUTFORMAT" to "application/json", "MAXFEATURES" to "2")
        return features.map { feature ->
            val form = feature.form ?: return@map feature
            val fields = form.fields.filter { it.relation != null && !it.hidden }
            if (fields.isEmpty()) return@map feature
            val layer = metadata.layers.firstOrNull { it.name == feature.layerName } ?: return@map feature
            val typeName = typeName(layer.name)
            val required = fields.flatMap { field -> listOf(field.name) + field.relation!!.dependencies.orEmpty().map { it.second } }.distinct()
            val raw = if (feature.id.isBlank()) null else properties(base + mapOf(
                "TYPENAME" to typeName, "FEATUREID" to "$typeName.${feature.id.substringAfterLast('.')}",
                "PROPERTYNAME" to required.joinToString(",")))
            val replacements = mutableMapOf<String, String>()
            for (field in fields) {
                val relation = field.relation!!
                val code = raw?.value(field.name)
                // Do not retain a known unreliable WMS relation label when raw lookup fails.
                replacements[field.name] = code ?: "—"
                if (code == null || relation.dependencies == null) continue
                val target = metadata.layers.firstOrNull { it.projectLayerId.isNotBlank() && it.projectLayerId == relation.layerId }
                    ?: metadata.layers.singleOrNull { it.name == relation.layerName }
                    ?: continue
                val pairs = mutableListOf(relation.key to code)
                var complete = true
                relation.dependencies.forEach { (targetField, sourceField) ->
                    val parent = raw.value(sourceField)
                    if (parent == null) complete = false else pairs.add(targetField to parent)
                }
                if (!complete) continue
                val values = properties(base + mapOf("TYPENAME" to typeName(target.name),
                    "PROPERTYNAME" to listOf(relation.key, relation.value).distinct().joinToString(","),
                    "FILTER" to equalityFilter(pairs)))
                values?.value(relation.value)?.let { replacements[field.name] = it }
            }
            val updated = feature.attributes.filterNot { attribute -> fields.any {
                attribute.first.equals(it.name, true) || attribute.first.equals(it.alias, true)
            } } + replacements.toList()
            feature.copy(attributes = updated, formItems = form.display(updated))
        }
    }

    private fun JSONObject.value(name: String): String? {
        val key = keys().asSequence().firstOrNull { it.equals(name, true) } ?: return null
        return opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.takeIf { it.isNotBlank() }
    }
    private fun typeName(name: String) = name.substringAfterLast(':').trim().replace(Regex("\\s+"), "_")
    internal fun equalityFilter(pairs: List<Pair<String, String>>): String {
        fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&apos;")
        val clauses = pairs.joinToString("") { (field, value) ->
            "<ogc:PropertyIsEqualTo><ogc:PropertyName>${escape(field)}</ogc:PropertyName><ogc:Literal>${escape(value)}</ogc:Literal></ogc:PropertyIsEqualTo>"
        }
        val expression = if (pairs.size > 1) "<ogc:And>$clauses</ogc:And>" else clauses
        return "<ogc:Filter xmlns:ogc=\"http://www.opengis.net/ogc\">$expression</ogc:Filter>"
    }
}
