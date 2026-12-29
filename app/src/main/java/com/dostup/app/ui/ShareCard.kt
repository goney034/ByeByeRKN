package com.dostup.app.ui

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dostup.app.DostupApp
import com.dostup.app.R
import com.dostup.app.share.Hotspot
import com.dostup.app.share.ShareProxy
import com.dostup.app.share.TetherInterfaces
import com.dostup.app.vpn.VpnStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.extra.SuperArrow
import top.yukonga.miuix.kmp.extra.SuperSwitch

@Composable
internal fun ShareCard(enabled: Boolean, requestConnect: () -> Unit) {
    val context = LocalContext.current
    val app = DostupApp.instance
    val hotspot = app.hotspot
    val state by hotspot.state.collectAsStateWithLifecycle()
    val status by app.vpn.status.collectAsStateWithLifecycle()
    val failed by app.shareFailed.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val addresses by remember(enabled, state) {
        flow {
            while (enabled) {
                emit(TetherInterfaces.addresses(app).mapNotNull { it.hostAddress })
                delay(2_000)
            }
        }.flowOn(Dispatchers.IO)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    fun enable(createNetwork: Boolean) {
        app.store.updateSettings { it.copy(shareVpn = true) }
        if (createNetwork) hotspot.start()
        val now = app.vpn.status.value
        if (now == VpnStatus.Disconnected || now is VpnStatus.Failed) requestConnect()
    }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // A denied Wi-Fi permission still allows a manually enabled hotspot or USB tethering.
        enable(createNetwork = true)
    }
    fun start() {
        scope.launch {
            val existing = withContext(Dispatchers.IO) { TetherInterfaces.addresses(app).isNotEmpty() }
            if (existing || hotspot.permitted()) enable(createNetwork = !existing)
            else permissions.launch(hotspot.permissions)
        }
    }

    SectionCard {
        SuperSwitch(
            title = stringResource(R.string.share_vpn),
            summary = stringResource(R.string.share_vpn_summary),
            checked = enabled,
            onCheckedChange = { on ->
                if (on) start() else {
                    app.store.updateSettings { it.copy(shareVpn = false) }
                    hotspot.stop()
                }
            },
            insideMargin = RowMargin,
        )
        if (!enabled) return@SectionCard
        val wifi = state as? Hotspot.State.Active
        if (wifi != null) {
            RowDivider()
            BasicComponent(
                title = stringResource(R.string.share_wifi_name, wifi.ssid),
                summary = stringResource(R.string.share_password, wifi.password),
                insideMargin = RowMargin,
            )
        }
        RowDivider()
        when {
            failed -> BasicComponent(title = stringResource(R.string.share_failed), insideMargin = RowMargin)
            status == VpnStatus.Disconnected || status is VpnStatus.Failed -> SuperArrow(
                title = stringResource(R.string.share_connect), onClick = { start() }, insideMargin = RowMargin,
            )
            status !is VpnStatus.Connected || state == Hotspot.State.Starting -> BasicComponent(
                title = stringResource(R.string.share_starting), insideMargin = RowMargin,
            )
            addresses.isNotEmpty() -> BasicComponent(
                title = stringResource(R.string.share_address),
                summary = addresses.joinToString("\n") { "$it:${ShareProxy.DEFAULT_PORT}" } +
                    "\n" + stringResource(R.string.share_protocols),
                insideMargin = RowMargin,
            )
            else -> SuperArrow(
                title = stringResource(R.string.share_start),
                summary = stringResource(if (state == Hotspot.State.Unavailable) R.string.share_unavailable else R.string.share_no_hotspot),
                onClick = { start() }, insideMargin = RowMargin,
            )
        }
        if (wifi == null && state != Hotspot.State.Starting && addresses.isEmpty()) {
            RowDivider()
            SuperArrow(
                title = stringResource(R.string.share_system), insideMargin = RowMargin,
                onClick = {
                    val opened = listOf("android.settings.TETHER_SETTINGS", Settings.ACTION_WIRELESS_SETTINGS,
                        Settings.ACTION_SETTINGS).any { runCatching { context.startActivity(Intent(it)) }.isSuccess }
                    if (!opened) Toast.makeText(context, R.string.err_open_link, Toast.LENGTH_SHORT).show()
                },
            )
        }
        RowDivider()
        BasicComponent(
            title = stringResource(R.string.share_how),
            summary = stringResource(R.string.share_how_summary),
            insideMargin = RowMargin,
        )
    }
}
