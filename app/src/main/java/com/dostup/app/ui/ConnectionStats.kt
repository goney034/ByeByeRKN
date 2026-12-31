package com.dostup.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dostup.app.R
import com.dostup.app.vpn.ResponseLevel
import com.dostup.app.vpn.Traffic
import com.dostup.app.vpn.VpnController
import com.dostup.app.vpn.VpnStatus
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun ConnectionStats(vpn: VpnController, session: VpnStatus.Connected) = key(session) {
    val traffic by vpn.traffic.collectAsStateWithLifecycle()
    val response by remember(vpn) { vpn.responseTimes(session) }.collectAsStateWithLifecycle(initialValue = null)
    StatsRow(traffic, response)
}

/** Shared with the Xray tab, which passes its own accent. */
@Composable
internal fun StatsRow(traffic: Traffic, response: Long?, accent: Color = Palette.brand) {
    val level = ResponseLevel.of(response)
    val latency = response?.let { stringResource(R.string.unit_ms, it) } ?: "—"
    val down = rate(traffic.rxPerSecond)
    val up = rate(traffic.txPerSecond)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 300.dp * LocalDensity.current.fontScale
        val responseTitle = stringResource(R.string.stat_response)
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (compact) {
                Row(
                    Modifier.semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Signal(level)
                    Text(responseTitle, color = Palette.textTertiary, fontSize = 12.sp)
                    MetricValue(latency)
                }
                Spacer(Modifier.height(10.dp))
            }
            Row(Modifier.fillMaxWidth()) {
                if (!compact) {
                    Metric(responseTitle, latency, Modifier.weight(1f)) { Signal(level) }
                }
                Metric(stringResource(R.string.stat_download), down, Modifier.weight(1f)) {
                    Arrow(download = true, accent)
                }
                Metric(stringResource(R.string.stat_upload), up, Modifier.weight(1f)) {
                    Arrow(download = false, accent)
                }
            }
        }
    }
}

@Composable
private fun Metric(
    label: String, value: String, modifier: Modifier, icon: @Composable () -> Unit,
) {
    Column(modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            icon()
            Text(label, color = Palette.textTertiary, fontSize = 12.sp)
        }
        Spacer(Modifier.height(3.dp))
        MetricValue(value)
    }
}

@Composable
private fun MetricValue(value: String) {
    Text(ltr(value), color = Palette.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center)
}

@Composable
private fun Signal(level: ResponseLevel) {
    val (target, description) = when (level) {
        ResponseLevel.GOOD -> Color(0xFF4ADE80) to R.string.response_good
        ResponseLevel.FAIR -> Color(0xFFFACC15) to R.string.response_fair
        ResponseLevel.SLOW -> Palette.danger to R.string.response_slow
        ResponseLevel.UNKNOWN -> Palette.bgPanel to R.string.response_unknown
    }
    val color by animateColorAsState(target, tween(180), label = "response")
    val label = stringResource(description)
    Canvas(Modifier.size(16.dp).semantics { contentDescription = label }) {
        val unit = size.width / 16
        repeat(3) { i ->
            val height = (4 + 5 * i) * unit
            drawRoundRect(
                if (i < level.bars) color else Palette.bgPanel,
                Offset((1 + i * 5) * unit, 15 * unit - height),
                Size(3.6f * unit, height), CornerRadius(1.2f * unit),
            )
        }
    }
}

@Composable
private fun Arrow(download: Boolean, color: Color) {
    Canvas(Modifier.size(16.dp)) {
        val unit = size.width / 16
        val direction = if (download) 1 else -1
        val tip = center + Offset(0f, direction * 5.5f * unit)
        fun line(from: Offset) = drawLine(color, from, tip, 1.8f * unit, StrokeCap.Round)
        line(center - Offset(0f, direction * 5.5f * unit))
        line(tip + Offset(-4 * unit, -direction * 4 * unit))
        line(tip + Offset(4 * unit, -direction * 4 * unit))
    }
}

// Keep the number before its unit in RTL layouts.
private fun ltr(value: String) = "\u2066$value\u2069"

@Composable
private fun rate(bytes: Long?) = bytes?.let { stringResource(R.string.stat_rate, formatBytes(it)) } ?: "—"

@Composable
private fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> stringResource(R.string.size_bytes, bytes)
    bytes < 1024 * 1024 -> stringResource(R.string.size_kb, bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> stringResource(R.string.size_mb, bytes / (1024.0 * 1024))
    else -> stringResource(R.string.size_gb, bytes / (1024.0 * 1024 * 1024))
}
