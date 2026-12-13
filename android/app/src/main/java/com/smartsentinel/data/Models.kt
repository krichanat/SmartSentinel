package com.smartsentinel.data

import kotlinx.serialization.Serializable

/** JSON the hub returns from /api/state (see firmware/sentinel-hub, fillState()). */
@Serializable
data class HubState(
    val fw: String = "",
    val uptime: Long = 0,
    val time: Long? = null,
    val sensor: Sensor = Sensor(),
    val outputs: List<HubOutput> = emptyList(),
    val camera: Camera = Camera(),
    val alerts: List<String> = emptyList(),
    val thresholds: Thresholds = Thresholds(),
    val wifi: Wifi = Wifi(),
    val lastEvent: Long = 0,
    /** Changes every time the hub starts; event ids restart from 1 then. */
    val boot: Long = 0,
)

@Serializable
data class Sensor(
    val temperature: Double? = null,
    val humidity: Double? = null,
    val age: Long = -1,
    val ok: Boolean = false,
)

@Serializable
data class HubOutput(
    val id: String,
    val name: String,
    val on: Boolean,
    val color: String? = null,
    val gpio: Int? = null,
)

@Serializable
data class Camera(
    val online: Boolean = false,
    val res: String? = null,
    val sensor: String? = null,
    val light: Boolean? = null,
    val vflip: Int? = null,
    val hmirror: Int? = null,
    val quality: Int? = null,
)

@Serializable
data class Thresholds(
    val enabled: Boolean = true,
    val tempHigh: Double = 35.0,
    val tempLow: Double = 15.0,
    val humHigh: Double = 80.0,
    val humLow: Double = 25.0,
)

@Serializable
data class Wifi(
    val ssid: String = "",
    val connected: Boolean = false,
    val rssi: Int = 0,
    val ip: String = "",
    val ap: String = "",
)

@Serializable
data class HubInfo(
    val name: String = "",
    val fw: String = "",
    val mac: String = "",
    val configured: Boolean = false,
    val pairing: Boolean = false,
    /** SHA-256 of the hub's HTTPS certificate, pinned at pairing. */
    val tls: String = "",
)

@Serializable
data class EventsResponse(val events: List<HubEventDto> = emptyList())

@Serializable
data class HubEventDto(
    val id: Long,
    val type: String,
    val active: Boolean,
    val value: Double = 0.0,
    val ago: Long = 0,
    val time: Long? = null,
)

/** An event with an absolute time, computed when it was fetched. */
data class HubEvent(val id: Long, val type: String, val active: Boolean, val value: Double, val atMillis: Long)

@Serializable
data class PairResponse(val token: String = "", val mac: String = "", val tls: String = "", val error: String? = null)

/** How the phone currently reaches the hub. */
enum class Route { HOME_NETWORK, HUB_WIFI, REMOTE }

sealed interface Link {
    /** No hub saved yet: the user has to pair. */
    data object NotPaired : Link
    data object Connecting : Link
    data class Online(val route: Route, val base: String) : Link
    data class Offline(val reason: String?) : Link
    /** The saved token was rejected (hub reset or token removed): pair again. */
    data object Unauthorized : Link
    data object Demo : Link
}

/** A device read from Google Home, as shown in the app and sent to the hub's OLED. */
data class HomeDevice(
    val id: String,
    val name: String,
    val room: String?,
    val kind: Kind,
    val on: Boolean?,
    val online: Boolean,
) {
    enum class Kind { LIGHT, PLUG, SWITCH, SENSOR, THERMOSTAT, OTHER }
}
