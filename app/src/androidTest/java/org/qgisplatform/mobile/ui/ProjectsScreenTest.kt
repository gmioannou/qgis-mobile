package org.qgisplatform.mobile.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qgisplatform.mobile.projects.PlatformBranding
import org.qgisplatform.mobile.projects.Project
import org.qgisplatform.mobile.projects.ProjectsState
import org.qgisplatform.mobile.ui.theme.QgisMobileTheme

@RunWith(AndroidJUnit4::class)
class ProjectsScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun brandingAndCatalogRenderWithWorkingHeaderActions() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val logo = instrumentation.context.assets.open("platform-icon.png").use { it.readBytes() }
        var refreshed = false
        var disconnected = false
        var opened = ""
        compose.setContent {
            QgisMobileTheme {
                ProjectsScreen(ProjectsState(platform = "https://geografica.online",
                    branding = PlatformBranding("Geografica Online", logo), loading = false,
                    projects = listOf(
                        Project("akamas", "Akamas", "Planning zones, parcels, and protected areas.", true, true),
                        Project("cadastre", "Cadastre", "Cadastral maps and property boundaries.", true, false),
                        Project("survey", "Survey archive", "Archived field surveys.", false, true),
                    )), false, {}, { refreshed = true }, { disconnected = true }, onOpen = { opened = it.projectName })
            }
        }
        compose.onNodeWithText("Geografica Online").assertIsDisplayed()
        compose.onNodeWithText("Akamas").assertIsDisplayed()
        compose.onNodeWithText("Cadastre").assertIsDisplayed()
        compose.onNodeWithText("Unavailable").assertIsDisplayed()
        compose.onNodeWithText("Akamas").performClick()
        compose.runOnIdle { assertTrue(opened == "akamas") }
        compose.onNodeWithText("Survey archive").assertIsNotEnabled()
        val screenshot = File(instrumentation.targetContext.cacheDir, "projects-preview.png")
        screenshot.outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        compose.onNodeWithContentDescription("Refresh projects").performClick()
        compose.runOnIdle { assertTrue(refreshed) }
        compose.onNodeWithContentDescription("Disconnect").performClick()
        compose.runOnIdle { assertTrue(disconnected) }
    }
}
