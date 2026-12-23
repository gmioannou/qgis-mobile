package org.qgisplatform.mobile.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.qgisplatform.mobile.auth.AuthStore
import org.qgisplatform.mobile.auth.AuthViewModel
import org.qgisplatform.mobile.connection.ConnectionStore
import org.qgisplatform.mobile.connection.PlatformOrigin
import org.qgisplatform.mobile.ui.theme.QgisMobileTheme

/** Uses memory-only account storage; never reads or changes the user's saved account. */
class PublicAccessTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun browsePublicCatalogOpenMapAndReturnToSignIn() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveMapTest") == "true")
        val store = object : AuthStore {
            override suspend fun read(): String? = null
            override suspend fun write(value: String) { error("Guest flow must not persist tokens") }
            override suspend fun clear() {}
        }
        val connections = object : ConnectionStore {
            override fun load() = PlatformOrigin.parse("https://geografica.online")
            override suspend fun save(origin: PlatformOrigin) {}
            override suspend fun clear() {}
        }
        lateinit var auth: AuthViewModel
        compose.runOnUiThread {
            auth = AuthViewModel(compose.activity.application as Application, store = store, connections = connections)
        }
        compose.setContent {
            viewModel<AuthViewModel>(factory = viewModelFactory { initializer { auth } })
            QgisMobileTheme { QgisMobileApp(autoLocate = false) }
        }
        compose.waitUntil(10_000) { !auth.state.value.busy }
        compose.onNodeWithText("Connect").performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("ΚΡΑΤΙΚΑ ΔΑΣΗ").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(auth.state.value.isGuest)
        assertFalse(auth.state.value.signedIn)
        compose.onNodeWithText("Public projects").assertIsDisplayed()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Geografica Online").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Geografica Online").assertIsDisplayed()
        compose.waitUntil(60_000) {
            compose.onAllNodesWithTag("project_thumbnail_forests", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        File(instrumentation.targetContext.cacheDir, "public-projects-preview.png").outputStream().use {
            instrumentation.uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.onNodeWithText("ΚΡΑΤΙΚΑ ΔΑΣΗ").performClick()
        compose.waitUntil(60_000) {
            compose.onAllNodes(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "Map ready"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Back to projects").performClick()
        compose.onNodeWithContentDescription("Login").assertIsDisplayed()
        compose.onNodeWithText("Geografica Online").performClick()
        compose.onNodeWithText("Connect").assertIsDisplayed()
        assertTrue(auth.state.value.isGuest)
    }
}
