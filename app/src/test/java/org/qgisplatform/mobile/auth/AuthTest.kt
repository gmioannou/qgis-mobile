package org.qgisplatform.mobile.auth

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import javax.crypto.KeyGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import net.openid.appauth.*
import org.qgisplatform.mobile.connection.PlatformChecker
import org.qgisplatform.mobile.connection.PlatformOrigin
import org.qgisplatform.mobile.connection.ConnectionStore
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

class SessionCipherTest {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    @Test fun encryptsWithFreshIvAndRejectsTamperingOrWrongKey() {
        val cipher = SessionCipher { key }
        val bytes = "access-token and refresh-token".toByteArray()
        val first = cipher.seal(bytes)
        val second = cipher.seal(bytes)
        assertFalse(first.contentEquals(second))
        assertArrayEquals(bytes, cipher.open(first))
        assertFalse(first.toString(Charsets.UTF_8).contains("refresh-token"))
        first[first.lastIndex] = (first.last().toInt() xor 1).toByte()
        assertTrue(runCatching { cipher.open(first) }.isFailure)
        val wrongKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        assertTrue(runCatching { SessionCipher { wrongKey }.open(second) }.isFailure)
        assertTrue(runCatching { cipher.open(byteArrayOf(1, 2)) }.isFailure)
    }
}

class AuthSettingsTest {
    @Test fun validatesAndCanonicalizesIssuer() {
        val settings = AuthSettings.parse("maps.example.org", " https://id.example.org/realms/team/ ", " mobile ")
        assertEquals("https://maps.example.org", settings.platform)
        assertEquals("https://id.example.org/realms/team", settings.issuer)
        assertEquals("mobile", settings.clientId)
        for (issuer in listOf("http://id.example.org", "https://user:pass@id.example.org", "https://id.example.org?q=1", "https://id.example.org/#x")) {
            assertTrue(runCatching { AuthSettings.parse(settings.platform, issuer, "mobile") }.isFailure)
        }
        assertTrue(runCatching { AuthSettings.parse(settings.platform, settings.issuer, "client secret") }.isFailure)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuthViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val platform = "https://maps.example.org"
    private lateinit var application: Application
    private lateinit var store: MemoryStore
    private lateinit var network: FakeNetwork
    private lateinit var service: FakeService

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        application = RuntimeEnvironment.getApplication()
        application.getSharedPreferences("platform_connection", Context.MODE_PRIVATE)
            .edit().putString("origin", platform).commit()
        store = MemoryStore()
        network = FakeNetwork()
        service = FakeService(application)
    }
    @After fun cleanup() { service.dispose(); Dispatchers.resetMain() }

    private class MemoryStore : AuthStore {
        var value: String? = null
        override suspend fun read() = value
        override suspend fun write(value: String) { this.value = value }
        override suspend fun clear() { value = null }
    }
    private class FakeNetwork : OidcNetwork() {
        var rejectApi = false
        var rejectPassword = false
        override suspend fun passwordSignIn(settings: AuthSettings, username: String, password: String): TokenResponse {
            if (rejectPassword) throw AuthFailure(AuthError.CREDENTIALS)
            val request = TokenRequest.Builder(configuration(), settings.clientId).setGrantType("password").build()
            return TokenResponse.Builder(request).setTokenType("Bearer").setAccessToken("native-access")
                .setRefreshToken("native-refresh").setAccessTokenExpiresIn(3600L).build()
        }
        override suspend fun endPasswordSession(settings: AuthSettings, configuration: AuthorizationServiceConfiguration,
            refreshToken: String) = Unit
        override suspend fun discover(settings: AuthSettings) = configuration()
        override suspend fun validateApiAccess(platform: String, accessToken: String) {
            if (rejectApi) throw AuthFailure(AuthError.SESSION_EXPIRED)
        }
    }
    private class FakeService(app: Application) : AuthorizationService(app) {
        var request: AuthorizationRequest? = null
        var tokenCalls = 0
        var invalidGrant = false
        override fun getAuthorizationRequestIntent(request: AuthorizationRequest): Intent {
            this.request = request
            return Intent("test.login")
        }
        override fun performTokenRequest(request: TokenRequest, callback: TokenResponseCallback) = respond(request, callback)
        override fun performTokenRequest(request: TokenRequest, auth: ClientAuthentication, callback: TokenResponseCallback) = respond(request, callback)
        private fun respond(request: TokenRequest, callback: TokenResponseCallback) {
            tokenCalls++
            if (invalidGrant) callback.onTokenRequestCompleted(null, AuthorizationException.TokenRequestErrors.INVALID_GRANT)
            else callback.onTokenRequestCompleted(TokenResponse.Builder(request).setTokenType("Bearer")
                .setAccessToken("access-$tokenCalls").setRefreshToken("refresh-$tokenCalls")
                .setAccessTokenExpiresIn(3600L).build(), null)
        }
    }

