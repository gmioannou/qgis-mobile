package org.qgisplatform.mobile.auth

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.openid.appauth.*
import net.openid.appauth.connectivity.DefaultConnectionBuilder
import org.qgisplatform.mobile.connection.PreferencesConnectionStore
import org.qgisplatform.mobile.connection.ConnectionStore
import org.qgisplatform.mobile.connection.PlatformChecker
import org.qgisplatform.mobile.connection.PlatformHealthClient
import org.qgisplatform.mobile.connection.PlatformOrigin
import org.qgisplatform.mobile.connection.ConnectionError
import org.qgisplatform.mobile.connection.ConnectionFailure

/** UI state deliberately contains no tokens, authorization codes, or PKCE verifiers. */
data class AuthUiState(
    val platform: String? = null,
    val issuer: String = "",
    val clientId: String = MOBILE_CLIENT_ID,
    val busy: Boolean = false,
    val signedIn: Boolean = false,
    val isGuest: Boolean = false,
    val hasSession: Boolean = false,
    val signedOut: Boolean = false,
    val error: AuthError? = null,
    val connectionError: ConnectionError? = null,
)

class AuthViewModel @JvmOverloads constructor(
    application: Application,
    private val store: AuthStore = SecureAuthStore(application),
    private val network: OidcNetwork = OidcNetwork(),
    private val service: AuthorizationService = createService(application),
    private val checker: PlatformChecker = PlatformHealthClient(),
    private val connections: ConnectionStore = PreferencesConnectionStore(application),
) : AndroidViewModel(application) {
    private val mutex = Mutex()
    private var initialized = false
    private var record: AuthRecord? = null
    private val mutableState = MutableStateFlow(AuthUiState())
    val state = mutableState.asStateFlow()

    init {
        selectPlatform(connections.load()?.value)
    }

    fun selectPlatform(platform: String?) {
        viewModelScope.launch {
            mutex.withLock {
                if (initialized && state.value.platform == platform) return@withLock
                mutableState.value = AuthUiState(platform = platform, busy = true,
                    issuer = platform?.let { AuthSettings.defaults(it).issuer }.orEmpty())
                try {
                    val restored = store.read()?.let(AuthRecord::restore)
                    record = if (restored?.settings?.platform == platform) restored else {
                        if (restored != null) store.clear()
                        platform?.let { AuthRecord(AuthSettings.defaults(it)) }
                    }
                    initialized = true
                    record?.let {
                        mutableState.value = state.value.copy(issuer = it.settings.issuer,
                            clientId = it.settings.clientId, hasSession = it.auth != null)
                        if (it.auth != null) validateSessionLocked()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    val reason = (e as? AuthFailure)?.reason ?: AuthError.RESTORE
                    if (reason == AuthError.RESTORE) {
                        runCatching { store.clear() }
                        record = platform?.let { AuthRecord(AuthSettings.defaults(it)) }
                        initialized = true
                    }
                    mutableState.value = state.value.copy(error = reason, signedIn = false)
                } finally {
                    mutableState.value = state.value.copy(busy = false)
                }
            }
        }
    }

    fun editIssuer(value: String) {
        if (!state.value.busy && !state.value.signedIn) mutableState.value = state.value.copy(issuer = value, error = null)
    }
    fun editClientId(value: String) {
        if (!state.value.busy && !state.value.signedIn) mutableState.value = state.value.copy(clientId = value, error = null)
    }

    fun signIn(launch: (Intent) -> Unit) = operate {
        val platform = state.value.platform ?: throw AuthFailure(AuthError.SETTINGS)
        val settings = AuthSettings.parse(platform, state.value.issuer, state.value.clientId)
        val configuration = network.discover(settings)
        val request = AuthorizationRequest.Builder(configuration, settings.clientId,
            ResponseTypeValues.CODE, Uri.parse(LOGIN_REDIRECT))
            .setScope("openid profile email")
            .setPrompt("login")
            .build()
        check(request.codeVerifier != null && request.codeVerifierChallengeMethod == "S256")
        // Force a real login after local logout even if a browser SSO cookie remains.
        val intent = service.getAuthorizationRequestIntent(request)
        store.clear()
        record = AuthRecord(settings, pendingRequest = request.jsonSerializeString(), startedAt = System.currentTimeMillis())
        persistLocked()
        mutableState.value = state.value.copy(signedIn = false, hasSession = false, signedOut = false,
            issuer = settings.issuer, clientId = settings.clientId)
        launch(intent)
    }

    fun completeSignIn(data: Intent?) = operate(allowQueue = true) {
        val current = record ?: throw AuthFailure(AuthError.RESPONSE)
        val pending = current.pendingRequest ?: throw AuthFailure(AuthError.RESPONSE)
        val request = AuthorizationRequest.jsonDeserialize(pending)
        // Consume once before any token exchange; replayed callbacks cannot reuse the verifier.
        record = AuthRecord(current.settings)
        persistLocked()
        val response = data?.let(AuthorizationResponse::fromIntent)
        val error = data?.let(AuthorizationException::fromIntent)
        if (response == null) {
            val cancelled = error == null || error.code == AuthorizationException.GeneralErrors.USER_CANCELED_AUTH_FLOW.code
            throw AuthFailure(if (cancelled) AuthError.CANCELLED else AuthError.RESPONSE)
        }
        if (!matchesPending(request, response, pending, current.startedAt)) throw AuthFailure(AuthError.RESPONSE)
        val auth = AuthState(response, null)
        val tokens = exchange(response.createTokenExchangeRequest())
        auth.update(tokens, null)
        if (!auth.isAuthorized || auth.refreshToken.isNullOrBlank()) throw AuthFailure(AuthError.TOKEN)
        record = AuthRecord(current.settings, auth)
        persistLocked()
        mutableState.value = state.value.copy(hasSession = true)
        validateSessionLocked()
    }

    fun checkSession() = operate { validateSessionLocked() }

    fun rejectSession(platform: String) = operate(allowQueue = true) {
        if (state.value.signedIn && record?.settings?.platform == platform) {
            clearSessionLocked()
            mutableState.value = state.value.copy(error = AuthError.SESSION_EXPIRED)
        }
    }

    fun browsePublic(address: String) = operate {
        val origin = try { PlatformOrigin.parse(address) }
            catch (_: IllegalArgumentException) { throw ConnectionFailure(ConnectionError.INVALID_URL) }
        checker.check(origin)
        // Guest requests never restore or reuse an earlier account's credentials.
        store.clear()
        val settings = AuthSettings.defaults(origin.value)
        record = AuthRecord(settings)
        connections.save(origin)
        initialized = true
        mutableState.value = AuthUiState(platform = origin.value, issuer = settings.issuer,
            clientId = settings.clientId, busy = true, isGuest = true)
    }

    fun connectWithPassword(address: String, username: String, password: String) = operate {
        val origin = try { PlatformOrigin.parse(address) }
            catch (_: IllegalArgumentException) { throw ConnectionFailure(ConnectionError.INVALID_URL) }
        if (username.isBlank() || password.isEmpty()) throw AuthFailure(AuthError.CREDENTIALS_REQUIRED)
        checker.check(origin)
        val settings = record?.settings?.takeIf { it.platform == origin.value } ?: AuthSettings.defaults(origin.value)
        val tokens = network.passwordSignIn(settings, username.trim(), password)
        val auth = AuthState(tokens.request.configuration).apply { update(tokens, null) }
        network.validateApiAccess(origin.value, tokens.accessToken!!)
        store.clear()
        record = AuthRecord(settings, auth)
        try {
            persistLocked()
            connections.save(origin)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            clearSessionLocked()
            throw AuthFailure(AuthError.STORAGE)
        }
        initialized = true
        mutableState.value = AuthUiState(platform = origin.value, issuer = settings.issuer,
            clientId = settings.clientId, busy = true, signedIn = true, hasSession = true)
    }

    fun disconnect() = disconnect(stayConnected = false)

    fun logoutToPublic() = disconnect(stayConnected = true)

    private fun disconnect(stayConnected: Boolean) = operate {
        if (state.value.isGuest) {
            mutableState.value = state.value.copy(isGuest = false)
            return@operate
        }
        val current = record
        val refresh = current?.auth?.refreshToken
        val config = current?.auth?.authorizationServiceConfiguration
        clearSessionLocked()
        mutableState.value = state.value.copy(signedOut = true, isGuest = stayConnected && state.value.platform != null)
        if (current != null && refresh != null && config != null) {
            try { network.endPasswordSession(current.settings, config, refresh) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { throw AuthFailure(AuthError.LOGOUT_INCOMPLETE) }
        }
    }

    /** Project and map clients must request a fresh token for their exact selected platform. */
    suspend fun freshAccessToken(platform: String): String = mutex.withLock {
        if (state.value.isGuest || record?.settings?.platform != platform) throw AuthFailure(AuthError.SESSION_EXPIRED)
        freshTokenLocked()
    }

    suspend fun userProfile(platform: String): UserProfile = mutex.withLock {
        if (!state.value.signedIn || record?.settings?.platform != platform) throw AuthFailure(AuthError.SESSION_EXPIRED)
        try {
            network.userProfile(record!!.settings, freshTokenLocked())
        } catch (e: AuthFailure) {
            if (e.reason == AuthError.SESSION_EXPIRED) {
                clearSessionLocked()
                mutableState.value = state.value.copy(error = AuthError.SESSION_EXPIRED)
            }
            throw e
        }
    }

    fun signOut(launch: (Intent) -> Unit) = operate {
        val current = record ?: throw AuthFailure(AuthError.SESSION_EXPIRED)
        val auth = current.auth
        val config = auth?.authorizationServiceConfiguration
        val idToken = auth?.idToken
        val request = if (config?.endSessionEndpoint != null && idToken != null) {
            EndSessionRequest.Builder(config)
                .setIdTokenHint(idToken).setPostLogoutRedirectUri(Uri.parse(LOGOUT_REDIRECT)).build()
        } else null
        clearSessionLocked()
        mutableState.value = state.value.copy(signedOut = true)
        if (request != null) launch(service.getEndSessionRequestIntent(request))
    }

    fun completeSignOut(data: Intent?) {
        if (data == null || EndSessionResponse.fromIntent(data) == null) {
            mutableState.value = state.value.copy(error = AuthError.LOGOUT_INCOMPLETE)
        }
    }

    fun forgetPlatform(onForgotten: () -> Unit) = operate {
        clearSessionLocked()
        // Keep the selected platform until connection storage confirms removal.
        // If that write fails, the user can still sign in again to the saved platform.
        mutableState.value = state.value.copy(signedOut = true)
        onForgotten()
    }

    private fun operate(allowQueue: Boolean = false, action: suspend () -> Unit) {
        if (state.value.busy && !allowQueue) return
        mutableState.value = state.value.copy(busy = true, error = null, connectionError = null)
        viewModelScope.launch {
            mutex.withLock {
                mutableState.value = state.value.copy(busy = true, error = null, connectionError = null)
                try {
                    action()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    val reason = when (e) {
                        is AuthFailure -> e.reason
                        is ActivityNotFoundException -> AuthError.NO_BROWSER
                        else -> AuthError.STORAGE
                    }
                    mutableState.value = if (e is ConnectionFailure) state.value.copy(error = null, connectionError = e.reason)
                        else state.value.copy(error = reason)
                } finally {
                    mutableState.value = state.value.copy(busy = false)
                }
            }
        }
    }

    private suspend fun validateSessionLocked() {
        val platform = record?.settings?.platform ?: throw AuthFailure(AuthError.SESSION_EXPIRED)
        val token = freshTokenLocked()
        try {
            network.validateApiAccess(platform, token)
        } catch (e: AuthFailure) {
            if (e.reason == AuthError.SESSION_EXPIRED) clearSessionLocked()
            throw e
        }
        mutableState.value = state.value.copy(signedIn = true, hasSession = true, signedOut = false)
    }

    private suspend fun freshTokenLocked(): String {
        val current = record ?: throw AuthFailure(AuthError.SESSION_EXPIRED)
        val auth = current.auth ?: throw AuthFailure(AuthError.SESSION_EXPIRED)
        try {
            val refreshed = auth.needsTokenRefresh
            if (refreshed) {
                val refreshToken = auth.refreshToken ?: throw AuthFailure(AuthError.SESSION_EXPIRED)
                val configuration = auth.authorizationServiceConfiguration ?: throw AuthFailure(AuthError.SESSION_EXPIRED)
                // Password-grant sessions have no AuthorizationResponse. Build refresh requests
                // from the stored configuration/client rather than AuthState's browser-flow helper.
                val request = TokenRequest.Builder(configuration, current.settings.clientId)
                    .setGrantType(GrantTypeValues.REFRESH_TOKEN).setRefreshToken(refreshToken).build()
                suspendCancellableCoroutine<Unit> { continuation ->
                    service.performTokenRequest(request) { response, error ->
                        auth.update(response, error)
                        if (response == null || error != null) {
                            val reason = if (error?.error == "invalid_grant" || !auth.isAuthorized)
                                AuthError.SESSION_EXPIRED else AuthError.NETWORK
                            continuation.resumeWith(Result.failure(AuthFailure(reason)))
                        } else continuation.resumeWith(Result.success(Unit))
                    }
                }
            }
            val token = auth.accessToken?.takeIf { it.isNotBlank() }
                ?: throw AuthFailure(AuthError.SESSION_EXPIRED)
            if (refreshed) persistLocked() // Includes rotated refresh tokens.
            return token
        } catch (e: AuthFailure) {
            if (e.reason == AuthError.SESSION_EXPIRED) clearSessionLocked()
            throw e
        }
    }

    private suspend fun exchange(request: TokenRequest): TokenResponse = suspendCancellableCoroutine { continuation ->
        service.performTokenRequest(request) { response, error ->
            if (response != null && error == null) continuation.resumeWith(Result.success(response))
            else continuation.resumeWith(Result.failure(AuthFailure(AuthError.TOKEN)))
        }
    }

    private suspend fun clearSessionLocked() {
        val settings = record?.settings
        // Clear in-memory references even when disk/key deletion reports an error.
        record = settings?.let { AuthRecord(it) }
        mutableState.value = state.value.copy(signedIn = false, hasSession = false, isGuest = false)
        try { store.clear(); persistLocked() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { throw AuthFailure(AuthError.STORAGE) }
    }

    private suspend fun persistLocked() {
        try { record?.let { store.write(it.serialize()) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { throw AuthFailure(AuthError.STORAGE) }
    }

    override fun onCleared() {
        service.dispose()
        super.onCleared()
    }

    companion object {
        private fun createService(application: Application) = AuthorizationService(application,
            AppAuthConfiguration.Builder().setConnectionBuilder { uri ->
                DefaultConnectionBuilder.INSTANCE.openConnection(uri).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 15_000
                }
            }.build())

        internal fun matchesPending(request: AuthorizationRequest, response: AuthorizationResponse,
            pendingJson: String, startedAt: Long, now: Long = System.currentTimeMillis()): Boolean {
            return now - startedAt in 0..900_000 &&
                response.request.jsonSerializeString() == pendingJson &&
                MessageDigest.isEqual(request.state.orEmpty().toByteArray(), response.state.orEmpty().toByteArray()) &&
                !request.state.isNullOrBlank() && !response.authorizationCode.isNullOrBlank()
        }
    }
}
