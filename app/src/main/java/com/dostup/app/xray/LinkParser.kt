package com.dostup.app.xray

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

/** One server: a display name and an Xray outbound. */
data class Server(val name: String, val outbound: JSONObject)

/** Reads share links (vless, vmess, trojan, ss, socks) and Xray JSON. Encrypted files are not read. */
object LinkParser {
    private val PROXIES = setOf("vless", "vmess", "trojan", "shadowsocks", "socks")

    /** Splits pasted text into entries: a whole JSON document, or one link per line. */
    fun split(text: String): List<String> {
        val t = text.trim().removePrefix("\uFEFF")
        return if (t.startsWith("{")) listOf(t) else t.lines().map { it.trim() }.filter { "://" in it }
    }

    fun parse(entry: String): Server? = runCatching {
        when (entry.substringBefore("://").lowercase()) {
            "vmess" -> vmess(entry)
            "vless" -> uriServer(entry, "vless")
            "trojan" -> uriServer(entry, "trojan")
            "ss" -> shadowsocks(entry)
            "socks", "socks5" -> socks(entry)
            else -> json(entry)
        }
    }.getOrNull()

    /** The full config handed to the core: only our TUN inbound and the chosen outbound. */
    fun config(server: Server): String = JSONObject()
        .put("log", JSONObject().put("loglevel", "warning"))
        .put("inbounds", JSONArray().put(JSONObject()
            .put("tag", "tun").put("protocol", "tun")
            .put("settings", JSONObject().put("name", "xray0").put("MTU", 1500))
            .put("sniffing", JSONObject().put("enabled", true).put("destOverride", JSONArray(listOf("http", "tls", "quic"))))))
        .put("outbounds", JSONArray().put(server.outbound))
        .toString()

    private fun json(text: String): Server {
        val root = JSONObject(text)
        val list = root.optJSONArray("outbounds") ?: JSONArray().put(root)
        // Only the proxy outbound is taken: imported inbounds or log paths never reach the core.
        val out = (0 until list.length()).map { list.getJSONObject(it) }.first { it.optString("protocol") in PROXIES }
        out.optJSONObject("settings")?.let { out.put("settings", flatten(it)) }
        return Server(root.optString("remarks").ifBlank { out.getString("protocol") }, out)
    }

    /** Older exports nest the server in "vnext"/"servers", which this core no longer accepts. */
    private fun flatten(settings: JSONObject): JSONObject {
        val server = (settings.optJSONArray("vnext") ?: settings.optJSONArray("servers"))?.optJSONObject(0) ?: return settings
        val user = server.optJSONArray("users")?.optJSONObject(0)
        val flat = JSONObject()
        for (source in listOfNotNull(server, user)) for (key in source.keys()) if (key != "users") flat.put(key, source.get(key))
        return flat
    }

    /** A subscription body: links one per line, usually wrapped in base64. */
    fun subscription(body: String): List<String> {
        val text = if ("://" in body) body else runCatching { b64(body.filterNot { it.isWhitespace() }) }.getOrDefault("")
        return split(text).filter { parse(it) != null }.distinct()
    }

    private fun b64(s: String): String {
        val clean = s.trim().replace('-', '+').replace('_', '/').trimEnd('=')
        return String(Base64.getDecoder().decode(clean + "=".repeat((4 - clean.length % 4) % 4)), Charsets.UTF_8)
    }

    private fun dec(s: String) = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")

    private class Link(link: String) {
        val name = dec(link.substringAfter('#', ""))
        private val uri = URI(link.substringBefore('#').replace(" ", "%20").replace("|", "%7C"))
        val user: String = uri.rawUserInfo.orEmpty()
        val host: String = requireNotNull(uri.host).removeSurrounding("[", "]")
        val port: Int = uri.port.also { require(it in 1..65535) }
        val query: Map<String, String> = uri.rawQuery.orEmpty().split('&').filter { '=' in it }
            .associate { it.substringBefore('=') to dec(it.substringAfter('=')) }
    }

    private fun uriServer(link: String, protocol: String): Server {
        val l = Link(link)
        val id = dec(l.user)
        require(id.isNotEmpty())
        val settings = if (protocol == "vless") {
            val user = JSONObject().put("id", id).put("encryption", l.query["encryption"] ?: "none")
            l.query["flow"]?.takeIf { it.isNotEmpty() }?.let { user.put("flow", it) }
            user.put("address", l.host).put("port", l.port)
        } else {
            JSONObject().put("address", l.host).put("port", l.port).put("password", id)
        }
        val query = if (protocol == "trojan" && "security" !in l.query) l.query + ("security" to "tls") else l.query
        return Server(l.name.ifBlank { l.host }, outbound(protocol, settings, stream(query)))
    }

