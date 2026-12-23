package org.qgisplatform.mobile.projects

import android.graphics.Bitmap
import org.qgisplatform.mobile.map.MapRepository
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.qgisplatform.mobile.auth.AuthError
import org.qgisplatform.mobile.auth.AuthFailure
import org.qgisplatform.mobile.connection.PlatformOrigin

data class Project(
    val projectName: String,
    val name: String,
    val description: String,
    val available: Boolean,
    val isPrivate: Boolean,
)

data class PlatformBranding(val name: String, val logo: ByteArray? = null, val displayName: String = name, val wideLogo: Boolean = false)

enum class ProjectsError { NETWORK, INVALID_RESPONSE, ACCESS_DENIED, SIGN_IN_REQUIRED }
class ProjectsFailure(val reason: ProjectsError) : Exception()

interface ProjectCatalog {
    suspend fun projects(platform: String, accessToken: String?): List<Project>
    suspend fun thumbnail(platform: String, project: String, token: suspend () -> String?): Bitmap? = null
    suspend fun branding(platform: String): PlatformBranding
}

class ProjectsRepository(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build(),
) : ProjectCatalog {
    override suspend fun projects(platform: String, accessToken: String?): List<Project> {
        val origin = PlatformOrigin.parse(platform)
        require(accessToken == null || accessToken.isNotBlank())
        val request = Request.Builder().url("${origin.value}/api/v1/projects")
            .header("Accept", "application/json")
            .apply { accessToken?.let { header("Authorization", "Bearer $it") } }.build()
        return execute(request) { response ->
            when (response.code) {
                200 -> parseProjects(readBody(response, 4_194_304).toString(Charsets.UTF_8))
                    .filter { accessToken != null || !it.isPrivate }
                401 -> throw AuthFailure(AuthError.SESSION_EXPIRED)
                403 -> throw ProjectsFailure(ProjectsError.ACCESS_DENIED)
                else -> throw ProjectsFailure(ProjectsError.NETWORK)
            }
        }
    }

    override suspend fun thumbnail(platform: String, project: String, token: suspend () -> String?): Bitmap =
        MapRepository(client).projectThumbnail(platform, project, token)

    override suspend fun branding(platform: String): PlatformBranding {
        val origin = PlatformOrigin.parse(platform)
        val manifest = execute(Request.Builder().url("${origin.value}/manifest.webmanifest").build()) {
            if (it.code != 200) throw ProjectsFailure(ProjectsError.INVALID_RESPONSE)
            JSONObject(readBody(it, 262_144).toString(Charsets.UTF_8))
        }
        val name = manifest.optString("name").trim().takeIf { it.isNotBlank() }
            ?: manifest.optString("short_name").trim().takeIf { it.isNotBlank() }
            ?: origin.url.host
        val icons = manifest.optJSONArray("icons") ?: JSONArray()
        val webHeader = try { webHeader(platform) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        val url = webHeader?.logo ?: (0 until icons.length()).firstNotNullOfOrNull { index ->
            val icon = icons.optJSONObject(index) ?: return@firstNotNullOfOrNull null
            val type = icon.optString("type")
            if (type.isNotBlank() && type !in listOf("image/png", "image/jpeg", "image/webp")) return@firstNotNullOfOrNull null
            safeLogoUrl(platform, icon.optString("src"))
        }
        val logo = if (url == null) null else try {
            execute(Request.Builder().url(url).build()) {
                if (it.code == 200) readBody(it, 1_048_576) else null
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        return PlatformBranding(name.take(160), logo,
            displayName = if (webHeader != null && logo != null) webHeader.displayName else name,
            wideLogo = webHeader != null && logo != null)
    }

    private suspend fun webHeader(platform: String): WebHeader? {
        val html = execute(Request.Builder().url("$platform/").build()) {
            if (!it.isSuccessful) return@execute ""
            readBody(it, 262_144).toString(Charsets.UTF_8)
        }
        val scripts = Regex("""<script\b[^>]*\bsrc=["']([^"']+)["'][^>]*>""", RegexOption.IGNORE_CASE)
            .findAll(html).mapNotNull { safeLogoUrl(platform, it.groupValues[1]) }.take(3)
        for (script in scripts) {
            val bundle = execute(Request.Builder().url(script).build()) {
                if (!it.isSuccessful) return@execute ""
                readBody(it, 4_194_304).toString(Charsets.UTF_8)
            }
            parseWebHeader(bundle, platform)?.let { return it }
        }
        return null
    }


    private fun readBody(response: Response, limit: Long): ByteArray {
        val body = response.body ?: throw ProjectsFailure(ProjectsError.INVALID_RESPONSE)
        if (body.source().request(limit + 1)) throw ProjectsFailure(ProjectsError.INVALID_RESPONSE)
        return body.bytes()
    }

    private suspend fun <T> execute(request: Request, parse: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: java.io.IOException) {
                continuation.resumeWith(Result.failure(ProjectsFailure(ProjectsError.NETWORK)))
            }
            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching {
                    response.use {
                        try { parse(it) }
                        catch (e: AuthFailure) { throw e }
                        catch (e: ProjectsFailure) { throw e }
                        catch (_: java.io.IOException) { throw ProjectsFailure(ProjectsError.NETWORK) }
                        catch (_: Exception) { throw ProjectsFailure(ProjectsError.INVALID_RESPONSE) }
                    }
                })
            }
        })
    }

    companion object {
        // Read static Vue header values without evaluating downloaded JavaScript.
        internal fun parseWebHeader(bundle: String, platform: String): WebHeader? {
            val image = Regex("""class:[`"']brand-logo[`"'],\s*src:\w+\((\w+)\),\s*alt:[`"']([^`"']*)[`"']""").find(bundle) ?: return null
            val identifier = Regex.escape(image.groupValues[1])
            val src = Regex("""\b$identifier\s*=\s*[`"']([^`"']+)[`"']""").find(bundle)?.groupValues?.get(1) ?: return null
            val logo = safeLogoUrl(platform, src) ?: return null
            val label = Regex("""class:[`"']brand-product[`"']\},\s*[`"']([^`"']+)[`"']""").find(bundle)?.groupValues?.get(1) ?: return null
            return WebHeader(logo, label.take(160))
        }

        internal fun safeLogoUrl(platform: String, src: String): String? {
            if (src.isBlank()) return null
            val origin = PlatformOrigin.parse(platform).url
            val url = origin.resolve(src) ?: return null
            return url.takeIf { it.scheme == "https" && it.host == origin.host && it.port == origin.port &&
                it.username.isEmpty() && it.password.isEmpty() && it.fragment == null }?.toString()
        }

        internal fun parseProjects(text: String): List<Project> {
            if (text.trim() == "null") return emptyList()
            val array = JSONArray(text)
            val names = mutableSetOf<String>()
            return (0 until array.length()).map { index ->
                val value = array.getJSONObject(index)
                val projectName = value.getString("projectName").trim()
                if (projectName.isEmpty() || !names.add(projectName)) throw ProjectsFailure(ProjectsError.INVALID_RESPONSE)
                Project(projectName, value.optString("name").trim().ifBlank { projectName },
                    value.optString("description").takeUnless { value.isNull("description") }.orEmpty(),
                    value.optString("status") == "ready", value.optString("visibility") != "public")
            }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        }
    }
}

internal data class WebHeader(val logo: String, val displayName: String)
