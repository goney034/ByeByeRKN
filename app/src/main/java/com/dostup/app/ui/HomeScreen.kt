package com.dostup.app.ui

import android.widget.Toast
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import android.content.pm.PackageManager
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dostup.app.BuildConfig
import com.dostup.app.R
import com.dostup.app.data.RouteCheck
import com.dostup.app.data.SplitMode
import com.dostup.app.data.Store
import com.dostup.app.split.AppCatalog
import com.dostup.app.system.BackgroundWork
import com.dostup.app.update.ApkInstaller
import com.dostup.app.update.UpdateChecker
import com.dostup.app.vpn.ExitInfo
import com.dostup.app.vpn.VpnController
import com.dostup.app.vpn.VpnStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.extra.SuperSwitch

@Composable
fun HomeScreen(
    vpn: VpnController,
    store: Store,
    updates: UpdateChecker,
    requestConnect: () -> Unit,
    openApps: () -> Unit,
    openSettings: () -> Unit,
    openUpdate: () -> Unit,
) {
    val status by vpn.status.collectAsStateWithLifecycle()
    val exit by vpn.exit.collectAsStateWithLifecycle()
    val newVersion by updates.newVersion.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Only on phones whose makers stop background apps on their own; the fix is in Settings.
    var backgroundAtRisk by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        backgroundAtRisk = BackgroundWork.aggressiveMaker && !BackgroundWork.batteryUnrestricted(context)
    }

    val buttonFocus = remember { FocusRequester() }
    // A TV remote has nothing to start from: put it on the main button.
    LaunchedEffect(Unit) {
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) runCatching { buttonFocus.requestFocus() }
    }
    val chips: @Composable ColumnScope.() -> Unit = {
        SplitChip(store, openApps)
        newVersion?.let { version ->
            Spacer(Modifier.height(8.dp))
            HomeChip(Icons.Outlined.Info, stringResource(R.string.update_available, version), openUpdate)
        }
        if (backgroundAtRisk) {
            Spacer(Modifier.height(8.dp))
            HomeChip(Icons.Outlined.Warning, stringResource(R.string.background_chip), openSettings)
        }
    }
    val button: @Composable (Dp) -> Unit = { size ->
        ConnectButton(
            connected = status is VpnStatus.Connected,
            working = status is VpnStatus.Working,
            label = stringResource(when (status) {
                is VpnStatus.Connected -> R.string.action_disconnect
                is VpnStatus.Working -> R.string.status_connecting
                VpnStatus.Disconnecting -> R.string.status_disconnecting
                else -> R.string.action_connect
            }),
            modifier = Modifier.focusRequester(buttonFocus),
            diameter = size,
            enabled = status != VpnStatus.Disconnecting,
        ) {
            when (status) {
                VpnStatus.Disconnected, is VpnStatus.Failed -> requestConnect()
                else -> vpn.disconnect()
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Palette.bgBase).statusBarsPadding()) {
        ThemeToggle(Modifier.align(Alignment.TopEnd).padding(8.dp))
        // TVs and phones turned sideways: side by side, since a column doesn't fit the height.
        if (maxWidth > maxHeight && maxWidth >= WIDE_LAYOUT_MIN_WIDTH) {
            Row(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(horizontal = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    chips()
                    Spacer(Modifier.height(16.dp))
                    // A phone on its side is short: a smaller button leaves room for the status.
                    button(150.dp)
                    Spacer(Modifier.height(12.dp))
                    StatusLine(status)
                }
                Spacer(Modifier.width(32.dp))
                Box(Modifier.weight(1f)) { ServerCard(status, vpn, store, exit, sheet = false) }
            }
        } else {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(16.dp))
                chips()
                Spacer(Modifier.weight(1f))
                button(190.dp)
                Spacer(Modifier.height(36.dp))
                StatusLine(status)
                Spacer(Modifier.weight(1f))
                ServerCard(status, vpn, store, exit)
            }
        }
    }
}

private val WIDE_LAYOUT_MIN_WIDTH = 600.dp

