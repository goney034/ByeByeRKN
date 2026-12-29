package com.dostup.app.xray

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class LinkParserTest {
    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray())
    private fun parse(s: String) = LinkParser.parse(s)!!

    @Test fun vlessReality() {
        val s = parse("vless://uuid@example.com:443?type=tcp&security=reality&pbk=KEY&sid=ab&sni=a.com&flow=xtls-rprx-vision#My%20Server")
        assertEquals("My Server", s.name)
        val stream = s.outbound.getJSONObject("streamSettings")
        assertEquals("KEY", stream.getJSONObject("realitySettings").getString("publicKey"))
    }

    @Test fun vmessWs() {
        val s = parse("vmess://" + b64("""{"ps":"v","add":"1.2.3.4","port":"80","id":"u","net":"ws","path":"/p","host":"h.com"}"""))
        assertEquals("/p", s.outbound.getJSONObject("streamSettings").getJSONObject("wsSettings").getString("path"))
    }

    @Test fun trojanDefaultsToTls() =
        assertEquals("tls", parse("trojan://pw@h.com:443").outbound.getJSONObject("streamSettings").getString("security"))

    @Test fun shadowsocksBothForms() {
        for (link in listOf("ss://${b64("aes-256-gcm:pw")}@h.com:8388#a", "ss://${b64("aes-256-gcm:pw@h.com:8388")}#a")) {
            val server = parse(link).outbound.getJSONObject("settings").getJSONArray("servers").getJSONObject(0)
            assertEquals("pw", server.getString("password"))
            assertEquals(8388, server.getInt("port"))
        }
    }

    @Test fun jsonKeepsOnlyTheProxyOutbound() {
        val s = parse("""{"inbounds":[{"port":1}],"outbounds":[{"protocol":"freedom"},{"protocol":"socks","settings":{}}]}""")
        val config = JSONObject(LinkParser.config(s))
        assertEquals("tun", config.getJSONArray("inbounds").getJSONObject(0).getString("protocol"))
        assertEquals("socks", config.getJSONArray("outbounds").getJSONObject(0).getString("protocol"))
    }

    @Test fun rubbishAndEncryptedAreRejected() {
        assertNull(LinkParser.parse("NPVT1\nabc,def,ghi"))
        assertNull(LinkParser.parse("vless://nohost"))
    }
}
