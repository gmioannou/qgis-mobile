package org.qgisplatform.mobile.ui

import android.graphics.Bitmap
import android.graphics.PointF
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.qgisplatform.mobile.map.MapBounds
import org.qgisplatform.mobile.map.MapViewerViewModel
import org.qgisplatform.mobile.ui.theme.QgisMobileTheme

/** Public read-only live identify; never reads the saved account. */
class LiveIdentifyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun tapOnPublicMapShowsAttributesAndDismissClearsSelection() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveMapTest") == "true")
        val model = MapViewerViewModel()
        compose.setContent {
            viewModel<MapViewerViewModel>(factory = viewModelFactory { initializer { model } })
            QgisMobileTheme { MapViewerRoute("https://geografica.online", "forests", "Forests", {null},
                {fail("Unexpected authentication request")}, {}, autoLocate = false) }
        }
        compose.waitUntil(60_000) { model.state.value.tilesReady || model.state.value.error != null }
        assertNull(model.state.value.error)
        assertTrue(model.state.value.metadata!!.identifyLayers.isNotEmpty())
        var location = PointF()
        compose.runOnIdle {
            fun find(view: View): MapView? {
                if (view is MapView) return view
                if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
                return null
            }
            val map = find(compose.activity.window.decorView) ?: error("Map missing")
            val bounds = MapBounds.fromMercator(3674999.0,4164999.0,3675001.0,4165001.0)
            map.getMapAsync { location = it.projection.toScreenLocation(LatLng((bounds.north+bounds.south)/2,(bounds.west+bounds.east)/2)) }
        }
        compose.onNodeWithTag("map_canvas").performTouchInput { click(Offset(location.x,location.y)) }
        compose.waitUntil(30_000) { model.state.value.identify?.loading == false }
        assertNull(model.state.value.identify!!.error)
        assertTrue(model.state.value.identify!!.features.isNotEmpty())
        compose.onNodeWithText("Identify").assertIsDisplayed()
        val first = model.state.value.identify!!.features.first()
        assertTrue(first.attributes.isNotEmpty())
        assertNotNull("PROJECTINFO form should be attached to identify results", first.form)
        assertEquals(first.form!!.display(first.attributes), first.formItems)
        assertTrue(first.formItems!!.isNotEmpty())
        compose.onNodeWithText(first.layerTitle).assertIsDisplayed()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        File(instrumentation.targetContext.cacheDir,"identify-preview.png").outputStream().use {
            instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG,100,it)
        }
        compose.onNodeWithContentDescription("Close identify results").performClick()
        compose.runOnIdle { assertNull(model.state.value.identify) }
    }
}
