package org.qgisplatform.mobile.connection

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.time.Instant
import java.time.format.DateTimeParseException
import javax.net.ssl.SSLException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject

enum class ConnectionError {
    INVALID_URL, UNREACHABLE, TIMEOUT, TLS, UNHEALTHY, ACCESS_DENIED,
    REDIRECT, INVALID_RESPONSE, SERVER, SAVE_FAILED,
}

class ConnectionFailure(val reason: ConnectionError) : IOException()

fun interface PlatformChecker {
    suspend fun check(origin: PlatformOrigin)
}

class PlatformHealthClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build(),
) : PlatformChecker {
    override suspend fun check(origin: PlatformOrigin): Unit = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(origin.healthUrl)
            .header("Accept", "application/json").build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.failure(classify(e)))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    try {
                        response.use { validate(it) }
                    } catch (e: IOException) {
                        throw classify(e)
                    }
                }
                continuation.resumeWith(result)
            }
        })
    }

    private fun classify(e: IOException): ConnectionFailure = if (e is ConnectionFailure) e else {
        ConnectionFailure(when (e) {
            is SSLException -> ConnectionError.TLS
            is SocketTimeoutException, is java.io.InterruptedIOException -> ConnectionError.TIMEOUT
            is UnknownHostException -> ConnectionError.UNREACHABLE
            else -> ConnectionError.UNREACHABLE
        })
    }

    private fun validate(response: Response) {
        when (response.code) {
            200 -> Unit
            401, 403 -> throw ConnectionFailure(ConnectionError.ACCESS_DENIED)
            in 300..399 -> throw ConnectionFailure(ConnectionError.REDIRECT)
            503 -> throw ConnectionFailure(ConnectionError.UNHEALTHY)
            404 -> throw ConnectionFailure(ConnectionError.INVALID_RESPONSE)
            else -> throw ConnectionFailure(ConnectionError.SERVER)
        }
        val body = response.body ?: throw ConnectionFailure(ConnectionError.INVALID_RESPONSE)
        // Avoid buffering an unbounded page when a URL points at an unrelated service.
        if (body.source().request(65_537)) throw ConnectionFailure(ConnectionError.INVALID_RESPONSE)
        val health = try {
            JSONObject(body.string())
        } catch (_: JSONException) {
            throw ConnectionFailure(ConnectionError.INVALID_RESPONSE)
        }
        if (!health.has("status") || !health.has("database") || !health.has("checkedAt")) {
            throw ConnectionFailure(ConnectionError.INVALID_RESPONSE)
        }
        if (health.optString("status") != "ok" || health.optString("database") != "ok") {
            throw ConnectionFailure(ConnectionError.UNHEALTHY)
        }
        try {
            Instant.parse(health.optString("checkedAt"))
        } catch (_: DateTimeParseException) {
            throw ConnectionFailure(ConnectionError.INVALID_RESPONSE)
        }
    }
}
