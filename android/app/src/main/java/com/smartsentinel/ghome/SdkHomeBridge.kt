package com.smartsentinel.ghome

import android.content.Context
import android.util.Log
import androidx.activity.ComponentActivity
import com.google.home.ConnectivityState
import com.google.home.DeviceType
import com.google.home.FactoryRegistry
import com.google.home.ForcePermissionFlow
import com.google.home.Home
import com.google.home.HomeClient
import com.google.home.HomeConfig
import com.google.home.HomeException
import com.google.home.PermissionsState
import com.google.home.matter.standard.AirPurifierDevice
import com.google.home.matter.standard.AirQualitySensorDevice
import com.google.home.matter.standard.ColorTemperatureLightDevice
import com.google.home.matter.standard.ContactSensorDevice
import com.google.home.matter.standard.DimmableLightDevice
import com.google.home.matter.standard.DimmablePlugInUnitDevice
import com.google.home.matter.standard.ExtendedColorLightDevice
import com.google.home.matter.standard.FanDevice
import com.google.home.matter.standard.GenericSwitchDevice
import com.google.home.matter.standard.HumiditySensorDevice
import com.google.home.matter.standard.OccupancySensorDevice
import com.google.home.matter.standard.OnOff
import com.google.home.matter.standard.OnOffLightDevice
import com.google.home.matter.standard.OnOffLightSwitchDevice
import com.google.home.matter.standard.OnOffPluginUnitDevice
import com.google.home.matter.standard.RoomAirConditionerDevice
import com.google.home.matter.standard.TemperatureSensorDevice
import com.google.home.matter.standard.ThermostatDevice
import com.smartsentinel.data.HomeDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * [GoogleHomeBridge] backed by the Google Home APIs for Android (1.12). It lists every device in the
 * Google Home the user allowed (Matter devices and "Works with Google Home" cloud devices alike) and
 * switches the ones that have the Matter OnOff trait.
 *
 * Access is per app: the first time, [connect] shows Google's consent screen where the user picks the
 * account and the home. Google keeps that grant, so later launches go straight to [GoogleHomeBridge.Status.READY].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SdkHomeBridge(context: Context, private val scope: CoroutineScope) : GoogleHomeBridge {

    // Only the types and traits listed here are decoded; anything else shows up as an unknown type.
    private val registry = FactoryRegistry(
        traits = listOf(OnOff),
        types = listOf(
            OnOffLightDevice, DimmableLightDevice, ColorTemperatureLightDevice, ExtendedColorLightDevice,
            OnOffPluginUnitDevice, DimmablePlugInUnitDevice, OnOffLightSwitchDevice, GenericSwitchDevice,
            ThermostatDevice, RoomAirConditionerDevice, FanDevice, AirPurifierDevice,
            TemperatureSensorDevice, HumiditySensorDevice, ContactSensorDevice, OccupancySensorDevice, AirQualitySensorDevice,
        ),
    )

    private val client: HomeClient = Home.getClient(
        context.applicationContext,
        homeConfig = HomeConfig(coroutineContext = Dispatchers.IO, factoryRegistry = registry),
    )

    override val status = MutableStateFlow(GoogleHomeBridge.Status.NOT_SET_UP)

    /** The OnOff trait of each switchable device, by device id, from the latest update. */
    @Volatile private var switches: Map<String, OnOff> = emptyMap()

    init {
        scope.launch {
            client.hasPermissions()
                .catch { e -> Log.w(TAG, "hasPermissions", e); status.value = GoogleHomeBridge.Status.ERROR }
                .collect { state ->
                    status.value = when (state) {
                        PermissionsState.GRANTED -> GoogleHomeBridge.Status.READY
                        PermissionsState.NOT_GRANTED -> GoogleHomeBridge.Status.NEEDS_PERMISSION
                        PermissionsState.PERMISSIONS_STATE_UNAVAILABLE -> GoogleHomeBridge.Status.ERROR
                        else -> return@collect // still starting up
                    }
                }
        }
    }

    override val devices: StateFlow<List<HomeDevice>> = status
        .flatMapLatest { if (it == GoogleHomeBridge.Status.READY) liveDevices() else flowOf(emptyList()) }
        .catch { e -> Log.w(TAG, "devices", e); emit(emptyList()) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Devices with their room names; re-emits whenever a device, its state or a room changes. */
    private fun liveDevices() = combine(client.devices(), client.rooms()) { devices, rooms -> devices to rooms.associate { it.id to it.name } }
        .flatMapLatest { (devices, roomNames) ->
            if (devices.isEmpty()) flowOf(emptyList())
            else combine(devices.map { d -> d.types().map { types -> Row(d.id.id, d.name, roomNames[d.roomId], types) } }) { rows ->
                switches = rows.mapNotNull { r -> r.onOff?.let { r.id to it } }.toMap()
                rows.map { it.toModel() }.sortedWith(compareBy({ it.room ?: "￿" }, { it.name }))
            }
        }

    private class Row(val id: String, val name: String, val room: String?, types: Set<DeviceType>) {
        val primary = types.firstOrNull { it.metadata.isPrimaryType } ?: types.firstOrNull()
        val onOff = types.firstNotNullOfOrNull { t -> t.traits().filterIsInstance<OnOff>().firstOrNull() }

        fun toModel(): HomeDevice {
            val conn = primary?.metadata?.sourceConnectivity?.connectivityState
            return HomeDevice(
                id = id,
                name = name,
                room = room,
                kind = kindOf(primary),
                on = onOff?.onOff,
                // Google's guidance: treat PARTIALLY_ONLINE as online.
                online = conn == ConnectivityState.ONLINE || conn == ConnectivityState.PARTIALLY_ONLINE,
            )
        }
    }

    override suspend fun setOn(id: String, on: Boolean) {
        val trait = switches[id] ?: return
        try {
            if (on) trait.on() else trait.off()
        } catch (e: HomeException) {
            Log.w(TAG, "setOn $id", e)
        }
    }

    override fun attach(activity: ComponentActivity) = client.registerActivityResultCallerForPermissions(activity)

    override suspend fun connect() {
        try {
            client.requestPermissions(ForcePermissionFlow.FORCE_LAUNCH)
        } catch (e: HomeException) {
            Log.w(TAG, "requestPermissions", e)
        }
    }

    companion object {
        private const val TAG = "SdkHomeBridge"

        private fun kindOf(t: DeviceType?): HomeDevice.Kind = when (t?.factory) {
            OnOffLightDevice, DimmableLightDevice, ColorTemperatureLightDevice, ExtendedColorLightDevice -> HomeDevice.Kind.LIGHT
            OnOffPluginUnitDevice, DimmablePlugInUnitDevice -> HomeDevice.Kind.PLUG
            OnOffLightSwitchDevice, GenericSwitchDevice -> HomeDevice.Kind.SWITCH
            ThermostatDevice, RoomAirConditionerDevice -> HomeDevice.Kind.THERMOSTAT
            TemperatureSensorDevice, HumiditySensorDevice, ContactSensorDevice, OccupancySensorDevice, AirQualitySensorDevice -> HomeDevice.Kind.SENSOR
            else -> HomeDevice.Kind.OTHER
        }
    }
}
