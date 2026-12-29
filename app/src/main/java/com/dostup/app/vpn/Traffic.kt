package com.dostup.app.vpn

data class Traffic(
    val rx: Long = 0,
    val tx: Long = 0,
    val rxPerSecond: Long? = null,
    val txPerSecond: Long? = null,
)

/** One meter per VPN session. Use elapsed time since the last read, including scheduling delays. */
internal class TrafficMeter {
    private var previous: Traffic? = null
    private var previousAt = 0L

    fun sample(current: Traffic, elapsedMs: Long): Traffic {
        val last = previous
        val interval = elapsedMs - previousAt
        previous = current
        previousAt = elapsedMs
        if (last == null || interval <= 0) return current
        fun rate(total: Long, before: Long): Long? =
            if (total < before) null else ((total - before) * 1000.0 / interval).toLong()
        return current.copy(rxPerSecond = rate(current.rx, last.rx), txPerSecond = rate(current.tx, last.tx))
    }
}

internal enum class ResponseLevel(val bars: Int) {
    UNKNOWN(0), SLOW(1), FAIR(2), GOOD(3);

    companion object {
        fun of(ms: Long?) = when {
            ms == null || ms < 0 -> UNKNOWN
            ms <= 100 -> GOOD
            ms <= 200 -> FAIR
            else -> SLOW
        }
    }
}
