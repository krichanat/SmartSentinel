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

/** How a value compares with what is normal for it; the UI pairs each with an icon and words. */
enum class Level { NORMAL, HIGH, LOW }

fun Metric.level(v: Double, range: ClosedFloatingPointRange<Double>?): Level = when {
    this == Metric.PM -> if (v > 37.5) Level.HIGH else Level.NORMAL
    range == null -> Level.NORMAL
    v > range.endInclusive -> Level.HIGH
    v < range.start -> Level.LOW
    else -> Level.NORMAL
}

/** Readings grouped into one period (an hour or a day): [start] in unix seconds. */
@androidx.compose.runtime.Immutable
data class Bucket(val start: Long, val avg: Double, val min: Double, val max: Double)

/**
 * Groups one column of the history into local hours or local days, oldest first. Hours are shown as a
 * row of values and days as low–high ranges (the hourly and 10-day patterns of Google's Pixel Weather).
 */
fun HistoryResponse.buckets(col: Int, daily: Boolean): List<Bucket> {
    val zone = java.time.ZoneId.systemDefault()
    val groups = LinkedHashMap<Long, MutableList<Double>>()
    for (p in points) {
        val t = p.getOrNull(0)?.toLong() ?: continue
        val v = p.getOrNull(col) ?: continue
        val key = if (daily) java.time.Instant.ofEpochSecond(t).atZone(zone).toLocalDate().atStartOfDay(zone).toEpochSecond()
        else t - Math.floorMod(t + zone.rules.getOffset(java.time.Instant.ofEpochSecond(t)).totalSeconds, 3600L)
        groups.getOrPut(key) { ArrayList() } += v
    }
    return groups.map { (k, vs) -> Bucket(k, vs.average(), vs.min(), vs.max()) }
}

/** Change over the last hour (latest reading minus the one about 60 minutes before), or null. */
fun HistoryResponse.hourChange(col: Int): Double? {
    val rows = points.mapNotNull { p -> val t = p.getOrNull(0); val v = p.getOrNull(col); if (t != null && v != null) t.toLong() to v else null }
    val last = rows.lastOrNull() ?: return null
    val before = rows.lastOrNull { it.first <= last.first - 3300 } ?: return null
    if (last.first - before.first > 5400) return null
    return last.second - before.second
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
