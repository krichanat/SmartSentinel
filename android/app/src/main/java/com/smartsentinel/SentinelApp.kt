package com.smartsentinel

import android.app.Application
import com.smartsentinel.data.HubDiscovery
import com.smartsentinel.data.EspG2p
import com.smartsentinel.data.HubRepository
import com.smartsentinel.data.SettingsStore
import com.smartsentinel.ghome.SdkHomeBridge
import com.smartsentinel.notify.AlertNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Holds the app-wide singletons (small app: plain constructor injection, no DI framework). */
class SentinelApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var settings: SettingsStore private set
    lateinit var repository: HubRepository private set

    override fun onCreate() {
        super.onCreate()
        val notifier = AlertNotifier(this).also { it.createChannels() }
        settings = SettingsStore(this)
        repository = HubRepository(settings, HubDiscovery(this), notifier, scope, SdkHomeBridge(this, scope), EspG2p(this))
    }
}
