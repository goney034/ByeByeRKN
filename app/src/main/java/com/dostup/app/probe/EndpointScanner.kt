package com.dostup.app.probe

import com.dostup.app.awg.AwgParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.random.Random

object WarpEndpoints {
    const val HOST = "engage.cloudflareclient.com"

    // The lists live in EndpointCatalog, so a newer signed copy can replace them at run time.
    val ports: List<Int> get() = EndpointCatalog.current.ports
    val prefixes: List<String> get() = EndpointCatalog.current.prefixes

    /**
     * IPv6 endpoints embed the IPv4 one in their last 32 bits: engage.cloudflareclient.com is
     * 2606:4700:d0::a29f:c001, i.e. 162.159.192.1. IPv6 is often filtered less than IPv4.
     */
    val v6Prefixes: List<String> get() = EndpointCatalog.current.v6Prefixes

    private val wellKnown: List<String> get() = EndpointCatalog.current.wellKnown

    /**
     * Covers every address family, because the data centre a route exits from depends on the
     * family. About one in five is IPv6, free to probe: unreachable ones fail instantly.
     */
    fun sample(count: Int, random: Random = Random.Default): List<String> {
        val catalog = EndpointCatalog.current
        // Names would need DNS, which a scan must not wait for; the catalog may still carry one.
        val result = LinkedHashSet(wellKnown.filter { isLiteral(hostOf(it)) })
        val families = prefixes.shuffled(random)
        var next = 0
        // A small downloaded catalog may hold fewer distinct endpoints than asked for.
        var draws = 0
        while (result.size < count && draws++ < count * MAX_DRAWS_PER_ENDPOINT) {
            val port = ports.random(random)
            result += if (catalog.v6Prefixes.isNotEmpty() && random.nextInt(5) == 0) {
                "[${v6Prefixes.random(random)}%02x]:$port".format(random.nextInt(FIRST_HOST, LAST_HOST + 1))
            } else {
                "${families[next++ % families.size]}${random.nextInt(FIRST_HOST, LAST_HOST + 1)}:$port"
            }
        }
        return result.toList()
    }

    const val V6_FAMILY = "v6"

    /**
     * Every address of a family's /24 is an endpoint (measured: 10 of 10 random hosts in each
     * family answered). The first ten are what every public config generator hands out.
     */
    private const val FIRST_HOST = 1
    private const val LAST_HOST = 254
    private const val MAX_DRAWS_PER_ENDPOINT = 20

    /** Routes in one family tend to share an exit, so results are judged per family. */
    fun familyOf(endpoint: String): String = when {
        endpoint.startsWith("[") -> V6_FAMILY
        endpoint.startsWith(HOST) -> "162.159.192." // what the hostname resolves to
        else -> endpoint.substringBeforeLast(':').substringBeforeLast('.') + "."
    }

    fun hostOf(endpoint: String): String {
        val separator = endpoint.lastIndexOf(':')
        require(separator > 0) { "endpoint must be host:port" }
        return endpoint.substring(0, separator).removePrefix("[").removeSuffix("]")
    }

    fun portOf(endpoint: String): Int = endpoint.substring(endpoint.lastIndexOf(':') + 1).toInt()

    /** An IPv4 or IPv6 address rather than a name: resolving it never touches DNS. */
    fun isLiteral(host: String): Boolean = ':' in host || (host.isNotEmpty() && host.all { it.isDigit() || it == '.' })

    fun resolve(endpoint: String): InetSocketAddress {
        val host = hostOf(endpoint)
        val port = portOf(endpoint)
        return try {
            InetSocketAddress(InetAddress.getByName(host), port)
        } catch (_: Exception) {
            InetSocketAddress.createUnresolved(host, port)
        }
    }
}

class EndpointScanner(
    private val probe: HandshakeProbe,
    /** Turns "host:port" into an address; the app passes one that looks names up outside the tunnel. */
    private val resolve: (String) -> InetSocketAddress = WarpEndpoints::resolve,
) {
    class Hit(val endpoint: String, val params: AwgParams, val rttMs: Long)

    /** Probes every endpoint with every obfuscation variant and returns those that answered, fastest first. */
    suspend fun scan(
        endpoints: List<String>,
        variants: List<AwgParams>,
        onProgress: (done: Int, total: Int, found: Int) -> Unit = { _, _, _ -> },
    ): List<Hit> = scanRoutes(endpoints.flatMap { endpoint -> variants.map { endpoint to it } }, onProgress)

    /** Probes specific endpoint and obfuscation pairs, such as routes remembered for this network. */
    suspend fun scanRoutes(
        routes: List<Pair<String, AwgParams>>,
        onProgress: (done: Int, total: Int, found: Int) -> Unit = { _, _, _ -> },
    ): List<Hit> = scanUntil(routes, onProgress) { false }.orEmpty()

    private sealed interface ProbeEvent {
        class Sent(val socket: DatagramSocket) : ProbeEvent
        class Done(val socket: DatagramSocket?, val hit: Hit?) : ProbeEvent
    }

    /**
     * Only overlap receiving replies with the real tunnel. All probe initiations must have
     * left first, since they use the same WireGuard key. A successful early attempt returns
     * null and closes pending receives. Otherwise the caller gets the full sorted batch.
     */
    suspend fun scanUntil(
        routes: List<Pair<String, AwgParams>>,
        onProgress: (done: Int, total: Int, found: Int) -> Unit = { _, _, _ -> },
        tryEarly: suspend (List<Hit>) -> Boolean,
    ): List<Hit>? = coroutineScope {
        // Each probe emits at most two events, including while the caller is testing a tunnel.
        val events = Channel<ProbeEvent>(Channel.UNLIMITED, onUndeliveredElement = {
            if (it is ProbeEvent.Sent) it.socket.close()
        })
        val semaphore = Semaphore(PARALLELISM)
        for ((endpoint, params) in routes) {
            launch(Dispatchers.IO) {
                semaphore.withPermit {
                    var sent: DatagramSocket? = null
                    val rtt = runCatching {
                        probe.probe(resolve(endpoint), params, TIMEOUT_MS) { socket ->
                            sent = socket
                            if (events.trySend(ProbeEvent.Sent(socket)).isFailure) socket.close()
                        }
                    }.getOrNull()
                    events.trySend(ProbeEvent.Done(sent, rtt?.let { Hit(endpoint, params, it) }))
                }
            }
        }
        val waiting = mutableSetOf<DatagramSocket>()
        val hits = mutableListOf<Hit>()
        var done = 0
        var evaluatedHits = 0
        try {
            while (done < routes.size) {
                ensureActive()
                when (val event = events.receive()) {
                    is ProbeEvent.Sent -> waiting.add(event.socket)
                    is ProbeEvent.Done -> {
                        event.socket?.let { waiting.remove(it) }
                        event.hit?.let { hits.add(it) }
                        onProgress(++done, routes.size, hits.size)
                    }
                }
                if (waiting.isNotEmpty() && done + waiting.size == routes.size && hits.size > evaluatedHits) {
                    evaluatedHits = hits.size
                    if (tryEarly(hits.sortedBy { it.rttMs })) return@coroutineScope null
                }
            }
            hits.sortedBy { it.rttMs }
        } finally {
            waiting.forEach { it.close() }
            events.cancel()
        }
    }

    private companion object {
        const val PARALLELISM = 24
        const val TIMEOUT_MS = 1500
    }
}
