package com.dostup.app.probe

import kotlin.math.abs
import kotlin.math.roundToLong

/** What repeated probes of one route measured. A null sample is a probe nothing answered. */
class RouteQuality(samples: List<Long?>) {
    private val answered = samples.filterNotNull()
    val lossPercent: Int = if (samples.isEmpty()) 100 else (samples.size - answered.size) * 100 / samples.size
    val medianMs: Long? = answered.sorted().getOrNull(answered.size / 2)

    /** Mean difference between consecutive replies. */
    val jitterMs: Long =
        if (answered.size < 2) 0 else answered.zipWithNext { a, b -> abs(a - b) }.average().roundToLong()

    /** Lower is better. In a game a lost packet hurts far more than a few milliseconds. */
    val score: Long = medianMs?.let { it + 2 * jitterMs + 10 * lossPercent } ?: Long.MAX_VALUE
}
