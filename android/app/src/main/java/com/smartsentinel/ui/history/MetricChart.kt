package com.smartsentinel.ui.history

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.patrykandpatrick.vico.compose.cartesian.CartesianChartHost
import com.patrykandpatrick.vico.compose.cartesian.CartesianDrawingContext
import com.patrykandpatrick.vico.compose.cartesian.CartesianMeasuringContext
import com.patrykandpatrick.vico.compose.cartesian.Zoom
import com.patrykandpatrick.vico.compose.cartesian.axis.Axis
import com.patrykandpatrick.vico.compose.cartesian.axis.HorizontalAxis
import com.patrykandpatrick.vico.compose.cartesian.axis.VerticalAxis
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianChartModelProducer
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianLayerRangeProvider
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianValueFormatter
import com.patrykandpatrick.vico.compose.cartesian.data.lineSeries
import com.patrykandpatrick.vico.compose.cartesian.decoration.HorizontalBox
import com.patrykandpatrick.vico.compose.cartesian.decoration.HorizontalLine
import com.patrykandpatrick.vico.compose.cartesian.layer.LineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLine
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.marker.CartesianMarker
import com.patrykandpatrick.vico.compose.cartesian.marker.DefaultCartesianMarker
import com.patrykandpatrick.vico.compose.cartesian.marker.LineCartesianLayerMarkerTarget
import com.patrykandpatrick.vico.compose.cartesian.marker.rememberDefaultCartesianMarker
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoScrollState
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoZoomState
import com.patrykandpatrick.vico.compose.common.Fill
import com.patrykandpatrick.vico.compose.common.Insets
import com.patrykandpatrick.vico.compose.common.MarkerCornerBasedShape
import com.patrykandpatrick.vico.compose.common.Position
import com.patrykandpatrick.vico.compose.common.component.ShapeComponent
import com.patrykandpatrick.vico.compose.common.component.rememberLineComponent
import com.patrykandpatrick.vico.compose.common.component.rememberShapeComponent
import com.patrykandpatrick.vico.compose.common.component.rememberTextComponent
import com.patrykandpatrick.vico.compose.common.LayeredComponent
import com.patrykandpatrick.vico.compose.m3.common.rememberM3VicoTheme
import com.patrykandpatrick.vico.compose.common.ProvideVicoTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A line to draw: its values, colour and whether it is the highlighted one (solid) or context (dashed). */
class ChartLine(val series: MetricSeries, val color: Color, val label: String, val emphasized: Boolean)

/**
 * Time-series line chart following the Material data visualization guidance
 * (m2.material.io/design/communication/data-visualization):
 * - line chart for continuous change over time, y range fitted to the data (no zero baseline needed);
 * - colour used sparingly: the main series in the primary colour, the comparison series neutral and
 *   dashed ("vary a line's texture to represent different data types");
 * - a balanced number of horizontal axis labels; threshold lines / ranges give context;
 * - details on demand: touch and hold shows the time and values (progressive disclosure).
 *
 * [compact] draws the simplified version for small cards: the main line only, no axes, no marker.
 */
