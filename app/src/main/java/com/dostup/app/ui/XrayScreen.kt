package com.dostup.app.ui

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.net.VpnService
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.dostup.app.R
import com.dostup.app.vpn.VpnController
import com.dostup.app.vpn.VpnStatus
import com.dostup.app.xray.LinkParser
import com.dostup.app.xray.XrayVpnService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton

private const val MAX_BYTES = 1024 * 1024

private fun load(context: Context): List<String> {
    val saved = context.getSharedPreferences("xray", Context.MODE_PRIVATE).getString("servers", null) ?: return emptyList()
    val a = JSONArray(saved)
    return List(a.length()) { a.getString(it) }
}

private fun save(context: Context, list: List<String>, selected: Int) {
    context.getSharedPreferences("xray", Context.MODE_PRIVATE).edit()
        .putString("servers", JSONArray(list).toString()).putInt("selected", selected).apply()
}

private fun readText(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.openInputStream(uri)!!.use { input ->
        val buffer = ByteArray(MAX_BYTES)
        var size = 0
        while (size < buffer.size) {
            val n = input.read(buffer, size, buffer.size - size)
            if (n < 0) break
            size += n
        }
        String(buffer, 0, size, Charsets.UTF_8)
    }
}.getOrNull()

/** Fork: the second VPN of the app, for the user's own V2Ray/Xray servers. */
@Composable
fun XrayScreen(vpn: VpnController) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var servers by remember { mutableStateOf(load(context)) }
    var selected by remember {
        mutableIntStateOf(context.getSharedPreferences("xray", Context.MODE_PRIVATE).getInt("selected", 0))
    }
    var status by remember { mutableStateOf(XrayVpnService.OFF) }
    var detail by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                status = intent.getStringExtra(XrayVpnService.EXTRA_STATUS) ?: XrayVpnService.OFF
                detail = intent.getStringExtra(XrayVpnService.EXTRA_DETAIL).orEmpty()
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(XrayVpnService.ACTION_STATUS), ContextCompat.RECEIVER_NOT_EXPORTED)
        XrayVpnService.query(context)
        onDispose { context.unregisterReceiver(receiver) }
    }

    fun toast(id: Int, vararg args: Any) = Toast.makeText(context, resources.getString(id, *args), Toast.LENGTH_LONG).show()

    fun import(text: String?) {
        if (text == null) return toast(R.string.xray_read_failed)
        if (text.trimStart().startsWith("NPV")) return toast(R.string.xray_encrypted)
        val added = LinkParser.split(text).filter { LinkParser.parse(it) != null && it !in servers }
        if (added.isEmpty()) return toast(R.string.xray_nothing)
        servers = servers + added
        save(context, servers, selected)
        toast(R.string.xray_added, added.size)
    }

    fun start() {
        val server = servers.getOrNull(selected)?.let(LinkParser::parse) ?: return toast(R.string.xray_pick)
        status = XrayVpnService.CONNECTING
        scope.launch {
            // One VPN at a time: WARP goes down first, and stops trying to come back.
            vpn.disconnect()
            vpn.status.first { it == VpnStatus.Disconnected }
            XrayVpnService.start(context, LinkParser.config(server))
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) start() else toast(R.string.toast_vpn_permission_needed)
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) import(readText(context, uri))
    }
    val active = status == XrayVpnService.CONNECTING || status == XrayVpnService.CONNECTED || status == XrayVpnService.NO_REPLY

    Column(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Xray", color = Palette.textPrimary, fontSize = 22.sp)
        val label = when (status) {
            XrayVpnService.CONNECTING -> R.string.xray_connecting
            XrayVpnService.CONNECTED -> R.string.xray_connected
            XrayVpnService.NO_REPLY -> R.string.xray_no_reply
            XrayVpnService.FAILED -> R.string.xray_failed
            else -> R.string.xray_off
        }
        Text(stringResource(label) + if (detail.isEmpty()) "" else "\n$detail", color = Palette.textPrimary, maxLines = 4)
        TextButton(
            stringResource(if (active) R.string.xray_disconnect else R.string.xray_connect),
            {
                if (active) XrayVpnService.stop(context) else {
                    val ask = VpnService.prepare(context)
                    if (ask == null) start() else permission.launch(ask)
                }
            },
            Modifier.fillMaxWidth(),
            colors = ButtonDefaults.textButtonColorsPrimary(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(stringResource(R.string.xray_paste), {
                val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                import(clip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty())
            }, Modifier.weight(1f))
            TextButton(stringResource(R.string.xray_file), { file.launch(arrayOf("*/*")) }, Modifier.weight(1f))
        }
        if (servers.isEmpty()) Text(stringResource(R.string.xray_empty), color = Palette.textQuaternary)
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(servers) { index, raw ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        selected = index
                        save(context, servers, selected)
                    }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        (if (index == selected) "● " else "○ ") + (remember(raw) { LinkParser.parse(raw)?.name } ?: "?"),
                        Modifier.weight(1f),
                        color = if (index == selected) Palette.brand else Palette.textPrimary,
                    )
                    TextButton(stringResource(R.string.xray_delete), {
                        servers = servers.filterIndexed { i, _ -> i != index }
                        if (index < selected) selected--
                        save(context, servers, selected)
                    })
                }
            }
        }
    }
}