    @Test fun loginUsesS256AndConsumesPendingStateBeforeExchange() = runTest(dispatcher) {
        val model = AuthViewModel(application, store, network, service)
        runCurrent()
        model.signIn {}
        runCurrent()
        val request = service.request!!
        assertEquals("S256", request.codeVerifierChallengeMethod)
        assertEquals(LOGIN_REDIRECT, request.redirectUri.toString())
        assertTrue(request.codeVerifier!!.length >= 43)
        assertNotNull(AuthRecord.restore(store.value!!).pendingRequest)
        val response = AuthorizationResponse.Builder(request).setState(request.state).setAuthorizationCode("test-code").build()
        model.completeSignIn(response.toIntent())
        runCurrent()
        assertTrue(model.state.value.signedIn)
        assertEquals(1, service.tokenCalls)
        assertNull(AuthRecord.restore(store.value!!).pendingRequest)
        assertEquals("refresh-1", AuthRecord.restore(store.value!!).auth?.refreshToken)
        model.completeSignIn(response.toIntent())
        runCurrent()
        assertEquals(1, service.tokenCalls) // Replay must not exchange a second time.
    }

    @Test fun forgedAndExpiredCallbacksNeverExchangeTokens() = runTest(dispatcher) {
        val model = AuthViewModel(application, store, network, service)
        runCurrent()
        model.signIn {}; runCurrent()
        val request = service.request!!
        val forged = AuthorizationResponse.Builder(request).setState("wrong-state").setAuthorizationCode("code").build()
        model.completeSignIn(forged.toIntent()); runCurrent()
        assertEquals(0, service.tokenCalls)
        assertEquals(AuthError.RESPONSE, model.state.value.error)
        val response = AuthorizationResponse.Builder(request).setState(request.state).setAuthorizationCode("code").build()
        assertFalse(AuthViewModel.matchesPending(request, response, request.jsonSerializeString(), 1, 900_002))
    }

    @Test fun restoresAndRefreshesExpiredSessionAndPersistsRotation() = runTest(dispatcher) {
        seedExpiredSession()
        val model = AuthViewModel(application, store, network, service)
        runCurrent()
        assertTrue(model.state.value.signedIn)
        assertEquals(1, service.tokenCalls)
        assertEquals("refresh-1", AuthRecord.restore(store.value!!).auth?.refreshToken)
        assertEquals("access-1", model.freshAccessToken(platform))
        assertEquals(1, service.tokenCalls) // Still fresh; no duplicate refresh.
        assertTrue(runCatching { model.freshAccessToken("https://other.example.org") }.isFailure)
        model.signOut {}; runCurrent()
        assertFalse(model.state.value.hasSession)
        assertTrue(model.state.value.signedOut)
        assertNull(AuthRecord.restore(store.value!!).auth)
    }

    @Test fun invalidGrantAndRejectedAudienceClearSession() = runTest(dispatcher) {
        seedExpiredSession()
        service.invalidGrant = true
        val model = AuthViewModel(application, store, network, service)
        runCurrent()
        assertEquals(AuthError.SESSION_EXPIRED, model.state.value.error)
        assertFalse(model.state.value.hasSession)
        assertNull(AuthRecord.restore(store.value!!).auth)
        service.invalidGrant = false
        network.rejectApi = true
        model.signIn {}; runCurrent()
        val request = service.request!!
        model.completeSignIn(AuthorizationResponse.Builder(request).setState(request.state)
            .setAuthorizationCode("code").build().toIntent())
        runCurrent()
        assertFalse(model.state.value.signedIn)
        assertNull(AuthRecord.restore(store.value!!).auth)
    }

