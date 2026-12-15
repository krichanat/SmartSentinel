package com.smartsentinel

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.smartsentinel.service.MonitorService
import com.smartsentinel.ui.SentinelNavHost
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartsentinel.ui.theme.Palette
import com.smartsentinel.ui.theme.SentinelTheme
import com.smartsentinel.ui.theme.ThemeChoice
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class MainActivity : ComponentActivity() {
    private val app get() = application as SentinelApp

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Google Home APIs: the consent screen is launched through this activity, so register before it starts.
        app.repository.googleHome.attach(this)
        // Alerts are the point of the app, so ask for notifications up front (Android 13 runtime permission).
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}.launch(Manifest.permission.POST_NOTIFICATIONS)
        // Resume background monitoring if the user had it on (e.g. after the app was updated).
        val first = runBlocking { app.settings.settings.first() }
        if (first.monitor) MonitorService.start(this)
        setContent {
            // Colour choice from Settings; the first value is read above so the app never flashes another theme.
            val s by app.settings.settings.collectAsStateWithLifecycle(first)
            SentinelTheme(ThemeChoice(s.dynamicColor, Palette.of(s.palette))) { SentinelNavHost() }
        }
    }

    override fun onStart() {
        super.onStart()
        app.repository.acquire(foreground = true)
    }

    override fun onStop() {
        app.repository.release(foreground = true)
        super.onStop()
    }
}
