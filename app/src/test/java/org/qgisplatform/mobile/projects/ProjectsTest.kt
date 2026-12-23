package org.qgisplatform.mobile.projects

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.qgisplatform.mobile.auth.AuthError
import org.qgisplatform.mobile.auth.AuthFailure

class ProjectsRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var repository: ProjectsRepository
    private lateinit var platform: String
    private val catalog = """[
        {"projectName":"zoning","name":"Zoning","description":"Planning zones","status":"unavailable","visibility":"private"},
        {"projectName":"akamas","name":"Akamas","description":"Protected areas","status":"ready","visibility":"public"}
    ]"""

    @Before fun setup() {
        val cert = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val keys = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server = MockWebServer().apply { useHttps(keys.sslSocketFactory(), false); start() }
        platform = server.url("/").toString().removeSuffix("/")
        repository = ProjectsRepository(OkHttpClient.Builder()
            .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
            .followRedirects(false).followSslRedirects(false).callTimeout(3, TimeUnit.SECONDS).build())
    }
    @After fun cleanup() { server.shutdown() }

    @Test fun loadsAuthenticatedCatalogWithAvailabilityAndStableNames() = runTest {
        server.enqueue(MockResponse().setBody(catalog))
        val projects = repository.projects(platform, "user-token")
        assertEquals(listOf("Akamas", "Zoning"), projects.map { it.name })
        assertTrue(projects.first().available)
        assertFalse(projects.first().isPrivate)
        assertFalse(projects.last().available)
        assertTrue(projects.last().isPrivate)
        val request = server.takeRequest()
        assertEquals("/api/v1/projects", request.path)
        assertEquals("Bearer user-token", request.getHeader("Authorization"))
    }

    @Test fun anonymousCatalogOmitsCredentialsAndExcludesPrivateProjects() = runTest {
        server.enqueue(MockResponse().setBody(catalog))
        val projects = repository.projects(platform, null)
        assertEquals(listOf("akamas"), projects.map { it.projectName })
        assertNull(server.takeRequest().getHeader("Authorization"))
        server.enqueue(MockResponse().setResponseCode(401))
        assertTrue(runCatching { repository.projects(platform, null) }.isFailure)
        assertEquals(2, server.requestCount)
    }

    @Test fun unauthorizedAndRedirectResponsesNeverFallBackToAnonymous() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        val rejected = runCatching { repository.projects(platform, "expired") }.exceptionOrNull()
        assertEquals(AuthError.SESSION_EXPIRED, (rejected as AuthFailure).reason)
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://elsewhere.example.org"))
        assertTrue(runCatching { repository.projects(platform, "secret") }.isFailure)
        assertEquals(2, server.requestCount)
    }

    @Test fun brandingUsesPublicManifestAndLogoWithoutAuthorization() = runTest {
        server.enqueue(MockResponse().setBody("""{"name":"Geografica Online","icons":[{"src":"/icon-192.png","type":"image/png"}]}"""))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setBody("example-image"))
        val branding = repository.branding(platform)
        assertEquals("Geografica Online", branding.name)
        assertEquals("example-image", branding.logo!!.toString(Charsets.UTF_8))
        val manifest = server.takeRequest()
        assertEquals("/", server.takeRequest().path)
        val logo = server.takeRequest()
        assertEquals("/manifest.webmanifest", manifest.path)
        assertEquals("/icon-192.png", logo.path)
        assertNull(manifest.getHeader("Authorization"))
        assertNull(logo.getHeader("Authorization"))
    }

    @Test fun headerBrandingUsesExistingWebWordmarkAndLabel() = runTest {
        server.enqueue(MockResponse().setBody("""{"name":"Geografica Online","icons":[{"src":"/icon-192.png"}]}"""))
        server.enqueue(MockResponse().setBody("""<script type="module" src="/assets/index.js"></script>"""))
        server.enqueue(MockResponse().setBody("""var logo=`/assets/geografica-logo-123.png`;J(`img`,{class:`brand-logo`,src:I(logo),alt:`Geografica`});J(`span`,{class:`brand-product`},`Online`,-1)"""))
        server.enqueue(MockResponse().setBody("wordmark"))
        val branding = repository.branding(platform)
        assertEquals("Geografica Online", branding.name)
        assertEquals("Online", branding.displayName)
        assertTrue(branding.wideLogo)
        assertEquals("wordmark", branding.logo!!.toString(Charsets.UTF_8))
        assertEquals("/manifest.webmanifest", server.takeRequest().path)
        assertEquals("/", server.takeRequest().path)
        assertEquals("/assets/index.js", server.takeRequest().path)
        val logo = server.takeRequest()
        assertEquals("/assets/geografica-logo-123.png", logo.path)
        assertNull(logo.getHeader("Authorization"))
    }

    @Test fun crossOriginLogoIsRejectedButPlatformNameStillLoads() = runTest {
        server.enqueue(MockResponse().setBody("""{"name":"Customer GIS","icons":[{"src":"https://elsewhere.example.org/logo.png"}]}"""))
        server.enqueue(MockResponse().setResponseCode(404))
        val branding = repository.branding(platform)
        assertEquals("Customer GIS", branding.name)
        assertNull(branding.logo)
        assertEquals(2, server.requestCount)
        assertNull(ProjectsRepository.safeLogoUrl(platform, "http://localhost/icon.png"))
        assertNull(ProjectsRepository.safeLogoUrl(platform, "https://user:password@localhost/icon.png"))
    }

    @Test fun rejectsMalformedAndDuplicateCatalogsAndHandlesEmptyCatalog() {
        assertTrue(ProjectsRepository.parseProjects("[]").isEmpty())
        assertTrue(ProjectsRepository.parseProjects("null").isEmpty())
        assertTrue(runCatching { ProjectsRepository.parseProjects("<html>login</html>") }.isFailure)
        assertTrue(runCatching { ProjectsRepository.parseProjects("""[{"projectName":"one"},{"projectName":"one"}]""") }.isFailure)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ProjectsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val platform = "https://maps.example.org"
    private val sample = Project("akamas", "Akamas", "Planning zones", true, true)
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun cleanup() { Dispatchers.resetMain() }

    private class Catalog : ProjectCatalog {
        var result: List<Project> = emptyList()
        var error: Exception? = null
        var gate: CompletableDeferred<Unit>? = null
        var brandingError = false
        override suspend fun projects(platform: String, accessToken: String?): List<Project> {
            gate?.await()
            error?.let { throw it }
            return result
        }
        override suspend fun branding(platform: String): PlatformBranding {
            if (brandingError) throw IllegalStateException("No manifest")
            return PlatformBranding("Customer GIS")
        }
    }

    @Test fun loadsAndSearchesWhileOptionalBrandingFailureUsesHostname() = runTest(dispatcher) {
        val catalog = Catalog().apply { result = listOf(sample); brandingError = true }
        val model = ProjectsViewModel(catalog)
        model.load(platform, { "fresh-token" }, {}); runCurrent()
        assertFalse(model.state.value.loading)
        assertEquals("maps.example.org", model.state.value.branding.name)
        model.search("planning")
        assertEquals(listOf(sample), model.state.value.visibleProjects)
        model.search("missing")
        assertTrue(model.state.value.visibleProjects.isEmpty())
    }

    @Test fun refreshFailurePreservesResultsAndCanRetry() = runTest(dispatcher) {
        val catalog = Catalog().apply { result = listOf(sample) }
        val model = ProjectsViewModel(catalog)
        model.load(platform, { "token" }, {}); runCurrent()
        catalog.error = ProjectsFailure(ProjectsError.NETWORK)
        model.load(platform, { "token" }, {}); runCurrent()
        assertEquals(listOf(sample), model.state.value.projects)
        assertEquals(ProjectsError.NETWORK, model.state.value.error)
        catalog.error = null
        catalog.result = emptyList()
        model.load(platform, { "token" }, {}); runCurrent()
        assertNull(model.state.value.error)
        assertTrue(model.state.value.projects.isEmpty())
    }

    @Test fun rejectsSessionAndClearsAccountDataWhenLeavingRoute() = runTest(dispatcher) {
        val catalog = Catalog().apply { result = listOf(sample) }
        val model = ProjectsViewModel(catalog)
        var rejected = false
        model.load(platform, { "token" }, {}); runCurrent()
        catalog.error = AuthFailure(AuthError.SESSION_EXPIRED)
        model.load(platform, { "expired" }, { rejected = true }); runCurrent()
        assertTrue(rejected)
        model.clear()
        assertEquals(ProjectsState(), model.state.value)
    }

    @Test fun enteringGuestModeImmediatelyClearsPrivateRows() = runTest(dispatcher) {
        val catalog = Catalog().apply { result = listOf(sample) }
        val model = ProjectsViewModel(catalog)
        model.load(platform, { "token" }, {}); runCurrent()
        assertEquals(listOf(sample), model.state.value.projects)
        catalog.gate = CompletableDeferred()
        model.load(platform, { null }, {}, publicAccess = true)
        assertTrue(model.state.value.publicAccess)
        assertTrue(model.state.value.projects.isEmpty())
        model.clear()
    }

    @Test fun oldRequestCannotRestoreProjectsAfterLogout() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val catalog = Catalog().apply { result = listOf(sample); this.gate = gate }
        val model = ProjectsViewModel(catalog)
        model.load(platform, { "token" }, {}); runCurrent()
        model.clear()
        gate.complete(Unit); runCurrent()
        assertTrue(model.state.value.projects.isEmpty())
        assertEquals("", model.state.value.platform)
    }
}
