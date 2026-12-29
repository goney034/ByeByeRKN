package com.dostup.app.data

/** Evaluated only after a working WARP tunnel has been confirmed. */
enum class RouteCheck {
    PASSED, QUICK, RUSSIAN_EXIT, UNKNOWN_REGION, NETWORK_PENDING, TELEGRAM_UNREACHABLE;

    val accepted get() = this == PASSED || this == QUICK
    val temporary get() = !accepted && this != RUSSIAN_EXIT

    fun retryDue(checkedAt: Long, now: Long) = temporary && now - checkedAt >= 120_000L

    companion object {
        fun restore(saved: String, good: Boolean): RouteCheck =
            entries.find { it.name == saved } ?: if (good) PASSED else RUSSIAN_EXIT
    }
}
