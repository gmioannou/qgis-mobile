package org.qgisplatform.mobile.connection

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class PlatformOriginTest {
    @Test fun normalizesHostnameAndPort() {
        assertEquals("https://maps.example.org", PlatformOrigin.parse(" MAPS.example.org/ ").value)
        assertEquals("https://maps.example.org:8443", PlatformOrigin.parse("https://maps.example.org:8443/").value)
        assertEquals("https://maps.example.org/health", PlatformOrigin.parse("maps.example.org").healthUrl.toString())
    }

    @Test fun rejectsUnsafeOrServiceUrls() {
        listOf("", "http://maps.example.org", "https://user:secret@maps.example.org", "https://maps.example.org/ows",
            "https://maps.example.org?MAP=foo", "https://maps.example.org/#x", "not an address", "ftp://maps.example.org")
            .forEach { input ->
                assertTrue("Should reject $input", runCatching { PlatformOrigin.parse(input) }.isFailure)
            }
    }
}

class PlatformHealthClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var origin: PlatformOrigin
    private val healthy = """{"status":"ok","database":"ok","checkedAt":"2026-12-11T08:00:00Z"}"""

    @Before fun setup() {
        val cert = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverCerts = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientCerts = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server = MockWebServer().apply { useHttps(serverCerts.sslSocketFactory(), false); start() }
        client = OkHttpClient.Builder().sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
            .followRedirects(false).followSslRedirects(false).callTimeout(3, TimeUnit.SECONDS).build()
        origin = PlatformOrigin.parse(server.url("/").toString())
    }
    @After fun cleanup() { server.shutdown() }

    @Test fun validatesHealthAndRequestsOnlyPublicEndpoint() = runTest {
        server.enqueue(MockResponse().setBody(healthy))
        PlatformHealthClient(client).check(origin)
        val request = server.takeRequest()
        assertEquals("/health", request.path)
        assertEquals("application/json", request.getHeader("Accept"))
        assertNull(request.getHeader("Authorization"))
    }

    @Test fun rejectsUnhealthyAndUnrelatedResponses() = runTest {
        val cases = listOf(
            MockResponse().setResponseCode(503) to ConnectionError.UNHEALTHY,
            MockResponse().setResponseCode(403) to ConnectionError.ACCESS_DENIED,
            MockResponse().setResponseCode(500) to ConnectionError.SERVER,
            MockResponse().setBody("<html>Login</html>") to ConnectionError.INVALID_RESPONSE,
            MockResponse().setBody("{}") to ConnectionError.INVALID_RESPONSE,
            MockResponse().setBody(healthy.replace("\"database\":\"ok\"", "\"database\":\"unavailable\"")) to ConnectionError.UNHEALTHY,
            MockResponse().setBody(healthy.replace("2026-12-11T08:00:00Z", "invalid")) to ConnectionError.INVALID_RESPONSE,
            MockResponse().setBody("x".repeat(65_537)) to ConnectionError.INVALID_RESPONSE,
        )
        for ((response, error) in cases) {
            server.enqueue(response)
            assertEquals(error, failure { PlatformHealthClient(client).check(origin) })
        }
    }

    @Test fun refusesRedirectsWithoutFollowingThem() = runTest {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/login")))
        assertEquals(ConnectionError.REDIRECT, failure { PlatformHealthClient(client).check(origin) })
        assertEquals(1, server.requestCount)
    }

    @Test fun rejectsUntrustedCertificate() = runTest {
        assertEquals(ConnectionError.TLS, failure { PlatformHealthClient().check(origin) })
    }

    @Test fun mapsBodyTimeout() = runTest {
        server.enqueue(MockResponse().setBody(healthy).setBodyDelay(2, TimeUnit.SECONDS))
        val shortClient = client.newBuilder().readTimeout(100, TimeUnit.MILLISECONDS).build()
        assertEquals(ConnectionError.TIMEOUT, failure { PlatformHealthClient(shortClient).check(origin) })
    }

    private suspend fun failure(block: suspend () -> Unit): ConnectionError {
        try { block(); fail("Expected a connection failure") } catch (e: ConnectionFailure) { return e.reason }
        error("unreachable")
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun cleanup() { Dispatchers.resetMain() }

    private class Store(var origin: PlatformOrigin? = null) : ConnectionStore {
        var failSave = false
        override fun load() = origin
        override suspend fun save(origin: PlatformOrigin) {
            if (failSave) throw ConnectionFailure(ConnectionError.SAVE_FAILED)
            this.origin = origin
        }
        override suspend fun clear() { origin = null }
    }

    @Test fun savesOnlyAfterHealthSuccessAndRestoresWithoutClaimingLiveConnection() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val store = Store()
        val model = ConnectionViewModel(PlatformChecker { gate.await() }, store)
        model.edit("maps.example.org")
        model.connect()
        runCurrent()
        assertTrue(model.state.value.busy)
        assertNull(store.origin)
        model.edit("other.example.org") // Cannot replace an in-flight check.
        gate.complete(Unit)
        runCurrent()
        assertEquals("https://maps.example.org", store.origin?.value)
        assertEquals(store.origin?.value, model.state.value.verifiedOrigin)
        val restored = ConnectionViewModel(PlatformChecker {}, store)
        assertEquals(store.origin?.value, restored.state.value.input)
        assertNull(restored.state.value.verifiedOrigin)
        model.edit("other.example.org")
        assertNull(model.state.value.verifiedOrigin)
        model.forget()
        runCurrent()
        assertNull(store.origin)
        assertEquals(ConnectionState(), model.state.value)
    }

    @Test fun failurePreservesPreviousSavedPlatform() = runTest(dispatcher) {
        val old = PlatformOrigin.parse("old.example.org")
        val store = Store(old)
        val model = ConnectionViewModel(PlatformChecker { throw ConnectionFailure(ConnectionError.UNHEALTHY) }, store)
        model.edit("new.example.org")
        model.connect()
        runCurrent()
        assertEquals(old, store.origin)
        assertEquals(ConnectionError.UNHEALTHY, model.state.value.error)
        assertNull(model.state.value.verifiedOrigin)
    }

    @Test fun saveFailureIsNotPresentedAsSuccess() = runTest(dispatcher) {
        val store = Store().apply { failSave = true }
        val model = ConnectionViewModel(PlatformChecker {}, store)
        model.edit("maps.example.org")
        model.connect()
        runCurrent()
        assertEquals(ConnectionError.SAVE_FAILED, model.state.value.error)
        assertNull(model.state.value.verifiedOrigin)
        assertFalse(model.state.value.busy)
    }
}
