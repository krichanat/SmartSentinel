package com.smartsentinel.ghome

import androidx.activity.ComponentActivity
import com.smartsentinel.data.HomeDevice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The app's view of Google Home: a list of devices with on/off state, and a way to switch them.
 *
 * The real implementation, [SdkHomeBridge], uses the Google Home APIs for Android (com.google.home.*).
 * That SDK is not on Maven (tools/get-home-sdk.sh downloads it), and the app's package name + signing
 * SHA-1 must be registered as an Android OAuth client with the Google account added as a test user.
 */
interface GoogleHomeBridge {
    enum class Status { NOT_SET_UP, NEEDS_PERMISSION, READY, ERROR }

    val status: StateFlow<Status>
    val devices: StateFlow<List<HomeDevice>>
    suspend fun setOn(id: String, on: Boolean)

    /** Called from the activity's onCreate so the consent screen can be shown from it. */
    fun attach(activity: ComponentActivity) {}

    /** Shows Google's consent screen to grant (or change) access to a home. */
    suspend fun connect() {}
}

/** Sample devices for demo mode, so every screen can be tried without a hub or a Google account. */
class DemoHomeBridge : GoogleHomeBridge {
    override val status = MutableStateFlow(GoogleHomeBridge.Status.READY)
    override val devices = MutableStateFlow(
        listOf(
            HomeDevice("d1", "Living room lamp", "Living room", HomeDevice.Kind.LIGHT, true, true),
            HomeDevice("d2", "Desk plug", "Bedroom", HomeDevice.Kind.PLUG, false, true),
            HomeDevice("d3", "Porch light", "Outside", HomeDevice.Kind.LIGHT, false, true),
            HomeDevice("d4", "Air purifier", "Bedroom", HomeDevice.Kind.SWITCH, true, false),
        )
    )

    override suspend fun setOn(id: String, on: Boolean) {
        devices.value = devices.value.map { if (it.id == id) it.copy(on = on) else it }
    }
}
