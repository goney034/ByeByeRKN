package com.dostup.app.vpn

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ReserveProbeTest {
    @Test
    fun confirmedWarpDoesNotNeedAnInternetProbe() = runBlocking {
        val exit = ExitInfo("HEL", "RU", "", true)
        assertEquals(ReserveProbe.Result.Warp(exit), ReserveProbe.decide(exit) { error("unexpected probe") })
    }

    @Test
    fun explicitWarpOffCannotPassWithOrdinaryInternet() = runBlocking {
        val exit = ExitInfo("HEL", "RU", "", false)
        assertEquals(ReserveProbe.Result.Failed, ReserveProbe.decide(exit) { error("unexpected probe") })
    }

    @Test
    fun onlyExpectedInternetResponseCountsAndNeverConfirmsWarp() = runBlocking {
        assertEquals(ReserveProbe.Result.InternetOnly, ReserveProbe.decide(null) { 204 })
        for (code in listOf(null, 200, 302, 401, 500)) {
            assertEquals(ReserveProbe.Result.Failed, ReserveProbe.decide(null) { code })
        }
    }
}
