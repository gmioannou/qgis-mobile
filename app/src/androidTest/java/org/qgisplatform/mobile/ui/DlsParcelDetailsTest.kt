package org.qgisplatform.mobile.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.qgisplatform.mobile.map.*
import org.qgisplatform.mobile.ui.theme.QgisMobileTheme

class DlsParcelDetailsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun parcelMoreShowsSignInMessageForGuest() {
        compose.setContent {
            QgisMobileTheme {
                IdentifySheet(IdentifyState(IdentifyPoint(33.0, 35.0, 10.0), loading = false,
                    features = listOf(IdentifiedFeature("parcels", "Parcels", "parcels.1", listOf("sbpi_id_no" to "176669.0")))),
                    {}, {}, "https://example.org", { null }, {}) { Box(Modifier.fillMaxSize()) }
            }
        }
        compose.onNodeWithText("More").performScrollTo().performClick()
        compose.onNodeWithText("Sign in to load DLS parcel details.").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertIsDisplayed()
    }
}
