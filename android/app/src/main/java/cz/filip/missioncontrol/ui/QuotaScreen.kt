package cz.filip.missioncontrol.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import cz.filip.missioncontrol.data.Api
import cz.filip.missioncontrol.data.ApiError
import cz.filip.missioncontrol.data.QuotaAlert
import cz.filip.missioncontrol.data.QuotaBots
import cz.filip.missioncontrol.data.QuotaDay
import cz.filip.missioncontrol.data.QuotaEngine
import cz.filip.missioncontrol.data.QuotaLogic
import cz.filip.missioncontrol.data.QuotaLogic.Band
import cz.filip.missioncontrol.data.QuotaProvider
import cz.filip.missioncontrol.data.QuotaStrings
import cz.filip.missioncontrol.data.QuotaView
import cz.filip.missioncontrol.data.QuotaWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private fun bandColor(b: Band): Color = when (b) {
    Band.Good -> Mc.Good; Band.Warn -> Mc.Warn; Band.Bad, Band.Critical -> Mc.Bad; Band.Unknown -> Mc.Idle
}

private fun nowS(): Long = System.currentTimeMillis() / 1000

/**
 * Usage/quota dashboard (Systems > Quota): daemon GET /api/usage relayed by mc-pi as GET /api/desk/usage,
 * with daemon GET /api/usage/history?days=30 folded in by the Pi under "history" (one phone call).
 * (read-only, app bearer like the other desk reads; the Pi's own /api/usage is the older usage guard).
 * Window bars with reset + forecast, alerts, per-engine/model ledger rows, a daily token chart and the
 * bots caps. Estimates are labelled as estimates, stale/unknown data is labelled, never shown as exact.
 * Pull to refresh (plus a refresh button with instant pending state); a gentle 30 s poll while visible.
 * EN/CS by device language. Layout wraps/ellipsises at 360 dp and scales with the system font size.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuotaScreen(onLoggedOut: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = remember { QuotaStrings.forLanguage(Locale.getDefault().language) }
    var view by remember { mutableStateOf<QuotaView?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(nowS()) }
    var period by remember { mutableIntStateOf(0) }        // 0 today, 1 = 7 days, 2 = 30 days

    suspend fun load() {
        try {
            val j = withContext(Dispatchers.IO) { Api.get(ctx, "/api/desk/usage") }
            view = QuotaLogic.parse(j)
            error = null
            now = nowS()
        } catch (e: ApiError) {
            if (e.code == 401) onLoggedOut() else error = e.message ?: s.loadFailed
        }
    }

    fun refresh() {
        if (refreshing) return
        refreshing = true                                  // instant pending feedback, before any network
        scope.launch { load(); refreshing = false }
    }

    LifecycleResumeEffect(Unit) { resumed = true; onPauseOrDispose { resumed = false } }
    LaunchedEffect(resumed) { while (resumed) { load(); delay(30_000) } }
    LaunchedEffect(resumed) { while (resumed) { now = nowS(); delay(20_000) } }

    PullToRefreshBox(isRefreshing = refreshing, onRefresh = ::refresh, modifier = modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val v = view
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Header(s.title) }
                RefreshButton(s, refreshing, "mc-quota-refresh", ::refresh)
            }
            if (v != null) {
                val age = v.generatedAt?.let { now - it }
                val stale = v.stale == true || v.windows.any { it.stale } || (age != null && age > 600)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        v.disabled -> Chip(s.disabled, Mc.Bad, Mc.BadBg)
                        v.known == false -> Chip(s.quotaUnknown, Mc.Warn, Mc.WarnBg)
                        stale -> Chip(s.stale, Mc.Warn, Mc.WarnBg)
                        else -> Chip(s.live, Mc.Good, Mc.GoodBg)
                    }
                    Text(
                        if (v.generatedAt != null) "${s.updated} ${clock(v.generatedAt.toDouble())}" else "${s.updated}: ${s.unknown}",
                        color = Mc.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (v.ledgerKnown == false && v.ledgerLabel.isNotBlank()) {
                    Text(v.ledgerLabel, color = Mc.Warn, fontSize = 12.sp)
                }
            }
            error?.let { e ->
                McCard {
                    Text(e, color = Mc.Bad, fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                    RefreshButton(s, refreshing, "mc-quota-retry", ::refresh, label = s.retry)
                }
            }
            if (v == null) {
                if (error == null) SkeletonCards()
                return@Column
            }
            if (!v.anySection) {
                McCard {
                    Text(s.noDataTitle, color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text(s.noDataBody, color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                }
                return@Column
            }

            if (v.alerts.isNotEmpty()) {
                Label(s.alerts)
                v.alerts.sortedByDescending { QuotaLogic.alertRank(it.threshold) }.forEach { AlertCard(it, s) }
            }

            Label(s.windows)
            when {
                !v.windowsPresent -> EmptyNote(s.notReported)
                v.windows.isEmpty() -> EmptyNote(s.emptyWindows)
                else -> v.windows.forEach { WindowCard(it, s, now) }
            }

            if (v.providersPresent) {
                Label(s.providers)
                if (v.providers.isEmpty()) EmptyNote(s.notReported) else McCard {
                    v.providers.forEachIndexed { i, p ->
                        if (i > 0) Spacer(Modifier.height(10.dp))
                        ProviderRow(p, s)
                    }
                }
            }

            Label(s.engines)
            PeriodPicker(s, period) { period = it }
            when {
                !v.aggregatesPresent -> EmptyNote(s.notReported)
                v.engines.isEmpty() -> EmptyNote(s.emptyEngines)
                else -> McCard {
                    v.engines.sortedByDescending { it.period(period)?.totalTokens ?: -1L }
                        .forEachIndexed { i, e ->
                            if (i > 0) Spacer(Modifier.height(12.dp))
                            EngineRow(e, period, s)
                        }
                }
            }

            if (v.costSource.isNotBlank()) {
                Text(
                    v.costSource + if (v.costAsOf.isNotBlank()) " (${v.costAsOf})" else "",
                    color = Mc.Muted, fontSize = 11.sp,
                )
            }

            Label(s.history)
            if (v.historyLedgerKnown == false && v.historyLedgerLabel.isNotBlank()) {
                Text(v.historyLedgerLabel, color = Mc.Warn, fontSize = 12.sp)
            }
            when {
                !v.historyPresent -> EmptyNote(s.notReported)
                v.history.isEmpty() -> EmptyNote(s.emptyHistory)
                else -> McCard { HistoryChart(v.history.takeLast(14), s) }
            }

            Label(s.bots)
            val bots = v.bots
            if (!v.botsPresent || bots == null) EmptyNote(s.notReported)
            else if (bots.known == false) EmptyNote(bots.label.ifBlank { s.notReported })
            else BotsCard(bots, s)
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun RefreshButton(s: QuotaStrings, busy: Boolean, tag: String, onClick: () -> Unit, label: String = s.refresh) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.mcTag(tag).heightIn(min = 44.dp).clip(RoundedCornerShape(50))
            .background(if (busy) Mc.ButtonDark else Mc.Chip)
            .clickable(enabled = !busy, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(16.dp), color = Mc.Muted, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(if (busy) s.refreshing else label, color = if (busy) Mc.Muted else Mc.Text,
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun Chip(text: String, fg: Color, bg: Color) {
    Text(text, color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 10.dp, vertical = 4.dp))
}

@Composable
private fun EmptyNote(text: String) = Text(text, color = Mc.Muted, fontSize = 14.sp)

@Composable
private fun AlertCard(a: QuotaAlert, s: QuotaStrings) {
    val rank = QuotaLogic.alertRank(a.threshold)
    val color = when { rank >= 3 -> Mc.Bad; rank == 2 -> Mc.Warn; else -> Mc.Muted }
    McCard {
        Row(verticalAlignment = Alignment.Top) {
            Box(Modifier.padding(top = 5.dp).size(8.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                val head = listOf(
                    a.agent.takeIf { it.isNotBlank() }?.let { QuotaLogic.providerLabel(it, s) }
                        ?: listOf(QuotaLogic.providerLabel(a.provider, s), QuotaLogic.windowLabel(a.window, s))
                            .filter { it.isNotBlank() }.joinToString("  ·  ").takeIf { it.isNotBlank() },
                    a.usedPct?.let { QuotaLogic.pctText(it, s) },
                ).filterNotNull().joinToString("  ·  ")
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(head, color = Mc.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f))
                    if (a.isNew) Chip(s.newAlert, Mc.Bad, Mc.BadBg)
                }
                if (a.message.isNotBlank()) Text(a.message, color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
                val sub = listOfNotNull(
                    a.threshold?.let { "≥ ${QuotaLogic.pctText(it, s)}" },
                    a.kind.takeIf { it.isNotBlank() },
                ).joinToString("  ·  ")
                if (sub.isNotBlank()) Text(sub, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}

@Composable
private fun ProviderRow(p: QuotaProvider, s: QuotaStrings) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(QuotaLogic.providerLabel(p.engine, s), color = Mc.Text, fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (p.quotaLabel.isNotBlank()) Text(p.quotaLabel, color = Mc.Muted, fontSize = 12.sp,
                modifier = Modifier.padding(top = 2.dp))
        }
        Spacer(Modifier.width(8.dp))
        when (p.quotaKnown) {
            true -> Chip(s.live, Mc.Good, Mc.GoodBg)
            false -> Chip(s.quotaUnknown, Mc.Warn, Mc.WarnBg)
            null -> Chip(s.unknown, Mc.Muted, Mc.ButtonDark)
        }
    }
}

@Composable
private fun WindowCard(w: QuotaWindow, s: QuotaStrings, now: Long) {
    val band = QuotaLogic.band(w.usedPct)
    val color = bandColor(band)
    val frac by animateFloatAsState(((w.usedPct ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f), tween(500), label = "quota")
    McCard(Modifier.alpha(if (w.stale || w.expired) 0.75f else 1f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(QuotaLogic.windowTitle(w, s), color = Mc.Text, fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = listOf(w.name, w.source).filter { it.isNotBlank() }.joinToString("  ·  ")
                if (sub.isNotBlank()) Text(sub, color = Mc.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (w.expired) { Chip(s.expired, Mc.Bad, Mc.BadBg); Spacer(Modifier.width(8.dp)) }
            if (w.stale) { Chip(s.stale, Mc.Warn, Mc.WarnBg); Spacer(Modifier.width(8.dp)) }
            Text(QuotaLogic.pctText(w.usedPct, s), color = color, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        // Bar with 70/85/95 threshold ticks (the alert bands).
        Box(Modifier.padding(top = 10.dp).fillMaxWidth().height(10.dp)) {
            Box(Modifier.fillMaxSize().clip(RoundedCornerShape(5.dp)).background(Mc.ButtonDark))
            if (w.usedPct != null) Box(Modifier.fillMaxWidth(frac).height(10.dp).clip(RoundedCornerShape(5.dp)).background(color))
            val tick = Mc.Text
            Canvas(Modifier.fillMaxSize()) {
                for (t in listOf(0.70f, 0.85f, 0.95f)) {
                    drawLine(tick, Offset(size.width * t, 0f), Offset(size.width * t, size.height), strokeWidth = 1.5.dp.toPx())
                }
            }
        }
        Text(
            "${s.resets} ${QuotaLogic.untilText(w.resetAt, now, s)}" +
                (w.resetAt?.let { "  ·  ${clock(it.toDouble())}" } ?: ""),
            color = Mc.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp),
        )
        val f = w.forecast
        if (f == null || f.known != true) {
            Text(f?.reason?.takeIf { it.isNotBlank() } ?: s.noForecast, color = Mc.Muted, fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp))
        } else {
            Text("${s.forecast} · ${QuotaLogic.confidenceLabel(f.confidence, s)}", color = Mc.Muted,
                fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            FlowRowText(
                listOf(
                    "${s.burn} ${QuotaLogic.burnText(f.burnPctPerHour, s)}",
                    "${s.fullAt} ${QuotaLogic.untilText(f.eta100At, now, s)}",
                    "${s.atReset} ${QuotaLogic.pctText(f.projectedPctAtReset, s)}",
                ),
            )
            val basis = QuotaLogic.forecastBasis(f, s)
            Text(s.estimateNote + if (basis.isNotBlank()) "  ·  $basis" else "",
                color = Mc.Muted, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowText(items: List<String>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.padding(top = 2.dp)) {
        items.forEach { Text(it, color = Mc.Text, fontSize = 13.sp) }
    }
}

@Composable
private fun PeriodPicker(s: QuotaStrings, selected: Int, onSelect: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(s.today, s.d7, s.d30).forEachIndexed { i, label ->
            val on = i == selected
            Text(label, color = if (on) Mc.OnAccent else Mc.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, maxLines = 1,
                modifier = Modifier.weight(1f).heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
                    .background(if (on) Mc.Accent else Mc.ButtonDark)
                    .mcTag(keyedTag("mc-quota-range", label)).clickable { onSelect(i) }.padding(horizontal = 8.dp, vertical = 12.dp))
        }
    }
}

@Composable
private fun EngineRow(e: QuotaEngine, period: Int, s: QuotaStrings) {
    val p = e.period(period)
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                listOf(QuotaLogic.providerLabel(e.engine, s), e.model).filter { it.isNotBlank() }.joinToString("  ·  "),
                color = Mc.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(QuotaLogic.costText(p, s), color = Mc.Muted, fontSize = 13.sp, maxLines = 1)
        }
        if (p == null) {
            // No aggregate row this period: no usage reported, not unknown usage.
            Text(s.noPeriodUsage, color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
            return@Column
        }
        // Short lines instead of one long row, so 360 dp + large font never clips.
        Text(
            "${s.total} ${QuotaLogic.tokensText(p.totalTokens, s)}  ·  ${s.input} ${QuotaLogic.tokensText(p.inputTokens, s)}  ·  ${s.output} ${QuotaLogic.tokensText(p.outputTokens, s)}",
            color = Mc.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp),
        )
        Text(
            "${s.cache} ${QuotaLogic.tokensText(p.cacheRead, s)}/${QuotaLogic.tokensText(p.cacheCreation, s)}  ·  ${p.turns?.toString() ?: s.unknown} ${s.turns}  ·  ${p.toolCalls?.toString() ?: s.unknown} ${s.toolCalls}",
            color = Mc.Muted, fontSize = 13.sp,
        )
        if (p.costLabel.isNotBlank()) Text(p.costLabel, color = Mc.Muted, fontSize = 11.sp)
    }
}

/** Daily stacked bars (input under output), Canvas only. Unknown days draw as a hollow baseline tick. */
@Composable
private fun HistoryChart(days: List<QuotaDay>, s: QuotaStrings) {
    val max = days.maxOfOrNull { it.total } ?: 0
    val inColor = Mc.Text
    val outColor = Mc.Idle
    val baseColor = Mc.Border
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("${s.input} ${QuotaLogic.tokensText(days.sumOf { it.inputTokens }, s)}", color = Mc.Text, fontSize = 12.sp)
        Spacer(Modifier.width(12.dp))
        Text("${s.output} ${QuotaLogic.tokensText(days.sumOf { it.outputTokens }, s)}", color = Mc.Muted, fontSize = 12.sp)
        Spacer(Modifier.weight(1f))
        Text(QuotaLogic.tokensText(max, s), color = Mc.Muted, fontSize = 12.sp, maxLines = 1)
    }
    Canvas(
        Modifier.fillMaxWidth().height(120.dp).padding(top = 8.dp)
            .semantics { contentDescription = s.chartDesc },
    ) {
        val n = days.size.coerceAtLeast(1)
        val slot = size.width / n
        val barW = (slot * 0.62f).coerceAtLeast(2.dp.toPx())
        val base = size.height - 1.dp.toPx()
        drawLine(baseColor, Offset(0f, base), Offset(size.width, base), strokeWidth = 1.dp.toPx())
        days.forEachIndexed { i, d ->
            val x = slot * i + (slot - barW) / 2
            if (!d.known || max <= 0) {
                // No data for this day: a short baseline tick, not a zero-height "real" bar.
                drawRect(baseColor, Offset(x, base - 3.dp.toPx()), Size(barW, 3.dp.toPx()))
                return@forEachIndexed
            }
            val inH = (d.inputTokens.toFloat() / max) * (size.height - 8.dp.toPx())
            val outH = (d.outputTokens.toFloat() / max) * (size.height - 8.dp.toPx())
            if (inH > 0) drawRoundRect(inColor, Offset(x, base - inH), Size(barW, inH), CornerRadius(2.dp.toPx()))
            if (outH > 0) drawRoundRect(outColor, Offset(x, base - inH - outH), Size(barW, outH), CornerRadius(2.dp.toPx()))
            if (inH == 0f && outH == 0f) drawRect(baseColor, Offset(x, base - 3.dp.toPx()), Size(barW, 3.dp.toPx()))
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(shortDay(days.first().day), color = Mc.Muted, fontSize = 11.sp, maxLines = 1)
        Spacer(Modifier.weight(1f))
        Text(shortDay(days.last().day), color = Mc.Muted, fontSize = 11.sp, maxLines = 1)
    }
}

