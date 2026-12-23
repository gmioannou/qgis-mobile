package org.qgisplatform.mobile.map

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QgisFormTest {
    @Test fun customFormUsesGroupsAliasesAndHiddenFields() {
        val form = QgisForm.parse(JSONObject("""{"layout":"drag-and-drop","fields":[
          {"name":"secret","widget":{"type":"Hidden"}},
          {"name":"name","alias":"Road name"}, {"name":"code","alias":"Code"}],
          "elements":[{"type":"container","name":"Details","children":[
            {"type":"field","name":"code","showLabel":false},
            {"type":"field","name":"name"}, {"type":"field","name":"secret"}]}]}"""))!!
        assertEquals(listOf(IdentifyFormItem("Details"), IdentifyFormItem("", "7", 1),
            IdentifyFormItem("Road name", "Main", 1)),
            form.display(listOf("Road name" to "Main", "code" to "7", "secret" to "private", "extra" to "omitted")))
    }

    @Test fun designerFormFallsBackToGeneratedFieldOrder() {
        val form = QgisForm.parse(JSONObject("""{"layout":"ui-file","fields":[
          {"name":"b","alias":"Second"},{"name":"a","alias":"First"}]}"""))!!
        assertEquals(listOf(IdentifyFormItem("Second", "2"), IdentifyFormItem("First", "—")),
            form.display(listOf("a" to "—", "b" to "2")))
    }
    @Test fun widgetSettingsFormatValuesAndKeepHiddenFieldsOutOfIdentify() {
        val form = QgisForm.parse(JSONObject("""{"layout":"generated","fields":[
          {"name":"area","alias":"Area","widget":{"type":"Range","config":{"Precision":2}}},
          {"name":"status","alias":"Status","widget":{"type":"ValueMap","config":{"map":[{"Approved":1},{"Pending":2}]}}},
          {"name":"secret","widget":{"type":"Hidden"}}]}"""))!!
        assertEquals(listOf(IdentifyFormItem("Area", "12.35"), IdentifyFormItem("Status", "Approved")),
            form.display(listOf("AREA" to "12.345", "status" to "1", "secret" to "private")))
    }

    @Test fun projectInfoFormsAreAttachedToIdentifiedFeatures() {
        val metadata = MapMetadata("Project", listOf(MapLayer("roads", "Roads", true, queryable = true)),
            MapBounds.geographic(32.0, 34.0, 35.0, 36.0))
        val enriched = MapMetadataParser.enrich(metadata, """{"layers":[{"name":"roads","form":{
          "layout":"drag-and-drop","fields":[{"name":"id"},{"name":"name","alias":"Road name"}],
          "elements":[{"type":"container","name":"Details","columns":2,"children":[{"type":"field","name":"name"}]}]
        }}]}""")
        val feature = IdentifyParser.parse("""{"type":"FeatureCollection","features":[{
          "type":"Feature","id":"roads.7","properties":{"id":7,"name":"Οδός"}}]}""", enriched.layers).single()
        assertNotNull(feature.form)
        assertEquals(2, feature.form!!.elements!!.single().columns)
        assertEquals(listOf(IdentifyFormItem("Details"), IdentifyFormItem("Road name", "Οδός", 1)), feature.formItems)
    }

}
