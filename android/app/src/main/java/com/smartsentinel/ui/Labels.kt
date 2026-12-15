package com.smartsentinel.ui

import android.content.Context
import com.smartsentinel.R

/** Localised text for hub event types (shared by the alerts screen and notifications). */
fun eventTitle(context: Context, type: String, active: Boolean): String = context.getString(
    when (type) {
        "temp_high" -> if (active) R.string.ev_temp_high else R.string.ev_temp_high_clear
        "temp_low" -> if (active) R.string.ev_temp_low else R.string.ev_temp_low_clear
        "hum_high" -> if (active) R.string.ev_hum_high else R.string.ev_hum_high_clear
        "hum_low" -> if (active) R.string.ev_hum_low else R.string.ev_hum_low_clear
        "sensor_fault" -> if (active) R.string.ev_sensor_fault else R.string.ev_sensor_ok
        "camera_offline" -> if (active) R.string.ev_camera_offline else R.string.ev_camera_online
        "paired" -> R.string.ev_paired
        "auth_lock" -> R.string.ev_auth_lock
        else -> R.string.ev_unknown
    }
)

/** Second line of an event; empty when there is nothing to add (a fault that has cleared needs no advice). */
fun eventBody(context: Context, type: String, value: Double, active: Boolean = true): String = when (type) {
    "temp_high", "temp_low" -> context.getString(R.string.ev_value_temp, value)
    "hum_high", "hum_low" -> context.getString(R.string.ev_value_hum, value)
    "sensor_fault" -> if (active) context.getString(R.string.ev_body_sensor) else ""
    "camera_offline" -> if (active) context.getString(R.string.ev_body_camera) else ""
    "paired" -> context.getString(R.string.ev_body_paired)
    "auth_lock" -> context.getString(R.string.ev_body_auth_lock)
    else -> ""
}

/** Short label for an active alert key from /api/state. */
fun alertLabel(context: Context, key: String): String = eventTitle(context, key, true)
