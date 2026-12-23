package org.qgisplatform.mobile.auth

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.AuthorizationServiceDiscovery
import net.openid.appauth.TokenRequest
import net.openid.appauth.TokenResponse
import okhttp3.FormBody
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject

open class OidcNetwork(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build(),
) {
    open suspend fun discover(settings: AuthSettings): AuthorizationServiceConfiguration {
        val url = settings.issuer.toHttpUrl().newBuilder()
            .addPathSegments(".well-known/openid-configuration").build()
        val json = execute(Request.Builder().url(url).header("Accept", "application/json").build()) { response ->
            if (!response.isSuccessful) throw AuthFailure(AuthError.DISCOVERY)
            val body = response.body ?: throw AuthFailure(AuthError.DISCOVERY)
            if (body.source().request(262_145)) throw AuthFailure(AuthError.DISCOVERY)
            JSONObject(body.string())
        }
        if (json.optString("issuer") != settings.issuer) throw AuthFailure(AuthError.DISCOVERY)
        val methods = json.optJSONArray("code_challenge_methods_supported")
        if (methods == null || (0 until methods.length()).none { methods.optString(it) == "S256" }) {
            throw AuthFailure(AuthError.DISCOVERY)
        }
        // Keycloak endpoints must remain on the configured issuer's HTTPS origin.
        val issuerOrigin = settings.issuer.toHttpUrl()
        for (name in listOf("authorization_endpoint", "token_endpoint", "end_session_endpoint")) {
            val endpoint = runCatching { json.getString(name).toHttpUrl() }
                .getOrElse { throw AuthFailure(AuthError.DISCOVERY) }
            if (endpoint.scheme != "https" || endpoint.host != issuerOrigin.host || endpoint.port != issuerOrigin.port ||
                endpoint.username.isNotEmpty() || endpoint.password.isNotEmpty() || endpoint.fragment != null) {
                throw AuthFailure(AuthError.DISCOVERY)
            }
        }
        return AuthorizationServiceConfiguration(AuthorizationServiceDiscovery(json))
    }

    open suspend fun userProfile(settings: AuthSettings, accessToken: String): UserProfile {
        val request = Request.Builder().url("${settings.issuer}/protocol/openid-connect/userinfo")
            .header("Authorization", "Bearer $accessToken").header("Accept", "application/json").build()
        val json = execute(request) { response ->
            if (response.code == 401) throw AuthFailure(AuthError.SESSION_EXPIRED)
            if (!response.isSuccessful) throw AuthFailure(AuthError.NETWORK)
            val body = response.body ?: throw AuthFailure(AuthError.NETWORK)
            if (body.source().request(262_145)) throw AuthFailure(AuthError.NETWORK)
            JSONObject(body.string())
        }
        fun field(name: String) = if (json.isNull(name)) "" else json.optString(name).trim().take(320)
        if (field("sub").isBlank()) throw AuthFailure(AuthError.NETWORK)
        val email = field("email")
        val picture = field("picture").ifBlank {
            if (email.isBlank()) "" else {
                val hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(email.lowercase(java.util.Locale.ROOT).toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
                "https://gravatar.com/avatar/$hash?s=128&d=404"
            }
        }
        val url = runCatching { picture.toHttpUrl() }.getOrNull()?.takeIf {
            it.scheme == "https" && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
        }
        val image = if (url == null) null else try {
            // Pictures may be hosted elsewhere. Never send the session token with image requests.
            execute(Request.Builder().url(url).build()) { response ->
                val body = response.body
                if (!response.isSuccessful || body == null || body.source().request(1_048_577)) null else body.bytes()
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        return UserProfile(field("name").ifBlank {
            listOf(field("given_name"), field("family_name")).filter { it.isNotBlank() }.joinToString(" ")
        }, field("preferred_username"), email, image)
    }

    open suspend fun validateApiAccess(platform: String, accessToken: String) {
        val request = Request.Builder().url("$platform/api/v1/projects")
            .header("Authorization", "Bearer $accessToken").header("Accept", "application/json").build()
        execute(request) {
            when (it.code) {
                200 -> Unit
                401 -> throw AuthFailure(AuthError.SESSION_EXPIRED)
                403 -> throw AuthFailure(AuthError.API_ACCESS)
                else -> throw AuthFailure(AuthError.NETWORK)
            }
        }
    }

    open suspend fun passwordSignIn(settings: AuthSettings, username: String, password: String): TokenResponse {
        val configuration = discover(settings)
        val request = Request.Builder().url(configuration.tokenEndpoint.toString())
            .post(FormBody.Builder().add("grant_type", "password").add("client_id", settings.clientId)
                .add("scope", "openid profile email").add("username", username).add("password", password).build())
            .header("Accept", "application/json").build()
        val json = execute(request) { response ->
            val body = response.body ?: throw AuthFailure(AuthError.TOKEN)
            if (body.source().request(262_145)) throw AuthFailure(AuthError.TOKEN)
            val json = JSONObject(body.string())
            if (response.code != 200) {
                throw AuthFailure(when (json.optString("error")) {
                    "invalid_grant" -> AuthError.CREDENTIALS
                    "unauthorized_client", "invalid_client" -> AuthError.DIRECT_LOGIN_DISABLED
                    else -> AuthError.TOKEN
                })
            }
            json
        }
        // AuthState serializes TokenResponse.request. Never put credentials into that request.
        // Only the transient HTTPS form above contains the username and password.
        val safeRequest = TokenRequest.Builder(configuration, settings.clientId)
            .setGrantType("password").setScope("openid profile email").build()
        val tokens = TokenResponse.Builder(safeRequest).fromResponseJson(json).build()
        if (tokens.accessToken.isNullOrBlank() || tokens.refreshToken.isNullOrBlank() ||
            !tokens.tokenType.equals("Bearer", ignoreCase = true) ||
            (tokens.accessTokenExpirationTime ?: 0) <= System.currentTimeMillis()) {
            throw AuthFailure(AuthError.TOKEN)
        }
        return tokens
    }

    open suspend fun endPasswordSession(settings: AuthSettings, configuration: AuthorizationServiceConfiguration,
        refreshToken: String) {
        val endpoint = configuration.endSessionEndpoint ?: return
        val request = Request.Builder().url(endpoint.toString())
            .post(FormBody.Builder().add("client_id", settings.clientId).add("refresh_token", refreshToken).build())
            .build()
        execute(request) { if (it.code !in listOf(200, 204)) throw AuthFailure(AuthError.LOGOUT_INCOMPLETE) }
    }

    private suspend fun <T> execute(request: Request, parse: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: java.io.IOException) {
                    continuation.resumeWith(Result.failure(AuthFailure(AuthError.NETWORK)))
                }
                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching {
                        response.use {
                            try { parse(it) } catch (e: AuthFailure) { throw e }
                            catch (_: Exception) { throw AuthFailure(AuthError.DISCOVERY) }
                        }
                    })
                }
            })
        }
}

data class UserProfile(val name: String, val username: String, val email: String, val picture: ByteArray? = null)
