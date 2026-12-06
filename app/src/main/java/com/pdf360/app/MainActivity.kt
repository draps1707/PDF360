package com.pdf360.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pdf360.app.model.AppThemeMode
import com.pdf360.app.ui.Pdf360App
import com.pdf360.app.ui.theme.Pdf360Theme

class MainActivity : ComponentActivity() {

    private var externalPdfUri by mutableStateOf<Uri?>(null)
    private var themeMode by mutableStateOf(AppThemeMode.AUTO)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        enablePeakRefreshRate120Hz()
        handleIncomingIntent(intent)

        setContent {
            Pdf360Theme(themeMode = themeMode) {
                Pdf360App(
                    themeMode = themeMode,
                    onThemeModeChange = { themeMode = it },
                    incomingPdfUri = externalPdfUri,
                    onIncomingUriConsumed = { externalPdfUri = null }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        enablePeakRefreshRate120Hz()
    }

    /**
     * Requests the highest native display refresh rate (120 Hz / 144 Hz) matching current resolution
     * so scrolling 10,000-page textbooks feels silky smooth.
     */
    @Suppress("DEPRECATION")
    private fun enablePeakRefreshRate120Hz() {
        runCatching {
            val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                windowManager.defaultDisplay
            } ?: return

            val currentMode = activeDisplay.mode
            val bestMode = activeDisplay.supportedModes
                .filter {
                    it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight
                }
                .maxByOrNull { it.refreshRate }

            if (bestMode != null) {
                val params = window.attributes
                params.preferredDisplayModeId = bestMode.modeId
                params.preferredRefreshRate = bestMode.refreshRate
                window.attributes = params
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { uri ->
                externalPdfUri = uri
            }
        }
    }
}
