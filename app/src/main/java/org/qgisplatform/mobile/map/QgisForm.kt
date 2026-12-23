package org.qgisplatform.mobile.map

import org.json.JSONArray
import org.json.JSONObject

data class IdentifyFormItem(val label: String, val value: String? = null, val depth: Int = 0)
data class QgisFormField(val name: String, val alias: String, val hidden: Boolean,
    val precision: Int? = null, val valueLabels: Map<String, String> = emptyMap(), val relation: QgisValueRelation? = null)
data class QgisFormElement(val type: String, val name: String, val index: Int, val showLabel: Boolean,
    val children: List<QgisFormElement>, val columns: Int = 1)
data class QgisForm(val fields: List<QgisFormField>, val elements: List<QgisFormElement>?) {
    fun display(attributes: List<Pair<String, String>>): List<IdentifyFormItem> {
        fun render(nodes: List<QgisFormElement>, depth: Int): List<IdentifyFormItem> = nodes.flatMap { node ->
            when (node.type) {
                "field" -> {
                    val field = fields.firstOrNull { it.name == node.name } ?: fields.getOrNull(node.index)
                    listOfNotNull(field?.let { fieldItem(it, attributes, node.showLabel, depth) })
                }
                "container" -> {
                    val children = render(node.children, depth + 1)
                    if (children.isEmpty()) emptyList() else
                        (if (node.showLabel && node.name.isNotBlank()) listOf(IdentifyFormItem(node.name, depth = depth)) else emptyList()) + children
                }
                else -> emptyList()
            }
        }
        return elements?.let { render(it, 0) } ?: fields.mapNotNull { fieldItem(it, attributes, true, 0) }
    }

    fun fieldItem(field: QgisFormField, attributes: List<Pair<String, String>>, showLabel: Boolean = true,
        depth: Int = 0): IdentifyFormItem? {
        if (field.hidden) return null
        val values = attributes.toMap()
        val raw = values[field.name] ?: values[field.alias] ?: attributes.firstOrNull {
            it.first.equals(field.name, true) || it.first.equals(field.alias, true)
        }?.second ?: return null
        val value = field.valueLabels[raw] ?: field.precision?.let { precision ->
            runCatching { raw.toBigDecimal().setScale(precision, java.math.RoundingMode.HALF_UP).toPlainString() }.getOrNull()
        } ?: raw
        return IdentifyFormItem(if (showLabel) field.alias else "", value, depth)
    }

    companion object {
        fun parse(json: JSONObject?): QgisForm? {
            val array = json?.optJSONArray("fields") ?: return null
            val fields = (0 until minOf(array.length(), 1000)).map { index ->
                val field = array.optJSONObject(index) ?: JSONObject()
                val name = field.optString("name")
                val widget = field.optJSONObject("widget")
                val config = widget?.optJSONObject("config")
                val labels = mutableMapOf<String, String>()
                if (widget?.optString("type") == "ValueMap") {
                    val map = config?.opt("map")
                    val entries = if (map is JSONArray) (0 until minOf(map.length(), 1000)).mapNotNull { map.optJSONObject(it) }
                        else listOfNotNull(map as? JSONObject)
                    entries.forEach { entry -> entry.keys().asSequence().take(1000).forEach { label ->
                        entry.opt(label)?.takeUnless { it == JSONObject.NULL }?.let { labels[it.toString()] = label }
                    } }
                }
                QgisFormField(name, field.optString("alias").ifBlank { name }, widget?.optString("type") == "Hidden",
                    precision = if (widget?.optString("type") == "Range" && config?.has("Precision") == true)
                        config.optInt("Precision", -1).takeIf { it in 0..15 } else null,
                    valueLabels = labels, relation = if (widget?.optString("type") == "ValueRelation")
                        QgisValueRelation.parse(config) else null)
            }
            if (fields.isEmpty()) return null
            fun nodes(array: JSONArray?, depth: Int): List<QgisFormElement> {
                if (depth > 16) return emptyList()
                return (0 until minOf(array?.length() ?: 0, 1000)).mapNotNull { index ->
                    val node = array?.optJSONObject(index) ?: return@mapNotNull null
                    QgisFormElement(node.optString("type"), node.optString("name"), node.optInt("fieldIndex", -1),
                        node.optBoolean("showLabel", true), nodes(node.optJSONArray("children"), depth + 1), node.optInt("columns", 1).coerceIn(1, 4))
                }
            }
            val elements = nodes(json.optJSONArray("elements"), 0)
            return QgisForm(fields, elements.takeIf { json.optString("layout") == "drag-and-drop" && it.isNotEmpty() })
        }
    }
}

data class QgisValueRelation(val layerId: String, val layerName: String, val key: String, val value: String,
    val dependencies: List<Pair<String, String>>?) {
    companion object {
        fun parse(config: JSONObject?): QgisValueRelation? {
            config ?: return null
            val key = config.optString("Key")
            val value = config.optString("Value")
            if (key.isBlank() || value.isBlank()) return null
            val expression = config.optString("FilterExpression").takeUnless { config.isNull("FilterExpression") }.orEmpty().trim()
            val pattern = Regex("""^"([^"]+)"\s*=\s*current_value\(\s*['"]([^'"]+)['"]\s*\)$""", RegexOption.IGNORE_CASE)
            val clauses = if (expression.isEmpty()) emptyList() else expression.split(Regex("""\s+AND\s+""", RegexOption.IGNORE_CASE))
            val matches = clauses.map { pattern.matchEntire(it.trim()) }
            return QgisValueRelation(config.optString("Layer"), config.optString("LayerName"), key, value,
                if (matches.any { it == null }) null else matches.map { it!!.groupValues[1] to it.groupValues[2] })
        }
    }
}
