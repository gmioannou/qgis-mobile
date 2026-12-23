package org.qgisplatform.mobile.map

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.text.NumberFormat
import java.util.Locale

data class DlsRecord(val title: String, val attributes: List<Pair<String, String>>, val children: List<DlsRecord> = emptyList())
class DlsSignInRequired : Exception()

/** Display the same DLS fields as the platform, without rendering upstream HTML. */
object DlsParcelInfo {
    fun validId(value: String): Boolean = value.matches(Regex("[0-9]{1,20}")) &&
        value.toULongOrNull()?.let { it > 0uL } == true

    fun parcelId(feature: IdentifiedFeature): String? {
        val alias = feature.form?.fields?.firstOrNull { it.name.equals("sbpi_id_no", true) }?.alias
        return feature.attributes.firstOrNull {
            it.first.equals("sbpi_id_no", true) || (!alias.isNullOrBlank() && it.first.equals(alias, true))
        }?.second?.trim()?.let { value ->
            runCatching { value.toBigDecimal().toBigIntegerExact().toString() }
                .getOrNull()?.takeIf(::validId)
        }
    }

    fun parse(text: String): List<DlsRecord> {
        try {
            val root = JSONTokener(text).nextValue()
            val records = when (root) {
                is JSONArray -> (0 until root.length()).map { root.getJSONObject(it) }
                is JSONObject -> listOf(root)
                else -> throw MapFailure(MapError.INVALID_RESPONSE)
            }
            // A successful HTTP response containing an error object is not a parcel record.
            if (records.any { !it.has("PrPropertyId") && !it.has("Id") && !it.has("PrPropertyTypeId") })
                throw MapFailure(MapError.INVALID_RESPONSE)
            return records.mapIndexed { index, record -> record(record, index) }
        } catch (e: MapFailure) { throw e }
        catch (_: Exception) { throw MapFailure(MapError.INVALID_RESPONSE) }
    }

