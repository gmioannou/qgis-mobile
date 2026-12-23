package org.qgisplatform.mobile.map

import org.junit.Assert.*
import org.junit.Test

class DlsParcelInfoTest {
    @Test fun acceptsOnlyPositiveUnsignedIdsWithoutRounding() {
        fun feature(value: String) = IdentifiedFeature("parcels", "Parcels", "parcels.1", listOf("SBPI_ID_NO" to value))
        assertEquals("18446744073709551615", DlsParcelInfo.parcelId(feature("18446744073709551615")))
        listOf("0", "-1", "12.5", "12/34", "18446744073709551616", "—").forEach {
            assertNull(DlsParcelInfo.parcelId(feature(it)))
        }
        assertEquals("123", DlsParcelInfo.parcelId(feature(" 123 ")))
        assertEquals("176669", DlsParcelInfo.parcelId(feature("176669.0")))
        assertEquals("123", DlsParcelInfo.parcelId(feature("123.000")))
        assertEquals("120", DlsParcelInfo.parcelId(feature("1.2e2")))
        assertEquals("18446744073709551615", DlsParcelInfo.parcelId(feature("18446744073709551615.0")))
        assertNull(DlsParcelInfo.parcelId(feature("0.0")))
    }

    @Test fun resolvesAliasedHiddenSbpiField() {
        val feature = IdentifiedFeature("parcels", "Parcels", "parcels.1", listOf("SBPI identifier" to "123"),
            form = QgisForm(listOf(QgisFormField("sbpi_id_no", "SBPI identifier", true)), null))
        assertEquals("123", DlsParcelInfo.parcelId(feature))
    }

    @Test fun displaysParcelFieldsZonesBuildingsAndUnits() {
        val record = DlsParcelInfo.parse("""[{
          "PrPropertyId": 123, "PrPropertyTypeId": 1, "PrDistrictNameEl": "Λευκωσία",
          "PrBlockValue": "0", "PrRegistrationNo": "123", "PrExtents": 0,
          "PrRegistrationDate": "2020-06-03T00:00:00", "PrPriceBase2": 1234.5,
          "ParcelPlanZones": [{"PrTotalExtent": 100, "PrAffectedExtent": 25,
            "PrPlanningZone": {"PrName": "Κα4", "PrDensityRateQty": 1.2, "PrStoreyNoQty": 3}}],
          "PrPropertySubproperty": [
            {"PrRelationType": 2, "PrSubPropertyCategoryId": 2, "PrUnitId": 20,
              "PrSubPropertyKind": {"PrNameEn": "Building"}},
            {"PrRelationType": 3, "PrSubPropertyCategoryId": 3, "PrBuildingId": 20,
              "PrUnitId": 21, "UnitFloorNo": 0, "PrIsLegal": 1,
              "PrSubPropertyKind": {"PrNameEn": "Flat"}}
          ]
        }]""").single()
        assertEquals("Λευκωσία", record.attributes.toMap()["District"])
        assertEquals("0/123", record.attributes.toMap()["Block/registration number"])
        assertEquals("0", record.attributes.toMap()["Parcel area (sq.m)"])
        assertEquals("03/06/2020", record.attributes.toMap()["Registration date"])
        assertTrue(record.attributes.toMap().getValue("Value 1.1.2021").contains("1,234.50"))
        assertEquals("25.00%", record.children.first().attributes.toMap()["Affected percentage"])
        val flat = record.children.last().children.single()
        assertEquals("Flat", flat.title)
        assertEquals("0", flat.attributes.toMap()["Floor"])
        assertEquals("Yes", flat.attributes.toMap()["Legal"])
    }

    @Test fun handlesSingleRecordEmptyResultsAndInvalidResponses() {
        assertEquals("Parcel 1", DlsParcelInfo.parse("""{"PrPropertyId":1,"PrPropertyTypeId":1}""").single().title)
        assertTrue(DlsParcelInfo.parse("[]").isEmpty())
        listOf("null", "<html>Unavailable</html>", "{\"error\":\"Unavailable\"}").forEach { body ->
            assertTrue(runCatching { DlsParcelInfo.parse(body) }.exceptionOrNull() is MapFailure)
        }
    }
}
