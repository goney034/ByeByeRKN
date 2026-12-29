package com.dostup.app.data

import com.dostup.app.masque.MasqueRoute
import com.dostup.app.masque.MasqueTarget
import com.dostup.app.probe.WarpEndpoints
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the app has learned about routes on one network (a Wi-Fi or a mobile operator), so it
 * starts from what worked here instead of from what worked somewhere else.
 *
 * The exit data centre depends on the address family (162.159.192.x may leave via Helsinki while
 * 8.x.x.x leaves via Moscow), so bad results are remembered per family and expire: routing changes.
 */
class RouteBook(
    private val routes: MutableList<Route> = mutableListOf(),
    private val badFamilies: MutableMap<String, Long> = hashMapOf(),
    private var masque: MasqueResult? = null,
    /** When every MASQUE route failed here, so searches skip it for a while. */
    private var masqueFailedAt: Long = 0,
) {
    class Route(val candidate: Candidate, val check: RouteCheck, val okAt: Long, val failures: Int) {
        val good get() = check.accepted
    }

    data class MasqueResult(
        val route: MasqueRoute, val check: RouteCheck, val okAt: Long, val failures: Int,
        val target: MasqueTarget? = null,
    ) {
        val good get() = check.accepted
    }

    fun savedTarget(now: Long): MasqueTarget? =
        masque?.takeIf { it.failures == 0 && now - it.okAt < ROUTE_TTL_MS }?.target

    /** The MASQUE route that was fully good here, worth trying before a fresh scan. */
    fun knownMasque(now: Long): MasqueRoute? = masque?.takeIf { (it.good || it.check.retryDue(it.okAt, now)) && now - it.okAt < ROUTE_TTL_MS }?.route

    /** A fresh MASQUE success can be more recent than every cached AWG route. */
    fun preferMasque(now: Long): Boolean {
        val last = masque ?: return false
        return knownMasque(now) != null && last.failures == 0 &&
            routes.none { it.good && it.failures == 0 && it.okAt >= last.okAt }
    }

    /** Seed the first quick search with all verified routes, including regional fallbacks. */
    fun forQuickConnect(): RouteBook = RouteBook(
        routes.map { Route(it.candidate, RouteCheck.QUICK, it.okAt, it.failures) }.toMutableList(),
        masque = masque?.let { it.copy(check = RouteCheck.QUICK) },
    )

    fun isMasqueFailing(now: Long): Boolean = now - masqueFailedAt < BAD_FAMILY_TTL_MS

    fun recordMasqueSuccess(route: MasqueRoute, check: RouteCheck, now: Long, target: MasqueTarget? = null) {
        masque = MasqueResult(route, check, now, 0, target)
        masqueFailedAt = 0
    }

    fun recordMasqueFailure(route: MasqueRoute) {
        val known = masque?.takeIf { it.route == route } ?: return
        masque = if (known.failures + 1 >= MAX_FAILURES) null else known.copy(failures = known.failures + 1)
    }

    /** Every MASQUE route was tried here and none connected. */
    fun recordMasqueUnreachable(now: Long) {
        masqueFailedAt = now
    }

    fun clearMasqueUnreachable() {
        masqueFailedAt = 0
    }

    /** Remembered routes worth trying, the most trustworthy first. */
    fun known(now: Long): List<Candidate> = routes
        .filter { now - it.okAt < ROUTE_TTL_MS }
        .sortedWith(compareByDescending<Route> { it.good }.thenBy { it.failures }.thenByDescending { it.okAt })
        .map { it.candidate }

    /** Routes that were fully good here: the ones worth reconnecting to. */
    fun knownGood(now: Long): List<Candidate> {
        val good = routes.filter { it.good || it.check.retryDue(it.okAt, now) }.map { it.candidate }
        return known(now).filter { candidate -> good.any { it === candidate } }
    }

    /** The best route that worked with caveats, kept as a fallback rather than tried first. */
    fun knownFallback(now: Long): Candidate? {
        val degraded = routes.filter { !it.good }.map { it.candidate }
        return known(now).firstOrNull { candidate -> degraded.any { it === candidate } }
    }

    fun recordSuccess(candidate: Candidate, check: RouteCheck, now: Long) {
        routes.removeAll { it.candidate.sameRoute(candidate) }
        routes.add(Route(candidate, check, now, 0))
        val family = WarpEndpoints.familyOf(candidate.endpoint)
        when (check) {
            RouteCheck.RUSSIAN_EXIT -> badFamilies[family] = now
            RouteCheck.UNKNOWN_REGION -> Unit
            else -> badFamilies.remove(family)
        }
        trim(now)
    }

    /** A route that stopped working loses trust and is forgotten after a few failures. */
    fun recordFailure(candidate: Candidate) {
        val index = routes.indexOfFirst { it.candidate.sameRoute(candidate) }
        if (index < 0) return
        val route = routes[index]
        if (route.failures + 1 >= MAX_FAILURES) {
            routes.removeAt(index)
        } else {
            routes[index] = Route(route.candidate, route.check, route.okAt, route.failures + 1)
        }
    }

    fun isBadFamily(endpoint: String, now: Long): Boolean =
        badFamilies[WarpEndpoints.familyOf(endpoint)]?.let { now - it < BAD_FAMILY_TTL_MS } ?: false

    /**
     * Which of the endpoints that answered a probe to try, in order: one per address family,
     * since the exit depends on the family, and families already known to be bad go last.
     * Among the rest IPv6 goes after IPv4: on mobile it answered a probe while the tunnel over it
     * then never completed a handshake, which cost a full timeout.
     */
    fun attemptOrder(hits: List<Candidate>, now: Long): List<Candidate> {
        val perFamily = hits.distinctBy { WarpEndpoints.familyOf(it.endpoint) }
        val (bad, fresh) = perFamily.partition { isBadFamily(it.endpoint, now) }
        return fresh.sortedBy { WarpEndpoints.familyOf(it.endpoint) == WarpEndpoints.V6_FAMILY } + bad
    }

    private fun trim(now: Long) {
        routes.removeAll { now - it.okAt >= ROUTE_TTL_MS }
        known(now).drop(MAX_ROUTES).forEach { dropped -> routes.removeAll { it.candidate === dropped } }
    }

    fun toJson(): String = JSONObject()
        .put("routes", JSONArray().apply {
            routes.forEach {
                put(JSONObject().put("c", it.candidate.toJson()).put("good", it.good).put("check", it.check.name).put("okAt", it.okAt).put("failures", it.failures))
            }
        })
        .put("bad", JSONObject().apply { badFamilies.forEach { (family, at) -> put(family, at) } })
        .put("masqueFailedAt", masqueFailedAt)
        .apply {
            masque?.let {
                put("masque", JSONObject().put("route", it.route.name).put("good", it.good).put("check", it.check.name).put("okAt", it.okAt).put("failures", it.failures)
                    .put("endpoint", it.target?.endpoint).put("sni", it.target?.sni))
            }
        }
        .toString()

    companion object {
        const val MAX_ROUTES = 6
        const val MAX_FAILURES = 3
        const val ROUTE_TTL_MS = 7L * 24 * 3600 * 1000
        const val BAD_FAMILY_TTL_MS = 24L * 3600 * 1000

        fun fromJson(json: String): RouteBook = runCatching {
            val root = JSONObject(json)
            val routes = mutableListOf<Route>()
            val array = root.getJSONArray("routes")
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                // Ignore retired presets without losing the other routes for this network.
                val candidate = runCatching { Candidate.fromJson(item.getString("c")) }.getOrNull() ?: continue
                routes += Route(
                    candidate,
                    RouteCheck.restore(item.optString("check"), item.getBoolean("good")),
                    item.getLong("okAt"),
                    item.getInt("failures"),
                )
            }
            val bad = hashMapOf<String, Long>()
            val badJson = root.getJSONObject("bad")
            badJson.keys().forEach { bad[it] = badJson.getLong(it) }
            // Books saved before MASQUE existed simply have no MASQUE results.
            val masque = root.optJSONObject("masque")?.let {
                runCatching {
                    val route = MasqueRoute.valueOf(it.getString("route"))
                    val check = RouteCheck.restore(it.optString("check"), it.getBoolean("good"))
                    val target = it.optString("endpoint").takeIf(String::isNotBlank)?.let { endpoint ->
                        MasqueTarget(route, endpoint, it.optString("sni"))
                    }
                    MasqueResult(route, check, it.getLong("okAt"), it.getInt("failures"), target)
                }.getOrNull()
            }
            RouteBook(routes, bad, masque, root.optLong("masqueFailedAt", 0))
        }.getOrDefault(RouteBook())
    }
}
