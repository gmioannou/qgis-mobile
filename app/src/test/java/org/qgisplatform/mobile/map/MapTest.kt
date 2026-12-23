package org.qgisplatform.mobile.map

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.qgisplatform.mobile.auth.AuthError
import org.qgisplatform.mobile.auth.AuthFailure
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private val extent = MapBounds.geographic(32.0, 34.0, 35.0, 36.0)
private val metadataXml = """<WMS_Capabilities version="1.3.0"><Capability><Layer><Title>Survey map</Title>
<EX_GeographicBoundingBox><westBoundLongitude>32</westBoundLongitude><eastBoundLongitude>35</eastBoundLongitude>
<southBoundLatitude>34</southBoundLatitude><northBoundLatitude>36</northBoundLatitude></EX_GeographicBoundingBox>
<Layer visible="1"><Name>roads</Name><Title>Road network</Title><Style><Name>not-a-layer</Name></Style></Layer>
<Layer visible="0"><Name>hidden</Name></Layer>
<Layer visible="1"><Title>Basemaps</Title><Layer visible="1"><Name>base</Name></Layer></Layer>
</Layer><LayerDrawingOrder>base,hidden,roads</LayerDrawingOrder></Capability></WMS_Capabilities>"""

class MapGeometryTest {
    @Test fun projectsMercatorAndLimitsImageSizeWithoutChangingBounds() {
        val bounds = MapBounds.geographic(-180.0, -MERCATOR_LIMIT, 180.0, MERCATOR_LIMIT)
        val projected = bounds.mercatorBbox().split(',').map(String::toDouble)
        assertEquals(-20037508.342789244, projected[0], 0.001)
        assertEquals(20037508.342789244, projected[3], 0.001)
        val inverse = MapBounds.fromMercator(projected[0], projected[1], projected[2], projected[3])
        assertEquals(bounds.north, inverse.north, 0.000001)
        val viewport = MapViewport.fit(extent, 2160, 4320, 3f)
        assertEquals(1024, viewport.width)
        assertEquals(2048, viewport.height)
        assertEquals(extent, viewport.bounds)
        assertTrue(runCatching { MapBounds.geographic(35.0, 36.0, 32.0, 34.0) }.isFailure)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapMetadataTest {
    @Test fun parsesLayerOrderVisibilityAndGeographicExtent() {
        val metadata = MapMetadataParser.parse(metadataXml)
        assertEquals("Survey map", metadata.title)
        assertEquals(listOf("base", "roads"), metadata.visibleLayers)
        assertEquals(extent, metadata.extent)
        assertFalse(metadata.layers.any { it.name == "not-a-layer" })
        val hiddenGroup = metadataXml.replace("<Layer visible=\"1\"><Title>Basemaps", "<Layer visible=\"0\"><Title>Basemaps")
        assertEquals(listOf("roads"), MapMetadataParser.parse(hiddenGroup).visibleLayers)
    }
    @Test fun supportsMercatorProjectInitialExtentAndRejectsUnsafeXml() {
        val bbox = extent.mercatorBbox().split(',')
        val json = """{"initialExtent":{"crs":"EPSG:3857","xmin":${bbox[0]},"ymin":${bbox[1]},"xmax":${bbox[2]},"ymax":${bbox[3]}}}"""
        assertEquals(extent.south, MapMetadataParser.initialExtent(json)!!.south, 0.000001)
        assertNull(MapMetadataParser.initialExtent("{}"))
        assertTrue(runCatching { MapMetadataParser.parse("<!DOCTYPE x [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><x>&x;</x>") }.isFailure)
        assertTrue(runCatching { MapMetadataParser.parse("<ServiceExceptionReport><ServiceException>Invalid project</ServiceException></ServiceExceptionReport>") }.isFailure)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var repository: MapRepository
    private lateinit var platform: String
    @Before fun setup() {
        val cert = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val keys = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server = MockWebServer().apply { useHttps(keys.sslSocketFactory(), false); start() }
        platform = server.url("/").toString().removeSuffix("/")
        repository = MapRepository(OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
            .followRedirects(false).followSslRedirects(false).callTimeout(3, TimeUnit.SECONDS).build())
    }
    @After fun cleanup() { server.shutdown() }

    @Test fun metadataUsesHeadersAndEnrichesProjectSources() = runTest {
        server.enqueue(MockResponse().setBody(metadataXml))
        server.enqueue(MockResponse().setBody("""{"layers":[{"name":"base","nativeSource":{"type":"xyz","url":"https://tiles.example.org/{z}/{x}/{y}.png"}}]}"""))
        val metadata = repository.metadata(platform, "survey & plan") { "private-token" }
        assertNotNull(metadata.layers.first { it.name == "base" }.nativeSource)
        List(2) { server.takeRequest() }.forEach {
            assertEquals("Bearer private-token", it.getHeader("Authorization"))
            assertEquals("no-store", it.getHeader("Cache-Control"))
            assertEquals("survey & plan", it.requestUrl!!.queryParameter("MAP"))
        }
    }

    @Test fun projectPreviewMatchesWebDimensionsVisibleLayersAndExtentRatio() = runTest {
        server.enqueue(MockResponse().setBody(metadataXml))
        server.enqueue(MockResponse().setBody("{}"))
        val bitmap = Bitmap.createBitmap(480, 270, Bitmap.Config.ARGB_8888)
        val jpeg = ByteArrayOutputStream().apply { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, this) }.toByteArray()
        server.enqueue(MockResponse().setBody(Buffer().write(jpeg)))
        assertEquals(480, repository.projectThumbnail(platform, "project") { "private-token" }.width)
        val requests = List(3) { server.takeRequest() }
        requests.forEach { assertEquals("Bearer private-token", it.getHeader("Authorization")) }
        val url = requests.last().requestUrl!!
        assertEquals("image/jpeg", url.queryParameter("FORMAT"))
        assertEquals("base,roads", url.queryParameter("LAYERS"))
        assertEquals("480", url.queryParameter("WIDTH"))
        assertEquals("270", url.queryParameter("HEIGHT"))
        val b = url.queryParameter("BBOX")!!.split(',').map(String::toDouble)
        assertEquals(16.0 / 9, (b[2] - b[0]) / (b[3] - b[1]), 0.000001)
    }

    @Test fun basemapPreviewsUseOnlyTheirLayerAndProtectedHeaders() = runTest {
        val bitmap = Bitmap.createBitmap(160, 140, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val png = ByteArrayOutputStream().apply { bitmap.compress(Bitmap.CompressFormat.PNG, 100, this) }.toByteArray()
        server.enqueue(MockResponse().setBody(Buffer().write(png)))
        assertEquals(160, repository.thumbnail(platform, "project", "Satellite & terrain", extent) { "token" }.width)
        val request = server.takeRequest()
        assertEquals("Bearer token", request.getHeader("Authorization"))
        assertEquals("no-store", request.getHeader("Cache-Control"))
        assertEquals("Satellite & terrain", request.requestUrl!!.queryParameter("LAYERS"))
        server.enqueue(MockResponse().setBody("<ServiceException>Preview failed</ServiceException>"))
        assertTrue(runCatching { repository.thumbnail(platform, "project", "base", extent) { null } }.isFailure)
    }

    @Test fun metadataRejectsUnauthorizedAndRedirects() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        val error = runCatching { repository.metadata(platform, "project") { "token" } }.exceptionOrNull()
        assertEquals(AuthError.SESSION_EXPIRED, (error as AuthFailure).reason)
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://elsewhere.example.org"))
        assertTrue(runCatching { repository.metadata(platform, "project") { "token" } }.isFailure)
        assertEquals(2, server.requestCount)
    }

}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapViewerViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var service: Service
    @Before fun setup() { Dispatchers.setMain(dispatcher); service = Service() }
    @After fun cleanup() { Dispatchers.resetMain() }
    private class Service : MapService {
        var failure: Exception? = null
        var gate: CompletableDeferred<Unit>? = null
        var result: MapMetadata? = null
        override suspend fun metadata(platform: String, project: String, token: MapTokenProvider): MapMetadata {
            gate?.await()
            failure?.let { throw it }
            return result ?: MapMetadataParser.parse(metadataXml)
        }
    }
    @Test fun keepsViewportAndRefreshesTilesWithoutReloadingMetadata() = runTest(dispatcher) {
        val model = MapViewerViewModel(service)
        model.load("https://maps.example.org", "project", { "token" }, {}); runCurrent()
        val first = MapViewport.fit(extent, 32, 32, 1f)
        model.render(first); model.tilesReady()
        assertEquals(first, model.state.value.viewport)
        assertTrue(model.state.value.tilesReady)
        model.rendererFailed()
        assertNotNull(model.state.value.metadata)
        model.retry()
        assertEquals(1, model.state.value.tileRevision)
        assertNull(model.state.value.error)
        assertFalse(model.state.value.tilesReady)
    }
    @Test fun basemapSwitchPreservesOtherLayersCameraAndLayerOrder() = runTest(dispatcher) {
        service.result = MapMetadata("Project", listOf(
            MapLayer("sat", "Satellite", true, exclusiveGroup = "bases"),
            MapLayer("road", "Road", false, exclusiveGroup = "bases"),
            MapLayer("overlay", "Overlay", true)), extent)
        val model = MapViewerViewModel(service)
        model.load("https://maps.example.org", "project", { null }, {}); runCurrent()
        val viewport = MapViewport.fit(extent, 32, 32, 1f)
        model.render(viewport)
        model.selectBasemap("road")
        assertEquals(listOf("road", "overlay"), model.state.value.metadata!!.visibleLayers)
        assertEquals(listOf("sat", "road", "overlay"), model.state.value.metadata!!.layers.map { it.name })
        assertEquals(viewport, model.state.value.viewport)
    }

    @Test fun selectingCurrentBasemapLeavesReadyStateUnchanged() = runTest(dispatcher) {
        service.result = MapMetadata("Project", listOf(
            MapLayer("sat", "Satellite", true, exclusiveGroup = "bases"),
            MapLayer("road", "Road", false, exclusiveGroup = "bases")), extent)
        val model = MapViewerViewModel(service)
        model.load("https://maps.example.org", "project", { null }, {}); runCurrent()
        model.render(MapViewport.fit(extent, 32, 32, 1f))
        model.tilesReady()
        val ready = model.state.value
        model.selectBasemap("sat")
        assertSame(ready, model.state.value)
        assertFalse(model.state.value.rendering)
        assertTrue(model.state.value.tilesReady)
    }

    @Test fun clearsOnLeavingAndRejectsExpiredSession() = runTest(dispatcher) {
        val model = MapViewerViewModel(service)
        var rejected = false
        service.failure = AuthFailure(AuthError.SESSION_EXPIRED)
        model.load("https://maps.example.org", "project", { "token" }, { rejected = true }); runCurrent()
        assertTrue(rejected)
        service.failure = null
        service.gate = CompletableDeferred()
        model.load("https://maps.example.org", "project", { "token" }, {}); runCurrent()
        model.clear()
        service.gate!!.complete(Unit); runCurrent()
        assertNull(model.state.value.metadata)
    }
}
