package com.smartsentinel.data

import androidx.compose.runtime.Immutable

import kotlinx.serialization.Serializable

/** JSON the hub returns from /api/state (see firmware/sentinel-hub, fillState()). */
@Serializable
@Immutable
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
    val display: Display = Display(),
    val weather: Weather = Weather(),
    /** Outdoor PM2.5 at the weather place (Open-Meteo air quality); null until the first reading. */
    val air: Air? = null,
    val iqair: IqAir = IqAir(),
    val openaq: OpenAq = OpenAq(),
    val matter: MatterInfo = MatterInfo(),
    /** Points stored for the history charts (one every 5 minutes, up to 7 days). */
    val historyPoints: Int = 0,
    /** Worker host the hub is linked to, or empty; the app uses it to reach the hub from anywhere. */
    val cloudHost: String = "",
    /** The Google Home devices the hub knows, with the names given on the hub. */
    val ghome: List<HubHomeName> = emptyList(),
    /** A device switch from the hub's screen for the app to run through Google Home, while the hub waits. */
    val cmd: HubCommand? = null,
)

/** A Google Home device as the hub has it: [alias] is the name given on the hub ("" = none). */
@Serializable
@Immutable
data class HubHomeName(val id: String = "", val alias: String = "")

/** "Turn [on] device [id]", chosen on the hub's screen; the app reports back with the same [seq]. */
@Serializable
@Immutable
data class HubCommand(val seq: Long = 0, val id: String = "", val on: Boolean = false)

/** Outdoor air: [pm25] in µg/m³ for this hour, [aqi] the US AQI, [age] seconds since it was fetched. */
@Serializable
@Immutable
data class Air(val pm25: Double = 0.0, val aqi: Int = -1, val age: Int = 0, val source: String = "", val city: String = "", val state: String = "", val country: String = "", val provider: String = "")

/** IQAir on the hub: whether a key is saved (the key itself is never sent back), its last problem, and the city picked ([city] empty = nearest). */
@Serializable
data class IqAir(val key: Boolean = false, val error: String? = null, val country: String = "", val state: String = "", val city: String = "")

/** OpenAQ on the hub: whether a key is saved, the last problem, and the station chosen ([sensor] 0 = nearest). */
@Serializable
data class OpenAq(val key: Boolean = false, val error: String? = null, val sensor: Long = 0, val name: String = "")

/** An OpenAQ station with PM2.5 near the weather place: [dist] in metres, [age] seconds since it last reported (-1 unknown). */
@Serializable
data class OaStation(val sensor: Long = 0, val name: String = "", val provider: String = "", val dist: Int = 0, val age: Long = -1)

@Serializable
data class OaList(val items: List<OaStation> = emptyList(), val error: String? = null)

/** One IQAir list from the hub (countries, states or cities), or the error IQAir gave. */
@Serializable
data class IqList(val items: List<String> = emptyList(), val error: String? = null)

/**
 * The hub as a Matter device (Google Home). [code] (11 digits) and [qr] (a link whose data= part is the
 * QR payload "MT:...") are only sent while it is not in a home yet.
 */
@Serializable
@Immutable
data class MatterInfo(
    val running: Boolean = false,
    val commissioned: Boolean = false,
    val online: Boolean = false,
    val code: String? = null,
    val qr: String? = null,
) {
    /** The "MT:..." setup payload, for Google's commissioning screen. */
    val payload: String? get() = qr?.substringAfter("data=", "")?.replace("%3A", ":")?.ifEmpty { null }
}

/** GET /api/history: rows of [unix time, desk °C, desk %RH, outdoor PM2.5, outdoor °C, outdoor %RH], nulls for gaps. */
@Serializable
@Immutable
data class HistoryResponse(val interval: Int = 300, val points: List<List<Double?>> = emptyList())

/**
 * Weather the hub shows on its main page (Open-Meteo). [auto] = place found from the home's public IP;
 * otherwise [lat]/[lon]/[place] were chosen in the app. [temp] is null until the first reading.
 * [code] is the WMO weather code.
 */
@Serializable
@Immutable
data class Weather(
    val on: Boolean = true,
    val auto: Boolean = true,
    val place: String = "",
    val lat: Double? = null,
    val lon: Double? = null,
    val temp: Double? = null,
    val code: Int = -1,
    val day: Boolean = true,
    val age: Int? = null,
)

