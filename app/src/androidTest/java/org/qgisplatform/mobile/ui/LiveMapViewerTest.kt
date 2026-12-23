package org.qgisplatform.mobile.ui

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import org.maplibre.android.maps.MapView
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qgisplatform.mobile.map.MapViewerViewModel
import org.qgisplatform.mobile.ui.theme.QgisMobileTheme

/** Opt-in read-only integration check against a public project; never uses a saved account. */
@RunWith(AndroidJUnit4::class)
class LiveMapViewerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun publicProjectRendersZoomsAndFitsExtent() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveMapTest") == "true")
        val model = MapViewerViewModel()
        var back = false
        compose.setContent {
            viewModel<MapViewerViewModel>(factory = viewModelFactory { initializer { model } })
            QgisMobileTheme {
                MapViewerRoute("https://geografica.online", "forests", "ΚΡΑΤΙΚΑ ΔΑΣΗ",
                    token = { null }, onUnauthorized = { fail("Public project unexpectedly required authentication") },
                    onBack = { back = true }, autoLocate = false)
            }
        }
        compose.waitUntil(60_000) { model.state.value.tilesReady || model.state.value.error != null }
        assertNull(model.state.value.error)
        assertTrue(model.state.value.tilesReady)
        compose.onNodeWithContentDescription("Back to projects").assertIsDisplayed()
        val canvas = compose.onNodeWithTag("map_canvas").fetchSemanticsNode().boundsInRoot
        val location = compose.onNodeWithContentDescription("Zoom to current location").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val home = compose.onNodeWithContentDescription("Project extent").fetchSemanticsNode().boundsInRoot
        assertTrue(location.center.x > canvas.center.x)
        assertTrue(location.center.y > canvas.center.y)
        assertTrue(location.bottom <= home.top)
        compose.onNodeWithContentDescription("Zoom in").assertDoesNotExist()
        compose.onNodeWithContentDescription("Zoom out").assertDoesNotExist()
        val first = model.state.value.viewport!!
        assertTrue("Spread gesture must zoom in", pinch(spread = true) > 0)
        compose.waitUntil(60_000) {
            (model.state.value.viewport != first && !model.state.value.rendering) || model.state.value.error != null
        }
        assertNull(model.state.value.error)
        val zoomed = model.state.value.viewport!!
        assertTrue(zoomed.bounds.east - zoomed.bounds.west < first.bounds.east - first.bounds.west)
        assertTrue("Pinch gesture must zoom out", pinch(spread = false) < 0)
        compose.waitUntil(60_000) {
            (model.state.value.viewport != zoomed && !model.state.value.rendering) || model.state.value.error != null
        }
        assertNull(model.state.value.error)
        val zoomedOut = model.state.value.viewport!!
        assertTrue(zoomedOut.bounds.east - zoomedOut.bounds.west > zoomed.bounds.east - zoomed.bounds.west)
        compose.onNodeWithContentDescription("Basemap").performClick()
        compose.onNodeWithText("Map type").assertIsDisplayed()
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("basemap_preview_Google Satellite", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val sheetInstrumentation = InstrumentationRegistry.getInstrumentation()
        File(sheetInstrumentation.targetContext.cacheDir, "basemap-selector-preview.png").outputStream().use {
            sheetInstrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.onNodeWithText("Google Maps", substring = true).performClick()
        compose.waitUntil(60_000) { !model.state.value.rendering }
        compose.onNodeWithText("Map type").assertDoesNotExist()
        assertTrue(model.state.value.metadata!!.layers.first { it.name == "Google Maps" }.visible)
        assertFalse(model.state.value.metadata!!.layers.first { it.name == "Google Satellite" }.visible)
        compose.onNodeWithContentDescription("Project extent").performClick()
        compose.waitUntil(60_000) {
            val bounds = model.state.value.viewport?.bounds
            bounds != null && bounds.east - bounds.west >= (first.bounds.east - first.bounds.west) * 0.98 && !model.state.value.rendering
        }
        assertNull(model.state.value.error)
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val screenshot = instrumentation.uiAutomation.takeScreenshot()
        File(instrumentation.targetContext.cacheDir, "map-viewer-preview.png").outputStream().use {
            screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.onNodeWithContentDescription("Back to projects").performClick()
        compose.runOnIdle { assertTrue(back) }
    }
    @Test fun refreshingMapReplacesViewAndFinishesLoading() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveMapTest") == "true")
        val model = MapViewerViewModel()
        compose.setContent {
            viewModel<MapViewerViewModel>(factory = viewModelFactory { initializer { model } })
            QgisMobileTheme {
                MapViewerRoute("https://geografica.online", "forests", "Forests", token = { null },
                    onUnauthorized = { fail("Public map required authentication") }, onBack = {}, autoLocate = false)
            }
        }
        fun waitForMap() {
            compose.waitUntil(60_000) { model.state.value.tilesReady || model.state.value.error != null }
            assertNull(model.state.value.error)
            assertTrue(model.state.value.tilesReady)
            assertFalse(model.state.value.rendering)
        }
        fun nativeMap(view: View): MapView? {
            if (view is MapView) return view
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                nativeMap(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        waitForMap()
        repeat(3) {
            var before: MapView? = null
            compose.runOnIdle { before = nativeMap(compose.activity.window.decorView) }
            assertNotNull(before)
            val revision = model.state.value.tileRevision
            compose.onNodeWithContentDescription("Refresh map").performClick()
            compose.waitUntil(10_000) { model.state.value.tileRevision == revision + 1 }
            waitForMap()
            compose.runOnIdle {
                val after = nativeMap(compose.activity.window.decorView)
                assertNotNull(after)
                assertNotSame(before, after)
                assertTrue(after!!.isAttachedToWindow)
            }
        }
    }

    private fun pinch(spread: Boolean): Double {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun findMap(view: View): View? {
            if (view.contentDescription?.toString() == "Interactive map") return view
            if (view is ViewGroup) for (index in 0 until view.childCount) {
                findMap(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        val bounds = Rect()
        var native: MapView? = null
        var before = 0.0
        var after = 0.0
        compose.runOnIdle {
            val view = findMap(compose.activity.window.decorView) ?: error("Map view missing")
            native = view as MapView
            native!!.getMapAsync { before = it.cameraPosition.zoom }
            val position = IntArray(2)
            view.getLocationOnScreen(position)
            bounds.set(position[0], position[1], position[0] + view.width, position[1] + view.height)
        }
        val pivotX = bounds.exactCenterX() - 100f
        val pivotY = bounds.exactCenterY()
        val pointers = Array(2) { index -> MotionEvent.PointerProperties().apply { id = index; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coordinates = Array(2) { MotionEvent.PointerCoords().apply { pressure = 1f; size = 1f; y = pivotY } }
        fun positions(radius: Float) { coordinates[0].x = pivotX - radius; coordinates[1].x = pivotX + radius }
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, count: Int) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, count,
                pointers, coordinates, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { assertTrue(automation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        val start = if (spread) 40f else 200f
        val end = if (spread) 200f else 40f
        positions(start)
        send(MotionEvent.ACTION_DOWN, 1)
        SystemClock.sleep(20)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2)
        for (step in 1..30) {
            SystemClock.sleep(20)
            positions(start + (end - start) * step / 30)
            send(MotionEvent.ACTION_MOVE, 2)
        }
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2)
        send(MotionEvent.ACTION_UP, 1)
        SystemClock.sleep(800)
        compose.runOnIdle {
            native!!.getMapAsync { after = it.cameraPosition.zoom }
        }
        return after - before
    }

}
