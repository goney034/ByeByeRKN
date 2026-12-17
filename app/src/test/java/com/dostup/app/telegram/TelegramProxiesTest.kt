package com.dostup.app.telegram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TelegramProxiesTest {
    private val key = "1234567890abcdef".repeat(2)

    @Test
    fun cacheExpiresAfterOneDay() {
        val savedAt = 123456789L
        assertTrue(TelegramProxies.fresh(savedAt, savedAt))
        assertTrue(TelegramProxies.fresh(savedAt, savedAt + 86_399_999))
        assertFalse(TelegramProxies.fresh(savedAt, savedAt + 86_400_000))
        assertFalse(TelegramProxies.fresh(savedAt, savedAt - 1))
        assertFalse(TelegramProxies.fresh(0, 1000))
    }

    @Test
    fun proxyUsesOnlySwitchAndPlatformSupport() {
        assertTrue(TelegramProxies.shouldUse(enabled = true, available = true))
        assertFalse(TelegramProxies.shouldUse(enabled = false, available = true))
        assertFalse(TelegramProxies.shouldUse(enabled = true, available = false))
        assertFalse(TelegramProxies.shouldUse(enabled = false, available = false))
    }

    @Test
    fun acceptsFeedFormatsAndRemovesDuplicates() {
        val links = listOf(
            "\uFEFFhttps://t.me/proxy?server=192.0.2.1&port=443&secret=$key",
            "tg://proxy?port=443&secret=$key&server=192.0.2.1",
            "tg://proxy?server=192.0.2.2&port=80&secret=$key",
            "tg://proxy?server=192.0.2.3&port=443&secret=ee${key}6578616d706c652e6f7267",
        )
        val result = TelegramProxies.parseList(links.joinToString("\r\n"))
        assertEquals(listOf("192.0.2.1", "192.0.2.2"), result.map { it.server })
        assertEquals(443, result.first().port)
    }

    @Test
    fun rejectsInvalidOrUnrelatedLinks() {
        val links = listOf(
            "https://t.me.evil.org/proxy?server=example.org&port=443&secret=$key",
            "tg://proxy?server=127.0.0.1&port=443&secret=$key",
            "tg://proxy?server=192.168.0.1&port=443&secret=$key",
            "tg://proxy?server=example.org%26x%3D1&port=443&secret=$key",
            "tg://proxy?server=192.0.2.1&port=443&secret=invalid",
            "tg://proxy?server=192.0.2.1&port=65536&secret=$key",
            "tg://proxy?server=example.org&server=other.example&port=443&secret=$key",
        )
        assertTrue(TelegramProxies.parseList(links.joinToString("\n")).isEmpty())
    }
}
