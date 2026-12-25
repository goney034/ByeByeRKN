package com.dostup.app.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteQualityTest {
    @Test
    fun measuresLossMedianAndJitter() {
        val q = RouteQuality(listOf(50L, 60L, null, 50L))
        assertEquals(25, q.lossPercent)
        assertEquals(50L, q.medianMs)
        assertEquals(10L, q.jitterMs)
    }

    @Test
    fun steadyRouteBeatsFasterLossyOne() {
        assertTrue(RouteQuality(listOf(90L, 90L, 90L, 90L)).score < RouteQuality(listOf(40L, null, 40L, 40L)).score)
    }

    @Test
    fun deadRouteIsWorst() {
        assertEquals(Long.MAX_VALUE, RouteQuality(listOf(null, null)).score)
        assertEquals(100, RouteQuality(emptyList()).lossPercent)
    }
}