    private fun vmess(link: String): Server {
        val j = JSONObject(b64(link.substringAfter("://")))
        val host = j.getString("add")
        val settings = JSONObject().put("address", host).put("port", j.getString("port").toInt())
            .put("id", j.getString("id")).put("security", j.optString("scy").ifBlank { "auto" })
        // vmess JSON uses its own key names; map them onto the URI ones.
        val net = j.optString("net").ifBlank { "tcp" }
        val q = mutableMapOf("type" to net, "security" to j.optString("tls"), "headerType" to j.optString("type"))
        for (k in listOf("host", "path", "sni", "alpn", "fp")) if (j.optString(k).isNotEmpty()) q[k] = j.getString(k)
        if (net == "grpc") { q["serviceName"] = j.optString("path"); q["mode"] = j.optString("type") }
        return Server(j.optString("ps").ifBlank { host }, outbound("vmess", settings, stream(q)))
    }

    private fun shadowsocks(link: String): Server {
        var body = link.substringAfter("://").substringBefore('#')
        require("plugin=" !in body) { "plugins are not supported" }
        body = body.substringBefore('?').trimEnd('/')
        if ('@' !in body) body = b64(body)
        val userInfo = body.substringBeforeLast('@')
        val creds = if (':' in userInfo) dec(userInfo) else b64(dec(userInfo))
        val address = body.substringAfterLast('@')
        val host = address.substringBeforeLast(':').removeSurrounding("[", "]")
        val server = JSONObject().put("address", host).put("port", address.substringAfterLast(':').toInt())
            .put("method", creds.substringBefore(':')).put("password", creds.substringAfter(':'))
        val name = dec(link.substringAfter('#', "")).ifBlank { host }
        return Server(name, outbound("shadowsocks", server, null))
    }

    private fun socks(link: String): Server {
        val l = Link(link)
        val server = JSONObject().put("address", l.host).put("port", l.port)
        if (l.user.isNotEmpty()) {
            val creds = if (':' in l.user) dec(l.user) else b64(dec(l.user))
            server.put("user", creds.substringBefore(':')).put("pass", creds.substringAfter(':'))
        }
        return Server(l.name.ifBlank { l.host }, outbound("socks", server, null))
    }

    private fun outbound(protocol: String, settings: JSONObject, stream: JSONObject?): JSONObject {
        val out = JSONObject().put("protocol", protocol).put("settings", settings)
        stream?.let { out.put("streamSettings", it) }
        return out
    }

    private fun stream(q: Map<String, String>): JSONObject {
        fun v(k: String) = q[k]?.takeIf { it.isNotEmpty() }
        val network = when (val t = v("type") ?: "tcp") {
            "h2", "http", "kcp", "quic" -> error("transport $t is not supported")
            "splithttp" -> "xhttp"
            else -> t
        }
        val s = JSONObject().put("network", network)
        val path = v("path")
        val host = v("host")
        fun transport(key: String) = JSONObject().also { o ->
            path?.let { o.put("path", it) }
            host?.let { o.put("host", it) }
            s.put(key, o)
        }
        when (network) {
            "ws" -> transport("wsSettings")
            "httpupgrade" -> transport("httpupgradeSettings")
            "xhttp" -> transport("xhttpSettings").apply {
                v("mode")?.let { put("mode", it) }
                v("extra")?.let { put("extra", JSONObject(it)) }
            }
            "grpc" -> s.put("grpcSettings", JSONObject().put("serviceName", v("serviceName").orEmpty())
                .put("multiMode", v("mode") == "multi").apply { v("authority")?.let { put("authority", it) } })
            "tcp", "raw" -> if (v("headerType") == "http") {
                val request = JSONObject().put("path", JSONArray((path ?: "/").split(',')))
                host?.let { request.put("headers", JSONObject().put("Host", JSONArray(it.split(',')))) }
                s.put("tcpSettings", JSONObject().put("header", JSONObject().put("type", "http").put("request", request)))
            }
        }
        val security = v("security")
        if (security == "tls" || security == "reality") {
            val t = JSONObject()
            (v("sni") ?: host)?.let { t.put("serverName", it) }
            v("fp")?.let { t.put("fingerprint", it) }
            if (security == "tls") {
                v("alpn")?.let { t.put("alpn", JSONArray(it.split(','))) }
            } else {
                t.put("publicKey", v("pbk").orEmpty()).put("shortId", v("sid").orEmpty()).put("spiderX", v("spx").orEmpty())
            }
            s.put("security", security).put("${security}Settings", t)
        }
        return s
    }
}
