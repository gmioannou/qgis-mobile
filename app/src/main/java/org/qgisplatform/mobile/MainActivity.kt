package org.qgisplatform.mobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.qgisplatform.mobile.ui.QgisMobileApp
import org.qgisplatform.mobile.ui.theme.QgisMobileTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            QgisMobileTheme { QgisMobileApp() }
        }
    }
}