/** Amnezia-style connect button: a thin ring with a soft glow, a spinning arc while connecting. */
@Composable
internal fun ConnectButton(
    connected: Boolean,
    working: Boolean,
    label: String,
    modifier: Modifier = Modifier,
    diameter: Dp = 190.dp,
    enabled: Boolean = true,
    accent: Color = Palette.brand,
    onClick: () -> Unit,
) {
    val active by animateFloatAsState(if (connected) 1f else 0f, tween(230), label = "ring")
    val sweep by animateFloatAsState(if (working) 160f else 360f, tween(260), label = "sweep")

    // Spins only while connecting, so an idle screen doesn't redraw every frame. The angle comes from
    // the frame clock, not from an animation: phones that switch animations off (MIUI power saving,
    // "remove animations") make animateTo finish at once, and the arc then looked frozen.
    var rotation by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(working) {
        if (working) {
            var last = withFrameNanos { it }
            while (isActive) {
                val now = withFrameNanos { it }
                rotation = (rotation + (now - last) / 1_000_000_000f * 360f) % 360f
                last = now
            }
        }
    }

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // A remote or keyboard needs to see where it is: the ring thickens and lights up.
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, label = "press")

    Box(
        modifier
            .size(diameter)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .drawWithCache {
                val stroke = (if (focused) 4.dp else 2.dp).toPx()
                val radius = (size.minDimension - stroke) / 2
                // Soft glow on both sides of the ring, fading out over glowWidth.
                val glowWidth = 30.dp.toPx()
                val outer = radius + glowWidth
                fun halo(color: Color) = Brush.radialGradient(
                        0f to Color.Transparent,
                        (radius - glowWidth) / outer to Color.Transparent,
                        radius / outer to color.copy(alpha = 0.22f),
                        1f to Color.Transparent,
                        center = Offset(size.width / 2, size.height / 2),
                        radius = outer,
                )
                val idle = if (focused) accent else Palette.textSecondary
                val dim = halo(idle)
                val bright = halo(accent)
                val style = Stroke(stroke, cap = StrokeCap.Round)
                onDrawBehind {
                    val progress = active.coerceIn(0f, 1f)
                    if (progress < 1f) drawCircle(dim, outer, alpha = 0.35f * (1f - progress))
                    if (progress > 0f) drawCircle(bright, outer, alpha = progress)
                    rotate(rotation) {
                        drawArc(
                            color = lerp(idle, accent, progress),
                            startAngle = 100f,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = Offset(center.x - radius, center.y - radius),
                            size = Size(radius * 2, radius * 2),
                            style = style,
                        )
                    }
                }
            }
            // Clipped after drawing so the glow can spill outside the circle.
            .clip(RoundedCornerShape(50))
            .clickable(interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (connected) accent else Palette.textPrimary,
            fontSize = (20f * diameter.value / 190f).sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun StatusLine(status: VpnStatus) {
    val now by produceState(System.currentTimeMillis(), status) {
        while (status is VpnStatus.Connected) {
            value = System.currentTimeMillis()
            delay(1000)
        }
    }
    val (text, color) = when (status) {
        VpnStatus.Disconnected -> stringResource(R.string.status_idle_hint) to Palette.textTertiary
        VpnStatus.Disconnecting -> "" to Palette.textTertiary
        is VpnStatus.Working -> status.stage to Palette.textTertiary
        is VpnStatus.Failed -> status.message to Palette.danger
        is VpnStatus.Connected -> {
            val duration = formatDuration((now - status.since) / 1000)
            val line = stringResource(when {
                status.reserve && !status.verified -> R.string.status_internet_only
                status.verified -> R.string.status_connected
                else -> R.string.status_connected_unverified
            }, duration)
            val warning = when (status.check) {
                RouteCheck.RUSSIAN_EXIT -> R.string.status_degraded
                RouteCheck.TELEGRAM_UNREACHABLE -> R.string.status_telegram_unreachable
                RouteCheck.UNKNOWN_REGION -> R.string.status_region_unknown
                RouteCheck.NETWORK_PENDING -> R.string.status_network_pending
                else -> null
            }
            (if (warning != null) line + "\n" + stringResource(warning) else line) to Palette.brand
        }
    }
    Text(
        text,
        color = color,
        fontSize = 15.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 32.dp).heightIn(min = 44.dp),
    )
}

@Composable
private fun SplitChip(store: Store, onClick: () -> Unit) {
    val context = LocalContext.current
    val settings by store.settings.collectAsStateWithLifecycle()
    val label by produceState(stringResource(R.string.split_tunnel), settings.splitMode, settings.excludedApps, settings.includedApps) {
        value = withContext(Dispatchers.IO) {
            val res = context.resources
            when (settings.splitMode) {
                SplitMode.ALL -> res.getString(R.string.split_chip_off)
                SplitMode.EXCLUDE -> AppCatalog.installedOnly(context, settings.excludedApps).size
                    .let { res.getQuantityString(R.plurals.split_chip_direct, it, it) }
                SplitMode.INCLUDE -> AppCatalog.installedOnly(context, settings.includedApps).size
                    .let { res.getQuantityString(R.plurals.split_chip_only, it, it) }
            }
        }
    }
    HomeChip(Icons.AutoMirrored.Outlined.List, label, onClick)
}

@Composable
private fun HomeChip(icon: ImageVector, label: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Row(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Palette.bgSurface)
            .border(1.5.dp, if (focused) Palette.brand else Color.Transparent, RoundedCornerShape(12.dp))
            .clickable(interaction, LocalIndication.current, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = Palette.textTertiary)
        Spacer(Modifier.width(8.dp))
        Text(label, color = Palette.textSecondary, fontSize = 14.sp)
    }
}

