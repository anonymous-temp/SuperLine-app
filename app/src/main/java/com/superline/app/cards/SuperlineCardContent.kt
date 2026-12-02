package com.superline.app.cards

import com.superline.core.personal.PatientDates
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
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
import com.superline.core.cards.LabPanel
import com.superline.core.cards.LabRow
import com.superline.core.cards.NewsFacts
import com.superline.core.cards.RecoveryCard
import com.superline.core.cards.TrialVisual
import com.superline.app.bootstrap.PatientLoadingDots
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaCard
import com.wangzan101.mika.ui.components.PillTone
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.StatusPill
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaSpace
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlin.math.ceil

@Composable
internal fun SuperlineCardContent(state: CardLoad, bookingStatus: BookingStatus?, retry: () -> Unit) {
    MikaCard {
        Column(Modifier.fillMaxWidth().padding(MikaSpace.S16), verticalArrangement = Arrangement.spacedBy(MikaSpace.S8)) {
            when (state) {
                CardLoad.Loading -> PatientLoadingDots()
                CardLoad.Missing, CardLoad.Failed -> {
                    Body("这张卡没打开")
                    TextButton(onClick = retry) { Text("再试一次", style = MikaType.BodyStrong, color = MikaTheme.colors.accent) }
                }
                is CardLoad.Available -> CardDetails(state.card, bookingStatus)
            }
        }
    }
}

