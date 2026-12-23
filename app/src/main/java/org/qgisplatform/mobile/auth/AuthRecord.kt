package org.qgisplatform.mobile.auth

import net.openid.appauth.AuthState
import org.json.JSONObject

/** Contains secrets. Serialize only into AuthStore; never expose or log this record. */
class AuthRecord(
    val settings: AuthSettings,
    val auth: AuthState? = null,
    val pendingRequest: String? = null,
    val startedAt: Long = 0,
) {
    fun serialize(): String = JSONObject().apply {
        put("version", 1)
        put("platform", settings.platform)
        put("issuer", settings.issuer)
        put("clientId", settings.clientId)
        put("auth", auth?.jsonSerializeString())
        put("pending", pendingRequest)
        put("startedAt", startedAt)
    }.toString()

    companion object {
        fun restore(json: String): AuthRecord {
            val value = JSONObject(json)
            require(value.getInt("version") == 1)
            val settings = AuthSettings.parse(value.getString("platform"), value.getString("issuer"), value.getString("clientId"))
            return AuthRecord(settings,
                if (value.has("auth")) AuthState.jsonDeserialize(value.getString("auth")) else null,
                if (value.has("pending")) value.getString("pending") else null,
                value.optLong("startedAt"),
            )
        }
    }
}
