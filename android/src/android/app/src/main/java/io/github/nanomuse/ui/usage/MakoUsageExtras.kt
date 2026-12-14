package io.github.nanomuse.ui.usage

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.data.db.ChatDao
import com.openminis.app.ui.settings.SettingsSection
import io.github.nanomuse.usage.MakoUsage
import io.github.nanomuse.usage.MakoUsage.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * makoMuse: the Usage page's additions, under its totals: each metric over the last 24 hours,
 * the last 7 days and all time, and a trend line for one metric.
 */
@Composable
fun MakoUsageExtras(chatDao: ChatDao) {
    var summary by remember { mutableStateOf<MakoUsage.Summary?>(null) }
    LaunchedEffect(Unit) {
        summary = withContext(Dispatchers.IO) {
            MakoUsage.summarize(chatDao.allUsageRecords().mapNotNull(MakoUsage::use), System.currentTimeMillis())
        }
    }
    val s = summary ?: return
    PeriodTable(s)
    Trend(s)
}

private fun count(n: Long): String = when {
    n >= 1_000_000_000 -> String.format(Locale.US, "%.1fB", n / 1e9)
    n >= 1_000_000 -> String.format(Locale.US, "%.1fM", n / 1e6)
    n >= 1_000 -> String.format(Locale.US, "%.1fk", n / 1e3).replace(".0k", "k")
    else -> n.toString()
}

@Composable
private fun PeriodTable(s: MakoUsage.Summary) {
    SettingsSection(header = stringResource(R.string.mk_usage_periods_header)) {
        val cols = listOf(s.day, s.week, s.all)
        TableRow(
            label = "",
            values = listOf(
                stringResource(R.string.mk_usage_col_day),
                stringResource(R.string.mk_usage_col_week),
                stringResource(R.string.mk_usage_col_all),
            ),
            header = true,
        )
        TableRow(stringResource(R.string.mk_usage_row_input), cols.map { count(it.allInput) })
        TableRow(stringResource(R.string.mk_usage_row_output), cols.map { count(it.output) })
        if (s.all.cacheRead > 0) TableRow(stringResource(R.string.mk_usage_row_cache), cols.map { count(it.cacheRead) })
    }
}