/** "2026-12-18" -> "18.12."; anything else passes through shortened. */
private fun shortDay(day: String): String {
    val p = day.split("-")
    return if (p.size == 3 && p[0].length == 4) "${p[2].trimStart('0')}.${p[1].trimStart('0')}." else day.take(10)
}

@Composable
private fun BotsCard(b: QuotaBots, s: QuotaStrings) {
    val cap = b.dailyCap
    McCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                when {
                    cap == null -> s.capUnknown
                    cap == 0L -> "${s.dailyCap}: ${s.unlimited}"   // daemon: daily_cap 0 = unlimited
                    else -> "${s.dailyCap}: $cap"
                },
                color = Mc.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f),
            )
            Chip("${b.queued?.toString() ?: s.unknown} ${s.queued}", Mc.Muted, Mc.ButtonDark)
            Chip("${b.running?.toString() ?: s.unknown} ${s.running}", Mc.Muted, Mc.ButtonDark)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 8.dp),
        ) {
            Chip("${b.sessions?.toString() ?: s.unknown} ${s.sessions}", Mc.Muted, Mc.ButtonDark)
            if (b.killSwitch == true) Chip(s.killSwitch, Mc.Bad, Mc.BadBg)
            if (b.label.isNotBlank()) Text(b.label, color = Mc.Muted, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        b.byAgent.forEach { a ->
            Column(Modifier.padding(top = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(QuotaLogic.providerLabel(a.agent, s), color = Mc.Text, fontSize = 14.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            a.used == null -> s.unknown
                            cap != null && cap > 0 -> "${a.used} / $cap"
                            else -> "${a.used}"
                        },
                        color = Mc.Muted, fontSize = 13.sp, maxLines = 1,
                    )
                }
                val used = a.used
                if (used != null && cap != null && cap > 0) {
                    val frac = (used.toFloat() / cap).coerceIn(0f, 1f)
                    val pct = used * 100.0 / cap
                    Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Mc.ButtonDark)) {
                        Box(Modifier.fillMaxWidth(frac).height(6.dp).clip(RoundedCornerShape(3.dp))
                            .background(bandColor(QuotaLogic.band(pct))))
                    }
                }
            }
        }
    }
}
