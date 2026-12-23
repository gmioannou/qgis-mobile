package org.qgisplatform.mobile.map

import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IdentifyRelationsTest {
    private val form = QgisForm.parse(JSONObject("""{"fields":[
        {"name":"VIL_CODE","widget":{"type":"ValueRelation","config":{"Layer":"villages-id","Key":"VIL_CODE","Value":"VIL_NM_E","FilterExpression":"\"DIST_CODE\" = current_value('DIST_CODE')"}}},
        {"name":"QRTR_CODE","widget":{"type":"ValueRelation","config":{"Layer":"quarters-id","Key":"QRTR_CODE","Value":"QRTR_NM_E","FilterExpression":"\"DIST_CODE\" = current_value('DIST_CODE') AND \"VIL_CODE\" = current_value('VIL_CODE')"}}}
    ]}"""))!!
    private val metadata = MapMetadata("Cadastre", listOf(
        MapLayer("Parcels", "Parcels", true, form = form),
        MapLayer("villages", "Villages", false, projectLayerId = "villages-id"),
        MapLayer("quarters", "Quarters", false, projectLayerId = "quarters-id")
    ), MapBounds.geographic(32.0, 34.0, 35.0, 36.0))
    private val feature = IdentifiedFeature("Parcels", "Parcels", "Parcels.7601",
        listOf("VIL_CODE" to "PAFOS", "QRTR_CODE" to "AGIOS NEKTARIOS"), form = form)
    private fun collection(properties: String) = """{"features":[{"properties":$properties}]}"""

    @Test fun resolvesVillageAndQuarterUsingRawParentCodes() = runTest {
        val requests = mutableListOf<Map<String, String>>()
        val result = IdentifyRelations.resolve(listOf(feature), metadata) { request ->
            requests.add(request)
            when (request["TYPENAME"]) {
                "Parcels" -> collection("""{"DIST_CODE":1,"VIL_CODE":0,"QRTR_CODE":13}""")
                "villages" -> {
                    val filter = request.getValue("FILTER")
                    assertTrue(filter.contains("<ogc:PropertyName>DIST_CODE</ogc:PropertyName><ogc:Literal>1</ogc:Literal>"))
                    assertTrue(filter.contains("<ogc:PropertyName>VIL_CODE</ogc:PropertyName><ogc:Literal>0</ogc:Literal>"))
                    collection("""{"VIL_NM_E":"LEFKOSIA, LEFKOSIA"}""")
                }
                "quarters" -> {
                    val filter = request.getValue("FILTER")
                    assertTrue(filter.contains("<ogc:PropertyName>DIST_CODE</ogc:PropertyName><ogc:Literal>1</ogc:Literal>"))
                    assertTrue(filter.contains("<ogc:PropertyName>VIL_CODE</ogc:PropertyName><ogc:Literal>0</ogc:Literal>"))
                    assertTrue(filter.contains("<ogc:PropertyName>QRTR_CODE</ogc:PropertyName><ogc:Literal>13</ogc:Literal>"))
                    collection("""{"QRTR_NM_E":"KAΪMAKLI"}""")
                }
                else -> error("Unexpected lookup")
            }
        }.single()
        assertEquals("Parcels.7601", requests.first()["FEATUREID"])
        assertEquals(listOf("LEFKOSIA, LEFKOSIA", "KAΪMAKLI"), result.formItems!!.map { it.value })
        assertEquals(3, requests.size)
    }

    @Test fun ambiguousLookupShowsCodeInsteadOfWrongName() = runTest {
        val result = IdentifyRelations.resolve(listOf(feature), metadata) { request ->
            if (request["TYPENAME"] == "Parcels") collection("""{"DIST_CODE":1,"VIL_CODE":0,"QRTR_CODE":13}""")
            else """{"features":[{"properties":{"VIL_NM_E":"Wrong"}},{"properties":{"VIL_NM_E":"Other"}}]}"""
        }.single()
        assertEquals(listOf("0", "13"), result.formItems!!.map { it.value })
    }

    @Test fun missingRawCodesNeverRetainsIncorrectWmsLabels() = runTest {
        val result = IdentifyRelations.resolve(listOf(feature), metadata) { """{"features":[]}""" }.single()
        assertEquals(listOf("—", "—"), result.formItems!!.map { it.value })
    }
}
