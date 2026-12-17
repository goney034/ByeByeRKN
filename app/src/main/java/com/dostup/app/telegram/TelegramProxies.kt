package com.dostup.app.telegram

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Only plain 16-byte secrets and literal public IPv4 upstreams are supported. */
internal class TelegramProxy private constructor(val server: String, val port: Int, private val secret: String) {
    fun toJson(): JSONObject = JSONObject().put("endpoint", "$server:$port").put("secret", secret)

    companion object {
        private val secretFormat = Regex("[0-9a-f]{32}")

        fun parse(line: String): TelegramProxy? {
            if (line.length > 1024 || '#' in line) return null
            val query = when {
                line.startsWith("tg://proxy?") || line.startsWith("https://t.me/proxy?") -> line.substringAfter('?')
                else -> return null
            }
            val url = "https://t.me/proxy?$query".toHttpUrlOrNull() ?: return null
            if (url.querySize != 3) return null
            val host = url.queryParameter("server")?.lowercase() ?: return null
            val port = url.queryParameter("port")?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val secret = url.queryParameter("secret")?.lowercase() ?: return null
            if (!validServer(host) || !secretFormat.matches(secret)) return null
            return TelegramProxy(host, port, secret)
        }

        private fun validServer(host: String): Boolean {
            if (host.length > 253) return false
            val labels = host.split('.')
            if (labels.size != 4) return false
            val ip = labels.map { part ->
                val octet = part.toIntOrNull() ?: return false
                if (octet !in 0..255 || octet.toString() != part) return false
                octet
            }
            return ip[0] in 1..223 && ip[0] != 10 && ip[0] != 127 &&
                !(ip[0] == 169 && ip[1] == 254) && !(ip[0] == 172 && ip[1] in 16..31) &&
                !(ip[0] == 192 && ip[1] == 168) && !(ip[0] == 100 && ip[1] in 64..127)
        }
    }
}

internal object TelegramProxies {
    // The user's choice applies to every WARP exit, including quick connections.
    fun shouldUse(enabled: Boolean, available: Boolean) = enabled && available
    const val REFRESH_MS = 24 * 60 * 60 * 1000L
    fun fresh(savedAt: Long, now: Long) = savedAt > 0 && now - savedAt in 0 until REFRESH_MS
    private const val FEED = "https://raw.githubusercontent.com/SoliSpirit/mtproto/master/verified.txt"
    private const val MAX_BYTES = 1_048_576L
    private val client = OkHttpClient.Builder()
        .callTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    fun parseList(text: String): List<TelegramProxy> = text.removePrefix("\uFEFF").lineSequence()
        .mapNotNull { TelegramProxy.parse(it.trim()) }
        .distinctBy { it.server }
        .take(256)
        .toList()

    /** Replacing the tunnel cancels the pending download. */
    suspend fun fetch(): String? = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(Request.Builder().url(FEED).build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resume(null)

            override fun onResponse(call: Call, response: Response) {
                val proxies = try {
                    response.use {
                        val source = it.body?.source()
                        if (!it.isSuccessful || source == null || source.request(MAX_BYTES + 1)) emptyList()
                        else parseList(source.readUtf8())
                    }
                } catch (_: IOException) {
                    emptyList()
                }
                continuation.resume(proxies.takeIf { it.isNotEmpty() }?.let { list ->
                    JSONArray(list.shuffled().map { it.toJson() }).toString()
                })
            }
        })
    }
}
