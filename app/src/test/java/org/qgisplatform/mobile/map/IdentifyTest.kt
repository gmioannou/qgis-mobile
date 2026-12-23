package org.qgisplatform.mobile.map

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.qgisplatform.mobile.auth.AuthError
import org.qgisplatform.mobile.auth.AuthFailure
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private val pick = IdentifyPoint(33.0, 35.0, 10.0)
private val identifyMetadata = MapMetadata("Survey", listOf(
    MapLayer("roads", "Roads", true, queryable = true),
    MapLayer("roads.detail", "Detailed roads", true, queryable = true),
    MapLayer("hidden", "Hidden", false, queryable = true),
    MapLayer("raster", "Raster", true),
    MapLayer("xyz", "Basemap", true, NativeTileSource("https://example.org/{z}/{x}/{y}",256), queryable = true)
), MapBounds.geographic(32.0, 34.0, 35.0, 36.0))
private val featuresJson = """{"type":"FeatureCollection","features":[{"type":"Feature","id":"roads.detail.12","geometry":null,"properties":{"name":"Οδός","missing":null,"html":"<b>plain text</b>","count":3}}]}"""

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IdentifyRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var repository: MapRepository
    private lateinit var platform: String
    @Before fun setup() {
        val cert = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val keys = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server = MockWebServer().apply { useHttps(keys.sslSocketFactory(),false); start() }
        platform = server.url("/").toString().removeSuffix("/")
        repository = MapRepository(OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(),trust.trustManager)
            .followRedirects(false).followSslRedirects(false).build())
    }
    @After fun cleanup() { server.shutdown() }

    @Test fun dlsUsesPlatformProxyAndFreshBearerToken() = runTest {
        server.enqueue(MockResponse().setBody("[]"))
        assertTrue(repository.dlsParcel(platform, "18446744073709551615") { "fresh-token" }.isEmpty())
        val request = server.takeRequest()
        assertEquals("/api/v1/dls/parcels/identify", request.requestUrl!!.encodedPath)
        assertEquals("18446744073709551615", request.requestUrl!!.queryParameter("subPropertyId"))
        assertEquals("Bearer fresh-token", request.getHeader("Authorization"))
        assertEquals("application/json", request.getHeader("Accept"))
        assertEquals("no-store", request.getHeader("Cache-Control"))
        assertTrue(runCatching { repository.dlsParcel(platform, "123") { null } }.exceptionOrNull() is DlsSignInRequired)
        assertEquals(1, server.requestCount)
    }

    @Test fun dlsReportsExpiredSessionsAccessDenialAndInvalidResponses() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        assertTrue(runCatching { repository.dlsParcel(platform, "123") { "token" } }.exceptionOrNull() is AuthFailure)
        server.enqueue(MockResponse().setResponseCode(403))
        assertEquals(MapError.ACCESS_DENIED, (runCatching { repository.dlsParcel(platform, "123") { "token" } }.exceptionOrNull() as MapFailure).reason)
        server.enqueue(MockResponse().setBody("<html>Unavailable</html>"))
        assertEquals(MapError.INVALID_RESPONSE, (runCatching { repository.dlsParcel(platform, "123") { "token" } }.exceptionOrNull() as MapFailure).reason)
    }

    @Test fun queriesOnlyVisibleQueryableProjectLayersWithScreenResolutionAndProtectedHeaders() = runTest {
        server.enqueue(MockResponse().setBody(featuresJson))
        val result = repository.identify(platform,"survey & plan",identifyMetadata,pick) { "token" }
        assertEquals("Detailed roads",result.single().layerTitle)
        assertEquals("—",result.single().attributes.toMap()["missing"])
        assertEquals("<b>plain text</b>",result.single().attributes.toMap()["html"])
        val request = server.takeRequest()
        assertEquals("Bearer token",request.getHeader("Authorization"))
        assertEquals("no-store",request.getHeader("Cache-Control"))
        val url = request.requestUrl!!
        assertEquals("GetFeatureInfo",url.queryParameter("REQUEST"))
        assertEquals("roads.detail,roads",url.queryParameter("QUERY_LAYERS"))
        assertEquals("survey & plan",url.queryParameter("MAP"))
        assertEquals("128",url.queryParameter("X"))
        assertEquals("application/json",url.queryParameter("INFO_FORMAT"))
        val b = url.queryParameter("BBOX")!!.split(',').map(String::toDouble)
        assertEquals(2560.0,b[2]-b[0],0.00001)
    }
    @Test fun anonymousRequestsEmptyResultsAndNonQueryableMaps() = runTest {
        server.enqueue(MockResponse().setBody("""{"type":"FeatureCollection","features":[]}"""))
        assertTrue(repository.identify(platform,"survey",identifyMetadata,pick) { null }.isEmpty())
        assertNull(server.takeRequest().getHeader("Authorization"))
        assertTrue(repository.identify(platform,"survey",identifyMetadata.copy(layers=emptyList()),pick) { error("No request expected") }.isEmpty())
        assertEquals(1,server.requestCount)
    }
    @Test fun rejectsUnauthorizedRedirectsAndInvalidSuccessBodies() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        val error = runCatching { repository.identify(platform,"survey",identifyMetadata,pick) { "token" } }.exceptionOrNull()
        assertEquals(AuthError.SESSION_EXPIRED,(error as AuthFailure).reason)
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location","https://elsewhere.example.org"))
        assertTrue(runCatching { repository.identify(platform,"survey",identifyMetadata,pick) { "token" } }.isFailure)
        server.enqueue(MockResponse().setBody("<ServiceException>Not queryable</ServiceException>"))
        assertTrue(runCatching { repository.identify(platform,"survey",identifyMetadata,pick) { null } }.isFailure)
        assertEquals(3,server.requestCount)
    }
    @Test fun parcelsComeFirstWhileOtherResultsKeepTheirOrder() {
        val layers = listOf("roads", "Parcels", "zones").map { MapLayer(it, it, true, queryable = true) }
        val ids = listOf("roads.1", "Parcels.2", "zones.3", "Parcels.4", "roads.5")
        val json = """{"type":"FeatureCollection","features":[${ids.joinToString(",") {
            """{"type":"Feature","id":"$it","properties":{}}"""
        }}]}"""
        assertEquals(listOf("Parcels.2", "Parcels.4", "roads.1", "zones.3", "roads.5"),
            IdentifyParser.parse(json, layers).map { it.id })
    }

    @Test fun queryabilityInheritsButExplicitNonQueryableLayersRemainExcluded() {
        val xml = """<WMS_Capabilities><Capability><Layer queryable="1"><Title>Map</Title><BoundingBox CRS="EPSG:3857" minx="0" miny="0" maxx="100" maxy="100"/>
        <Layer visible="1"><Name>yes</Name></Layer><Layer visible="1" queryable="0"><Name>no</Name></Layer>
        <Layer visible="0" queryable="1"><Name>hidden</Name></Layer></Layer></Capability></WMS_Capabilities>"""
        assertEquals(listOf("yes"),MapMetadataParser.parse(xml).identifyLayers.map { it.name })
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class IdentifyViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private class Service : MapService {
        val requests = mutableListOf<CompletableDeferred<List<IdentifiedFeature>>>()
        override suspend fun metadata(platform: String,project: String,token: MapTokenProvider)=identifyMetadata
        override suspend fun identify(platform: String,project: String,metadata: MapMetadata,point: IdentifyPoint,token: MapTokenProvider): List<IdentifiedFeature> {
            val gate = CompletableDeferred<List<IdentifiedFeature>>(); requests += gate; return gate.await()
        }
    }
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun cleanup() { Dispatchers.resetMain() }
    @Test fun newerTapWinsAndDismissOrLeavingCannotRestoreResults() = runTest(dispatcher) {
        val service=Service();val model=MapViewerViewModel(service)
        model.load("https://maps.example.org","survey",{null},{});runCurrent()
        model.identify(pick);runCurrent()
        model.identify(pick.copy(longitude=34.0));runCurrent()
        service.requests[0].complete(emptyList());runCurrent()
        assertTrue(model.state.value.identify!!.loading)
        service.requests[1].complete(emptyList());runCurrent()
        assertFalse(model.state.value.identify!!.loading)
        assertEquals(34.0,model.state.value.identify!!.point.longitude,0.0)
        model.identify(pick);runCurrent();model.dismissIdentify()
        service.requests[2].complete(emptyList());runCurrent();assertNull(model.state.value.identify)
        model.identify(pick);runCurrent();model.clear()
        service.requests[3].complete(emptyList());runCurrent();assertNull(model.state.value.identify)
    }
    @Test fun expiredIdentifyRejectsSessionAndClearsResults() = runTest(dispatcher) {
        val service=Service();val model=MapViewerViewModel(service);var rejected=false
        model.load("https://maps.example.org","survey",{"token"},{rejected=true});runCurrent()
        model.identify(pick);runCurrent()
        service.requests.single().completeExceptionally(AuthFailure(AuthError.SESSION_EXPIRED));runCurrent()
        assertTrue(rejected);assertNull(model.state.value.identify)
    }
}