    private fun JSONObject.text(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        opt(key)?.takeUnless { it == JSONObject.NULL || it is JSONObject || it is JSONArray }
            ?.toString()?.trim()?.takeIf { it.isNotBlank() }
    }
    private fun JSONObject.objects(key: String): List<JSONObject> = optJSONArray(key)?.let { array ->
        (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }.orEmpty()
    private fun date(value: String): String = Regex("^(\\d{4})-(\\d{2})-(\\d{2})(?:T.*)?$").matchEntire(value)?.let {
        "${it.groupValues[3]}/${it.groupValues[2]}/${it.groupValues[1]}"
    } ?: value
    private fun MutableList<Pair<String, String>>.field(label: String, value: String?) {
        value?.takeIf { it.isNotBlank() }?.let { add(label to date(it)) }
    }
    private fun subproperty(item: JSONObject): DlsRecord {
        val attrs = mutableListOf<Pair<String, String>>()
        attrs.field("Category", item.optJSONObject("PrSubPropertyKindCategory")?.text("PrNameGr", "PrNameEn"))
        attrs.field("Sub-property ID", item.text("PrUnitId", "PrSubPropertyId"))
        item.text("PrIsLegal")?.let { attrs.field("Legal", if (it == "1") "Yes" else "No") }
        listOf("Floor" to "UnitFloorNo", "Plan" to "PlanNo", "Enclosed extent" to "PrEnclosedExtent",
            "Covered extent" to "PrCoveredExtent", "Uncovered extent" to "PrUncoveredExtent", "Effective date" to "PrEffectiveDate")
            .forEach { (label, key) -> attrs.field(label, item.text(key)) }
        return DlsRecord(item.optJSONObject("PrSubPropertyKind")?.text("PrNameGr", "PrNameEn") ?: "Sub-property", attrs)
    }

    private fun record(item: JSONObject, index: Int): DlsRecord {
        val parcel = item.optInt("PrPropertyTypeId") == 1 || item.optJSONObject("PrPropertyType")?.text("PrPropertyTypeCode") == "PCL"
        val unit = item.optInt("PrPropertyTypeId") == 3 || item.optJSONObject("PrPropertyType")?.optInt("PrPropertyTypeId") == 3
        val attrs = mutableListOf<Pair<String, String>>()
        if (parcel) {
            attrs.field("District", item.text("PrDistrictNameEl", "DistrictName"))
            attrs.field("Municipality/community", item.text("PrMunicipalityNameEl", "MunicipalityName"))
            attrs.field("Quarter", item.text("PrQuarterNameEl", "QuarterName"))
            attrs.field("Block/registration number", listOfNotNull(item.text("PrBlockValue"), item.text("PrRegistrationNo")).joinToString("/"))
            attrs.field("Block", item.text("PrBlockValue"))
            attrs.field("Sheet/plan", listOfNotNull(item.text("PrSheetValue"), item.text("PrPlanValue")).joinToString("/"))
            attrs.field("Location", item.text("PrLocation"))
            attrs.field("Parcel area (sq.m)", item.text("PrExtents", "PrParcelExtent"))
            listOf("Parcel perimeter" to "PrParcelPerimeter", "Parcel number" to "PrParcelNo", "Scale" to "PrScaleValue")
                .forEach { (label, key) -> attrs.field(label, item.text(key)) }
        }
        attrs.field("Property type", item.text("PrPropertyTypeNameEl", "PropertyTypeName"))
        attrs.field("Sub-property type", item.text("PrSubPropertyKindNameEl", "SubPropertyKindName"))
        if (!parcel) attrs.field("Registration number", item.text("PrRegistrationNo"))
        attrs.field("Registration date", item.text("PrRegistrationDate"))
        val euros = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("en-IE"))
        listOf("Value 1.1.2021" to "PrPriceBase2", "Value 1.1.2018" to "PrPriceBase1", "Value 1.1.1980" to "PrPriceBase3")
            .forEach { (label, key) -> item.text(key)?.let { value ->
                attrs.field(label, value.toBigDecimalOrNull()?.let(euros::format) ?: value)
            } }
        val subproperties = item.objects("PrPropertySubproperty")
        if (unit) {
            val primary = subproperties.firstOrNull { it.text("PrPropertyId") == item.text("PrPropertyId") &&
                it.optInt("PrRelationType", -1) == 0 && it.text("PrSubPropertyKindId") == item.text("PrSubPropertyKindId") }
            attrs.field("Flat number", item.text("PrFlatNo"))
            listOf("Floor" to "UnitFloorNo", "Enclosed extent" to "PrEnclosedExtent", "Covered veranda extent" to "PrCoveredExtent",
                "Uncovered veranda extent" to "PrUncoveredExtent").forEach { (label, key) -> attrs.field(label, primary?.text(key)) }
            attrs.field("Common share", item.text("PrCommonShare"))
        }
        val children = mutableListOf<DlsRecord>()
        if (parcel) {
            item.objects("ParcelPlanZones").forEach { zone ->
                val planning = zone.optJSONObject("PrPlanningZone")
                val fields = mutableListOf<Pair<String, String>>()
                val total = zone.text("PrTotalExtent")?.toDoubleOrNull()
                val affected = zone.text("PrAffectedExtent")?.toDoubleOrNull()
                if (total != null && total > 0 && affected != null) fields.field("Affected percentage", String.format(Locale.ROOT, "%.2f%%", affected / total * 100))
                listOf("Density" to "PrDensityRateQty", "Coverage" to "PrCoverageRate", "Floors" to "PrStoreyNoQty", "Height (m)" to "PrHeightMSR")
                    .forEach { (label, key) -> fields.field(label, planning?.text(key)) }
                children.add(DlsRecord("Planning zone ${planning?.text("PrName") ?: zone.text("PrPlanningZoneCode").orEmpty()}", fields))
            }
            val buildings = subproperties.filter { it.optInt("PrRelationType") == 2 && it.optInt("PrSubPropertyCategoryId") == 2 }
            buildings.forEach { building ->
                val id = building.text("PrUnitId", "PrSubPropertyId")
                val units = subproperties.filter { it.optInt("PrRelationType") == 3 && it.optInt("PrSubPropertyCategoryId") == 3 && id != null && it.text("PrBuildingId") == id }
                children.add(subproperty(building).copy(children = units.map(::subproperty)))
            }
        }
        if (unit) subproperties.filter { it.text("PrPropertyId") == item.text("PrPropertyId") && it.optInt("PrRelationType") in listOf(4, 7) }
            .forEach { children.add(subproperty(it)) }
        val title = item.text("PrSubPropertyKindNameEl", "SubPropertyKindName", "PrPropertyTypeNameEl", "PropertyTypeName")
            ?: if (parcel) "Parcel" else if (unit) "Unit" else "Property"
        return DlsRecord("$title ${item.text("PrRegistrationNo") ?: (index + 1)}", attrs, children)
    }
}
