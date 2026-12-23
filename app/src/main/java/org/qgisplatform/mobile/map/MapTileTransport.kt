package org.qgisplatform.mobile.map

import android.os.Handler
import android.os.Looper
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.maplibre.android.module.http.HttpRequestUtil
import org.qgisplatform.mobile.auth.AuthError
import org.qgisplatform.mobile.auth.AuthFailure
import org.qgisplatform.mobile.connection.PlatformOrigin

/** Session-scoped authorization for MapLibre's shared HTTP transport. Never forwards tokens to basemaps. */
internal object MapTileTransport {
    private data class Session(val platform: String, val project: String, val token: MapTokenProvider,
        val onUnauthorized: () -> Unit, val onFailure: () -> Unit, val rejected: AtomicBoolean = AtomicBoolean())
    private val sessions = ConcurrentHashMap<String, Session>()
    private val main = Handler(Looper.getMainLooper())
    private var installed = false

    internal val httpClient: OkHttpClient by lazy { OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS)
                .addInterceptor(Interceptor { chain ->
                    val original = chain.request()
                    val id = original.url.queryParameter("_mobile_session")
                    if (id == null) return@Interceptor chain.proceed(original.newBuilder().removeHeader("Authorization").build())
                    val session = sessions[id] ?: throw IOException("Map session ended")
                    val origin = PlatformOrigin.parse(session.platform).url
                    val url = original.url
                    if (url.scheme != origin.scheme || url.host != origin.host || url.port != origin.port ||
                        url.encodedPath != "/ows" || url.queryParameter("MAP") != session.project ||
                        url.queryParameter("REQUEST") != "GetMap") throw IOException("Invalid map request")
                    val request = original.newBuilder().url(url.newBuilder().removeAllQueryParameters("_mobile_session").build())
                        .removeHeader("Authorization").header("Cache-Control", "no-store")
                    try {
                        runBlocking { session.token() }?.let { request.header("Authorization", "Bearer $it") }
                    } catch (e: AuthFailure) {
                        if (e.reason == AuthError.SESSION_EXPIRED) reject(session)
                        else main.post { if (sessions[id] === session) session.onFailure() }
                        throw IOException("Map credentials unavailable")
                    } catch (_: Exception) { throw IOException("Map credentials unavailable") }
                    if (sessions[id] !== session || chain.call().isCanceled()) throw IOException("Map session ended")
                    try {
                        val response = chain.proceed(request.build())
                        if (response.code == 401) reject(session)
                        else if (!response.isSuccessful) main.post { if (sessions[id] === session) session.onFailure() }
                        // Private map pixels must not enter MapLibre's persistent resource cache.
                        response.newBuilder().header("Cache-Control", "no-store").removeHeader("Expires").build()
                    } catch (e: IOException) {
                        if (!chain.call().isCanceled()) main.post { if (sessions[id] === session) session.onFailure() }
                        throw e
                    }
                }).build()
    }

    @Synchronized fun open(platform: String, project: String, token: MapTokenProvider,
        onUnauthorized: () -> Unit, onFailure: () -> Unit): String {
        return UUID.randomUUID().toString().also { sessions[it] = Session(platform, project, token, onUnauthorized, onFailure) }
    }
    @Synchronized fun install() {
        if (!installed) {
            HttpRequestUtil.setLogEnabled(false)
            HttpRequestUtil.setPrintRequestUrlOnFailure(false)
            HttpRequestUtil.setOkHttpClient(httpClient)
            installed = true
        }
    }
    private fun reject(session: Session) {
        if (session.rejected.compareAndSet(false, true)) main.post {
            if (sessions.containsValue(session)) session.onUnauthorized()
        }
    }
    fun close(id: String) { sessions.remove(id) }
}
