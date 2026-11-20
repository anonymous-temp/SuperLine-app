package com.superline.app.cards

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.superline.app.confirm.BookingStatus
import com.superline.core.cards.CardDto
import com.superline.core.cards.RecoveryCard
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlin.math.ceil

@Composable
internal fun SuperlineCardContent(state: CardLoad, bookingStatus: BookingStatus?, retry: () -> Unit) {
    val c = MikaTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().background(c.surface, shape).border(1.dp, c.fill, shape).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (state) {
            CardLoad.Loading -> Body("正在取卡片")
            CardLoad.Missing -> Body("卡片暂时打不开")
            CardLoad.Failed -> {
                Body("卡片暂时打不开")
                TextButton(onClick = retry) { Body("重试") }
            }
            is CardLoad.Available -> CardDetails(state.card, bookingStatus)
        }
    }
}

@Composable
private fun CardDetails(card: CardDto, bookingStatus: BookingStatus?) {
    Text(card.title, Modifier.semantics { heading() }, style = MikaType.Body.copy(fontWeight = FontWeight.Bold),
        color = MikaTheme.colors.ink)
    if (card.bookingProposalId != null) Body(bookingStatus?.label ?: "暂时无法查看预约状态", strong = true)
    card.recovery?.let { RecoveryPlot(it) }
    card.trialPlain?.let { Body(it) }
    card.trialFitLabel?.let { label ->
        val colors = MikaTheme.colors
        Text(label, Modifier.background(colors.fill, RoundedCornerShape(12.dp)).padding(horizontal = 9.dp, vertical = 3.dp),
            style = MikaType.Label, color = colors.ink)
    }
    card.sections.filter { it.values.isNotEmpty() }.forEach { section ->
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            section.label?.let { Body(it, strong = true) }
            section.values.forEach { Body(it) }
        }
    }
    card.source?.let { source ->
        Body("出处：${source.name} · ${source.date}")
        source.url?.let { url ->
            val handler = LocalUriHandler.current
            TextButton(onClick = { runCatching { handler.openUri(url) } }) { Body("打开出处") }
        }
    }
}

@Composable
private fun Body(text: String, strong: Boolean = false) {
    Text(text, style = MikaType.Body.copy(fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal),
        color = MikaTheme.colors.ink)
}

@Composable
private fun RecoveryPlot(chart: RecoveryCard) {
    val colors = MikaTheme.colors
    val bandColors = listOf(colors.accent, colors.bad)
    val xValues = chart.weeks + chart.history.map { it.week } + listOfNotNull(chart.start?.week)
    val first = xValues.min()
    val last = xValues.max()
    val maxPads = ceil((chart.bands.flatMap { it.high } + chart.history.map { it.pads } +
        listOfNotNull(chart.start?.pads, chart.goal)).max().coerceAtLeast(1.0))
    var showWeeks by remember(chart) { mutableStateOf(false) }

    Body("估计 · 每天用几片尿垫", strong = true)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.height(132.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Body(label(maxPads))
            Body(label(maxPads / 2))
            Body("0")
        }
        Canvas(Modifier.weight(1f).height(132.dp)) {
            val inset = 8.dp.toPx()
            val width = (size.width - 2 * inset).coerceAtLeast(1f)
            val height = size.height - 2 * inset
            fun xy(week: Double, pads: Double) = Offset(
                inset + if (first == last) width / 2 else ((week - first) / (last - first)).toFloat() * width,
                inset + (1f - (pads / maxPads).toFloat()) * height,
            )
            fun line(points: List<Offset>, close: Boolean = false) = Path().apply {
                moveTo(points.first().x, points.first().y)
                points.drop(1).forEach { lineTo(it.x, it.y) }
                if (close) this.close()
            }
            fun series(values: List<Double>) = chart.weeks.zip(values, ::xy)
            for (level in listOf(0.0, maxPads / 2, maxPads)) {
                val y = xy(first, level).y
                drawLine(colors.ink2.copy(alpha = 0.25f), Offset(inset, y), Offset(size.width - inset, y))
            }
            chart.bands.forEachIndexed { index, band ->
                val low = series(band.low)
                val high = series(band.high)
                if (low.size == 1) drawLine(bandColors[index].copy(alpha = 0.45f), low.single(), high.single(), 6.dp.toPx())
                else drawPath(line(low + high.reversed(), close = true), bandColors[index].copy(alpha = 0.19f))
            }
            chart.goal?.let {
                val y = xy(first, it).y
                drawLine(colors.ink2, Offset(inset, y), Offset(size.width - inset, y), strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 4.dp.toPx())))
            }
            chart.bands.forEachIndexed { index, band ->
                val median = series(band.median)
                val color = bandColors[index]
                if (median.size == 1) drawCircle(color, 3.dp.toPx(), median.single())
                else drawPath(line(median), color, style = Stroke(2.dp.toPx(),
                    pathEffect = if (index == 0) null else PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 3.dp.toPx()))))
            }
            val actual = chart.history.map { xy(it.week, it.pads) }
            if (actual.size > 1) drawPath(line(actual), colors.ink, style = Stroke(2.dp.toPx()))
            actual.forEach { drawCircle(colors.ink, 2.5.dp.toPx(), it) }
            chart.start?.let { drawCircle(colors.ink, 4.dp.toPx(), xy(it.week, it.pads), style = Stroke(2.dp.toPx())) }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Body("第 ${label(first)} 周")
        if (last != first) Body("第 ${label(last)} 周")
    }
    Body(chart.bands.mapIndexed { i, band ->
        "${if (i == 0) "实线" else "虚线"}：${band.label}"
    }.joinToString("；") + "。色带为估计区间。")
    chart.summary().forEach { Body(it) }
    if (chart.weeks.size > 1) {
        TextButton(onClick = { showWeeks = !showWeeks }) { Body(if (showWeeks) "收起每周估计" else "查看每周估计") }
        if (showWeeks) chart.weeks.forEachIndexed { i, week ->
            Body("第 ${label(week)} 周 · " + chart.bands.joinToString("；") {
                "${it.label}每天 ${label(it.median[i])} 片，区间 ${label(it.low[i])}–${label(it.high[i])} 片"
            })
        }
    }
}

private fun label(value: Double) = java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
