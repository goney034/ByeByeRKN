package com.dostup.app.masque

/** The ways to reach WARP over MASQUE, in the order they are tried. */
enum class MasqueRoute(val title: String, val http2: Boolean, val disguisedSni: Boolean) {
    /** QUIC and HTTP/3 like the official client, with an ordinary site's name in the TLS handshake. */
    HTTP3("HTTP/3", http2 = false, disguisedSni = true),
    /** TCP and HTTP/2, for networks that drop UDP to unknown addresses. */
    HTTP2("HTTP/2", http2 = true, disguisedSni = true),
    /** As the official client shows itself, in case Cloudflare stops accepting other names. */
    HTTP3_PLAIN("HTTP/3", http2 = false, disguisedSni = false),
}

/** Only automatic names from the current catalog are eligible for reuse. */
data class MasqueTarget(val route: MasqueRoute, val endpoint: String, val sni: String) {
    companion object {
        fun select(
            route: MasqueRoute, endpoint: String, manualSni: String, saved: MasqueTarget?,
            catalog: List<String>, randomSni: () -> String,
        ): MasqueTarget {
            if (!route.disguisedSni) return MasqueTarget(route, endpoint, "")
            if (manualSni.isNotBlank()) return MasqueTarget(route, endpoint, manualSni)
            // A new registration may have a different endpoint and key.
            if (saved != null && saved.route == route && saved.endpoint == endpoint && saved.sni in catalog) return saved
            return MasqueTarget(route, endpoint, randomSni())
        }
    }
}
