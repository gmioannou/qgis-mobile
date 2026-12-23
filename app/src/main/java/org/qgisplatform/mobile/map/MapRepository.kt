package org.qgisplatform.mobile.map

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.*
import org.qgisplatform.mobile.auth.AuthError
import org.qgisplatform.mobile.auth.AuthFailure
import org.qgisplatform.mobile.connection.PlatformOrigin

typealias MapTokenProvider = suspend () -> String?

interface MapService {
    suspend fun metadata(platform: String, project: String, token: MapTokenProvider): MapMetadata
    suspend fun identify(platform: String, project: String, metadata: MapMetadata, point: IdentifyPoint, token: MapTokenProvider): List<IdentifiedFeature> = emptyList()
}

class MapRepository(
    private val client: OkHttpClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS).build(),
) : MapService {
    override suspend fun metadata(platform: String, project: String, token: MapTokenProvider): MapMetadata {
        val xml = request(platform, project, mapOf("SERVICE" to "WMS", "REQUEST" to "GetProjectSettings", "VERSION" to "1.3.0"), token, 4_194_304)
            .toString(Charsets.UTF_8)
        val metadata = withContext(Dispatchers.Default) {
            try { MapMetadataParser.parse(xml) }
            catch (e: MapFailure) { throw e }
            catch (_: Exception) { throw MapFailure(MapError.INVALID_RESPONSE) }
        }
        if (metadata.visibleLayers.isEmpty()) throw MapFailure(MapError.NO_LAYERS)
        val enriched = try {
            val json = request(platform, project, mapOf("SERVICE" to "PROJECTINFO", "VERSION" to "1.0.0"), token, 8_388_608)
            try { MapMetadataParser.enrich(metadata, json.toString(Charsets.UTF_8)) }
            catch (_: Exception) { metadata }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (auth: AuthFailure) { throw auth }
        catch (e: MapFailure) {
            if (e.reason == MapError.ACCESS_DENIED || e.reason == MapError.INVALID_PROJECT) throw e
            null
        }
        return enriched ?: metadata
    }

    override suspend fun identify(platform: String, project: String, metadata: MapMetadata, point: IdentifyPoint,
        token: MapTokenProvider): List<IdentifiedFeature> {
        val layers = metadata.identifyLayers
        if (layers.isEmpty()) return emptyList()
        val names = layers.joinToString(",") { it.name }
        val bytes = request(platform, project, linkedMapOf(
            "SERVICE" to "WMS", "REQUEST" to "GetFeatureInfo", "VERSION" to "1.1.1",
            "INFO_FORMAT" to "application/json", "FORMAT" to "image/png", "SRS" to "EPSG:3857",
            "BBOX" to point.bbox(), "WIDTH" to "256", "HEIGHT" to "256", "X" to "128", "Y" to "128",
            "LAYERS" to names, "QUERY_LAYERS" to names, "FEATURE_COUNT" to "20",
        ), token, 4_194_304)
        val features = withContext(Dispatchers.Default) { IdentifyParser.parse(bytes.toString(Charsets.UTF_8), layers) }
        return IdentifyRelations.resolve(features, metadata) { parameters ->
            request(platform, project, parameters, token, 4_194_304).toString(Charsets.UTF_8)
        }
    }

    suspend fun dlsParcel(platform: String, parcelId: String, token: MapTokenProvider): List<DlsRecord> {
        require(DlsParcelInfo.validId(parcelId))
        val accessToken = token() ?: throw DlsSignInRequired()
        val url = PlatformOrigin.parse(platform).url.newBuilder()
            .addPathSegments("api/v1/dls/parcels/identify").addQueryParameter("subPropertyId", parcelId).build()
        val request = Request.Builder().url(url).header("Accept", "application/json")
            .header("Cache-Control", "no-store").header("Authorization", "Bearer $accessToken").build()
        val bytes = execute(request, 4_194_304)
        return withContext(Dispatchers.Default) { DlsParcelInfo.parse(bytes.toString(Charsets.UTF_8)) }
    }

    suspend fun projectThumbnail(platform: String, project: String, token: MapTokenProvider): Bitmap {
        val metadata = metadata(platform, project, token)
        val b = metadata.extent.mercatorBbox().split(',').map(String::toDouble)
        val cx = (b[0] + b[2]) / 2; val cy = (b[1] + b[3]) / 2
        val width = maxOf(b[2] - b[0], (b[3] - b[1]) * 16 / 9)
        val height = width * 9 / 16
        val bbox = listOf(cx - width / 2, cy - height / 2, cx + width / 2, cy + height / 2).joinToString(",")
        val bytes = request(platform, project, linkedMapOf(
            "SERVICE" to "WMS", "REQUEST" to "GetMap", "VERSION" to "1.1.1", "FORMAT" to "image/jpeg",
            "SRS" to "EPSG:3857", "BBOX" to bbox, "WIDTH" to "480", "HEIGHT" to "270",
            "LAYERS" to metadata.visibleLayers.joinToString(","), "STYLES" to "",
        ), token, 2_097_152)
        return decodePreview(bytes, 480, 270)
    }

    private suspend fun decodePreview(bytes: ByteArray, width: Int, height: Int): Bitmap = withContext(Dispatchers.Default) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth != width || bounds.outHeight != height) throw MapFailure(MapError.INVALID_RESPONSE)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw MapFailure(MapError.INVALID_RESPONSE)
    }

    suspend fun thumbnail(platform: String, project: String, layer: String, extent: MapBounds, token: MapTokenProvider): Bitmap {
        val image = request(platform, project, linkedMapOf(
            "SERVICE" to "WMS", "REQUEST" to "GetMap", "VERSION" to "1.1.1", "FORMAT" to "image/png",
            "TRANSPARENT" to "FALSE", "SRS" to "EPSG:3857", "BBOX" to extent.mercatorBbox(),
            "WIDTH" to "160", "HEIGHT" to "140", "LAYERS" to layer, "STYLES" to "",
        ), token, 1_048_576)
        return withContext(Dispatchers.Default) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(image, 0, image.size, bounds)
            if (bounds.outWidth != 160 || bounds.outHeight != 140) throw MapFailure(MapError.INVALID_RESPONSE)
            BitmapFactory.decodeByteArray(image, 0, image.size) ?: throw MapFailure(MapError.INVALID_RESPONSE)
        }
    }

    private suspend fun request(platform: String, project: String, parameters: Map<String, String>, token: MapTokenProvider,
        limit: Long): ByteArray {
        val builder = Request.Builder().url(serviceUrl(platform, project, parameters)).header("Cache-Control", "no-store")
        token()?.let { builder.header("Authorization", "Bearer $it") }
        return execute(builder.build(), limit)
    }

    private suspend fun execute(request: Request, limit: Long): ByteArray =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: java.io.IOException) {
                    continuation.resumeWith(Result.failure(MapFailure(MapError.NETWORK)))
                }
                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching {
                        response.use {
                            when (it.code) {
                                200 -> Unit
                                401 -> throw AuthFailure(AuthError.SESSION_EXPIRED)
                                403 -> throw MapFailure(MapError.ACCESS_DENIED)
                                422 -> throw MapFailure(MapError.INVALID_PROJECT)
                                else -> throw MapFailure(MapError.NETWORK)
                            }
                            val body = it.body ?: throw MapFailure(MapError.INVALID_RESPONSE)
                            if (body.source().request(limit + 1)) throw MapFailure(MapError.INVALID_RESPONSE)
                            body.bytes()
                        }
                    }.fold({ Result.success(it) }, {
                        Result.failure(if (it is MapFailure || it is AuthFailure) it else MapFailure(MapError.NETWORK))
                    }))
                }
            })
        }

    companion object {
        internal fun serviceUrl(platform: String, project: String, parameters: Map<String, String>): HttpUrl {
            require(project.isNotBlank())
            return PlatformOrigin.parse(platform).url.newBuilder().addPathSegment("ows")
                .addQueryParameter("MAP", project).apply {
                    parameters.forEach { (key, value) -> addQueryParameter(key, value) }
                }.build()
        }
    }
}
