package com.smartsentinel.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.smartsentinel.SentinelApp
import com.smartsentinel.data.Thresholds
import com.smartsentinel.service.MonitorService
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * One view model for the whole app: the screens all show the same hub, so they share its state.
 * Actions run in viewModelScope; failures are sent to [messages] as error keys for a snackbar.
 */
class SentinelViewModel(app: Application) : AndroidViewModel(app) {
    private val sentinel = app as SentinelApp
    val repo = sentinel.repository
    private val store = sentinel.settings

    val settings = repo.settings
    val link = repo.link
    val state = repo.state
    val events = repo.events
    val discovered = repo.discovered
    val home = repo.home

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private fun launchAct(block: suspend () -> String?) = viewModelScope.launch { block()?.let { _messages.send(it) } }

    fun setOutput(id: String, on: Boolean? = null, color: String? = null) = launchAct { repo.setOutput(id, on, color) }
    fun setThresholds(t: Thresholds) = launchAct { repo.setThresholds(t) }
    // The Tap button's gestures go out one at a time, in order.
    private val gestures = Channel<Int>(Channel.UNLIMITED).also { ch ->
        viewModelScope.launch {
            for (g in ch) when {
                g > 0 -> repo.tap(g)
                g == HOLD_START -> repo.hold("start")
                g == HOLD_END -> repo.hold("end")
                else -> repo.hold("repeat")
            }
        }
    }
    /** [n] taps on the hub's light sensor, as the Tap button counted them. */
    fun tap(n: Int) { gestures.trySend(n) }
    /** The Tap button held: [first] when it becomes a hold, then every 0.5 s. */
    fun hold(first: Boolean) { gestures.trySend(if (first) HOLD_START else HOLD_REPEAT) }
    /** The Tap button let go after a hold. */
    fun holdEnd() { gestures.trySend(HOLD_END) }

    /** Sends hub screen settings, e.g. display("sleepSeconds" to 30). */
    fun display(vararg fields: Pair<String, Any>) = launchAct {
        repo.setDisplay(buildJsonObject {
            fields.forEach { (k, v) ->
                when (v) {
                    is Boolean -> put(k, v)
                    is Number -> put(k, v)
                    else -> put(k, v.toString())
                }
            }
        })
    }
    fun cameraControl(query: String) = launchAct { repo.cameraControl(query) }
    /** Sends voice settings or commands, e.g. voice("on" to true), voice("enroll" to true, "spot" to 2). */
    fun voice(vararg fields: Pair<String, Any>) = launchAct {
        repo.setVoice(buildJsonObject {
            fields.forEach { (k, v) ->
                when (v) {
                    is Boolean -> put(k, v)
                    is Number -> put(k, v)
                    else -> put(k, v.toString())
                }
            }
        })
    }
    /** Voice status polled while collected (live microphone level). */
    fun voiceLive() = repo.voiceLive()
    fun setHomeDevice(id: String, on: Boolean) = viewModelScope.launch { repo.setHomeDevice(id, on) }
    /** The name the hub shows and listens for ("" = Google Home's name). */
    fun setHomeAlias(id: String, name: String) = launchAct { repo.setHomeAlias(id, name) }
    fun connectHome() = viewModelScope.launch { repo.home.value.connect() }
    suspend fun snapshot(): Bitmap? = repo.snapshot()

    /** The hub's OLED, frame by frame, while something collects it (the hub screen settings). */
    fun oledFrames() = repo.oledFrames()
    suspend fun history(hours: Int) = repo.history(hours)

    private val _day = kotlinx.coroutines.flow.MutableStateFlow<com.smartsentinel.data.HistoryResponse?>(null)
    /** The last 24 hours, for the small charts on the dashboard. */
    val day: kotlinx.coroutines.flow.StateFlow<com.smartsentinel.data.HistoryResponse?> = _day
    fun refreshDay() = viewModelScope.launch { repo.history(24)?.let { _day.value = it } }
    fun cameraFrames() = repo.cameraFrames()

    /** Calls [done] with null on success or an error key. */
    fun pair(host: String, code: String, done: (String?) -> Unit) = viewModelScope.launch { done(repo.pair(host, code)) }

    fun forget() = viewModelScope.launch { repo.forget() }
    fun setDemo(on: Boolean) = viewModelScope.launch { repo.setDemo(on) }
    fun setHomeHost(v: String) = viewModelScope.launch { store.setHomeHost(v) }
    fun setRemoteHost(v: String) = viewModelScope.launch { store.setRemoteHost(v) }
    fun setAlerts(v: Boolean) = viewModelScope.launch { store.setAlerts(v) }

    fun setMonitor(v: Boolean) = viewModelScope.launch {
        store.setMonitor(v)
        if (v) MonitorService.start(getApplication()) else MonitorService.stop(getApplication())
    }
}

private const val HOLD_START = -1
private const val HOLD_REPEAT = -2
private const val HOLD_END = -3