@Composable
private fun TableRow(label: String, values: List<String>, header: Boolean = false) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val style = if (header) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodyMedium
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (header) 8.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = style, modifier = Modifier.weight(1.4f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        values.forEach { v ->
            Text(
                v,
                style = style,
                color = if (header) muted else MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun Trend(s: MakoUsage.Summary) {
    var metric by remember { mutableStateOf(MakoUsage.Metric.INPUT) }
    var week by remember { mutableStateOf(true) }
    val points = if (week) s.days else s.hours
    val dayFmt = remember { SimpleDateFormat("EEE d", Locale.getDefault()) }
    val hourFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val label: (Long) -> String = { t -> (if (week) dayFmt else hourFmt).format(Date(t)) }
    SettingsSection(
        header = stringResource(R.string.mk_usage_trend_header),
        footer = stringResource(R.string.mk_usage_trend_footer),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf(
                MakoUsage.Metric.INPUT to R.string.mk_usage_metric_input,
                MakoUsage.Metric.OUTPUT to R.string.mk_usage_metric_output,
                MakoUsage.Metric.CACHE to R.string.mk_usage_metric_cache,
            ).forEach { (m, res) ->
                FilterChip(selected = metric == m, onClick = { metric = m }, label = { Text(stringResource(res), maxLines = 1) })
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(selected = !week, onClick = { week = false }, label = { Text(stringResource(R.string.mk_usage_col_day)) })
            FilterChip(selected = week, onClick = { week = true }, label = { Text(stringResource(R.string.mk_usage_col_week)) })
        }
        TrendChart(
            values = points.map { it.totals.value(metric).toDouble() },
            starts = points.map { it.start },
            label = label,
            format = { count(it.toLong()) },
            // a new metric or period starts with the latest point read out
            key = metric to week,
        )
    }
}

/**
 * One series over time: a 2dp line with a light fill under it, a recessive baseline and
 * midline, and a readout above that follows a tap or drag (the latest point until then).
 */
@Composable
private fun TrendChart(
    values: List<Double>,
    starts: List<Long>,
    label: (Long) -> String,
    format: (Double) -> String,
    key: Any,
) {
    if (values.isEmpty()) return
    var picked by remember(key) { mutableStateOf(values.lastIndex) }
    val max = values.maxOrNull() ?: 0.0
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val i = picked.coerceIn(0, values.lastIndex)

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text(
                format(values[i]),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(label(starts[i]), style = MaterialTheme.typography.labelSmall, color = muted)
        }
        if (max <= 0.0) {
            Text(
                stringResource(R.string.mk_usage_trend_empty),
                style = MaterialTheme.typography.bodySmall,
                color = muted,
                modifier = Modifier.padding(vertical = 24.dp),
            )
        } else {
            Plot(values, starts, max, picked = i, onPick = { picked = it }, label = label, format = format)
        }
    }
}

@Composable
private fun Plot(
    values: List<Double>,
    starts: List<Long>,
    max: Double,
    picked: Int,
    onPick: (Int) -> Unit,
    label: (Long) -> String,
    format: (Double) -> String,
) {
    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val surface = MaterialTheme.colorScheme.surface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val i = picked
    // the gesture handlers outlive a change of metric or period; they always reach the current readout
    val pick by rememberUpdatedState(onPick)
    Column(Modifier.fillMaxWidth()) {
        Text(format(max), style = MaterialTheme.typography.labelSmall, color = muted, modifier = Modifier.padding(top = 6.dp))
        val n = values.size
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(132.dp)
                .padding(vertical = 6.dp)
                .pointerInput(n) {
                    detectTapGestures { o -> pick(nearest(o.x, size.width.toFloat(), n)) }
                }
                .pointerInput(n) {
                    detectHorizontalDragGestures { change, _ ->
                        pick(nearest(change.position.x, size.width.toFloat(), n))
                    }
                },
        ) {
            val w = size.width
            val h = size.height
            val pad = 6.dp.toPx() // room for the marker at the ends
            fun x(k: Int) = if (n == 1) w / 2 else pad + (w - 2 * pad) * k / (n - 1)
            fun y(v: Double) = (h - h * (v / max)).toFloat()
            val hair = 1.dp.toPx()
            drawLine(grid, Offset(0f, h), Offset(w, h), hair)
            drawLine(grid.copy(alpha = 0.5f), Offset(0f, h / 2), Offset(w, h / 2), hair)
            drawLine(grid.copy(alpha = 0.5f), Offset(0f, 0f), Offset(w, 0f), hair)
            val path = Path().apply {
                values.forEachIndexed { k, v -> if (k == 0) moveTo(x(k), y(v)) else lineTo(x(k), y(v)) }
            }
            val fill = Path().apply {
                addPath(path)
                lineTo(x(n - 1), h); lineTo(x(0), h); close()
            }
            drawPath(fill, Brush.verticalGradient(listOf(line.copy(alpha = 0.18f), line.copy(alpha = 0f))))
            drawPath(path, line, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            // crosshair and marker on the point being read, with a ring in the surface color
            drawLine(grid, Offset(x(i), 0f), Offset(x(i), h), hair)
            drawCircle(surface, radius = 6.dp.toPx(), center = Offset(x(i), y(values[i])))
            drawCircle(line, radius = 4.dp.toPx(), center = Offset(x(i), y(values[i])))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label(starts.first()), style = MaterialTheme.typography.labelSmall, color = muted)
            if (starts.size > 2) Text(label(starts[starts.size / 2]), style = MaterialTheme.typography.labelSmall, color = muted)
            Text(label(starts.last()), style = MaterialTheme.typography.labelSmall, color = muted)
        }
    }
}

private fun nearest(x: Float, width: Float, n: Int): Int =
    if (n <= 1 || width <= 0f) 0 else ((x / width) * (n - 1) + 0.5f).toInt().coerceIn(0, n - 1)
