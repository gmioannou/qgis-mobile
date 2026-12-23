package org.qgisplatform.mobile.auth

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.qgisplatform.mobile.connection.PlatformOrigin

const val MOBILE_CLIENT_ID = "qgis-platform-mobile"
const val LOGIN_REDIRECT = "org.qgisplatform.mobile:/oauth2redirect"
const val LOGOUT_REDIRECT = "org.qgisplatform.mobile:/logout"

data class AuthSettings(val platform: String, val issuer: String, val clientId: String) {
    companion object {
        fun defaults(platform: String) = AuthSettings(
            platform, "$platform/auth/realms/qgis-platform", MOBILE_CLIENT_ID,
        )

        fun parse(platform: String, issuer: String, clientId: String): AuthSettings {
            val origin = PlatformOrigin.parse(platform).value
            val url = issuer.trim().toHttpUrlOrNull() ?: throw AuthFailure(AuthError.SETTINGS)
            if (url.scheme != "https" || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.query != null || url.fragment != null || issuer.trim().any(Char::isWhitespace) ||
                !clientId.trim().matches(Regex("[A-Za-z0-9._:-]{1,128}"))) {
                throw AuthFailure(AuthError.SETTINGS)
            }
            return AuthSettings(origin, url.toString().removeSuffix("/"), clientId.trim())
        }
    }
}

enum class AuthError {
    SETTINGS, DISCOVERY, NETWORK, CANCELLED, RESPONSE, TOKEN, API_ACCESS,
    STORAGE, RESTORE, SESSION_EXPIRED, NO_BROWSER, LOGOUT_INCOMPLETE,
    CREDENTIALS, CREDENTIALS_REQUIRED, DIRECT_LOGIN_DISABLED,
}

class AuthFailure(val reason: AuthError) : Exception()
