package org.qgisplatform.mobile.auth

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OidcNetworkTest {
    private lateinit var server: MockWebServer
    private lateinit var network: OidcNetwork
    private lateinit var settings: AuthSettings
    private lateinit var base: String
    @Before fun setup() {
        val cert = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverCerts = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server = MockWebServer().apply { useHttps(serverCerts.sslSocketFactory(), false); start() }
        base = server.url("/").toString().removeSuffix("/")
        settings = AuthSettings.parse(base, "$base/realms/mobile", MOBILE_CLIENT_ID)
        network = OidcNetwork(OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
            .followRedirects(false).followSslRedirects(false).callTimeout(3, TimeUnit.SECONDS).build())
    }
    @After fun cleanup() { server.shutdown() }

    @Test fun loadsProfileAndFetchesPictureWithoutForwardingToken() = runTest {
        server.enqueue(MockResponse().setBody(JSONObject().put("sub", "user-1")
            .put("name", "Alex Smith").put("preferred_username", "alex")
            .put("email", "alex@example.com").put("picture", "$base/photo").toString()))
        server.enqueue(MockResponse().setBody("image-data"))
        val profile = network.userProfile(settings, "profile-token")
        assertEquals("Alex Smith", profile.name)
        assertEquals("alex", profile.username)
        assertEquals("alex@example.com", profile.email)
        assertArrayEquals("image-data".toByteArray(), profile.picture)
        val request = server.takeRequest()
        assertEquals("/realms/mobile/protocol/openid-connect/userinfo", request.path)
        assertEquals("Bearer profile-token", request.getHeader("Authorization"))
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test fun profileHandlesMissingPictureAndRejectsExpiredSession() = runTest {
        server.enqueue(MockResponse().setBody("{\"sub\":\"user-1\",\"preferred_username\":\"alex\"}"))
        val profile = network.userProfile(settings, "profile-token")
        assertEquals("alex", profile.username)
        assertNull(profile.picture)
        assertEquals(1, server.requestCount)
        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(AuthError.SESSION_EXPIRED, failure { network.userProfile(settings, "expired") })
    }

    private fun document() = JSONObject().apply {
        put("issuer", settings.issuer)
        put("authorization_endpoint", "$base/auth")
        put("token_endpoint", "$base/token")
        put("end_session_endpoint", "$base/logout")
        put("jwks_uri", "$base/keys")
        put("response_types_supported", JSONArray(listOf("code")))
        put("subject_types_supported", JSONArray(listOf("public")))
        put("id_token_signing_alg_values_supported", JSONArray(listOf("RS256")))
        put("code_challenge_methods_supported", JSONArray(listOf("S256")))
    }

    @Test fun preservesDiscoveryIssuerAndRequiresS256AndTrustedEndpoints() = runTest {
        server.enqueue(MockResponse().setBody(document().toString()))
        val config = network.discover(settings)
        assertEquals(settings.issuer, config.discoveryDoc!!.issuer.toString())
        assertEquals("/realms/mobile/.well-known/openid-configuration", server.takeRequest().path)
        for (invalid in listOf(
            document().put("issuer", "https://different.example.org"),
            document().put("token_endpoint", "https://different.example.org/token"),
            document().put("authorization_endpoint", "http://localhost/auth"),
            document().put("code_challenge_methods_supported", JSONArray(listOf("plain"))),
        )) {
            server.enqueue(MockResponse().setBody(invalid.toString()))
            assertEquals(AuthError.DISCOVERY, failure { network.discover(settings) })
        }
    }

    @Test fun rejectsDiscoveryRedirectAndMalformedOrOversizedDocuments() = runTest {
        for (response in listOf(
            MockResponse().setResponseCode(302).setHeader("Location", "$base/login"),
            MockResponse().setBody("<html>login</html>"),
            MockResponse().setBody("x".repeat(262_145)),
        )) {
            server.enqueue(response)
            assertEquals(AuthError.DISCOVERY, failure { network.discover(settings) })
        }
        assertEquals(3, server.requestCount)
    }

    @Test fun checksAudienceAtApiAndDoesNotForwardTokensOnRedirects() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        network.validateApiAccess(base, "test-token")
        val request = server.takeRequest()
        assertEquals("/api/v1/projects", request.path)
        assertEquals("Bearer test-token", request.getHeader("Authorization"))
        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(AuthError.SESSION_EXPIRED, failure { network.validateApiAccess(base, "test-token") })
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://elsewhere.example.org"))
        assertEquals(AuthError.NETWORK, failure { network.validateApiAccess(base, "test-token") })
        assertEquals(3, server.requestCount)
    }

    @Test fun directLoginSendsCredentialsOnlyInFormAndNeverSerializesThem() = runTest {
        server.enqueue(MockResponse().setBody(document().toString()))
        server.enqueue(MockResponse().setBody("""{"access_token":"access","refresh_token":"refresh","token_type":"Bearer","expires_in":3600}"""))
        val tokens = network.passwordSignIn(settings, "field-user", "private-password &+")
        server.takeRequest()
        val request = server.takeRequest()
        assertEquals("/token", request.path)
        val form = request.body.readUtf8()
        assertTrue(form.contains("grant_type=password"))
        assertTrue(form.contains("username=field-user"))
        assertTrue(form.contains("password=private-password%20%26%2B"))
        val auth = net.openid.appauth.AuthState(tokens.request.configuration).apply { update(tokens, null) }
        val saved = AuthRecord(settings, auth).serialize()
        assertFalse(saved.contains("private-password"))
        assertFalse(saved.contains("field-user"))
        assertEquals("refresh", AuthRecord.restore(saved).auth!!.refreshToken)
        server.enqueue(MockResponse().setResponseCode(204))
        network.endPasswordSession(settings, tokens.request.configuration, "refresh")
        assertEquals("/logout", server.takeRequest().path)
    }

    @Test fun directLoginDistinguishesBadCredentialsFromDisabledClient() = runTest {
        for ((code, error) in listOf("invalid_grant" to AuthError.CREDENTIALS,
            "unauthorized_client" to AuthError.DIRECT_LOGIN_DISABLED)) {
            server.enqueue(MockResponse().setBody(document().toString()))
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"$code"}"""))
            assertEquals(error, failure { network.passwordSignIn(settings, "user", "secret") })
        }
    }

    private suspend fun failure(block: suspend () -> Any): AuthError {
        try { block(); fail("Expected failure") } catch (e: AuthFailure) { return e.reason }
        error("unreachable")
    }
}
