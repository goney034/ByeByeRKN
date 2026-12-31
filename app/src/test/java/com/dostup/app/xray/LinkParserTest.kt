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
            val server = parse(link).outbound.getJSONObject("settings")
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

    @Test fun oldNestedJsonIsFlattened() {
        val s = parse("""{"protocol":"vless","settings":{"vnext":[{"address":"h.com","port":443,"users":[{"id":"u"}]}]}}""")
        assertEquals("u", s.outbound.getJSONObject("settings").getString("id"))
        assertEquals("h.com", s.outbound.getJSONObject("settings").getString("address"))
    }

    @Test fun subscriptionPlainAndBase64() {
        val lines = "trojan://pw@h.com:443\nrubbish\nvless://id@h.com:443?security=tls"
        assertEquals(2, LinkParser.subscription(lines).size)
        assertEquals(2, LinkParser.subscription(b64(lines)).size)
        assertEquals(0, LinkParser.subscription("<html>nope</html>").size)
    }

    /** Writes outbound-only configs that CI loads with the real core (see build-apk.yml). */
    @Test fun writeConfigsForTheCore() {
        val id = "11111111-1111-1111-1111-111111111111"
        val links = listOf(
            "vless://$id@example.com:443?security=reality&pbk=Z84J2IelR9ch3k8VtlVhhs5ycBUlXA7wHBWcBrjqnAw&sid=ab&sni=a.com&fp=chrome&flow=xtls-rprx-vision",
            "vless://$id@example.com:443?security=tls&type=ws&path=%2Fp&host=a.com",
            "vless://$id@example.com:443?security=tls&type=grpc&serviceName=s",
            "vless://$id@example.com:443?security=tls&type=xhttp&path=%2Fx",
            "vmess://" + b64("""{"add":"example.com","port":"443","id":"$id","net":"tcp","tls":"tls"}"""),
            "trojan://pw@example.com:443",
            "ss://${b64("aes-256-gcm:pw")}@example.com:8388",
            "socks://${b64("u:p")}@example.com:1080",
            """{"protocol":"vless","settings":{"vnext":[{"address":"example.com","port":443,"users":[{"id":"$id","encryption":"none"}]}]},"streamSettings":{"security":"tls"}}""",
        )
        val dir = java.io.File("build/xray-configs").apply { mkdirs() }
        links.forEachIndexed { i, link ->
            val config = JSONObject(LinkParser.config(parse(link)))
            config.remove("inbounds")
            dir.resolve("$i.json").writeText(config.toString())
        }
    }

    @Test fun rubbishAndEncryptedAreRejected() {
        assertNull(LinkParser.parse("NPVT1\nabc,def,ghi"))
        assertNull(LinkParser.parse("vless://nohost"))
    }
}
