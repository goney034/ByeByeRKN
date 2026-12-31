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
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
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

private fun loadSubs(context: Context): Map<String, List<String>> {
    val o = JSONObject(context.getSharedPreferences("xray", Context.MODE_PRIVATE).getString("subs", null) ?: "{}")
    return o.keys().asSequence().associateWith { url -> o.getJSONArray(url).let { a -> List(a.length()) { a.getString(it) } } }
}

private fun saveSubs(context: Context, subs: Map<String, List<String>>) {
    val o = JSONObject()
    subs.forEach { (url, list) -> o.put(url, JSONArray(list)) }
    context.getSharedPreferences("xray", Context.MODE_PRIVATE).edit().putString("subs", o.toString()).apply()
}

/** Null when the address can't be reached or holds no server we can use, so old servers are kept. */
private suspend fun fetch(url: String): List<String>? = withContext(Dispatchers.IO) {
    runCatching {
        // Panels choose the answer's format by client name; this one gets plain share links.
        val request = Request.Builder().url(url).header("User-Agent", "v2rayNG/1.8").build()
        OkHttpClient().newCall(request).execute().use { response ->
            val source = response.body!!.source()
            require(response.isSuccessful && !source.request(MAX_BYTES + 1L))
            LinkParser.subscription(source.readUtf8()).ifEmpty { null }
        }
    }.getOrNull()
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

/** Fork: the second VPN of the app, for the user's own V2Ray/Xray servers. Looks like Home, in its own colour. */
@Composable
fun XrayScreen(vpn: VpnController) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    var servers by remember { mutableStateOf(load(context)) }
    var selected by remember {
        mutableIntStateOf(context.getSharedPreferences("xray", Context.MODE_PRIVATE).getInt("selected", 0))
    }
    var subs by remember { mutableStateOf(loadSubs(context)) }
    var updating by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(XrayVpnService.OFF) }
    var detail by remember { mutableStateOf("") }
    var ping by remember { mutableLongStateOf(-1L) }
    var since by remember { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }

    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                status = intent.getStringExtra(XrayVpnService.EXTRA_STATUS) ?: XrayVpnService.OFF
                detail = intent.getStringExtra(XrayVpnService.EXTRA_DETAIL).orEmpty()
                ping = intent.getLongExtra(XrayVpnService.EXTRA_PING, -1)
                since = intent.getLongExtra(XrayVpnService.EXTRA_SINCE, 0)
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(XrayVpnService.ACTION_STATUS), ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    // Live ping: only while this screen is in front.
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var tick = 0
            while (true) {
                if (tick++ % 3 == 0) XrayVpnService.query(context)
                now = System.currentTimeMillis()
                delay(1000)
            }
        }
    }

    fun toast(id: Int, vararg args: Any) = Toast.makeText(context, resources.getString(id, *args), Toast.LENGTH_LONG).show()

    fun setServers(list: List<String>) {
        val current = servers.getOrNull(selected)
        servers = list
        selected = list.indexOf(current).coerceAtLeast(0)
        save(context, servers, selected)
    }

    fun import(text: String?) {
        if (text == null) return toast(R.string.xray_read_failed)
        if (text.trimStart().startsWith("NPV")) return toast(R.string.xray_encrypted)
        val added = LinkParser.split(text).filter { LinkParser.parse(it) != null && it !in servers }
        if (added.isEmpty()) return toast(R.string.xray_nothing)
        setServers(servers + added)
        toast(R.string.xray_added, added.size)
    }

    fun update(urls: Collection<String>) {
        if (updating) return
        updating = true
        scope.launch {
            var count = 0
            for (url in urls.toList()) {
                val fresh = fetch(url) ?: continue
                val old = subs[url].orEmpty().toSet()
                setServers((servers.filterNot { it in old } + fresh).distinct())
                subs = subs + (url to fresh)
                saveSubs(context, subs)
                count += fresh.size
            }
            updating = false
            if (count == 0) toast(R.string.xray_sub_failed) else toast(R.string.xray_sub_done, count)
        }
    }

    fun clipboard() = context.getSystemService(ClipboardManager::class.java).primaryClip
        ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()

    fun start() {
        val server = servers.getOrNull(selected)?.let(LinkParser::parse) ?: return toast(R.string.xray_pick)
        status = XrayVpnService.CONNECTING
        detail = ""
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
    val connected = status == XrayVpnService.CONNECTED
    val working = status == XrayVpnService.CONNECTING
    val active = connected || working || status == XrayVpnService.NO_REPLY
    val server = servers.getOrNull(selected)?.let { raw -> remember(raw) { LinkParser.parse(raw) } }

    LazyColumn(
        Modifier.fillMaxSize().background(Palette.bgBase).statusBarsPadding(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                ConnectButton(
                    connected = connected,
                    working = working,
                    label = stringResource(when {
                        working -> R.string.status_connecting
                        active -> R.string.action_disconnect
                        else -> R.string.action_connect
                    }),
                    accent = Palette.xray,
                ) {
                    if (active) XrayVpnService.stop(context) else {
                        val ask = VpnService.prepare(context)
                        if (ask == null) start() else permission.launch(ask)
                    }
                }
                Spacer(Modifier.height(36.dp))
                val line = when (status) {
                    XrayVpnService.CONNECTING -> stringResource(R.string.xray_connecting)
                    XrayVpnService.CONNECTED -> stringResource(
                        R.string.xray_duration,
                        DateUtils.formatElapsedTime((now - since).coerceAtLeast(0) / 1000),
                    )
                    XrayVpnService.NO_REPLY -> stringResource(R.string.xray_no_reply)
                    XrayVpnService.FAILED -> if ("without TLS" in detail) stringResource(R.string.xray_no_tls)
                    else stringResource(R.string.xray_failed) + "\n" + detail
                    else -> stringResource(R.string.xray_off)
                }
                Text(
                    line,
                    color = when (status) {
                        XrayVpnService.CONNECTED -> Palette.xray
                        XrayVpnService.FAILED, XrayVpnService.NO_REPLY -> Palette.danger
                        else -> Palette.textTertiary
                    },
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
        item {
            SectionCard {
                Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(server?.name ?: "Xray", color = Palette.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    server?.let { Text(it.outbound.optString("protocol"), color = Palette.textTertiary, fontSize = 14.sp) }
                    if (active && ping >= 0) {
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.xray_ping, ping), color = Palette.xray, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(stringResource(R.string.xray_paste), { import(clipboard()) }, Modifier.weight(1f))
                TextButton(stringResource(R.string.xray_file), { file.launch(arrayOf("*/*")) }, Modifier.weight(1f))
            }
        }
        item { SectionTitle(stringResource(R.string.xray_subs)) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(stringResource(R.string.xray_sub_add), {
                    val url = clipboard().trim()
                    if (url.startsWith("https://") && url.none { it.isWhitespace() }) update(listOf(url)) else toast(R.string.xray_sub_bad)
                }, Modifier.weight(1f), enabled = !updating)
                TextButton(stringResource(R.string.xray_sub_update), { update(subs.keys) }, Modifier.weight(1f), enabled = !updating && subs.isNotEmpty())
            }
        }
        items(subs.keys.toList()) { url ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // Only the host: the rest of a subscription address is a secret token.
                Text("${Uri.parse(url).host} (${subs[url]?.size ?: 0})", Modifier.weight(1f), color = Palette.textSecondary)
                TextButton(stringResource(R.string.xray_delete), {
                    val old = subs[url].orEmpty().toSet()
                    setServers(servers.filterNot { it in old })
                    subs = subs - url
                    saveSubs(context, subs)
                }, enabled = !updating)
            }
        }
        if (servers.isEmpty()) item { Text(stringResource(R.string.xray_empty), color = Palette.textQuaternary) }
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
                    color = if (index == selected) Palette.xray else Palette.textPrimary,
                )
                TextButton(stringResource(R.string.xray_delete), { setServers(servers.filterIndexed { i, _ -> i != index }) })
            }
        }
    }
}