/** Bottom sheet-like summary of the server, like Amnezia's server drawer. */
@Composable
private fun ServerCard(status: VpnStatus, vpn: VpnController, store: Store, exit: ExitInfo?, sheet: Boolean = true) {
    val connected = status as? VpnStatus.Connected
    val custom = store.customConfig != null
    Column(
        Modifier
            .fillMaxWidth()
            .clip(if (sheet) RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp) else RoundedCornerShape(24.dp))
            .background(Palette.bgSurface)
            .animateContentSize(tween(230))
            .padding(start = 20.dp, end = 20.dp, top = if (sheet) 10.dp else 22.dp, bottom = 18.dp),
    ) {
        // The handle belongs to a sheet at the bottom of the screen, not to a card beside the button.
        if (sheet) {
            Box(
                Modifier.align(Alignment.CenterHorizontally).size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp)).background(Palette.bgPanel),
            )
            Spacer(Modifier.height(14.dp))
        }
        Text(
            if (custom) stringResource(R.string.server_custom) else "Cloudflare WARP",
            color = Palette.textPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        // Where traffic really leaves says more to a person than a server address.
        val language = LocalConfiguration.current.locales[0].language
        val place = connected?.let { exit?.city(language) ?: it.endpoint } ?: stringResource(R.string.server_auto)
        val protocol = if (connected?.masque != null) "MASQUE" else "AmneziaWG"
        val variant = connected?.masque?.title ?: connected?.obfuscation?.let { stringResource(it.titleRes) }
        Text(
            listOfNotNull(place, protocol, variant).joinToString(" · "),
            color = Palette.textTertiary,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        if (connected != null) {
            Spacer(Modifier.height(16.dp))
            ConnectionStats(vpn, connected)
        }
        if (!custom) {
            val settings by store.settings.collectAsStateWithLifecycle()
            val context = LocalContext.current
            Spacer(Modifier.height(14.dp))
            RowDivider()
            SuperSwitch(
                title = stringResource(R.string.quick_connect),
                summary = stringResource(R.string.quick_connect_summary),
                checked = settings.quickConnect,
                insideMargin = PaddingValues(top = 12.dp, bottom = 2.dp),
                onCheckedChange = { enabled ->
                    store.updateSettings { it.copy(quickConnect = enabled) }
                    if (status is VpnStatus.Connected || status is VpnStatus.Working) {
                        Toast.makeText(context, R.string.quick_connect_next, Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }
    }
}

private fun formatDuration(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Fork: day/night button. Shows a sun on the night screen (tap for day) and a moon on the day screen. */
@Composable
private fun ThemeToggle(modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val dark = AppTheme.isDark
    val color = Palette.textSecondary
    val label = stringResource(if (dark) R.string.theme_switch_to_day else R.string.theme_switch_to_night)
    Box(
        modifier
            .size(48.dp)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .clickable(role = androidx.compose.ui.semantics.Role.Button) { AppTheme.toggle(context) }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Canvas(Modifier.size(24.dp)) {
            val c = center
            if (dark) {
                // Sun: a disc with eight rays.
                val r = size.minDimension * 0.22f
                drawCircle(color, r, c)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val dx = Math.cos(a).toFloat()
                    val dy = Math.sin(a).toFloat()
                    drawLine(
                        color,
                        androidx.compose.ui.geometry.Offset(c.x + dx * r * 1.6f, c.y + dy * r * 1.6f),
                        androidx.compose.ui.geometry.Offset(c.x + dx * r * 2.2f, c.y + dy * r * 2.2f),
                        strokeWidth = 2.dp.toPx(),
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    )
                }
            } else {
                // Moon: a disc with a bite taken out of it.
                val r = size.minDimension * 0.42f
                val path = androidx.compose.ui.graphics.Path().apply {
                    addOval(androidx.compose.ui.geometry.Rect(c, r))
                }
                val bite = androidx.compose.ui.graphics.Path().apply {
                    addOval(androidx.compose.ui.geometry.Rect(androidx.compose.ui.geometry.Offset(c.x + r * 0.55f, c.y - r * 0.45f), r * 0.85f))
                }
                val moon = androidx.compose.ui.graphics.Path.combine(androidx.compose.ui.graphics.PathOperation.Difference, path, bite)
                drawPath(moon, color)
            }
        }
    }
}
