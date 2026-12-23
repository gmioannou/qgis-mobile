package org.qgisplatform.mobile.projects

import android.graphics.Bitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.qgisplatform.mobile.auth.AuthError
import org.qgisplatform.mobile.auth.AuthFailure
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProjectThumbnailsTest {
    private val dispatcher = StandardTestDispatcher()
    private val project = Project("survey", "Survey", "", true, true)
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun cleanup() { Dispatchers.resetMain() }
    private inner class Catalog : ProjectCatalog {
        var gate: CompletableDeferred<Unit>? = null
        var expired = false
        override suspend fun projects(platform: String, accessToken: String?) = listOf(project)
        override suspend fun branding(platform: String) = PlatformBranding("Example")
        override suspend fun thumbnail(platform: String, project: String, token: suspend () -> String?): Bitmap {
            token()
            gate?.await()
            if (expired) throw AuthFailure(AuthError.SESSION_EXPIRED)
            return Bitmap.createBitmap(480, 270, Bitmap.Config.ARGB_8888)
        }
    }
    @Test fun leavingRoutePreventsPendingPreviewFromReturning() = runTest(dispatcher) {
        val catalog = Catalog().apply { gate = CompletableDeferred() }
        val model = ProjectsViewModel(catalog)
        model.load("https://maps.example.org", { "token" }, {}); runCurrent()
        model.loadThumbnail(project, { "token" }, {}); runCurrent()
        model.clear()
        catalog.gate!!.complete(Unit); runCurrent()
        assertEquals(ProjectsState(), model.state.value)
    }
    @Test fun rejectedPreviewClearsAccountProjectsAndImages() = runTest(dispatcher) {
        val catalog = Catalog()
        val model = ProjectsViewModel(catalog)
        var rejected = false
        model.load("https://maps.example.org", { "token" }, {}); runCurrent()
        model.loadThumbnail(project, { "token" }, {}); runCurrent()
        assertNotNull(model.state.value.thumbnails[project.projectName])
        model.load("https://maps.example.org", { "token" }, {}); runCurrent()
        catalog.expired = true
        model.loadThumbnail(project, { "token" }, { rejected = true }); runCurrent()
        assertTrue(rejected)
        assertTrue(model.state.value.projects.isEmpty())
        assertTrue(model.state.value.thumbnails.isEmpty())
        assertEquals(ProjectsError.SIGN_IN_REQUIRED, model.state.value.error)
    }
}