/**
 * The hub's OLED. [pageSeconds] 0 = pages change only with BOOT or the app; [sleepSeconds] 0 = never sleeps.
 * [light] is the raw light-sensor reading (0..4095) and [cal] maps readings to brightness (1..255).
 */
@Serializable
@Immutable
data class Display(
    /** Seconds to hold the light sensor on a page to open the power menu, and to hold there to confirm. */
    val powerHold: Int = 3,
    val powerConfirm: Int = 3,
    /** In the power menu a hand closer than this to the distance sensor confirms, like holding the light sensor. */
    val powerTofMm: Int = 200,
    val pageSeconds: Int = 4,
    val page: Int = 0,
    val on: Boolean = true,
    val sleepSeconds: Int = 60,
    val wakeMm: Int = 100,
    /** A hand held in front of the distance sensor this long turns the screen off; 0 = never. */
    val handOffSeconds: Int = 2,
    /** Seconds after the clock on the main page. */
    val seconds: Boolean = false,
    /** Waking from off/AOD shows the main page; false = the page the screen slept on. */
    val wakeToMain: Boolean = true,
    /** OLED burn-in guard: the picture drifts by a pixel every 2 minutes. */
    val pixelShift: Boolean = true,
    /** The distance sensor may wake the screen only between these minutes of the day; equal = all day. */
    val tofFrom: Int = 0,
    val tofTo: Int = 0,
    val autoBrightness: Boolean = true,
    val brightness: Int = 200,
    val current: Int = 200,
    val light: Int = 0,
    val tof: Boolean = false,
    val distance: Int = -1,
    val cal: List<CalPoint> = emptyList(),
    /** A finger on the light sensor works like the BOOT button. */
    val tap: Boolean = true,
    /** Always-on display instead of switching the panel off; [aodItems] uses the AOD_* bits. */
    val aod: Boolean = false,
    val aodItems: Int = 0x0F,
    val aodActive: Boolean = false,
    /** AOD allowed between these minutes of the day; equal = all day. */
    val aodFrom: Int = 0,
    val aodTo: Int = 0,
    /** AOD switches off after this many seconds; 0 = stays. */
    val aodSeconds: Int = 0,
) {
    companion object {
        const val AOD_TIME = 1
        const val AOD_TEMP = 2
        const val AOD_HUM = 4
        const val AOD_ALERTS = 8
        const val AOD_STATUS = 16
    }
}

@Serializable
@Immutable
data class CalPoint(val light: Int, val b: Int)

@Serializable
@Immutable
data class Sensor(
    val temperature: Double? = null,
    val humidity: Double? = null,
    val age: Long = -1,
    val ok: Boolean = false,
)

@Serializable
@Immutable
data class HubOutput(
    val id: String,
    val name: String,
    val on: Boolean,
    val color: String? = null,
    val gpio: Int? = null,
)

@Serializable
@Immutable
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
@Immutable
data class Thresholds(
    val enabled: Boolean = true,
    val tempHigh: Double = 35.0,
    val tempLow: Double = 15.0,
    val humHigh: Double = 80.0,
    val humLow: Double = 25.0,
    /** Blink the hub's RGB light red while an alert is active. */
    val light: Boolean = true,
)

@Serializable
@Immutable
data class Wifi(
    val ssid: String = "",
    val connected: Boolean = false,
    val rssi: Int = 0,
    val ip: String = "",
    val ap: String = "",
)

@Serializable
@Immutable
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
@Immutable
data class EventsResponse(val events: List<HubEventDto> = emptyList())

@Serializable
@Immutable
data class HubEventDto(
    val id: Long,
    val type: String,
    val active: Boolean,
    val value: Double = 0.0,
    val ago: Long = 0,
    val time: Long? = null,
)

/** An event with an absolute time, computed when it was fetched. */
@Immutable
data class HubEvent(val id: Long, val type: String, val active: Boolean, val value: Double, val atMillis: Long)

@Serializable
@Immutable
data class PairResponse(val token: String = "", val mac: String = "", val tls: String = "", val error: String? = null)

/** How the phone currently reaches the hub. */
/** How the app reaches the hub. CLOUD goes through the Cloudflare Worker the hub keeps a socket open to. */
enum class Route { HOME_NETWORK, HUB_WIFI, REMOTE, CLOUD }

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
@Immutable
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