@Composable
fun MetricChart(
    lines: List<ChartLine>,
    metric: Metric,
    week: Boolean,
    modifier: Modifier = Modifier,
    normalRange: ClosedFloatingPointRange<Double>? = null,
    limit: Double? = null,
    limitLabel: String? = null,
    rangeLabel: String? = null,
    compact: Boolean = false,
    height: Dp = 240.dp,
) {
    val shown = lines.filter { !it.series.isEmpty }
    if (shown.isEmpty()) return
    val t0 = shown.first().series.t0
    val producer = remember { CartesianChartModelProducer() }
    LaunchedEffect(shown) {
        producer.runTransaction { lineSeries { shown.forEach { series(it.series.xs, it.series.ys) } } }
    }
    val scheme = MaterialTheme.colorScheme
    val timeFmt = remember(week) { SimpleDateFormat(if (week) "EEE" else "HH:mm", Locale.getDefault()) }
    val markerFmt = remember(week) { SimpleDateFormat(if (week) "EEE HH:mm" else "HH:mm", Locale.getDefault()) }
    fun timeOf(x: Double) = Date((t0 + (x * 60).toLong()) * 1000)

    val layer = rememberLineCartesianLayer(
        lineProvider = LineCartesianLayer.LineProvider.series(
            shown.map { l ->
                LineCartesianLayer.rememberLine(
                    fill = LineCartesianLayer.LineFill.single(Fill(l.color)),
                    stroke = if (l.emphasized) LineCartesianLayer.LineStroke.Continuous(thickness = if (compact) 2.dp else 3.dp)
                    else LineCartesianLayer.LineStroke.Dashed(thickness = 2.dp),
                    areaFill = null,
                )
            }
        ),
        rangeProvider = remember { CartesianLayerRangeProvider.auto() },
    )

    val decorations = buildList {
        if (normalRange != null && !compact) add(
            HorizontalBox(
                y = { normalRange },
                box = rememberShapeComponent(Fill(scheme.primary.copy(alpha = 0.08f))),
                labelComponent = rangeLabel?.let { rememberTextComponent(style = TextStyle(color = scheme.onSurfaceVariant, fontSize = MaterialTheme.typography.labelSmall.fontSize), padding = Insets(4.dp, 2.dp)) },
                label = { rangeLabel ?: "" },
                horizontalLabelPosition = Position.Horizontal.End,
                verticalLabelPosition = Position.Vertical.Top,
            )
        )
        if (limit != null) add(
            HorizontalLine(
                y = { limit },
                line = rememberLineComponent(fill = Fill(scheme.error), thickness = 1.dp),
                labelComponent = if (compact) null else rememberTextComponent(
                    style = TextStyle(color = scheme.error, fontSize = MaterialTheme.typography.labelSmall.fontSize),
                    padding = Insets(4.dp, 2.dp),
                ),
                label = { limitLabel ?: "" },
                horizontalLabelPosition = Position.Horizontal.End,
                verticalLabelPosition = Position.Vertical.Top,
            )
        )
    }

    // Touch and hold: a marker with the time and each line's value, as in the Vico sample marker.
    val marker: CartesianMarker? = if (compact) null else rememberDefaultCartesianMarker(
        label = rememberTextComponent(
            style = TextStyle(color = scheme.onSurface, fontSize = MaterialTheme.typography.labelMedium.fontSize),
            padding = Insets(8.dp, 4.dp),
            background = rememberShapeComponent(Fill(scheme.surfaceContainerHighest), MarkerCornerBasedShape(CircleShape)),
        ),
        valueFormatter = remember(shown, week) {
            DefaultCartesianMarker.ValueFormatter { _: CartesianDrawingContext, targets: List<CartesianMarker.Target> ->
                val t = targets.firstOrNull() ?: return@ValueFormatter ""
                val values = targets.filterIsInstance<LineCartesianLayerMarkerTarget>().flatMap { it.points }
                    .joinToString("  ") { metric.format(it.entry.y) + " " + metric.unit }
                markerFmt.format(timeOf(t.x)) + "  ·  " + values
            }
        },
        indicator = { color ->
            LayeredComponent(
                back = ShapeComponent(Fill(color), CircleShape),
                front = ShapeComponent(Fill(scheme.surface), CircleShape),
                padding = Insets(3.dp),
            )
        },
        indicatorSize = 12.dp,
    )

    val minutesPerLabel = if (week) 24 * 60 else 6 * 60
    val timeFormatter = remember(t0, week) {
        CartesianValueFormatter { _: CartesianMeasuringContext, x: Double, _: Axis.Position.Vertical? -> timeFmt.format(timeOf(x)) }
    }
    val yFormatter = remember(metric) {
        CartesianValueFormatter { _: CartesianMeasuringContext, y: Double, _: Axis.Position.Vertical? -> metric.format(y) }
    }

    ProvideVicoTheme(rememberM3VicoTheme()) {
        CartesianChartHost(
            chart = rememberCartesianChart(
                layer,
                startAxis = if (compact) null else VerticalAxis.rememberStart(
                    valueFormatter = yFormatter,
                    itemPlacer = remember { VerticalAxis.ItemPlacer.count({ 4 }) },
                ),
                bottomAxis = if (compact) null else HorizontalAxis.rememberBottom(
                    valueFormatter = timeFormatter,
                    itemPlacer = remember(minutesPerLabel) { HorizontalAxis.ItemPlacer.aligned(spacing = { minutesPerLabel / 5 }) },
                ),
                marker = marker,
                decorations = decorations,
                getXStep = { _, _, _ -> 5.0 },
            ),
            modelProducer = producer,
            scrollState = rememberVicoScrollState(scrollEnabled = false),
            zoomState = rememberVicoZoomState(zoomEnabled = false, initialZoom = Zoom.Content),
            modifier = modifier.fillMaxWidth().height(height),
        )
    }
}
