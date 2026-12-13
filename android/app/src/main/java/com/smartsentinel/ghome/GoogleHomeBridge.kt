package com.smartsentinel.ghome

import com.smartsentinel.data.HomeDevice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The app's view of Google Home: a list of devices with on/off state, and a way to switch them.
 *
 * The real implementation uses the Google Home APIs for Android (com.google.home.*). That SDK is not on
 * Maven: it is downloaded from the Google Home Developers site after signing in, and the app's package
 * name + signing SHA-1 must be registered as an OAuth client with the Google account added as a test user.
 * Until that is done, [UnavailableHomeBridge] is used and the UI explains the steps (see README).
 */
interface GoogleHomeBridge {
    enum class Status { NOT_SET_UP, NEEDS_PERMISSION, READY, ERROR }

    val status: StateFlow<Status>
    val devices: StateFlow<List<HomeDevice>>
    suspend fun setOn(id: String, on: Boolean)
}

class UnavailableHomeBridge : GoogleHomeBridge {
    override val status = MutableStateFlow(GoogleHomeBridge.Status.NOT_SET_UP)
    override val devices = MutableStateFlow(emptyList<HomeDevice>())
    override suspend fun setOn(id: String, on: Boolean) {}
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
