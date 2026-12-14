package com.smartsentinel.ui.history

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.ui.graphics.vector.ImageVector
import com.smartsentinel.R
import com.smartsentinel.data.HistoryResponse
import com.smartsentinel.data.HubState

/**
 * One measured quantity with its own detail page. [col] / [outCol] are columns of /api/history rows
 * ([unix time, desk °C, desk %RH, outdoor PM2.5, outdoor °C, outdoor %RH]).
 */
enum class Metric(val key: String, val title: Int, val icon: ImageVector, val unit: String, val col: Int, val outCol: Int?, val decimals: Int) {
    TEMP("temp", R.string.temperature, Icons.Filled.Thermostat, "°C", 1, 4, 1),
    HUM("hum", R.string.humidity, Icons.Filled.WaterDrop, "%", 2, 5, 0),
    PM("pm", R.string.history_pm25, Icons.Filled.Air, "µg/m³", 3, null, 0);

    fun format(v: Double) = "%.${decimals}f".format(v)

    /** Latest reading from the live hub state. */
    fun current(s: HubState): Double? = when (this) {
        TEMP -> s.sensor.temperature
        HUM -> s.sensor.humidity
        PM -> s.air?.pm25
    }

    /** The range the hub does not alert on (temperature, humidity), or null. */
    fun normalRange(s: HubState): ClosedFloatingPointRange<Double>? = when (this) {
        TEMP -> s.thresholds.tempLow..s.thresholds.tempHigh
        HUM -> s.thresholds.humLow..s.thresholds.humHigh
        PM -> null
    }

    /** A reference line: Thailand's 24-hour PM2.5 standard, 37.5 µg/m³ (Pollution Control Department, 2023). */
    val limit: Double? get() = if (this == PM) 37.5 else null

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key } ?: TEMP
    }
}

/** One series of a metric: x = minutes since [t0] (the first row), y = value; gaps are skipped. */
class MetricSeries(val t0: Long, val xs: List<Double>, val ys: List<Double>) {
    val isEmpty get() = ys.isEmpty()
}

fun HistoryResponse.series(col: Int): MetricSeries {
    val t0 = points.firstOrNull()?.getOrNull(0)?.toLong() ?: 0L
    val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
    for (p in points) {
        val t = p.getOrNull(0) ?: continue
        val v = p.getOrNull(col) ?: continue
        xs += (t.toLong() - t0) / 60.0
        ys += v
    }
    return MetricSeries(t0, xs, ys)
}