    @Test fun switchingPlatformDiscardsSecretsAndCancelledLoginIsRetryable() = runTest(dispatcher) {
        val model = AuthViewModel(application, store, network, service)
        runCurrent()
        model.signIn {}; runCurrent()
        model.completeSignIn(null); runCurrent()
        assertEquals(AuthError.CANCELLED, model.state.value.error)
        assertNull(AuthRecord.restore(store.value!!).pendingRequest)
        model.signIn {}; runCurrent()
        model.selectPlatform("https://other.example.org"); runCurrent()
        assertNull(store.value)
        assertFalse(model.state.value.hasSession)
        assertEquals("https://other.example.org", model.state.value.platform)
    }

    @Test fun nativeConnectSavesOnlyVerifiedSessionAndNeverPassword() = runTest(dispatcher) {
        var saved: PlatformOrigin? = null
        val connections = object : ConnectionStore {
            override fun load() = saved
            override suspend fun save(origin: PlatformOrigin) { saved = origin }
            override suspend fun clear() { saved = null }
        }
        val model = AuthViewModel(application, store, network, service, PlatformChecker {}, connections)
        runCurrent()
        network.rejectPassword = true
        model.connectWithPassword(platform, "user", "typed-secret"); runCurrent()
        assertEquals(AuthError.CREDENTIALS, model.state.value.error)
        assertNull(saved)
        assertNull(store.value)
        network.rejectPassword = false
        model.connectWithPassword(platform, "user", "typed-secret"); runCurrent()
        assertTrue(model.state.value.signedIn)
        assertEquals(platform, saved!!.value)
        assertFalse(store.value!!.contains("typed-secret"))
        model.disconnect(); runCurrent()
        assertFalse(model.state.value.signedIn)
        assertNull(AuthRecord.restore(store.value!!).auth)
    }

    @Test fun logoutKeepsPlatformAndSwitchesToPublicProjects() = runTest(dispatcher) {
        val connections = object : ConnectionStore {
            override fun load() = PlatformOrigin.parse(platform)
            override suspend fun save(origin: PlatformOrigin) {}
            override suspend fun clear() {}
        }
        val model = AuthViewModel(application, store, network, service, PlatformChecker {}, connections)
        runCurrent()
        model.connectWithPassword(platform, "user", "secret"); runCurrent()
        assertTrue(model.state.value.signedIn)
        model.logoutToPublic(); runCurrent()
        assertFalse(model.state.value.signedIn)
        assertFalse(model.state.value.hasSession)
        assertTrue(model.state.value.isGuest)
        assertEquals(platform, model.state.value.platform)
        assertNull(AuthRecord.restore(store.value!!).auth)
        model.disconnect(); runCurrent()
        assertFalse(model.state.value.isGuest)
    }

    @Test fun expiredNativeSessionWithoutBrowserResponseCanRefreshAfterRestart() = runTest(dispatcher) {
        val settings = AuthSettings.defaults(platform)
        val request = TokenRequest.Builder(configuration(), settings.clientId).setGrantType("password").build()
        val auth = AuthState(configuration()).apply {
            update(TokenResponse.Builder(request).setTokenType("Bearer").setAccessToken("expired-native")
                .setRefreshToken("native-refresh").setAccessTokenExpirationTime(0L).build(), null)
        }
        store.value = AuthRecord(settings, auth).serialize()
        val model = AuthViewModel(application, store, network, service)
        runCurrent()
        assertTrue(model.state.value.signedIn)
        assertEquals(1, service.tokenCalls)
        assertEquals("refresh-1", AuthRecord.restore(store.value!!).auth!!.refreshToken)
        assertEquals("access-1", model.freshAccessToken(platform))
    }

    private fun seedExpiredSession() {
        val settings = AuthSettings.defaults(platform)
        val request = AuthorizationRequest.Builder(configuration(), settings.clientId,
            ResponseTypeValues.CODE, Uri.parse(LOGIN_REDIRECT)).setScope("openid").build()
        val response = AuthorizationResponse.Builder(request).setState(request.state).setAuthorizationCode("old-code").build()
        val auth = AuthState(response, null)
        auth.update(TokenResponse.Builder(response.createTokenExchangeRequest()).setTokenType("Bearer")
            .setAccessToken("expired").setRefreshToken("old-refresh").setAccessTokenExpirationTime(0L).build(), null)
        store.value = AuthRecord(settings, auth).serialize()
    }

    companion object {
        private fun configuration() = AuthorizationServiceConfiguration(
            Uri.parse("https://maps.example.org/auth"), Uri.parse("https://maps.example.org/token"))
    }
}
