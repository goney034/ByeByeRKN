package com.dostup.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrafficTest {
    @Test
    fun usesActualTimeAndKeepsTotals() {
        val meter = TrafficMeter()
        assertNull(meter.sample(Traffic(600, 50), 100).rxPerSecond)
        assertEquals(Traffic(3600, 800, 2000, 500), meter.sample(Traffic(3600, 800), 1600))
        assertEquals(Traffic(3600, 800, 0, 0), meter.sample(Traffic(3600, 800), 2600))
    }

    @Test
    fun counterResetOrClockAnomalyDoesNotCauseASpike() {
        val meter = TrafficMeter()
        meter.sample(Traffic(2000, 1000), 0)
        assertEquals(Traffic(50, 1100, null, 100), meter.sample(Traffic(50, 1100), 1000))
        assertEquals(Traffic(60, 1200), meter.sample(Traffic(60, 1200), 1000))
        assertEquals(Traffic(80, 1250, 20, 50), meter.sample(Traffic(80, 1250), 2000))
    }

    @Test
    fun responseLevelsUseDistinctBarCountsAndAnUnknownState() {
        assertEquals(0, ResponseLevel.of(null).bars)
        assertEquals(3, ResponseLevel.of(0).bars)
        assertEquals(3, ResponseLevel.of(100).bars)
        assertEquals(2, ResponseLevel.of(101).bars)
        assertEquals(2, ResponseLevel.of(200).bars)
        assertEquals(1, ResponseLevel.of(201).bars)
    }
}