@Composable
private fun CardDetails(card: CardDto, bookingStatus: BookingStatus?) {
    val colors = MikaTheme.colors
    Text(bookingCardTitle(card, bookingStatus), Modifier.semantics { heading() },
        style = MikaType.BodyStrong, color = colors.ink)
    card.recovery?.let { RecoveryPlot(it) }
    card.news?.let { NewsFactsView(it) }
    card.trialVisual?.let { TrialVisualView(it) }
    card.lab?.let { LabPanelView(it) }
    if (card.trialVisual?.checked != true) card.trialFitLabel?.let { label ->
        StatusPill(label, when (label) {
            "可能符合" -> PillTone.Ok
            "还说不准" -> PillTone.Warn
            else -> PillTone.Neutral
        })
    }
    card.trialPlain?.let { Text(it, style = MikaType.Body, color = colors.ink, maxLines = 3,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
    val sections = card.sections.filter { it.values.isNotEmpty() }
    val trialDetails = card.trialFitLabel != null
    val folded = trialDetails || card.news != null
    var more by remember(card.id) { mutableStateOf(false) }
    sections.forEach { section ->
        // A news summary (the only card with a source) is one short paragraph per sentence, up to eight; a wider gap
        // keeps them apart when unfolded.
        Column(verticalArrangement = Arrangement.spacedBy(if (card.source != null) MikaSpace.S8 else MikaSpace.S4)) {
            section.label?.let { Text(it, style = MikaType.Label, color = colors.ink3) }
            val visible = if (folded && !more) section.values.take(1) else section.values
            visible.forEach { Body(it) }
        }
    }
    if (card.news != null && sections.any { it.values.size > 1 }) {
        ListRow(null, if (more) "收起" else "看摘要", onClick = { more = !more }) { RowChevron() }
    }
    if (trialDetails && (sections.any { it.values.size > 1 } || card.trialPlain != null)) {
        ListRow(null, if (more) "收起专业信息" else "专业信息", onClick = { more = !more }) { RowChevron() }
        if (more) card.trialPlain?.let { Body(it) }
    }
    card.source?.let { source ->
        Text("${source.name} · ${PatientDates.plain(source.date)}", style = MikaType.Caption, color = colors.ink2)
        source.url?.let { url ->
            val handler = LocalUriHandler.current
            HorizontalDivider(color = colors.hair)
            ListRow(null, "看原文", onClick = { runCatching { handler.openUri(url) } }) { RowChevron() }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chips(first: String?, rest: List<String>, firstTone: PillTone = PillTone.Accent) {
    if (first == null && rest.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(MikaSpace.S4), verticalArrangement = Arrangement.spacedBy(MikaSpace.S4)) {
        first?.let { StatusPill(it, firstTone) }
        rest.forEach { StatusPill(it, PillTone.Neutral) }
    }
}

/** A news item's checked numbers as bars: one row per group, the bar's length is the value against the larger of the pair. */
@Composable
private fun NewsFactsView(facts: NewsFacts) {
    val colors = MikaTheme.colors
    Chips(facts.kind, facts.chips)
    facts.figures.forEach { fig ->
        Column(verticalArrangement = Arrangement.spacedBy(MikaSpace.S4)) {
            Text(fig.label, style = MikaType.Caption, color = colors.ink2)
            val top = fig.values.maxOf { it.second }.coerceAtLeast(if (fig.unit == "%") 100.0 else 0.0).takeIf { it > 0 } ?: 1.0
            fig.values.forEachIndexed { i, (name, value) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MikaSpace.S8)) {
                    if (name.isNotBlank()) Text(name, Modifier.width(64.dp), style = MikaType.Caption, color = colors.ink2, maxLines = 1)
                    Box(Modifier.weight(1f).height(8.dp).background(colors.fill, MikaShapes.Pill)) {
                        Box(Modifier.fillMaxWidth((value / top).toFloat().coerceIn(0.02f, 1f)).fillMaxHeight()
                            .background(colors.series[i % colors.series.size], MikaShapes.Pill))
                    }
                    Text(fig.texts[i] + fig.unit, style = MikaType.BodyStrong, color = colors.ink)
                }
            }
        }
    }
}

/** A trial at a glance: design chips and place, the criteria as one segmented bar, and what is still missing. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrialVisualView(v: TrialVisual) {
    val colors = MikaTheme.colors
    Chips(null, v.chips + listOfNotNull(v.place))
    if (v.checked && v.total > 0) {
        Row(Modifier.fillMaxWidth().height(8.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            listOf(v.pass to colors.ok, v.unknown to colors.warn, v.blocks to colors.bad).filter { it.first > 0 }.forEach { (n, color) ->
                Box(Modifier.weight(n.toFloat()).fillMaxHeight().background(color, MikaShapes.Pill))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(MikaSpace.S12)) {
            Text("符合 ${v.pass}", style = MikaType.Caption, color = colors.ok)
            Text("待确认 ${v.unknown}", style = MikaType.Caption, color = colors.warn)
            Text("不符合 ${v.blocks}", style = MikaType.Caption, color = colors.bad)
        }
    } else if (v.total > 0) {
        Text("登记了 ${v.total} 条入选和排除条件，还没逐条核对", style = MikaType.Caption, color = colors.ink2)
    }
    if (v.missing.isNotEmpty()) {
        Text("还缺", style = MikaType.Label, color = colors.ink3)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(MikaSpace.S4), verticalArrangement = Arrangement.spacedBy(MikaSpace.S4)) {
            v.missing.forEach { StatusPill(it, PillTone.Warn) }
        }
    }
}

/** A lab report: out-of-range items first, each with its value, reference and a small line of his earlier values. */
@Composable
private fun LabPanelView(panel: LabPanel) {
    val colors = MikaTheme.colors
    Chips(panel.source, listOfNotNull(panel.date?.let(PatientDates::plain),
        if (panel.flagged > 0) "${panel.flagged} 项超出参考范围" else "都在参考范围内"))
    val ordered = panel.rows.sortedBy { if (it.flag.isNotEmpty()) 0 else 1 }
    var all by remember(panel) { mutableStateOf(false) }
    val shown = if (all || ordered.size <= LAB_ROWS) ordered else ordered.take(LAB_ROWS)
    Column {
        shown.forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider(color = colors.hair)
            LabRowView(row)
        }
    }
    if (ordered.size > LAB_ROWS) {
        ListRow(null, if (all) "收起" else "看全部 ${ordered.size} 项", onClick = { all = !all }) { RowChevron() }
    }
}

private const val LAB_ROWS = 6

@Composable
private fun LabRowView(row: LabRow) {
    val colors = MikaTheme.colors
    val tone = when (row.flag) {
        "↑" -> colors.bad
        "↓" -> colors.series.first()
        else -> colors.ink
    }
    Row(Modifier.fillMaxWidth().padding(vertical = MikaSpace.S8), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MikaSpace.S8)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(row.name, style = MikaType.Body, color = colors.ink, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            val note = listOfNotNull(row.reference?.let { "参考 $it" }, row.last?.let { "上次 ${PatientDates.plain(it)}" })
            if (note.isNotEmpty()) Text(note.joinToString(" · "), style = MikaType.Caption, color = colors.ink3, maxLines = 2)
        }
        val current = row.current
        if (current != null && row.history.isNotEmpty()) {
            Sparkline(row.history.map { it.second } + current, tone, Modifier.width(64.dp).height(28.dp))
        }
        Column(Modifier.widthIn(min = 56.dp), horizontalAlignment = Alignment.End) {
            Text(row.value + if (row.flag.isEmpty()) "" else " " + row.flag, style = MikaType.BodyStrong, color = tone, maxLines = 1)
            if (row.unit.isNotBlank()) Text(row.unit, style = MikaType.Hint, color = colors.ink3, maxLines = 1)
        }
    }
}

/** Earlier values in grey, this report's value as the coloured end point. */
@Composable
private fun Sparkline(values: List<Double>, accent: Color, modifier: Modifier) {
    val line = MikaTheme.colors.ink3
    Canvas(modifier) {
        val low = values.min()
        val span = (values.max() - low).takeIf { it > 0 } ?: 1.0
        val inset = 4.dp.toPx()
        val points = values.mapIndexed { i, value ->
            Offset(inset + (size.width - 2 * inset) * (if (values.size == 1) 0.5f else i / (values.size - 1f)),
                inset + (size.height - 2 * inset) * (1f - ((value - low) / span).toFloat()))
        }
        if (points.size > 1) drawPath(Path().apply {
            moveTo(points.first().x, points.first().y)
            points.drop(1).forEach { lineTo(it.x, it.y) }
        }, line, style = Stroke(1.5.dp.toPx()))
        points.dropLast(1).forEach { drawCircle(line, 1.8.dp.toPx(), it) }
        drawCircle(accent, 3.5.dp.toPx(), points.last())
    }
}

@Composable
private fun Body(text: String, strong: Boolean = false) {
    Text(PatientDates.plain(text), style = MikaType.Body.copy(fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal),
        color = MikaTheme.colors.ink)
}

@Composable
private fun RecoveryPlot(chart: RecoveryCard) {
    val colors = MikaTheme.colors
    val bandColors = colors.series
    val xValues = chart.weeks + chart.history.map { it.week } + listOfNotNull(chart.start?.week)
    val first = xValues.min()
    val last = xValues.max()
    val maxPads = ceil((chart.bands.flatMap { it.high } + chart.history.map { it.pads } +
        listOfNotNull(chart.start?.pads, chart.goal)).max().coerceAtLeast(1.0))
    var showWeeks by remember(chart) { mutableStateOf(false) }

    Body("每天用几片尿垫", strong = true)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.height(132.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(label(maxPads), style = MikaType.Hint, color = colors.ink3)
            Text(label(maxPads / 2), style = MikaType.Hint, color = colors.ink3)
            Text("0", style = MikaType.Hint, color = colors.ink3)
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
        Text("第 ${label(first)} 周", style = MikaType.Hint, color = colors.ink3)
        if (last != first) Text("第 ${label(last)} 周", style = MikaType.Hint, color = colors.ink3)
    }
    Column(verticalArrangement = Arrangement.spacedBy(MikaSpace.S4)) {
        chart.bands.forEachIndexed { i, band ->
            Row(
                Modifier.background(colors.fill, MikaShapes.Pill).padding(horizontal = MikaSpace.S8, vertical = MikaSpace.S4),
                horizontalArrangement = Arrangement.spacedBy(MikaSpace.S8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(10.dp, 3.dp).background(bandColors[i], MikaShapes.Pill))
                Text(band.label, style = MikaType.Caption, color = colors.ink2)
            }
        }
    }
    chart.summary().forEach { Body(it) }
    if (chart.weeks.size > 1) {
        ListRow(null, if (showWeeks) "收起每周预测" else "查看每周预测", onClick = { showWeeks = !showWeeks }) { RowChevron() }
        if (showWeeks) chart.weeks.forEachIndexed { i, week ->
            Body("第 ${label(week)} 周 · " + chart.bands.joinToString("；") {
                "${it.label}每天大约 ${label(it.median[i])} 片（${label(it.low[i])} 到 ${label(it.high[i])} 片）"
            })
        }
    }
}

private fun label(value: Double) = java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
