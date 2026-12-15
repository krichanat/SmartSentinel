package com.smartsentinel.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore("settings")

data class Settings(
    /** Address of the hub on the home network (IP or sentinel.local), learnt by discovery or typed in. */
    val homeHost: String = "",
    /** Public address + forwarded port of the home router (e.g. myhome.ddns.net:8443), reached over pinned HTTPS. */
    val remoteHost: String = "",
    /** Host of the Cloudflare Worker the hub is linked to (learnt from the hub); the route when away. */
    val cloudHost: String = "",
    val token: String = "",
    val hubMac: String = "",
    /** SHA-256 fingerprint of the hub's HTTPS certificate, learnt when pairing at home. */
    val tlsPin: String = "",
    val monitor: Boolean = false,
    val alerts: Boolean = true,
    val demo: Boolean = false,
    /** Colours from the wallpaper (Material dynamic colour); off uses [palette]. */
    val dynamicColor: Boolean = true,
    /** Key of the static palette used when dynamic colour is off (ui.theme.Palette). */
    val palette: String = "baseline",
) {
    val paired get() = token.isNotEmpty()
}

class SettingsStore(private val context: Context) {
    private object K {
        val home = stringPreferencesKey("home_host")
        val remote = stringPreferencesKey("remote_host")
        val cloud = stringPreferencesKey("cloud_host")
        val token = stringPreferencesKey("token")
        val mac = stringPreferencesKey("hub_mac")
        val pin = stringPreferencesKey("tls_pin")
        val monitor = booleanPreferencesKey("monitor")
        val alerts = booleanPreferencesKey("alerts")
        val demo = booleanPreferencesKey("demo")
        val dynamic = booleanPreferencesKey("dynamic_color")
        val palette = stringPreferencesKey("palette")
    }

    val settings: Flow<Settings> = context.dataStore.data.map { p: Preferences ->
        Settings(
            homeHost = p[K.home] ?: "",
            remoteHost = p[K.remote] ?: "",
            cloudHost = p[K.cloud] ?: "",
            token = p[K.token] ?: "",
            hubMac = p[K.mac] ?: "",
            tlsPin = p[K.pin] ?: "",
            monitor = p[K.monitor] ?: false,
            alerts = p[K.alerts] ?: true,
            demo = p[K.demo] ?: false,
            dynamicColor = p[K.dynamic] ?: true,
            palette = p[K.palette] ?: "baseline",
        )
    }

    suspend fun savePairing(host: String, token: String, mac: String, pin: String) = context.dataStore.edit {
        it[K.home] = host
        it[K.token] = token
        it[K.mac] = mac
        it[K.pin] = pin
        it[K.demo] = false
    }

    suspend fun forgetHub() = context.dataStore.edit {
        it.remove(K.token)
        it.remove(K.mac)
        it.remove(K.pin)
        it.remove(K.home)
        it.remove(K.cloud)
    }

    suspend fun setHomeHost(v: String) = context.dataStore.edit { it[K.home] = v.trim() }
    suspend fun setCloudHost(v: String) = context.dataStore.edit { it[K.cloud] = v.trim() }
    suspend fun setRemoteHost(v: String) = context.dataStore.edit { it[K.remote] = v.trim() }
    suspend fun setMonitor(v: Boolean) = context.dataStore.edit { it[K.monitor] = v }
    suspend fun setAlerts(v: Boolean) = context.dataStore.edit { it[K.alerts] = v }
    suspend fun setDemo(v: Boolean) = context.dataStore.edit { it[K.demo] = v }
    suspend fun setDynamicColor(v: Boolean) = context.dataStore.edit { it[K.dynamic] = v }
    suspend fun setPalette(v: String) = context.dataStore.edit { it[K.palette] = v }
}
