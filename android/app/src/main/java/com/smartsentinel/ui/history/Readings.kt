package com.smartsentinel.ui.history

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.smartsentinel.R
import com.smartsentinel.ui.home.pmLevel
import java.text.SimpleDateFormat
import java.util.Date

/**
 * Building blocks for showing readings, taken from Google's Pixel Weather (M3 Expressive): a row of
 * hourly values that reads without a chart, and low–high day ranges like its 10-day forecast.
 * Numbers that change use tabular figures (M3 typography: "where values may change often") so they
 * don't shift sideways; a status is always an icon plus words, never colour alone.
 */
fun TextStyle.tabular() = merge(TextStyle(fontFeatureSettings = "tnum"))

/** Small header at the top of a card: icon and label, as on Pixel Weather's detail cards. */
@Composable
fun CardHeader(icon: ImageVector, text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Short status in words with an icon: "Normal", "Too high", or the PM2.5 level. */
@Composable
fun statusText(metric: Metric, v: Double, range: ClosedFloatingPointRange<Double>?): String =
    if (metric == Metric.PM) stringResource(pmLevel(v))
    else when (metric.level(v, range)) {
        Level.NORMAL -> stringResource(R.string.metric_short_normal)
        Level.HIGH -> stringResource(R.string.metric_short_high)
        Level.LOW -> stringResource(R.string.metric_short_low)
    }

@Composable
fun StatusLine(metric: Metric, v: Double, range: ClosedFloatingPointRange<Double>?, text: String = statusText(metric, v, range), style: TextStyle = MaterialTheme.typography.titleMedium) {
    val ok = metric.level(v, range) == Level.NORMAL
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (ok) Icons.Filled.CheckCircle else Icons.Filled.Warning, contentDescription = null,
            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(text, style = style)
    }
}

private fun pattern(skeleton: String) =
    SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(java.util.Locale.getDefault(), skeleton), java.util.Locale.getDefault())

/**
 * The last hours as a row of values, newest ("Now") at the end, like Pixel Weather's hourly card but
 * looking back. The row always opens on "Now" and is scrolled back in time by hand: reverseLayout puts
 * the newest item at the end edge, and the row jumps back to it whenever a newer hour arrives (a keyed
 * list otherwise keeps the old first item in view, which left the row showing the morning).
 * The side padding matches the card's 16dp content inset so the first and last values sit as far from
 * the card edge as the header does. Values outside the normal range use the error colour and an icon.
 */
@Composable
fun HourlyRow(metric: Metric, hours: List<Bucket>, range: ClosedFloatingPointRange<Double>?, modifier: Modifier = Modifier) {
    val fmt = remember(LocalConfiguration.current) { pattern("j") }
    val now = stringResource(R.string.now)
    val items = remember(hours) { hours.asReversed() }
    val list = rememberLazyListState()
    LaunchedEffect(items.firstOrNull()?.start) { list.scrollToItem(0) }
    LazyRow(
        state = list,
        modifier = modifier.fillMaxWidth(),
        reverseLayout = true,
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items, key = { it.start }) { b ->
            val bad = metric.level(b.avg, range) != Level.NORMAL
            val label = if (b === items.first()) now else fmt.format(Date(b.start * 1000))
            val value = metric.format(b.avg)
            Column(
                Modifier.widthIn(min = 56.dp).clearAndSetSemantics { contentDescription = "$label $value ${metric.unit}" },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    value,
                    style = MaterialTheme.typography.titleMedium.tabular(),
                    color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(8.dp))
                if (bad) Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                else Spacer(Modifier.size(18.dp))
                Spacer(Modifier.height(8.dp))
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * One row per day: day name, lowest, a bar for the day's range placed on the week's overall range,
 * highest (the 10-day forecast pattern of Pixel Weather). Newest day first.
 */
@Composable
fun DailyRanges(metric: Metric, days: List<Bucket>, modifier: Modifier = Modifier) {
    if (days.isEmpty()) return
    val fmt = remember(LocalConfiguration.current) { pattern("EEEE") }
    val today = stringResource(R.string.today)
    val lo = days.minOf { it.min }
    val hi = days.maxOf { it.max }
    val span = (hi - lo).takeIf { it > 0 } ?: 1.0
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val fill = MaterialTheme.colorScheme.primary
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        days.asReversed().forEachIndexed { i, d ->
            val name = if (i == 0) today else fmt.format(Date(d.start * 1000))
            Row(
                Modifier.fillMaxWidth().clearAndSetSemantics {
                    contentDescription = "$name ${metric.format(d.min)}–${metric.format(d.max)} ${metric.unit}"
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(
                    metric.format(d.min), style = MaterialTheme.typography.bodyLarge.tabular(), textAlign = TextAlign.End,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(44.dp),
                )
                Canvas(Modifier.padding(horizontal = 12.dp).width(96.dp).height(8.dp)) {
                    val y = size.height / 2
                    val w = size.height
                    drawLine(track, Offset(w / 2, y), Offset(size.width - w / 2, y), strokeWidth = w, cap = StrokeCap.Round)
                    val usable = size.width - w
                    val a = w / 2 + usable * ((d.min - lo) / span).toFloat()
                    val b = w / 2 + usable * ((d.max - lo) / span).toFloat()
                    drawLine(fill, Offset(a, y), Offset(b, y), strokeWidth = w, cap = StrokeCap.Round)
                }
                Text(metric.format(d.max), style = MaterialTheme.typography.bodyLarge.tabular(), modifier = Modifier.width(44.dp))
            }
        }
    }
}
