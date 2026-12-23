package org.qgisplatform.mobile.map

import android.os.Looper
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapTilesTest {
    @Test fun parsesDifferentSourcesAndFallsBackForUnsupportedOrCredentialedSources() {
        val xyz = MapTileSources.parse(JSONObject("""{"type":"xyz","url":"https://tiles.example.org/{z}/{x}/{y}.jpg","maxZoom":19}"""))!!
        assertEquals(256, xyz.tileSize)
        assertEquals(19, xyz.maxZoom)
        val arc = MapTileSources.parse(JSONObject("""{"type":"arcgis-mapserver","url":"https://example.org/MapServer"}"""))!!
        assertEquals(512, arc.tileSize)
        assertTrue(arc.template.contains("/MapServer/export?"))
        assertTrue(arc.template.contains("{bbox-epsg-3857}"))
        for (url in listOf("http://example.org/{z}/{x}/{y}", "https://u:p@example.org/{z}/{x}/{y}", "https://example.org/no-template")) {
            assertNull(MapTileSources.parse(JSONObject().put("type", "xyz").put("url", url)))
        }
        assertNull(MapTileSources.parse(JSONObject("""{"type":"wms","url":"https://example.org/ows"}""")))
        assertNull(MapTileSources.nativeFor(MapLayer("base", "Base", true, xyz), "https://tiles.example.org"))
    }

    @Test fun enrichesByShortNamePreservingLayerOrderAndProjectBasemapGroups() {
        val base = MapMetadata("Project", listOf(MapLayer("sat", "Satellite", true), MapLayer("road", "Road", false), MapLayer("overlay", "Overlay", true)), MapBounds.geographic(32.0,34.0,35.0,36.0))
        val enriched = MapMetadataParser.enrich(base, """{"layers":[
          {"id":"a","name":"Satellite","shortName":"sat","nativeSource":{"type":"xyz","url":"https://a.example.org/{z}/{x}/{y}"}},
          {"id":"b","name":"Road","shortName":"road","nativeSource":{"type":"xyz","url":"https://b.example.org/{z}/{x}/{y}"}}],
          "tree":{"type":"root","children":[{"id":"bases","type":"group","mutuallyExclusive":true,"children":[{"type":"layer","id":"a"},{"type":"layer","id":"b"}]}]}}""")
        assertEquals(listOf("sat","overlay"), enriched.visibleLayers)
        assertEquals("bases", enriched.layers[0].exclusiveGroup)
        assertEquals("bases", enriched.layers[1].exclusiveGroup)
        assertNotNull(enriched.layers[1].nativeSource)
        assertNull(enriched.layers[2].nativeSource)
        assertEquals(base.layers.map { it.name }, enriched.layers.map { it.name })
    }

    @Test fun tileAuthorizationIsScopedAndRevokedWhileExternalRequestsRemainAnonymous() = runTest {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val keys = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val server = MockWebServer().apply { useHttps(keys.sslSocketFactory(), false); start() }
        val platform = server.url("/").toString().removeSuffix("/")
        var tokens = 0
        var rejected = 0
        val session = MapTileTransport.open(platform, "survey", { tokens++; "private-token" }, { rejected++ }, {})
        val client = MapTileTransport.httpClient.newBuilder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
            .callTimeout(3, TimeUnit.SECONDS).build()
        try {
            val template = MapTileSources.platformTemplate(platform, "survey", "roads", session).replace("{bbox-epsg-3857}", "0,0,1,1")
            server.enqueue(MockResponse().setBody("tile"))
            client.newCall(Request.Builder().url(template).build()).execute().use { assertEquals("no-store", it.header("Cache-Control")) }
            val protected = server.takeRequest()
            assertEquals("Bearer private-token", protected.getHeader("Authorization"))
            assertNull(protected.requestUrl!!.queryParameter("_mobile_session"))
            server.enqueue(MockResponse().setBody("public tile"))
            client.newCall(Request.Builder().url(server.url("/public.png")).header("Authorization", "Bearer must-not-leak").build()).execute().close()
            assertNull(server.takeRequest().getHeader("Authorization"))
            assertEquals(1, tokens)
            repeat(2) {
                server.enqueue(MockResponse().setResponseCode(401))
                client.newCall(Request.Builder().url(template).build()).execute().close()
                server.takeRequest()
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, rejected)
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/redirected")))
            client.newCall(Request.Builder().url(template).build()).execute().use { assertEquals(302, it.code) }
            server.takeRequest()
            MapTileTransport.close(session)
            assertTrue(runCatching { client.newCall(Request.Builder().url(template).build()).execute().close() }.isFailure)
            assertEquals(5, server.requestCount)
        } finally { MapTileTransport.close(session); server.shutdown() }
    }
}
