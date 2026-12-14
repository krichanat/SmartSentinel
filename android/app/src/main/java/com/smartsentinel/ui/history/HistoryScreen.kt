package com.smartsentinel.ui.history

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Functions
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.smartsentinel.R
import com.smartsentinel.data.HistoryResponse
import com.smartsentinel.ui.Nav
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.components.AppScaffold
import com.smartsentinel.ui.components.containerTransform
import com.smartsentinel.ui.home.pmLevel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Detail page for one metric, opened from its card on the dashboard (container transform).
 * Top to bottom, following the Material data-visualization guidance: the current value as the focal
 * point (emphasized type), a plain-language status with an icon (never colour alone), the time-range
 * data control, the legend above the chart (mobile), the chart, then the key points annotated in
 * words: highest and lowest with their times, and the average.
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
        if (r != null) data = r
        loading = false
    }
    val st = state
    val main = data?.series(metric.col)
    val outside = metric.outCol?.let { data?.series(it) }
    val primary = MaterialTheme.colorScheme.primary
    val neutral = MaterialTheme.colorScheme.onSurfaceVariant
    val mainLabel = stringResource(if (metric == Metric.PM) R.string.history_outside else R.string.history_desk)
    val outLabel = stringResource(R.string.history_outside)

    AppScaffold(title = stringResource(metric.title), onBack = nav::back, modifier = Modifier.containerTransform("metric-${metric.key}")) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (st != null) CurrentValue(metric, metric.current(st), metric.normalRange(st))

                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(R.string.history_24h, R.string.history_7d).forEachIndexed { i, label ->
                        SegmentedButton(
                            selected = week == (i == 1),
                            onClick = { week = i == 1 },
                            shape = SegmentedButtonDefaults.itemShape(i, 2),
                        ) { Text(stringResource(label)) }
                    }
                }

                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        when {
                            main == null && loading -> Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) { ContainedLoadingIndicator() }
                            main == null || main.isEmpty -> Text(
                                stringResource(if (failed) R.string.history_failed else R.string.history_empty),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            else -> {
                                val lines = listOfNotNull(
                                    ChartLine(main, primary, mainLabel, emphasized = true),
                                    outside?.takeIf { !it.isEmpty }?.let { ChartLine(it, neutral, outLabel, emphasized = false) },
                                )
                                if (lines.size > 1) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                                        lines.forEach { LegendItem(it) }
                                    }
                                }
                                MetricChart(
                                    lines = lines,
                                    metric = metric,
                                    week = week,
                                    normalRange = st?.let { metric.normalRange(it) },
                                    rangeLabel = stringResource(R.string.metric_range_label),
                                    limit = metric.limit,
                                    limitLabel = stringResource(R.string.metric_limit_label),
                                )
                                Spacer(Modifier.height(8.dp))
                                Text(stringResource(R.string.metric_hold_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }

                if (main != null && !main.isEmpty) Summary(metric, main, week)
            }
        }
    }
}

/** The value now in emphasized display type, with a status line that pairs an icon with words. */
@Composable
private fun CurrentValue(metric: Metric, value: Double?, range: ClosedFloatingPointRange<Double>?) {
    Column(Modifier.padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value?.let { metric.format(it) } ?: "--", style = MaterialTheme.typography.displayLargeEmphasized)
            Text(metric.unit, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(start = 4.dp, bottom = 10.dp))
        }
        if (value == null) return
        val (ok, text) = when {
            metric == Metric.PM -> (value <= 37.5) to stringResource(pmLevel(value))
            range == null -> true to ""
            value > range.endInclusive -> false to stringResource(R.string.metric_above, metric.format(range.start), metric.format(range.endInclusive), metric.unit)
            value < range.start -> false to stringResource(R.string.metric_below, metric.format(range.start), metric.format(range.endInclusive), metric.unit)
            else -> true to stringResource(R.string.metric_normal, metric.format(range.start), metric.format(range.endInclusive), metric.unit)
        }
        if (text.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (ok) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                contentDescription = null,
                tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(text, style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** Legend entry: a short sample of the line (solid or dashed) and its name. */
@Composable
private fun LegendItem(l: ChartLine) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(width = 20.dp, height = 12.dp)) {
            drawLine(
                l.color, start = Offset(0f, size.height / 2), end = Offset(size.width, size.height / 2),
                strokeWidth = (if (l.emphasized) 3.dp else 2.dp).toPx(),
                pathEffect = if (l.emphasized) null else PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())),
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(l.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                shapes = ListItemDefaults.segmentedShapes(i, rows.size),
                modifier = Modifier.padding(vertical = ListItemDefaults.SegmentedGap / 2),
                leadingContent = { Icon(r.icon, contentDescription = null) },
                supportingContent = r.at?.let { { Text(stringResource(R.string.metric_at, it)) } },
                trailingContent = { Text(r.value, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface) },
            ) { Text(r.label) }
        }
    }
}
