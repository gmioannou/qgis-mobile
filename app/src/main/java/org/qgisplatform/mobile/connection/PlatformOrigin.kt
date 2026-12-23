package org.qgisplatform.mobile.connection

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A deployment origin, never an arbitrary service URL or a URL containing credentials. */
@ConsistentCopyVisibility
data class PlatformOrigin private constructor(val url: HttpUrl) {
    val value: String get() = url.toString().removeSuffix("/")
    val healthUrl: HttpUrl get() = url.newBuilder().addPathSegment("health").build()

    companion object {
        fun parse(input: String): PlatformOrigin {
            val text = input.trim()
            require(text.isNotEmpty() && text.none(Char::isWhitespace))
            val candidate = if ("://" in text) text else "https://$text"
            val url = candidate.toHttpUrlOrNull() ?: throw IllegalArgumentException()
            require(url.scheme == "https")
            require(url.username.isEmpty() && url.password.isEmpty())
            require(url.encodedPath == "/" && url.query == null && url.fragment == null)
            return PlatformOrigin(url)
        }
    }
}
