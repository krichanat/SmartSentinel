package com.smartsentinel.ui.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.patrykandpatrick.vico.compose.cartesian.CartesianChartHost
import com.patrykandpatrick.vico.compose.cartesian.CartesianMeasuringContext
import com.patrykandpatrick.vico.compose.cartesian.Zoom
import com.patrykandpatrick.vico.compose.cartesian.axis.Axis
import com.patrykandpatrick.vico.compose.cartesian.axis.HorizontalAxis
import com.patrykandpatrick.vico.compose.cartesian.axis.VerticalAxis
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianChartModelProducer
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianLayerRangeProvider
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianValueFormatter
import com.patrykandpatrick.vico.compose.cartesian.data.lineSeries
import com.patrykandpatrick.vico.compose.cartesian.layer.LineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLine
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoScrollState
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoZoomState
import com.patrykandpatrick.vico.compose.common.Fill
import com.patrykandpatrick.vico.compose.common.ProvideVicoTheme
import com.patrykandpatrick.vico.compose.m3.common.rememberM3VicoTheme
import com.smartsentinel.R
import com.smartsentinel.data.HistoryResponse
import com.smartsentinel.ui.Nav
import com.smartsentinel.ui.SentinelViewModel
import com.smartsentinel.ui.components.AppScaffold
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One line on a chart: its label, colour and (x = 5-minute slot from the first point, y) pairs without gaps' nulls. */
private data class Series(val label: String, val color: Color, val xs: List<Int>, val ys: List<Double>)

/**
 * History charts (Vico, themed from the Material 3 colour scheme): desk and outdoor temperature, desk and
 * outdoor humidity, and outdoor PM2.5, for the last 24 hours or 7 days. A segmented button picks the range,
 * as in the M3 segmented-button guidance (2 to 5 related choices, one selected).
 */
@Composable
fun HistoryScreen(vm: SentinelViewModel, nav: Nav) {
    var days7 by rememberSaveable { mutableStateOf(false) }
    var data by remember { mutableStateOf<HistoryResponse?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(days7) {
        loading = true
        val r = vm.history(if (days7) 168 else 24)
        failed = r == null
        if (r != null) data = r
        loading = false
    }

    val desk = stringResource(R.string.history_desk)
    val outside = stringResource(R.string.history_outside)
    val cDesk = MaterialTheme.colorScheme.primary
    val cOut = MaterialTheme.colorScheme.tertiary
    val titles = listOf(stringResource(R.string.temperature), stringResource(R.string.humidity), stringResource(R.string.history_pm25))
    AppScaffold(title = stringResource(R.string.history_title), onBack = nav::back) { padding ->
        val dir = LocalLayoutDirection.current
        LazyVerticalGrid(
            columns = GridCells.Adaptive(360.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize().padding(start = padding.calculateStartPadding(dir), end = padding.calculateEndPadding(dir)),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(R.string.history_24h, R.string.history_7d).forEachIndexed { i, label ->
                        SegmentedButton(
                            selected = days7 == (i == 1),
                            onClick = { days7 = i == 1 },
                            shape = SegmentedButtonDefaults.itemShape(i, 2),
                        ) { Text(stringResource(label)) }
                    }
                }
            }
            val d = data
            when {
                d == null && loading -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { ContainedLoadingIndicator() }
                }
                d == null || d.points.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        stringResource(if (failed) R.string.history_failed else R.string.history_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                else -> {
                    val t0 = d.points.first()[0]!!.toLong()
                    fun series(label: String, color: Color, col: Int): Series {
                        val xs = ArrayList<Int>(); val ys = ArrayList<Double>()
                        for (p in d.points) {
                            val v = p.getOrNull(col) ?: continue
                            xs += ((p[0]!!.toLong() - t0) / d.interval).toInt(); ys += v
                        }
                        return Series(label, color, xs, ys)
                    }
                    val charts = listOf(
                        Triple(titles[0], "°C", listOf(series(desk, cDesk, 1), series(outside, cOut, 4))),
                        Triple(titles[1], "%", listOf(series(desk, cDesk, 2), series(outside, cOut, 5))),
                        Triple(titles[2], "µg/m³", listOf(series(outside, cOut, 3))),
                    )
                    charts.forEach { (title, unit, lines) -> item { ChartCard(title, unit, t0, d.interval, days7, lines) } }
                }
            }
        }
    }
}

@Composable
private fun ChartCard(title: String, unit: String, t0: Long, interval: Int, week: Boolean, all: List<Series>) {
    val lines = all.filter { it.ys.isNotEmpty() }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("$title ($unit)", style = MaterialTheme.typography.titleMedium)
            if (lines.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.history_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            Spacer(Modifier.height(4.dp))
            lines.forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                    Surface(color = s.color, shape = CircleShape, modifier = Modifier.size(10.dp)) {}
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${s.label}: " + stringResource(R.string.history_stats, "%.1f".format(s.ys.min()), "%.1f".format(s.ys.average()), "%.1f".format(s.ys.max())),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            val producer = remember { CartesianChartModelProducer() }
            LaunchedEffect(lines) {
                producer.runTransaction { lineSeries { lines.forEach { series(it.xs, it.ys) } } }
            }
            // Labels: clock time every 4 hours for a day, weekday every day for a week (x counts 5-minute slots).
            val slotsPerLabel = (if (week) 24 * 3600 else 4 * 3600) / interval
            val fmt = remember(week) { SimpleDateFormat(if (week) "EEE" else "HH:mm", Locale.getDefault()) }
            val timeFormatter = remember(t0, interval, week) {
                object : CartesianValueFormatter {
                    override fun format(context: CartesianMeasuringContext, value: Double, verticalAxisPosition: Axis.Position.Vertical?): CharSequence =
                        fmt.format(Date((t0 + value.toLong() * interval) * 1000))
                }
            }
            ProvideVicoTheme(rememberM3VicoTheme()) {
                CartesianChartHost(
                    chart = rememberCartesianChart(
                        rememberLineCartesianLayer(
                            lineProvider = LineCartesianLayer.LineProvider.series(
                                lines.map { s ->
                                    LineCartesianLayer.rememberLine(
                                        fill = LineCartesianLayer.LineFill.single(Fill(s.color)),
                                        areaFill = null,
                                    )
                                }
                            ),
                            rangeProvider = remember { CartesianLayerRangeProvider.auto() },  // fit the data, not from 0
                        ),
                        startAxis = VerticalAxis.rememberStart(),
                        bottomAxis = HorizontalAxis.rememberBottom(
                            valueFormatter = timeFormatter,
                            itemPlacer = remember(slotsPerLabel) { HorizontalAxis.ItemPlacer.aligned(spacing = { slotsPerLabel }) },
                        ),
                    ),
                    modelProducer = producer,
                    scrollState = rememberVicoScrollState(scrollEnabled = false),
                    zoomState = rememberVicoZoomState(zoomEnabled = false, initialZoom = Zoom.Content),
                    modifier = Modifier.fillMaxWidth().height(200.dp),
                )
            }
        }
    }
}
