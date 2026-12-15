package com.smartsentinel.ui.history

import com.smartsentinel.ui.components.segmentedItemColors
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Park
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartsentinel.R
import com.smartsentinel.data.HistoryResponse
import com.smartsentinel.ui.Nav
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.components.AppScaffold
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Detail page for one reading, laid out like Pixel Weather's detail screen (Google, M3 Expressive):
 * the value now as the one large focal point with its status in words, then a connected button group
 * to switch the period (M3: connected groups replace segmented buttons), then the period itself
 * (hours as a row of values, days as low–high ranges), then highest, lowest and average.
 */
@Composable
fun HistoryScreen(vm: SentinelViewModel, nav: Nav, metricKey: String) {
    val metric = Metric.of(metricKey)
    val state by vm.state.collectAsStateWithLifecycle()
    var week by rememberSaveable { mutableStateOf(false) }
    var data by remember { mutableStateOf<HistoryResponse?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(week) {
        loading = true
        val r = vm.history(if (week) 168 else 24)
        failed = r == null
        data = r
        loading = false
    }
    val st = state
    val range = st?.let { metric.normalRange(it) }
    val main = remember(data, week) { data?.buckets(metric.col, daily = week) }
    val outside = remember(data, week) { metric.outCol?.let { data?.buckets(it, daily = week) } }
    val series = remember(data) { data?.series(metric.col) }

    AppScaffold(title = stringResource(metric.title), onBack = nav::back) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val value = st?.let { metric.current(it) }
                Column(Modifier.padding(top = 8.dp)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(value?.let { metric.format(it) } ?: "--", style = MaterialTheme.typography.displayLargeEmphasized.tabular())
                        Text(metric.unit, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(start = 4.dp, bottom = 10.dp))
                    }
                    if (value != null) StatusLine(metric, value, range, longStatus(metric, value, range))
                }

                PeriodButtons(week) { week = it }

                when {
                    loading && main == null -> Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
                    main.isNullOrEmpty() -> Text(
                        stringResource(if (failed) R.string.history_failed else R.string.history_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> {
                        val inside = if (metric == Metric.PM) R.string.history_outside else R.string.history_desk
                        PeriodCard(if (metric == Metric.PM) Icons.Filled.Park else Icons.Filled.Home, stringResource(inside)) {
                            if (week) DailyRanges(metric, main, Modifier.padding(horizontal = 16.dp)) else HourlyRow(metric, main, range)
                        }
                        if (!outside.isNullOrEmpty()) PeriodCard(Icons.Filled.Park, stringResource(R.string.history_outside)) {
                            if (week) DailyRanges(metric, outside, Modifier.padding(horizontal = 16.dp)) else HourlyRow(metric, outside, null)
                        }
                        series?.takeIf { !it.isEmpty }?.let { Summary(metric, it, week) }
                    }
                }
            }
        }
    }
}

/** The status sentence with the user's own range, e.g. "Normal · alert below 18 or above 30 °C". */
@Composable
private fun longStatus(metric: Metric, v: Double, range: ClosedFloatingPointRange<Double>?): String {
    if (metric == Metric.PM || range == null) return statusText(metric, v, range)
    val a = metric.format(range.start); val b = metric.format(range.endInclusive)
    return when (metric.level(v, range)) {
        Level.HIGH -> stringResource(R.string.metric_above, a, b, metric.unit)
        Level.LOW -> stringResource(R.string.metric_below, a, b, metric.unit)
        Level.NORMAL -> stringResource(R.string.metric_normal, a, b, metric.unit)
    }
}

/** 24 hours / 7 days as a connected button group of toggle buttons (single select). */
@Composable
private fun PeriodButtons(week: Boolean, onChange: (Boolean) -> Unit) {
    val labels = listOf(R.string.history_24h, R.string.history_7d)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        labels.forEachIndexed { i, label ->
            ToggleButton(
                checked = week == (i == 1),
                onCheckedChange = { onChange(i == 1) },
                shapes = if (i == 0) ButtonGroupDefaults.connectedLeadingButtonShapes() else ButtonGroupDefaults.connectedTrailingButtonShapes(),
                modifier = Modifier.weight(1f).semantics { role = Role.RadioButton },
            ) { Text(stringResource(label)) }
        }
    }
}

@Composable
private fun PeriodCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceBright), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 16.dp)) {
            CardHeader(icon, title, Modifier.padding(horizontal = 16.dp))
            Spacer(Modifier.height(16.dp))
            content()  // the hourly row pads itself so it can scroll to the card edge
        }
    }
}

/** Highest, lowest and average over the shown period, with the time of each extreme (annotations). */
@Composable
private fun Summary(metric: Metric, s: MetricSeries, week: Boolean) {
    val fmt = remember(week) { SimpleDateFormat(if (week) "EEE HH:mm" else "HH:mm", Locale.getDefault()) }
    fun time(i: Int) = fmt.format(Date((s.t0 + (s.xs[i] * 60).toLong()) * 1000))
    val hi = s.ys.indices.maxBy { s.ys[it] }
    val lo = s.ys.indices.minBy { s.ys[it] }
    data class Row3(val icon: androidx.compose.ui.graphics.vector.ImageVector, val label: String, val value: String, val at: String?)
    val rows = listOf(
        Row3(Icons.Filled.ArrowUpward, stringResource(R.string.metric_highest), metric.format(s.ys[hi]) + " " + metric.unit, time(hi)),
        Row3(Icons.Filled.ArrowDownward, stringResource(R.string.metric_lowest), metric.format(s.ys[lo]) + " " + metric.unit, time(lo)),
        Row3(Icons.Filled.Functions, stringResource(R.string.metric_average), metric.format(s.ys.average()) + " " + metric.unit, null),
    )
    Column {
        rows.forEachIndexed { i, r ->
            SegmentedListItem(
                colors = segmentedItemColors(),
                shapes = ListItemDefaults.segmentedShapes(i, rows.size),
                modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
                leadingContent = { Icon(r.icon, contentDescription = null) },
                supportingContent = r.at?.let { { Text(stringResource(R.string.metric_at, it)) } },
                trailingContent = { Text(r.value, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface) },
            ) { Text(r.label) }
        }
    }
}
