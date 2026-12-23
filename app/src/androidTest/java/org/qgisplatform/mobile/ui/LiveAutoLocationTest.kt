package org.qgisplatform.mobile.ui

import android.graphics.Bitmap
import java.io.File
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.qgisplatform.mobile.map.MapViewerViewModel
import org.qgisplatform.mobile.ui.theme.QgisMobileTheme
import kotlin.math.abs

/** Opt in with an emulator GPS fix at Nicosia and foreground location permission granted. */
class LiveAutoLocationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun openingProjectAutomaticallyCentersOnDeviceAndHomeStillRestoresExtent() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveLocationTest") == "true")
        val model = MapViewerViewModel()
        compose.setContent {
            viewModel<MapViewerViewModel>(factory = viewModelFactory { initializer { model } })
            QgisMobileTheme { MapViewerRoute("https://geografica.online", "forests", "Forests", {null},
                {fail("Unexpected authentication request")}, {}) }
        }
        compose.waitUntil(40_000) {
            val bounds = model.state.value.viewport?.bounds
            bounds != null && abs((bounds.west+bounds.east)/2 - 33.3823) < 0.003 &&
                abs((bounds.south+bounds.north)/2 - 35.1856) < 0.003 && bounds.east-bounds.west < 0.03
        }
        compose.waitUntil(30_000) { !model.state.value.rendering }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        File(instrumentation.targetContext.cacheDir, "device-location-preview.png").outputStream().use {
            instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.onNodeWithContentDescription("Project extent").performClick()
        compose.waitUntil(30_000) { (model.state.value.viewport?.bounds?.let { it.east-it.west } ?: 0.0) > 1.0 }
        assertNull(model.state.value.error)
    }
}
